package com.droiddesktop.launcher.daemon

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import com.droiddesktop.launcher.tiling.PixelRect
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * Privileged standalone daemon executed via:
 * `app_process /system/bin com.droiddesktop.launcher.daemon.DroidDesktopDaemonMain --port <port> --token <token>`
 *
 * Binds exclusively to loopback (`127.0.0.1`) with constant-time 256-bit token authentication,
 * allowing DroidDesktop to stay fully functional on mobile data or after disconnecting Wireless
 * Debugging until reboot.
 */
object DroidDesktopDaemonMain {

    private const val TAG = "DroidDesktopDaemon"
    private const val LOOPBACK_HOST = "127.0.0.1"
    private const val SERVER_BACKLOG = 8
    private const val AUTH_TIMEOUT_MS = 5000
    private const val MAX_TASKS = 32
    private const val INVALID_DISPLAY = -1
    private const val SHELL_CALLING_PACKAGE = "com.android.shell"
    private const val WINDOWING_MODE_FULLSCREEN = 1
    private const val WINDOWING_MODE_FREEFORM = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
    private const val ACTIVITY_TYPE_STANDARD = 1
    private const val ACTIVITY_TYPE_HOME = 2
    private const val ACTIVITY_TYPE_RECENTS = 3
    private const val RESIZE_MODE_FORCED = 2
    private const val RESIZE_MODE_USER_FORCED = 3
    private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
    private const val CLICK_HOLD_MS = 12L
    private const val DOUBLE_CLICK_GAP_MS = 28L
    private const val CLICK_TAIL_PAD_MS = 2L
    private const val MS_TO_NS = 1_000_000L
    private const val LAUNCH_RESIZE_ATTEMPTS = 90
    private const val RESTORE_PRIMARY_ATTEMPTS = 35
    private const val RESTORE_FALLBACK_ATTEMPTS = 50
    private const val LAUNCH_RESIZE_POLL_MS = 4L
    private const val SETTLE_CHECK_DELAY_MS = 24L
    private const val BOUNDS_DRIFT_TOLERANCE_PX = 12

    private val WHITESPACE_REGEX = Regex("\\s+")

    private data class PendingResize(
        val seq: Long,
        val rect: Rect
    )

    private class ClickState(
        var downTimeMs: Long = 0L,
        var downOk: Boolean = false
    )

    private class TaskFieldCache(clazz: Class<*>) {
        val taskIdField: Field? = findFieldUncached(clazz, "taskId")
        val idField: Field? = findFieldUncached(clazz, "id")
        val isVisibleField: Field? = findFieldUncached(clazz, "isVisible")
        val isFocusedField: Field? = findFieldUncached(clazz, "isFocused")
        val configurationField: Field? = findFieldUncached(clazz, "configuration")
        val topActivityField: Field? = findFieldUncached(clazz, "topActivity")
        val baseActivityField: Field? = findFieldUncached(clazz, "baseActivity")
        val realActivityField: Field? = findFieldUncached(clazz, "realActivity")
    }

    private class WindowConfigMethodCache(clazz: Class<*>) {
        val getBounds: Method? = findMethodSafe(clazz, "getBounds")
        val getWindowingMode: Method? = findMethodSafe(clazz, "getWindowingMode")
        val getActivityType: Method? = findMethodSafe(clazz, "getActivityType")
    }

    private val reflectionLock = Any()
    private val densityLock = Any()
    private val systemOverrideLock = Any()
    private val running = AtomicBoolean(true)
    private val activeAuthenticatedClients = AtomicInteger(0)
    private val resizeSeqGen = AtomicLong(0L)
    private val latestTaskResizeSeq = ConcurrentHashMap<Int, Long>()
    private val pendingResizeRects = ConcurrentHashMap<Int, PendingResize>()
    private val resizeWorkerActive = ConcurrentHashMap<Int, AtomicBoolean>()
    private val taskResizeLocks = ConcurrentHashMap<Int, Any>()
    private val densitySeqGen = AtomicLong(0L)
    private val latestDensitySeq = AtomicLong(0L)

    @Volatile
    private var customDensityApplied = false

    @Volatile
    private var fastAnimationsApplied = false
    private var savedWindowAnimScale: String? = null
    private var savedTransitionAnimScale: String? = null

    @Volatile
    private var navBarHiddenApplied = false
    private var savedPolicyControl: String? = null

    @Volatile
    private var freeformSettingsApplied = false
    private val savedFreeformSettings = HashMap<String, String?>()
    private val freeformSettingKeys = listOf(
        "enable_freeform_support",
        "force_resizable_activities",
        "enable_non_resizable_multi_window",
        "freeform_window_management"
    )

    private val asyncPool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "DroidDesktop-DaemonAsync").apply { isDaemon = true }
    }
    private val inputQueue = OrderedInputQueue(
        workerName = "DroidDesktop-DaemonInput",
        onError = { err -> Log.w(TAG, "Ordered input worker failed", err) }
    )

    private val taskFieldCache = ConcurrentHashMap<Class<*>, TaskFieldCache>()
    private val windowConfigMethodCache = ConcurrentHashMap<Class<*>, WindowConfigMethodCache>()
    private val configGetWindowConfigCache = ConcurrentHashMap<Class<*>, Optional<Method>>()
    private val configWindowConfigFieldCache = ConcurrentHashMap<Class<*>, Optional<Field>>()

    @Volatile
    private var serverSocketRef: ServerSocket? = null

    @Volatile
    private var amInstance: Any? = null
    @Volatile
    private var amStartActivityRef: StartActivitySignatureMatcher.StartActivityMethodRef? = null
    @Volatile
    private var amMoveTaskToFrontMethod: Method? = null
    @Volatile
    private var amMoveTaskToFrontArity: Int = 0
    @Volatile
    private var getCurrentUserMethod: Method? = null
    @Volatile
    private var getCurrentUserResolved = false

    @Volatile
    private var atmInstance: Any? = null
    @Volatile
    private var atmStartActivityRef: StartActivitySignatureMatcher.StartActivityMethodRef? = null
    @Volatile
    private var getTasksMethod: Method? = null
    @Volatile
    private var getTasksArity: Int = 0
    @Volatile
    private var resizeTaskMethod: Method? = null
    @Volatile
    private var startActivityFromRecentsMethod: Method? = null
    @Volatile
    private var removeTaskMethod: Method? = null
    @Volatile
    private var moveTaskToBackMethod: Method? = null
    @Volatile
    private var moveTaskToBackArity: Int = 0
    @Volatile
    private var setFocusedTaskMethod: Method? = null
    @Volatile
    private var legacySetTaskWindowingModeMethod: Method? = null
    @Volatile
    private var setLaunchWindowingModeMethod: Method? = null
    @Volatile
    private var setLaunchWindowingModeResolved = false

    @Volatile
    private var inputManagerInstance: Any? = null
    @Volatile
    private var injectInputEventMethod: Method? = null
    @Volatile
    private var setDisplayIdMethod: Method? = null
    @Volatile
    private var setPointerIconTypeMethod: Method? = null
    @Volatile
    private var setActionButtonMethod: Method? = null

    @JvmStatic
    fun main(args: Array<String>) {
        runCatching {
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper()
            }
        }
        val config = parseArgs(args)
        if (config == null) {
            System.err.println("Usage: DroidDesktopDaemonMain --port <1..65535> --token <token>")
            exitProcess(2)
        }

        val (port, token) = config
        val expectedTokenBytes = token.toByteArray(StandardCharsets.UTF_8)
        val clientPool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "DroidDesktop-DaemonClient").apply { isDaemon = true }
        }

        val serverSocket = try {
            ServerSocket(port, SERVER_BACKLOG, InetAddress.getByName(LOOPBACK_HOST)).apply {
                reuseAddress = true
            }
        } catch (err: Throwable) {
            System.err.println("Failed to bind $LOOPBACK_HOST:$port: ${err.message}")
            exitProcess(3)
        }
        serverSocketRef = serverSocket

        try {
            while (running.get() && !serverSocket.isClosed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    if (!running.get() || serverSocket.isClosed) break
                    continue
                }
                clientPool.execute {
                    handleClient(client, expectedTokenBytes)
                }
            }
        } finally {
            restoreAllSystemOverridesImmediate()
            runCatching { serverSocket.close() }
            clientPool.shutdownNow()
            inputQueue.shutdown()
            asyncPool.shutdownNow()
        }
    }

    private fun parseArgs(args: Array<String>): Pair<Int, String>? {
        var port: Int? = null
        var token: String? = null
        var idx = 0
        while (idx < args.size) {
            when (args[idx]) {
                "--port" -> {
                    if (idx + 1 < args.size) {
                        port = args[idx + 1].toIntOrNull()
                        idx += 2
                    } else {
                        return null
                    }
                }
                "--token" -> {
                    if (idx + 1 < args.size) {
                        token = args[idx + 1]
                        idx += 2
                    } else {
                        return null
                    }
                }
                else -> idx++
            }
        }
        val validPort = port ?: return null
        val validToken = token?.takeIf { it.isNotBlank() } ?: return null
        if (validPort !in 1..65535) return null
        return validPort to validToken
    }

    private fun handleClient(socket: Socket, expectedTokenBytes: ByteArray) {
        var authenticated = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = AUTH_TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))

            val authLine = reader.readLine()
            val prefix = "${DaemonProtocol.CMD_AUTH} "
            if (authLine == null || !authLine.startsWith(prefix)) {
                writeLine(writer, "${DaemonProtocol.RESP_ERR} UNAUTHORIZED")
                return
            }

            val providedBytes = authLine.substring(prefix.length).toByteArray(StandardCharsets.UTF_8)
            if (!MessageDigest.isEqual(expectedTokenBytes, providedBytes)) {
                writeLine(writer, "${DaemonProtocol.RESP_ERR} UNAUTHORIZED")
                return
            }

            socket.soTimeout = 0
            writeLine(writer, DaemonProtocol.RESP_OK)
            authenticated = true
            activeAuthenticatedClients.incrementAndGet()

            while (running.get() && !socket.isClosed) {
                val line = reader.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val (response, shouldShutdown) = dispatchCommand(trimmed)
                writeLine(writer, response)
                if (shouldShutdown) {
                    running.set(false)
                    setSystemCursorVisibility(true)
                    restoreAllSystemOverridesImmediate()
                    inputQueue.shutdown()
                    runCatching { socket.close() }
                    runCatching { serverSocketRef?.close() }
                    exitProcess(0)
                }
            }
        } catch (_: Throwable) {
            // Client disconnected or timed out.
        } finally {
            if (authenticated) {
                setSystemCursorVisibility(true)
                val remaining = activeAuthenticatedClients.decrementAndGet().coerceAtLeast(0)
                if (remaining == 0) {
                    restoreAllSystemOverridesImmediate()
                }
            }
            runCatching { socket.close() }
        }
    }

    private fun writeLine(writer: BufferedWriter, line: String) {
        writer.write(line)
        writer.write('\n'.code)
        writer.flush()
    }

    private fun dispatchCommand(line: String): Pair<String, Boolean> {
        val parts = line.split(WHITESPACE_REGEX)
        val cmd = parts[0]
        return when (cmd) {
            DaemonProtocol.CMD_PING -> DaemonProtocol.RESP_PONG to false

            DaemonProtocol.CMD_ENABLE_FREEFORM -> {
                asyncPool.execute { enableFreeformSettings() }
                DaemonProtocol.RESP_OK to false
            }

            DaemonProtocol.CMD_GET_VISIBLE_TASKS -> {
                val encoded = DaemonProtocol.encodeTaskList(getVisibleTasks())
                "${DaemonProtocol.RESP_OK} $encoded" to false
            }

            DaemonProtocol.CMD_LAUNCH_FREEFORM -> {
                if (parts.size < 7) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val l = parts[3].toIntOrNull()
                    val t = parts[4].toIntOrNull()
                    val r = parts[5].toIntOrNull()
                    val b = parts[6].toIntOrNull()
                    if (l == null || t == null || r == null || b == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        val pkg = parts[1]
                        val cls = parts[2]
                        asyncPool.execute { launchComponentInFreeform(pkg, cls, l, t, r, b) }
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_RESTORE_FREEFORM -> {
                if (parts.size < 8) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val taskId = parts[1].toIntOrNull()
                    val l = parts[4].toIntOrNull()
                    val t = parts[5].toIntOrNull()
                    val r = parts[6].toIntOrNull()
                    val b = parts[7].toIntOrNull()
                    if (taskId == null || l == null || t == null || r == null || b == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        val pkg = parts[2]
                        val clsOrDash = parts[3]
                        asyncPool.execute {
                            restoreComponentInFreeform(taskId, pkg, clsOrDash, l, t, r, b)
                        }
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_RESIZE_TASK -> {
                if (parts.size < 6) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val taskId = parts[1].toIntOrNull()
                    val l = parts[2].toIntOrNull()
                    val t = parts[3].toIntOrNull()
                    val r = parts[4].toIntOrNull()
                    val b = parts[5].toIntOrNull()
                    if (taskId == null || l == null || t == null || r == null || b == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else if (taskId < 0 || r <= l || b <= t) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        enqueueAsyncResize(taskId, l, t, r, b)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_SET_WINDOWING_MODE -> {
                if (parts.size < 3) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val taskId = parts[1].toIntOrNull()
                    val mode = parts[2].toIntOrNull()
                    if (taskId == null || mode == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else if (parts.size >= 7) {
                        val l = parts[3].toIntOrNull()
                        val t = parts[4].toIntOrNull()
                        val r = parts[5].toIntOrNull()
                        val b = parts[6].toIntOrNull()
                        if (l == null || t == null || r == null || b == null) {
                            "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                        } else if (r > l && b > t) {
                            val seq = nextResizeSeq(taskId)
                            val taskLock = taskResizeLocks.computeIfAbsent(taskId) { Any() }
                            synchronized(taskLock) {
                                if (latestTaskResizeSeq[taskId] == seq) {
                                    setTaskWindowingMode(taskId, mode, Rect(l, t, r, b))
                                    resizeTask(taskId, l, t, r, b)
                                }
                            }
                            DaemonProtocol.RESP_OK to false
                        } else {
                            setTaskWindowingMode(taskId, mode)
                            DaemonProtocol.RESP_OK to false
                        }
                    } else {
                        setTaskWindowingMode(taskId, mode)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_FOCUS_TASK -> {
                val taskId = parts.getOrNull(1)?.toIntOrNull()
                if (taskId == null) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else if (parts.size >= 6) {
                    val l = parts[2].toIntOrNull()
                    val t = parts[3].toIntOrNull()
                    val r = parts[4].toIntOrNull()
                    val b = parts[5].toIntOrNull()
                    if (l == null || t == null || r == null || b == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        val bounds = if (r > l && b > t) Rect(l, t, r, b) else null
                        focusTask(taskId, bounds)
                        DaemonProtocol.RESP_OK to false
                    }
                } else {
                    focusTask(taskId)
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_MINIMIZE_TASK -> {
                val taskId = parts.getOrNull(1)?.toIntOrNull()
                if (taskId == null) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    minimizeTask(taskId)
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_CLOSE_TASK -> {
                val taskId = parts.getOrNull(1)?.toIntOrNull()
                if (taskId == null) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    closeTask(taskId)
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_SET_SYSTEM_CURSOR -> {
                val flag = parts.getOrNull(1)
                if (flag != "0" && flag != "1") {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    setSystemCursorVisibility(flag == "1")
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_SET_POINTER_ICON -> {
                val iconType = if (parts.size == 2) parts[1].toIntOrNull() else null
                if (iconType == null || iconType !in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    setSystemPointerIconType(iconType)
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_INJECT_HOVER -> {
                if (parts.size < 4) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val x = parts[1].toFloatOrNull()
                    val y = parts[2].toFloatOrNull()
                    val displayId = parts[3].toIntOrNull()
                    if (x == null || y == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectMouseHover(x, y, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_INJECT_CLICK -> {
                if (parts.size < 4) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val x = parts[1].toFloatOrNull()
                    val y = parts[2].toFloatOrNull()
                    val displayId = parts[3].toIntOrNull()
                    if (x == null || y == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectPrimaryClick(x, y, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_INJECT_DOUBLE_CLICK -> {
                if (parts.size < 4) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val x = parts[1].toFloatOrNull()
                    val y = parts[2].toFloatOrNull()
                    val displayId = parts[3].toIntOrNull()
                    if (x == null || y == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectDoubleClick(x, y, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_INJECT_RIGHT_CLICK -> {
                if (parts.size < 4) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val x = parts[1].toFloatOrNull()
                    val y = parts[2].toFloatOrNull()
                    val displayId = parts[3].toIntOrNull()
                    if (x == null || y == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectSecondaryClick(x, y, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_INJECT_DRAG -> {
                if (parts.size < 6) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val action = parts[1].toIntOrNull()
                    val x = parts[2].toFloatOrNull()
                    val y = parts[3].toFloatOrNull()
                    val downTime = parts[4].toLongOrNull()
                    val displayId = parts[5].toIntOrNull()
                    if (action == null || x == null || y == null || downTime == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectDragEvent(action, x, y, downTime, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_INJECT_SCROLL -> {
                if (parts.size < 6) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val x = parts[1].toFloatOrNull()
                    val y = parts[2].toFloatOrNull()
                    val vDelta = parts[3].toFloatOrNull()
                    val hDelta = parts[4].toFloatOrNull()
                    val displayId = parts[5].toIntOrNull()
                    if (x == null || y == null || vDelta == null || hDelta == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectScroll(x, y, vDelta, hDelta, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_INJECT_KEY -> {
                if (parts.size < 5) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val keyCode = parts[1].toIntOrNull()
                    val action = parts[2].toIntOrNull()
                    val metaState = parts[3].toIntOrNull()
                    val displayId = parts[4].toIntOrNull()
                    if (keyCode == null || action == null || metaState == null || displayId == null) {
                        "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                    } else {
                        injectKeyEvent(keyCode, action, metaState, displayId)
                        DaemonProtocol.RESP_OK to false
                    }
                }
            }

            DaemonProtocol.CMD_GET_IME -> {
                val imeId = getCurrentImeId().orEmpty()
                "${DaemonProtocol.RESP_OK} $imeId" to false
            }

            DaemonProtocol.CMD_SET_IME -> {
                val imeId = line.substringAfter(' ', "").trim()
                asyncPool.execute { setActiveIme(imeId) }
                DaemonProtocol.RESP_OK to false
            }

            DaemonProtocol.CMD_GET_DENSITY -> {
                val (physical, overrideDpi) = readDisplayDensity()
                "${DaemonProtocol.RESP_OK} $physical $overrideDpi" to false
            }

            DaemonProtocol.CMD_SET_DENSITY -> {
                if (parts.size != 2 || !DensitySelfHealPolicy.isAllowedSetDensityArg(parts[1])) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val seq = densitySeqGen.incrementAndGet()
                    latestDensitySeq.set(seq)
                    val ok = applyDisplayDensity(parts[1], seq)
                    if (ok) {
                        DaemonProtocol.RESP_OK to false
                    } else {
                        "${DaemonProtocol.RESP_ERR} APPLY_FAILED" to false
                    }
                }
            }

            DaemonProtocol.CMD_SET_FAST_ANIMATIONS -> {
                val flag = parts.getOrNull(1)
                if (flag != "0" && flag != "1") {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    setFastAnimations(flag == "1")
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_SET_NAV_BAR_HIDDEN -> {
                val flag = parts.getOrNull(1)
                if (flag != "0" && flag != "1") {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    setNavBarHidden(flag == "1")
                    DaemonProtocol.RESP_OK to false
                }
            }

            DaemonProtocol.CMD_PREPARE_CLEAN_EXIT -> {
                val restoreIme = parts.getOrNull(1)?.takeIf { SystemSettingsPolicy.isValidImeId(it) }
                prepareCleanExitImmediate(restoreIme)
                DaemonProtocol.RESP_OK to false
            }

            DaemonProtocol.CMD_GET_SYS_SETTING -> {
                val ns = parts.getOrNull(1).orEmpty()
                val key = parts.getOrNull(2).orEmpty()
                if (!SystemSettingsPolicy.isAllowedRead(ns, key)) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val value = readAndroidSetting(ns, key).orEmpty()
                    "${DaemonProtocol.RESP_OK} $value" to false
                }
            }

            DaemonProtocol.CMD_SET_SYS_SETTING -> {
                val ns = parts.getOrNull(1).orEmpty()
                val key = parts.getOrNull(2).orEmpty()
                val value = parts.getOrNull(3).orEmpty()
                if (parts.size != 4 || !SystemSettingsPolicy.isAllowedWrite(ns, key, value)) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val ok = writeAndroidSetting(ns, key, value)
                    if (ok) DaemonProtocol.RESP_OK to false else "${DaemonProtocol.RESP_ERR} APPLY_FAILED" to false
                }
            }

            DaemonProtocol.CMD_SET_RADIO -> {
                val radio = parts.getOrNull(1).orEmpty()
                val flag = parts.getOrNull(2).orEmpty()
                if (parts.size != 3 || !SystemSettingsPolicy.isAllowedRadio(radio, flag)) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val ok = applyRadioState(radio, flag == "1")
                    if (ok) DaemonProtocol.RESP_OK to false else "${DaemonProtocol.RESP_ERR} APPLY_FAILED" to false
                }
            }

            DaemonProtocol.CMD_GET_TOP_HOME -> {
                val pkg = queryRawTasks(MAX_TASKS)
                    .firstOrNull { it.isVisible && it.activityType == ACTIVITY_TYPE_HOME && !it.packageName.isNullOrBlank() }
                    ?.packageName
                    .orEmpty()
                "${DaemonProtocol.RESP_OK} $pkg" to false
            }

            DaemonProtocol.CMD_SHUTDOWN -> DaemonProtocol.RESP_OK to true

            else -> "${DaemonProtocol.RESP_ERR} UNKNOWN_COMMAND" to false
        }
    }

    private fun nextResizeSeq(taskId: Int): Long {
        val seq = resizeSeqGen.incrementAndGet()
        latestTaskResizeSeq.merge(taskId, seq) { old, incoming -> maxOf(old, incoming) }
        return seq
    }

    private fun enqueueAsyncResize(taskId: Int, left: Int, top: Int, right: Int, bottom: Int) {
        val seq = nextResizeSeq(taskId)
        val incoming = PendingResize(seq = seq, rect = Rect(left, top, right, bottom))
        pendingResizeRects.merge(taskId, incoming) { existing, next ->
            if (next.seq >= existing.seq) next else existing
        }
        val activeFlag = resizeWorkerActive.computeIfAbsent(taskId) { AtomicBoolean(false) }
        if (activeFlag.compareAndSet(false, true)) {
            asyncPool.execute { drainAsyncResize(taskId, activeFlag) }
        }
    }

    private fun drainAsyncResize(taskId: Int, activeFlag: AtomicBoolean) {
        try {
            while (running.get()) {
                val pending = pendingResizeRects.remove(taskId) ?: break
                resizeTaskIfLatest(taskId, pending.seq, pending.rect)
            }
        } finally {
            activeFlag.set(false)
            if (running.get() && pendingResizeRects.containsKey(taskId) && activeFlag.compareAndSet(false, true)) {
                asyncPool.execute { drainAsyncResize(taskId, activeFlag) }
            }
        }
    }

    private fun resizeTaskIfLatest(taskId: Int, seq: Long, rect: Rect): Boolean {
        if (taskId < 0 || rect.right <= rect.left || rect.bottom <= rect.top) return false
        val taskLock = taskResizeLocks.computeIfAbsent(taskId) { Any() }
        synchronized(taskLock) {
            val latest = latestTaskResizeSeq[taskId]
            if (latest != null && seq < latest) return false
            resizeTask(taskId, rect.left, rect.top, rect.right, rect.bottom)
            return true
        }
    }

    private fun bumpAndResizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): Long {
        val seq = nextResizeSeq(taskId)
        resizeTaskIfLatest(taskId, seq, Rect(left, top, right, bottom))
        return seq
    }

    private fun enableFreeformSettings() {
        synchronized(systemOverrideLock) {
            if (!freeformSettingsApplied) {
                for (key in freeformSettingKeys) {
                    savedFreeformSettings[key] = readGlobalSetting(key)
                }
            }
            for (key in freeformSettingKeys) {
                runCommand(arrayOf("settings", "put", "global", key, "1"))
            }
            freeformSettingsApplied = true
        }
    }

    private fun getVisibleTasks(): List<DaemonTaskInfo> {
        val tasks = queryRawTasks(MAX_TASKS)
        if (tasks.isEmpty()) return emptyList()
        val result = ArrayList<DaemonTaskInfo>(tasks.size)
        for (task in tasks) {
            if (!task.isVisible || task.isHomeOrRecents) continue
            val pkg = task.packageName?.takeIf { it.isNotBlank() } ?: continue
            result.add(
                DaemonTaskInfo(
                    taskId = task.taskId,
                    packageName = pkg,
                    bounds = PixelRect(
                        task.bounds.left,
                        task.bounds.top,
                        task.bounds.right,
                        task.bounds.bottom
                    ),
                    windowingMode = task.windowingMode,
                    isFocused = task.isFocused,
                    zOrderIndex = result.size
                )
            )
        }
        return result
    }

    private fun startActivityFreeform(
        packageName: String,
        className: String,
        flags: Int,
        targetBounds: Rect?
    ): Int {
        val componentName = if (className.contains('/')) {
            ComponentName.unflattenFromString(className) ?: ComponentName(packageName, className)
        } else {
            ComponentName(packageName, className)
        }
        val component = componentName.flattenToShortString()
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(componentName)
            .addFlags(flags)
        val options = buildWindowingModeBundle(WINDOWING_MODE_FREEFORM, targetBounds)
        val userId = resolveCurrentUserId()

        // 1) Primary fast path: direct Binder IPC via IActivityManager (eliminates cmd/am fork).
        ensureActivityManager()?.let { am ->
            amStartActivityRef?.let { ref ->
                if (invokeStartActivityBinder(am, ref, intent, options, userId)) {
                    return 0
                }
            }
        }

        // 2) Secondary Binder fallback: IActivityTaskManager.startActivity* when exposed.
        ensureActivityTaskManager()?.let { atm ->
            atmStartActivityRef?.let { ref ->
                if (invokeStartActivityBinder(atm, ref, intent, options, userId)) {
                    return 0
                }
            }
        }

        // 3) Final shell fallback carrying FLAG_ACTIVITY_NO_ANIMATION hex flags.
        val flagsHex = DaemonLaunchFlags.toHexString(flags)
        val primaryExit = runCommand(
            arrayOf(
                "cmd", "activity", "start-activity",
                "--windowingMode", WINDOWING_MODE_FREEFORM.toString(),
                "--activityType", ACTIVITY_TYPE_STANDARD.toString(),
                "-f", flagsHex,
                "-n", component
            )
        )
        if (primaryExit == 0) return 0
        return runCommand(
            arrayOf(
                "am", "start",
                "--windowingMode", WINDOWING_MODE_FREEFORM.toString(),
                "--activityType", ACTIVITY_TYPE_STANDARD.toString(),
                "-f", flagsHex,
                "-n", component
            )
        )
    }

    private fun invokeStartActivityBinder(
        service: Any,
        ref: StartActivitySignatureMatcher.StartActivityMethodRef,
        intent: Intent,
        options: Bundle,
        userId: Int
    ): Boolean {
        return runCatching {
            val args = ArrayList<Any?>(12)
            args.add(null) // IApplicationThread caller
            args.add(SHELL_CALLING_PACKAGE)
            if (ref.hasCallingFeatureId) {
                args.add(null) // callingFeatureId
            }
            args.add(intent)
            args.add(null) // resolvedType
            args.add(null) // resultTo IBinder
            args.add(null) // resultWho
            args.add(-1) // requestCode
            args.add(0) // startFlags
            args.add(null) // ProfilerInfo
            args.add(options)
            if (ref.hasUserId) {
                args.add(userId)
            }
            val result = ref.method.invoke(service, *args.toTypedArray())
            val ok = if (result is Int) DaemonLaunchFlags.isStartSuccess(result) else true
            if (!ok) {
                Log.w(TAG, "Binder ${ref.method.name} returned start error code=$result")
            }
            ok
        }.onFailure { err ->
            Log.w(TAG, "Binder ${ref.method.name} invocation failed", err)
        }.getOrDefault(false)
    }

    private fun isBoundsDrifted(actual: Rect, target: Rect): Boolean =
        abs(actual.left - target.left) > BOUNDS_DRIFT_TOLERANCE_PX ||
            abs(actual.top - target.top) > BOUNDS_DRIFT_TOLERANCE_PX ||
            abs(actual.right - target.right) > BOUNDS_DRIFT_TOLERANCE_PX ||
            abs(actual.bottom - target.bottom) > BOUNDS_DRIFT_TOLERANCE_PX

    private fun applyBoundsIfNeeded(
        snapshot: TaskSnapshot,
        targetBounds: Rect,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        expectedSeq: Long
    ) {
        val taskLock = taskResizeLocks.computeIfAbsent(snapshot.taskId) { Any() }
        synchronized(taskLock) {
            if (latestTaskResizeSeq[snapshot.taskId] != expectedSeq) return
            val needsMode = snapshot.windowingMode != WINDOWING_MODE_FREEFORM
            val drifted = isBoundsDrifted(snapshot.bounds, targetBounds)
            if (needsMode) {
                setTaskWindowingMode(snapshot.taskId, WINDOWING_MODE_FREEFORM, targetBounds)
            }
            if (needsMode || drifted) {
                resizeTask(snapshot.taskId, left, top, right, bottom)
            }
        }
    }

    private fun launchComponentInFreeform(
        packageName: String,
        className: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val pkg = packageName.trim()
        val cls = className.trim()
        if (pkg.isEmpty() || cls.isEmpty()) return

        val hasValidBounds = right > left && bottom > top
        val targetBounds = if (hasValidBounds) Rect(left, top, right, bottom) else null
        val launchFlags = DaemonLaunchFlags.buildLaunchFlags(isRestore = false)
        val exitCode = startActivityFreeform(pkg, cls, launchFlags, targetBounds)
        if (exitCode != 0) {
            Log.w(TAG, "startActivityFreeform exited with code $exitCode for $pkg/$cls")
        }

        if (targetBounds == null) return

        // Poll tightly so WindowManager registers newly spawned tasks with minimal latency.
        for (attempt in 0 until LAUNCH_RESIZE_ATTEMPTS) {
            val matching = queryRawTasks(MAX_TASKS)
                .filter { !it.isHomeOrRecents && it.packageName == pkg }
                .sortedWith(compareByDescending<TaskSnapshot> { it.isVisible }.thenByDescending { it.taskId })
                .firstOrNull()
            if (matching != null) {
                val mySeq = nextResizeSeq(matching.taskId)
                applyBoundsIfNeeded(matching, targetBounds, left, top, right, bottom, mySeq)

                // Quick conditional settle verify only if WM reverts mode or bounds after spawn.
                SystemClock.sleep(SETTLE_CHECK_DELAY_MS)
                if (latestTaskResizeSeq[matching.taskId] != mySeq) return
                val settled = queryRawTasks(MAX_TASKS).firstOrNull { it.taskId == matching.taskId }
                if (settled != null) {
                    applyBoundsIfNeeded(settled, targetBounds, left, top, right, bottom, mySeq)
                }
                return
            }
            if (attempt < LAUNCH_RESIZE_ATTEMPTS - 1) {
                SystemClock.sleep(LAUNCH_RESIZE_POLL_MS)
            }
        }
    }

    private fun restoreComponentInFreeform(
        taskId: Int,
        packageName: String,
        rawClassName: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val pkg = packageName.trim()
        var cls = rawClassName.trim().let { if (it == "-") "" else it }
        if (cls.isEmpty()) {
            cls = queryRawTasks(MAX_TASKS)
                .firstOrNull { (taskId >= 0 && it.taskId == taskId) || (pkg.isNotEmpty() && it.packageName == pkg) }
                ?.className
                .orEmpty()
        }
        val targetBounds = if (right > left && bottom > top) Rect(left, top, right, bottom) else null
        if (cls.isEmpty() || pkg.isEmpty()) {
            focusTask(taskId, targetBounds)
            return
        }

        val restoreFlags = DaemonLaunchFlags.buildLaunchFlags(isRestore = true)
        val exitCode = startActivityFreeform(pkg, cls, restoreFlags, targetBounds)
        if (exitCode != 0) {
            Log.w(TAG, "restoreComponentInFreeform exited with code $exitCode for $pkg/$cls")
        }

        var matching: TaskSnapshot? = null
        for (attempt in 0 until RESTORE_PRIMARY_ATTEMPTS) {
            matching = queryRawTasks(MAX_TASKS)
                .filter {
                    !it.isHomeOrRecents &&
                        ((taskId >= 0 && it.taskId == taskId) || it.packageName == pkg) &&
                        it.isVisible
                }
                .sortedWith(
                    compareByDescending<TaskSnapshot> { taskId >= 0 && it.taskId == taskId }
                        .thenByDescending { it.taskId }
                )
                .firstOrNull()
            if (matching != null) break
            if (attempt < RESTORE_PRIMARY_ATTEMPTS - 1) {
                SystemClock.sleep(LAUNCH_RESIZE_POLL_MS)
            }
        }

        if (matching == null) {
            val fallbackFlags = DaemonLaunchFlags.buildLaunchFlags(isRestore = false)
            val fallbackExit = startActivityFreeform(pkg, cls, fallbackFlags, targetBounds)
            if (fallbackExit != 0) {
                Log.w(TAG, "restoreComponentInFreeform fallback exited with code $fallbackExit for $pkg/$cls")
            }
            for (attempt in 0 until RESTORE_FALLBACK_ATTEMPTS) {
                val candidates = queryRawTasks(MAX_TASKS)
                    .filter {
                        !it.isHomeOrRecents &&
                            ((taskId >= 0 && it.taskId == taskId) || it.packageName == pkg)
                    }
                    .sortedWith(
                        compareByDescending<TaskSnapshot> { it.isVisible }
                            .thenByDescending { taskId >= 0 && it.taskId == taskId }
                            .thenByDescending { it.taskId }
                    )
                matching = candidates.firstOrNull { it.isVisible }
                    ?: if (attempt == RESTORE_FALLBACK_ATTEMPTS - 1) candidates.firstOrNull() else null
                if (matching != null) break
                if (attempt < RESTORE_FALLBACK_ATTEMPTS - 1) {
                    SystemClock.sleep(LAUNCH_RESIZE_POLL_MS)
                }
            }
        }

        if (matching != null && targetBounds != null) {
            val mySeq = nextResizeSeq(matching.taskId)
            applyBoundsIfNeeded(matching, targetBounds, left, top, right, bottom, mySeq)

            SystemClock.sleep(SETTLE_CHECK_DELAY_MS)
            if (latestTaskResizeSeq[matching.taskId] != mySeq) return
            val settled = queryRawTasks(MAX_TASKS).firstOrNull { it.taskId == matching.taskId }
            if (settled != null) {
                applyBoundsIfNeeded(settled, targetBounds, left, top, right, bottom, mySeq)
            }
        }
    }

    private fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (taskId < 0 || right <= left || bottom <= top) return
        val atm = ensureActivityTaskManager()
        val method = resizeTaskMethod
        if (atm != null && method != null) {
            val rect = Rect(left, top, right, bottom)
            val resized = runCatching {
                method.invoke(atm, taskId, rect, RESIZE_MODE_USER_FORCED)
                true
            }.recoverCatching { err ->
                Log.w(TAG, "IActivityTaskManager.resizeTask(USER_FORCED) failed for task $taskId, retrying FORCED", err)
                method.invoke(atm, taskId, rect, RESIZE_MODE_FORCED)
                true
            }.onFailure { err ->
                Log.w(TAG, "IActivityTaskManager.resizeTask failed for task $taskId", err)
            }.getOrDefault(false)
            if (resized) return
        }

        runCommand(
            arrayOf(
                "am", "task", "resize",
                taskId.toString(),
                left.toString(),
                top.toString(),
                right.toString(),
                bottom.toString()
            )
        )
    }

    private fun setTaskWindowingMode(taskId: Int, windowingMode: Int, bounds: Rect? = null) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager() ?: return

        // Primary Android 13-17 path: startActivityFromRecents with ActivityOptions.setLaunchWindowingMode.
        val recentsMethod = startActivityFromRecentsMethod
        if (recentsMethod != null) {
            val optionsBundle = buildWindowingModeBundle(windowingMode, bounds)
            val succeeded = runCatching {
                val res = recentsMethod.invoke(atm, taskId, optionsBundle)
                if (res is Int) res >= 0 else true
            }.onFailure { err ->
                Log.w(TAG, "startActivityFromRecents failed for task=$taskId mode=$windowingMode", err)
            }.getOrDefault(false)
            if (succeeded) return
        }

        // Secondary legacy fallback only if the primary path failed or is unavailable.
        val legacyMethod = legacySetTaskWindowingModeMethod
        if (legacyMethod != null) {
            runCatching {
                legacyMethod.invoke(atm, taskId, windowingMode, true)
            }.onFailure { err ->
                Log.w(TAG, "Legacy setTaskWindowingMode failed for task=$taskId", err)
            }
        }
    }

    private fun focusTask(taskId: Int, bounds: Rect? = null) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager() ?: return
        val current = queryRawTasks(MAX_TASKS).firstOrNull { it.taskId == taskId }

        if (current != null && current.isVisible && current.windowingMode == WINDOWING_MODE_FREEFORM) {
            moveTaskToFrontOnAm(taskId)
            val focusedMethod = setFocusedTaskMethod
            if (focusedMethod != null) {
                runCatching {
                    focusedMethod.invoke(atm, taskId)
                }.onFailure { err ->
                    Log.w(TAG, "setFocusedTask failed for task=$taskId", err)
                }
            }
            if (bounds != null) {
                val drifted = abs(current.bounds.left - bounds.left) > 12 ||
                    abs(current.bounds.top - bounds.top) > 12 ||
                    abs(current.bounds.right - bounds.right) > 12 ||
                    abs(current.bounds.bottom - bounds.bottom) > 12
                if (drifted) {
                    bumpAndResizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
                }
            }
            return
        }

        val recentsMethod = startActivityFromRecentsMethod
        if (recentsMethod != null) {
            val options = buildWindowingModeBundle(WINDOWING_MODE_FREEFORM, bounds)
            runCatching {
                recentsMethod.invoke(atm, taskId, options)
            }.onFailure { err ->
                Log.w(TAG, "startActivityFromRecents focus failed for task=$taskId", err)
            }
        }

        val focusedMethod = setFocusedTaskMethod
        if (focusedMethod != null) {
            runCatching {
                focusedMethod.invoke(atm, taskId)
            }.onFailure { err ->
                Log.w(TAG, "setFocusedTask failed for task=$taskId", err)
            }
        }

        if (bounds != null) {
            bumpAndResizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
    }

    private fun minimizeTask(taskId: Int) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager()

        // Try direct moveTaskToBack when exposed by the platform's IActivityTaskManager.
        val backMethod = moveTaskToBackMethod
        if (atm != null && backMethod != null) {
            val moved = runCatching {
                when (moveTaskToBackArity) {
                    1 -> backMethod.invoke(atm, taskId)
                    2 -> backMethod.invoke(atm, taskId, true)
                    else -> null
                }
                true
            }.onFailure { err ->
                Log.w(TAG, "moveTaskToBack failed for task=$taskId", err)
            }.getOrDefault(false)
            if (moved) return
        }

        // Try bringing the existing HOME task forward without destroying the minimized task's state.
        val homeTask = queryRawTasks(MAX_TASKS).firstOrNull { it.activityType == ACTIVITY_TYPE_HOME }
        val recentsMethod = startActivityFromRecentsMethod
        if (atm != null && homeTask != null && recentsMethod != null) {
            val broughtHome = runCatching {
                val options = ActivityOptions.makeBasic().toBundle()
                val res = recentsMethod.invoke(atm, homeTask.taskId, options)
                if (res is Int) res >= 0 else true
            }.getOrDefault(false)
            if (broughtHome) return
        }

        // Final safe fallback: launch HOME intent without killing app state or running slide animation.
        runCommand(
            arrayOf(
                "am", "start",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.HOME",
                "-f", DaemonLaunchFlags.toHexString(DaemonLaunchFlags.HOME_MINIMIZE_FLAGS)
            )
        )
    }

    private fun closeTask(taskId: Int) {
        if (taskId < 0) return
        pendingResizeRects.remove(taskId)
        latestTaskResizeSeq.remove(taskId)
        resizeWorkerActive.remove(taskId)
        taskResizeLocks.remove(taskId)
        val atm = ensureActivityTaskManager() ?: return
        val method = removeTaskMethod ?: return
        runCatching {
            method.invoke(atm, taskId)
        }.onFailure { err ->
            Log.w(TAG, "removeTask failed for task=$taskId", err)
        }
    }

    private fun setSystemCursorVisibility(visible: Boolean) {
        val iconType = if (visible) PointerIcon.TYPE_ARROW else PointerIcon.TYPE_NULL
        setSystemPointerIconType(iconType)
    }

    private fun setSystemPointerIconType(iconType: Int) {
        val im = ensureInputManager() ?: return
        val method = setPointerIconTypeMethod ?: return
        runCatching {
            method.invoke(im, iconType)
        }.onFailure { err ->
            Log.w(TAG, "setPointerIconType($iconType) failed", err)
        }
    }

    private fun injectMouseHover(x: Float, y: Float, displayId: Int) {
        inputQueue.enqueueEvent(OrderedInputQueue.InputKind.HOVER, coalesceHover = true) {
            val now = SystemClock.uptimeMillis()
            dispatchMotionEvent(
                downTime = now,
                eventTime = now,
                action = MotionEvent.ACTION_HOVER_MOVE,
                x = x,
                y = y,
                buttonState = 0,
                pressure = 0f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId
            )
        }
    }

    private fun injectPrimaryClick(x: Float, y: Float, displayId: Int) {
        scheduleClickSequence(x, y, displayId, MotionEvent.BUTTON_PRIMARY, isDouble = false)
    }

    private fun injectDoubleClick(x: Float, y: Float, displayId: Int) {
        scheduleClickSequence(x, y, displayId, MotionEvent.BUTTON_PRIMARY, isDouble = true)
    }

    private fun injectSecondaryClick(x: Float, y: Float, displayId: Int) {
        scheduleClickSequence(x, y, displayId, MotionEvent.BUTTON_SECONDARY, isDouble = false)
    }

    private fun scheduleClickSequence(
        x: Float,
        y: Float,
        displayId: Int,
        button: Int,
        isDouble: Boolean
    ) {
        val fallbackTapOnFail = button == MotionEvent.BUTTON_PRIMARY
        val clickStates = Array(if (isDouble) 2 else 1) { ClickState() }
        inputQueue.enqueueClick(
            isDouble = isDouble,
            holdNs = CLICK_HOLD_MS * MS_TO_NS,
            doubleGapNs = DOUBLE_CLICK_GAP_MS * MS_TO_NS,
            tailPadNs = CLICK_TAIL_PAD_MS * MS_TO_NS,
            onDown = { clickIndex, _ ->
                val state = clickStates[clickIndex]
                val downTime = SystemClock.uptimeMillis()
                state.downTimeMs = downTime
                state.downOk = dispatchButtonDown(downTime, x, y, button, displayId)
            },
            onUp = { clickIndex, epoch ->
                val state = clickStates[clickIndex]
                val effectiveDown = if (state.downTimeMs > 0L) state.downTimeMs else SystemClock.uptimeMillis()
                val upOk = dispatchButtonUp(effectiveDown, x, y, button, displayId)
                if (fallbackTapOnFail && (!state.downOk || !upOk) && inputQueue.isCurrentEpoch(epoch)) {
                    asyncPool.execute {
                        if (!inputQueue.isCurrentEpoch(epoch)) return@execute
                        runCommand(arrayOf("input", "tap", x.roundToInt().toString(), y.roundToInt().toString()))
                    }
                }
            }
        )
    }

    private fun dispatchButtonDown(
        downTime: Long,
        x: Float,
        y: Float,
        button: Int,
        displayId: Int
    ): Boolean {
        val isPrimary = button == MotionEvent.BUTTON_PRIMARY
        val downInjected = dispatchMotionEvent(
            downTime = downTime,
            eventTime = downTime,
            action = MotionEvent.ACTION_DOWN,
            x = x,
            y = y,
            buttonState = if (isPrimary) 0 else button,
            pressure = 1f,
            source = if (isPrimary) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_MOUSE,
            toolType = if (isPrimary) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
        if (!isPrimary && setActionButtonMethod != null) {
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime),
                action = MotionEvent.ACTION_BUTTON_PRESS,
                x = x,
                y = y,
                buttonState = button,
                pressure = 1f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId,
                actionButton = button
            )
        }
        return downInjected
    }

    private fun dispatchButtonUp(
        downTime: Long,
        x: Float,
        y: Float,
        button: Int,
        displayId: Int
    ): Boolean {
        val isPrimary = button == MotionEvent.BUTTON_PRIMARY
        if (!isPrimary && setActionButtonMethod != null) {
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L),
                action = MotionEvent.ACTION_BUTTON_RELEASE,
                x = x,
                y = y,
                buttonState = 0,
                pressure = 0f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId,
                actionButton = button
            )
        }
        return dispatchMotionEvent(
            downTime = downTime,
            eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L),
            action = MotionEvent.ACTION_UP,
            x = x,
            y = y,
            buttonState = 0,
            pressure = 0f,
            source = if (isPrimary) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_MOUSE,
            toolType = if (isPrimary) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
    }

    private fun injectDragEvent(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        displayId: Int
    ) {
        inputQueue.enqueueEvent(OrderedInputQueue.InputKind.DRAG) {
            val now = SystemClock.uptimeMillis()
            val effectiveDownTime = if (downTime in 1L..now) downTime else now
            val isReleased = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            val pressure = if (isReleased) 0f else 1f
            dispatchMotionEvent(
                downTime = effectiveDownTime,
                eventTime = now,
                action = action,
                x = x,
                y = y,
                buttonState = 0,
                pressure = pressure,
                source = InputDevice.SOURCE_TOUCHSCREEN,
                toolType = MotionEvent.TOOL_TYPE_FINGER,
                displayId = displayId
            )
        }
    }

    private fun injectScroll(
        x: Float,
        y: Float,
        vDelta: Float,
        hDelta: Float,
        displayId: Int
    ) {
        inputQueue.enqueueEvent(OrderedInputQueue.InputKind.SCROLL) {
            val now = SystemClock.uptimeMillis()
            dispatchMotionEvent(
                downTime = now,
                eventTime = now,
                action = MotionEvent.ACTION_SCROLL,
                x = x,
                y = y,
                buttonState = 0,
                pressure = 0f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId,
                vScroll = vDelta,
                hScroll = hDelta
            )
        }
    }

    private fun injectKeyEvent(keyCode: Int, action: Int, metaState: Int, displayId: Int) {
        inputQueue.enqueueEvent(OrderedInputQueue.InputKind.KEY) {
            val now = SystemClock.uptimeMillis()
            val event = KeyEvent(
                now,
                now,
                action,
                keyCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_KEYBOARD
            )
            val injected = injectInputEvent(event, displayId)
            if (!injected && action == KeyEvent.ACTION_DOWN) {
                runCommand(arrayOf("input", "keyevent", keyCode.toString()))
            }
        }
    }

    private fun getCurrentImeId(): String? {
        val output = runCommandWithOutput(
            arrayOf("settings", "get", "secure", "default_input_method")
        )?.trim()
        return if (output.isNullOrEmpty() || output == "null") null else output
    }

    private fun setActiveIme(imeId: String) {
        val target = imeId.trim()
        if (target.isEmpty()) return
        runCommand(arrayOf("ime", "enable", target))
        runCommand(arrayOf("ime", "set", target))
    }

    private fun readDisplayDensity(): Pair<Int, Int> {
        val output = runCommandWithOutput(arrayOf("cmd", "window", "density"))
            ?.takeIf { it.contains("density", ignoreCase = true) }
            ?: runCommandWithOutput(arrayOf("wm", "density")).orEmpty()
        return DensitySelfHealPolicy.parseDensityOutput(output)
    }

    private fun applyDisplayDensity(arg: String, seq: Long): Boolean {
        synchronized(densityLock) {
            if (latestDensitySeq.get() != seq) return false
            val trimmed = arg.trim()
            if (!DensitySelfHealPolicy.isAllowedSetDensityArg(trimmed)) return false
            val exitCode = runCommand(arrayOf("cmd", "window", "density", trimmed))
            val ok = if (exitCode == 0) {
                true
            } else {
                runCommand(arrayOf("wm", "density", trimmed)) == 0
            }
            if (ok) {
                customDensityApplied = trimmed != DensitySelfHealPolicy.RESET_ARG
            }
            return ok
        }
    }

    private fun resetDisplayDensityImmediate() {
        synchronized(densityLock) {
            val seq = densitySeqGen.incrementAndGet()
            latestDensitySeq.set(seq)
            val exitCode = runCommand(arrayOf("cmd", "window", "density", DensitySelfHealPolicy.RESET_ARG))
            if (exitCode != 0) {
                runCommand(arrayOf("wm", "density", DensitySelfHealPolicy.RESET_ARG))
            }
            customDensityApplied = false
        }
    }

    private fun setFastAnimations(enabled: Boolean) {
        synchronized(systemOverrideLock) {
            if (enabled) {
                if (!fastAnimationsApplied) {
                    savedWindowAnimScale = readGlobalSetting("window_animation_scale") ?: "1.0"
                    savedTransitionAnimScale = readGlobalSetting("transition_animation_scale") ?: "1.0"
                }
                runCommand(arrayOf("settings", "put", "global", "window_animation_scale", "0"))
                runCommand(arrayOf("settings", "put", "global", "transition_animation_scale", "0"))
                fastAnimationsApplied = true
            } else {
                restoreFastAnimationsLocked()
            }
        }
    }

    private fun restoreFastAnimationsLocked() {
        if (!fastAnimationsApplied) return
        val winScale = savedWindowAnimScale?.takeIf { it.isNotBlank() && it != "null" } ?: "1.0"
        val transScale = savedTransitionAnimScale?.takeIf { it.isNotBlank() && it != "null" } ?: "1.0"
        runCommand(arrayOf("settings", "put", "global", "window_animation_scale", winScale))
        runCommand(arrayOf("settings", "put", "global", "transition_animation_scale", transScale))
        savedWindowAnimScale = null
        savedTransitionAnimScale = null
        fastAnimationsApplied = false
    }

    private fun setNavBarHidden(hidden: Boolean) {
        synchronized(systemOverrideLock) {
            if (hidden) {
                if (!navBarHiddenApplied) {
                    savedPolicyControl = readGlobalSetting("policy_control")
                }
                runCommand(arrayOf("settings", "put", "global", "policy_control", "immersive.navigation=*"))
                navBarHiddenApplied = true
            } else {
                restoreNavBarHiddenLocked()
            }
        }
    }

    private fun restoreNavBarHiddenLocked() {
        if (!navBarHiddenApplied) return
        val previous = savedPolicyControl?.trim()
        if (previous.isNullOrEmpty() || previous == "null") {
            runCommand(arrayOf("settings", "delete", "global", "policy_control"))
        } else {
            runCommand(arrayOf("settings", "put", "global", "policy_control", previous))
        }
        savedPolicyControl = null
        navBarHiddenApplied = false
    }

    private fun restoreFreeformSettingsLocked(forceZero: Boolean) {
        if (!forceZero && !freeformSettingsApplied) return
        for (key in freeformSettingKeys) {
            val prev = if (forceZero) null else savedFreeformSettings[key]?.trim()
            val target = if (prev.isNullOrEmpty() || prev == "null" || forceZero) "0" else prev
            runCommand(arrayOf("settings", "put", "global", key, target))
        }
        savedFreeformSettings.clear()
        freeformSettingsApplied = false
    }

    private fun prepareCleanExitImmediate(restoreImeId: String?) {
        // 1) Normalize any active freeform app tasks out of floating popup mode so XOS sees a clean workspace.
        val openFreeform = queryRawTasks(MAX_TASKS).filter {
            !it.isHomeOrRecents && it.windowingMode == WINDOWING_MODE_FREEFORM
        }
        for (task in openFreeform) {
            runCatching { setTaskWindowingMode(task.taskId, WINDOWING_MODE_FULLSCREEN) }
            runCatching { minimizeTask(task.taskId) }
        }
        // 2) Unconditionally reset global display density to physical DPI.
        resetDisplayDensityImmediate()
        // 3) Synchronously restore animation scales, nav bar policy_control, and all 4 freeform global flags.
        synchronized(systemOverrideLock) {
            val winScale = savedWindowAnimScale?.takeIf { it.isNotBlank() && it != "null" && it != "0" && it != "0.0" } ?: "1.0"
            val transScale = savedTransitionAnimScale?.takeIf { it.isNotBlank() && it != "null" && it != "0" && it != "0.0" } ?: "1.0"
            runCommand(arrayOf("settings", "put", "global", "window_animation_scale", winScale))
            runCommand(arrayOf("settings", "put", "global", "transition_animation_scale", transScale))
            savedWindowAnimScale = null
            savedTransitionAnimScale = null
            fastAnimationsApplied = false

            val prevPolicy = savedPolicyControl?.trim()
            if (prevPolicy.isNullOrEmpty() || prevPolicy == "null") {
                runCommand(arrayOf("settings", "delete", "global", "policy_control"))
            } else {
                runCommand(arrayOf("settings", "put", "global", "policy_control", prevPolicy))
            }
            savedPolicyControl = null
            navBarHiddenApplied = false

            restoreFreeformSettingsLocked(forceZero = true)
        }
        // 4) Restore visible system pointer icon and user's normal Android IME synchronously.
        setSystemCursorVisibility(true)
        if (!restoreImeId.isNullOrBlank() && SystemSettingsPolicy.isValidImeId(restoreImeId)) {
            setActiveIme(restoreImeId)
        }
    }

    private fun restoreAllSystemOverridesImmediate() {
        if (customDensityApplied) {
            resetDisplayDensityImmediate()
        }
        synchronized(systemOverrideLock) {
            restoreFastAnimationsLocked()
            restoreNavBarHiddenLocked()
            restoreFreeformSettingsLocked(forceZero = false)
        }
    }

    private fun readGlobalSetting(key: String): String? =
        readAndroidSetting(SystemSettingsPolicy.NS_GLOBAL, key)

    private fun readAndroidSetting(namespace: String, key: String): String? {
        val output = runCommandWithOutput(arrayOf("settings", "get", namespace, key))?.trim()
        return if (output.isNullOrEmpty() || output == "null") null else output
    }

    private fun writeAndroidSetting(namespace: String, key: String, value: String): Boolean {
        if (!SystemSettingsPolicy.isAllowedWrite(namespace, key, value)) return false
        return runCommand(arrayOf("settings", "put", namespace, key, value.trim())) == 0
    }

    private fun applyRadioState(radio: String, enabled: Boolean): Boolean {
        return when (radio) {
            SystemSettingsPolicy.RADIO_WIFI -> {
                val cmdArg = if (enabled) "enabled" else "disabled"
                val svcArg = if (enabled) "enable" else "disable"
                runCommand(arrayOf("cmd", "wifi", "set-wifi-enabled", cmdArg)) == 0 ||
                    runCommand(arrayOf("svc", "wifi", svcArg)) == 0
            }
            SystemSettingsPolicy.RADIO_BLUETOOTH -> {
                val arg = if (enabled) "enable" else "disable"
                runCommand(arrayOf("cmd", "bluetooth_manager", arg)) == 0 ||
                    runCommand(arrayOf("svc", "bluetooth", arg)) == 0
            }
            SystemSettingsPolicy.RADIO_AIRPLANE -> {
                val arg = if (enabled) "enable" else "disable"
                runCommand(arrayOf("cmd", "connectivity", "airplane-mode", arg)) == 0
            }
            else -> false
        }
    }

    private fun queryRawTasks(maxNum: Int): List<TaskSnapshot> {
        val atm = ensureActivityTaskManager() ?: return emptyList()
        val method = getTasksMethod ?: return emptyList()

        val rawList = runCatching {
            when (getTasksArity) {
                4 -> method.invoke(atm, maxNum, false, false, INVALID_DISPLAY)
                3 -> method.invoke(atm, maxNum, false, false)
                1 -> method.invoke(atm, maxNum)
                else -> null
            } as? List<*>
        }.onFailure { err ->
            Log.w(TAG, "IActivityTaskManager.getTasks failed", err)
        }.getOrNull() ?: return emptyList()

        val snapshots = ArrayList<TaskSnapshot>(rawList.size)
        for (task in rawList) {
            if (task == null) continue
            val fields = taskFieldCache.computeIfAbsent(task.javaClass) { TaskFieldCache(it) }
            val taskId = readInt(task, fields.taskIdField) ?: readInt(task, fields.idField) ?: continue
            val isVisible = readBoolean(task, fields.isVisibleField) ?: true
            val isFocused = readBoolean(task, fields.isFocusedField) ?: false
            val config = readObj(task, fields.configurationField) as? Configuration
            // Never read TaskInfo.bounds directly; it was removed on modern Android releases.
            val windowConfig = config?.let { extractWindowConfiguration(it) }
            val wcMethods = windowConfig?.let {
                windowConfigMethodCache.computeIfAbsent(it.javaClass) { cls -> WindowConfigMethodCache(cls) }
            }
            val bounds = windowConfig?.let { wc ->
                wcMethods?.getBounds?.let { m -> runCatching { m.invoke(wc) as? Rect }.getOrNull() }
            } ?: Rect()
            val windowingMode = windowConfig?.let { wc ->
                wcMethods?.getWindowingMode?.let { m -> runCatching { m.invoke(wc) as? Int }.getOrNull() }
            } ?: 0
            val activityType = windowConfig?.let { wc ->
                wcMethods?.getActivityType?.let { m -> runCatching { m.invoke(wc) as? Int }.getOrNull() }
            } ?: 0
            val topComponent = (readObj(task, fields.topActivityField) as? ComponentName)
                ?: (readObj(task, fields.baseActivityField) as? ComponentName)
                ?: (readObj(task, fields.realActivityField) as? ComponentName)

            snapshots.add(
                TaskSnapshot(
                    taskId = taskId,
                    bounds = bounds,
                    windowingMode = windowingMode,
                    activityType = activityType,
                    isVisible = isVisible,
                    isFocused = isFocused,
                    packageName = topComponent?.packageName,
                    className = topComponent?.className
                )
            )
        }
        return snapshots
    }

    private fun dispatchMotionEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        pressure: Float,
        source: Int,
        toolType: Int,
        displayId: Int,
        actionButton: Int = 0,
        vScroll: Float? = null,
        hScroll: Float? = null
    ): Boolean {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                this.toolType = toolType
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                this.pressure = pressure
                size = 1f
                if (vScroll != null) setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
                if (hScroll != null) setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
            }
        )
        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            0,
            buttonState,
            1f,
            1f,
            0,
            0,
            source,
            0
        ) ?: return false
        try {
            if (actionButton != 0) {
                setActionButtonMethod?.let { method ->
                    runCatching { method.invoke(event, actionButton) }
                }
            }
            return injectInputEvent(event, displayId)
        } finally {
            event.recycle()
        }
    }

    private fun injectInputEvent(event: InputEvent, displayId: Int): Boolean {
        val im = ensureInputManager() ?: return false
        val injectMethod = injectInputEventMethod ?: return false
        if (displayId >= 0) {
            setDisplayIdMethod?.let { method ->
                runCatching { method.invoke(event, displayId) }
            }
        }
        return runCatching {
            val result = injectMethod.invoke(im, event, INJECT_INPUT_EVENT_MODE_ASYNC)
            result as? Boolean ?: true
        }.onFailure { err ->
            Log.w(TAG, "injectInputEvent failed for $event", err)
        }.getOrDefault(false)
    }

    private fun resolveLaunchWindowingModeMethod(): Method? {
        if (!setLaunchWindowingModeResolved) {
            synchronized(reflectionLock) {
                if (!setLaunchWindowingModeResolved) {
                    setLaunchWindowingModeMethod = findMethodSafe(
                        ActivityOptions::class.java,
                        "setLaunchWindowingMode",
                        Int::class.javaPrimitiveType
                    )
                    setLaunchWindowingModeResolved = true
                }
            }
        }
        return setLaunchWindowingModeMethod
    }

    private fun buildWindowingModeBundle(windowingMode: Int, bounds: Rect? = null): Bundle {
        val options = ActivityOptions.makeBasic()
        val setter = resolveLaunchWindowingModeMethod()
        if (setter != null) {
            runCatching {
                setter.invoke(options, windowingMode)
            }.onFailure { err ->
                Log.w(TAG, "ActivityOptions.setLaunchWindowingMode failed", err)
            }
        }
        if (bounds != null) {
            runCatching {
                options.setLaunchBounds(bounds)
            }.onFailure { err ->
                Log.w(TAG, "ActivityOptions.setLaunchBounds failed", err)
            }
        }
        return options.toBundle()
    }

    private fun resolveCurrentUserId(): Int {
        if (!getCurrentUserResolved) {
            synchronized(reflectionLock) {
                if (!getCurrentUserResolved) {
                    getCurrentUserResolved = true
                    getCurrentUserMethod = runCatching {
                        Class.forName("android.app.ActivityManager").getMethod("getCurrentUser")
                    }.getOrNull()
                }
            }
        }
        val method = getCurrentUserMethod ?: return 0
        return runCatching { (method.invoke(null) as? Int)?.coerceAtLeast(0) ?: 0 }.getOrDefault(0)
    }

    private fun ensureActivityManager(): Any? {
        amInstance?.let { return it }
        synchronized(reflectionLock) {
            amInstance?.let { return it }
            val instance = runCatching {
                val smClass = Class.forName("android.os.ServiceManager")
                val getService = smClass.getMethod("getService", String::class.java)
                val binder = getService.invoke(null, "activity") as? IBinder
                    ?: return@runCatching null
                val stubClass = Class.forName("android.app.IActivityManager\$Stub")
                val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
                asInterface.invoke(null, binder)
            }.onFailure { err ->
                Log.w(TAG, "Unable to bind IActivityManager", err)
            }.getOrNull() ?: return null

            amStartActivityRef = StartActivitySignatureMatcher.resolve(
                clazz = instance.javaClass,
                intentClass = Intent::class.java,
                binderClass = IBinder::class.java,
                bundleClass = Bundle::class.java
            )
            val resolvedMove5 = instance.javaClass.methods.firstOrNull { m ->
                m.name == "moveTaskToFront" && m.parameterTypes.size == 5 &&
                    m.parameterTypes[1] == String::class.java &&
                    m.parameterTypes[2] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[3] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[4] == Bundle::class.java
            }
            val resolvedMove3 = findMethodSafe(
                instance.javaClass,
                "moveTaskToFront",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            val resolvedMove2 = findMethodSafe(
                instance.javaClass,
                "moveTaskToFront",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            when {
                resolvedMove5 != null -> {
                    amMoveTaskToFrontMethod = resolvedMove5
                    amMoveTaskToFrontArity = 5
                }
                resolvedMove3 != null -> {
                    amMoveTaskToFrontMethod = resolvedMove3
                    amMoveTaskToFrontArity = 3
                }
                resolvedMove2 != null -> {
                    amMoveTaskToFrontMethod = resolvedMove2
                    amMoveTaskToFrontArity = 2
                }
            }
            amInstance = instance
            return instance
        }
    }

    private fun moveTaskToFrontOnAm(taskId: Int) {
        if (taskId < 0) return
        val am = ensureActivityManager() ?: return
        val method = amMoveTaskToFrontMethod ?: return
        runCatching {
            when (amMoveTaskToFrontArity) {
                5 -> method.invoke(am, null, SHELL_CALLING_PACKAGE, taskId, 0, null)
                3 -> method.invoke(am, taskId, 0, null)
                2 -> method.invoke(am, taskId, 0)
                else -> Unit
            }
        }.onFailure { err ->
            Log.w(TAG, "moveTaskToFront failed for task=$taskId", err)
        }
    }

    private fun ensureActivityTaskManager(): Any? {
        atmInstance?.let { return it }
        synchronized(reflectionLock) {
            atmInstance?.let { return it }
            val instance = runCatching {
                val smClass = Class.forName("android.os.ServiceManager")
                val getService = smClass.getMethod("getService", String::class.java)
                val binder = getService.invoke(null, "activity_task") as? IBinder
                    ?: return@runCatching null
                val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
                val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
                asInterface.invoke(null, binder)
            }.onFailure { err ->
                Log.e(TAG, "Unable to bind IActivityTaskManager", err)
            }.getOrNull() ?: return null

            val atmClass = instance.javaClass
            val resolvedGetTasks = findMethodSafe(
                atmClass,
                "getTasks",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )?.also { getTasksArity = 4 }
                ?: findMethodSafe(
                    atmClass,
                    "getTasks",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )?.also { getTasksArity = 3 }
                ?: findMethodSafe(
                    atmClass,
                    "getTasks",
                    Int::class.javaPrimitiveType
                )?.also { getTasksArity = 1 }

            getTasksMethod = resolvedGetTasks
            atmStartActivityRef = StartActivitySignatureMatcher.resolve(
                clazz = atmClass,
                intentClass = Intent::class.java,
                binderClass = IBinder::class.java,
                bundleClass = Bundle::class.java
            )
            resizeTaskMethod = findMethodSafe(
                atmClass,
                "resizeTask",
                Int::class.javaPrimitiveType,
                Rect::class.java,
                Int::class.javaPrimitiveType
            )
            startActivityFromRecentsMethod = findMethodSafe(
                atmClass,
                "startActivityFromRecents",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            removeTaskMethod = findMethodSafe(
                atmClass,
                "removeTask",
                Int::class.javaPrimitiveType
            )
            moveTaskToBackMethod = findMethodSafe(
                atmClass,
                "moveTaskToBack",
                Int::class.javaPrimitiveType
            )?.also { moveTaskToBackArity = 1 }
                ?: findMethodSafe(
                    atmClass,
                    "moveTaskToBack",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )?.also { moveTaskToBackArity = 2 }
            setFocusedTaskMethod = findMethodSafe(
                atmClass,
                "setFocusedTask",
                Int::class.javaPrimitiveType
            )
            legacySetTaskWindowingModeMethod = findMethodSafe(
                atmClass,
                "setTaskWindowingMode",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )

            atmInstance = instance
            return instance
        }
    }

    private fun ensureInputManager(): Any? {
        inputManagerInstance?.let { return it }
        synchronized(reflectionLock) {
            inputManagerInstance?.let { return it }

            val candidates = listOf(
                "android.hardware.input.InputManager",
                "android.hardware.input.InputManagerGlobal"
            )
            var resolvedInstance: Any? = null
            var resolvedInject: Method? = null
            var resolvedPointerIcon: Method? = null

            for (className in candidates) {
                val instance = runCatching {
                    val clazz = Class.forName(className)
                    clazz.getMethod("getInstance").invoke(null)
                }.getOrNull() ?: continue

                val inject = findMethodSafe(
                    instance.javaClass,
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                val pointerIcon = findMethodSafe(
                    instance.javaClass,
                    "setPointerIconType",
                    Int::class.javaPrimitiveType
                )

                if (resolvedInstance == null || (resolvedInject == null && inject != null)) {
                    resolvedInstance = instance
                    resolvedInject = inject
                }
                if (resolvedPointerIcon == null && pointerIcon != null) {
                    resolvedPointerIcon = pointerIcon
                }
                if (resolvedInject != null && resolvedPointerIcon != null) {
                    break
                }
            }

            if (resolvedInstance == null) {
                Log.e(TAG, "Unable to obtain InputManager or InputManagerGlobal instance")
                return null
            }

            injectInputEventMethod = resolvedInject
            setPointerIconTypeMethod = resolvedPointerIcon
            setDisplayIdMethod = findMethodSafe(
                InputEvent::class.java,
                "setDisplayId",
                Int::class.javaPrimitiveType
            )
            setActionButtonMethod = findMethodSafe(
                MotionEvent::class.java,
                "setActionButton",
                Int::class.javaPrimitiveType
            )

            inputManagerInstance = resolvedInstance
            return resolvedInstance
        }
    }

    private fun extractWindowConfiguration(config: Configuration): Any? {
        val method = configGetWindowConfigCache.computeIfAbsent(config.javaClass) { cls ->
            Optional.ofNullable(findMethodSafe(cls, "getWindowConfiguration"))
        }.orElse(null)
        if (method != null) {
            runCatching { method.invoke(config) }.getOrNull()?.let { return it }
        }
        val field = configWindowConfigFieldCache.computeIfAbsent(config.javaClass) { cls ->
            Optional.ofNullable(findFieldUncached(cls, "windowConfiguration"))
        }.orElse(null)
        return readObj(config, field)
    }

    private fun readObj(target: Any, field: Field?): Any? =
        field?.let { runCatching { it.get(target) }.getOrNull() }

    private fun readInt(target: Any, field: Field?): Int? =
        field?.let { runCatching { it.getInt(target) }.getOrNull() }

    private fun readBoolean(target: Any, field: Field?): Boolean? =
        field?.let { runCatching { it.getBoolean(target) }.getOrNull() }

    private fun findFieldUncached(clazz: Class<*>, name: String): Field? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            val target = current
            val found = runCatching {
                target.getDeclaredField(name).apply { isAccessible = true }
            }.getOrNull()
            if (found != null) return found
            current = target.superclass
        }
        return null
    }

    private fun findMethodSafe(
        clazz: Class<*>,
        name: String,
        vararg paramTypes: Class<*>?
    ): Method? {
        val types = Array<Class<*>>(paramTypes.size) { idx ->
            paramTypes[idx] ?: return null
        }
        return runCatching {
            clazz.getMethod(name, *types)
        }.getOrNull()
    }

    private fun runCommand(args: Array<String>): Int =
        runCatching {
            val process = ProcessBuilder(*args)
                .redirectErrorStream(true)
                .start()
            process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
        }.onFailure { err ->
            Log.w(TAG, "Command failed: ${args.joinToString(" ")}", err)
        }.getOrDefault(-1)

    private fun runCommandWithOutput(args: Array<String>): String? =
        runCatching {
            val process = ProcessBuilder(*args)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            process.waitFor()
            output
        }.onFailure { err ->
            Log.w(TAG, "Command output failed: ${args.joinToString(" ")}", err)
        }.getOrNull()

    private data class TaskSnapshot(
        val taskId: Int,
        val bounds: Rect,
        val windowingMode: Int,
        val activityType: Int,
        val isVisible: Boolean,
        val isFocused: Boolean = false,
        val packageName: String?,
        val className: String? = null
    ) {
        val isHomeOrRecents: Boolean
            get() = activityType == ACTIVITY_TYPE_HOME || activityType == ACTIVITY_TYPE_RECENTS
    }
}
