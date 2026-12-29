package com.droiddesktop.launcher.daemon

import android.app.ActivityOptions
import android.content.ComponentName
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
    private const val WINDOWING_MODE_FREEFORM = DaemonTaskInfo.WINDOWING_MODE_FREEFORM
    private const val ACTIVITY_TYPE_STANDARD = 1
    private const val ACTIVITY_TYPE_HOME = 2
    private const val ACTIVITY_TYPE_RECENTS = 3
    private const val RESIZE_MODE_FORCED = 2
    private const val RESIZE_MODE_USER_FORCED = 3
    private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
    private const val CLICK_HOLD_MS = 18L
    private const val DOUBLE_CLICK_GAP_MS = 35L
    private const val LAUNCH_RESIZE_ATTEMPTS = 35
    private const val LAUNCH_RESIZE_POLL_MS = 20L
    private const val XOS_SETTLE_DELAY_MS = 160L

    private val PHYSICAL_DENSITY_REGEX = Regex("Physical density:\\s*(\\d+)", RegexOption.IGNORE_CASE)
    private val OVERRIDE_DENSITY_REGEX = Regex("Override density:\\s*(\\d+)", RegexOption.IGNORE_CASE)

    private val reflectionLock = Any()
    private val inputLock = Any()
    private val densityLock = Any()
    private val running = AtomicBoolean(true)
    private val resizeSeqGen = AtomicLong(0L)
    private val latestTaskResizeSeq = ConcurrentHashMap<Int, Long>()
    private val densitySeqGen = AtomicLong(0L)
    private val latestDensitySeq = AtomicLong(0L)
    private val asyncPool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "DroidDesktop-DaemonAsync").apply { isDaemon = true }
    }

    @Volatile
    private var serverSocketRef: ServerSocket? = null

    @Volatile
    private var atmInstance: Any? = null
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
            runCatching { serverSocket.close() }
            clientPool.shutdownNow()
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

            while (running.get() && !socket.isClosed) {
                val line = reader.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val (response, shouldShutdown) = dispatchCommand(trimmed)
                writeLine(writer, response)
                if (shouldShutdown) {
                    running.set(false)
                    runCatching { socket.close() }
                    runCatching { serverSocketRef?.close() }
                    exitProcess(0)
                }
            }
        } catch (_: Throwable) {
            // Client disconnected or timed out.
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun writeLine(writer: BufferedWriter, line: String) {
        writer.write(line)
        writer.write('\n'.code)
        writer.flush()
    }

    private fun dispatchCommand(line: String): Pair<String, Boolean> {
        val parts = line.split(Regex("\\s+"))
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
                    } else {
                        latestTaskResizeSeq[taskId] = resizeSeqGen.incrementAndGet()
                        resizeTask(taskId, l, t, r, b)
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
                            setTaskWindowingMode(taskId, mode, Rect(l, t, r, b))
                            resizeTask(taskId, l, t, r, b)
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
                val arg = parts.getOrNull(1)?.trim().orEmpty()
                if (arg != "reset" && arg.toIntOrNull() == null) {
                    "${DaemonProtocol.RESP_ERR} BAD_ARGS" to false
                } else {
                    val seq = densitySeqGen.incrementAndGet()
                    latestDensitySeq.set(seq)
                    asyncPool.execute { applyDisplayDensity(arg, seq) }
                    DaemonProtocol.RESP_OK to false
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

    private fun enableFreeformSettings() {
        val keys = listOf(
            "enable_freeform_support",
            "force_resizable_activities",
            "enable_non_resizable_multi_window",
            "freeform_window_management"
        )
        for (key in keys) {
            runCommand(arrayOf("settings", "put", "global", key, "1"))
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
                    windowingMode = task.windowingMode
                )
            )
        }
        return result
    }

    private fun startActivityFreeform(component: String, flagsHex: String): Int {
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

        val component = if (cls.contains('/')) cls else "$pkg/$cls"
        val exitCode = startActivityFreeform(component, "0x18000000")
        if (exitCode != 0) {
            Log.w(TAG, "startActivityFreeform exited with code $exitCode for $component")
        }

        val hasValidBounds = right > left && bottom > top
        if (!hasValidBounds) return
        val targetBounds = Rect(left, top, right, bottom)

        // Poll briefly so WindowManager registers the newly launched task before resizing.
        for (attempt in 0 until LAUNCH_RESIZE_ATTEMPTS) {
            val matching = queryRawTasks(MAX_TASKS)
                .filter { !it.isHomeOrRecents && it.packageName == pkg }
                .sortedWith(compareByDescending<TaskSnapshot> { it.isVisible }.thenByDescending { it.taskId })
                .firstOrNull()
            if (matching != null) {
                if (matching.windowingMode != WINDOWING_MODE_FREEFORM) {
                    setTaskWindowingMode(matching.taskId, WINDOWING_MODE_FREEFORM, targetBounds)
                }
                val mySeq = resizeSeqGen.incrementAndGet()
                latestTaskResizeSeq[matching.taskId] = mySeq
                resizeTask(matching.taskId, left, top, right, bottom)

                // XOS 14 post-animation settle check: re-apply once if WM reverted mode or bounds.
                SystemClock.sleep(XOS_SETTLE_DELAY_MS)
                if (latestTaskResizeSeq[matching.taskId] != mySeq) return
                val settled = queryRawTasks(MAX_TASKS).firstOrNull { it.taskId == matching.taskId }
                if (settled != null) {
                    val needsMode = settled.windowingMode != WINDOWING_MODE_FREEFORM
                    val drifted = abs(settled.bounds.left - targetBounds.left) > 12 ||
                        abs(settled.bounds.top - targetBounds.top) > 12 ||
                        abs(settled.bounds.right - targetBounds.right) > 12 ||
                        abs(settled.bounds.bottom - targetBounds.bottom) > 12
                    if (needsMode || drifted) {
                        if (needsMode) {
                            setTaskWindowingMode(settled.taskId, WINDOWING_MODE_FREEFORM, targetBounds)
                        }
                        resizeTask(settled.taskId, left, top, right, bottom)
                    }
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

        val component = if (cls.contains('/')) cls else "$pkg/$cls"
        // FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_REORDER_TO_FRONT
        val exitCode = startActivityFreeform(component, "0x10020000")
        if (exitCode != 0) {
            Log.w(TAG, "restoreComponentInFreeform exited with code $exitCode for $component")
        }

        var matching: TaskSnapshot? = null
        for (attempt in 0 until 15) {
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
            if (attempt < 14) {
                SystemClock.sleep(LAUNCH_RESIZE_POLL_MS)
            }
        }

        if (matching == null) {
            val fallbackExit = startActivityFreeform(component, "0x18000000")
            if (fallbackExit != 0) {
                Log.w(TAG, "restoreComponentInFreeform fallback exited with code $fallbackExit for $component")
            }
            for (attempt in 0 until 20) {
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
                    ?: if (attempt == 19) candidates.firstOrNull() else null
                if (matching != null) break
                if (attempt < 19) {
                    SystemClock.sleep(LAUNCH_RESIZE_POLL_MS)
                }
            }
        }

        if (matching != null && targetBounds != null) {
            if (matching.windowingMode != WINDOWING_MODE_FREEFORM) {
                setTaskWindowingMode(matching.taskId, WINDOWING_MODE_FREEFORM, targetBounds)
            }
            val mySeq = resizeSeqGen.incrementAndGet()
            latestTaskResizeSeq[matching.taskId] = mySeq
            resizeTask(matching.taskId, left, top, right, bottom)

            SystemClock.sleep(XOS_SETTLE_DELAY_MS)
            if (latestTaskResizeSeq[matching.taskId] != mySeq) return
            val settled = queryRawTasks(MAX_TASKS).firstOrNull { it.taskId == matching.taskId }
            if (settled != null) {
                val needsMode = settled.windowingMode != WINDOWING_MODE_FREEFORM
                val drifted = abs(settled.bounds.left - targetBounds.left) > 12 ||
                    abs(settled.bounds.top - targetBounds.top) > 12 ||
                    abs(settled.bounds.right - targetBounds.right) > 12 ||
                    abs(settled.bounds.bottom - targetBounds.bottom) > 12
                if (needsMode || drifted) {
                    if (needsMode) {
                        setTaskWindowingMode(settled.taskId, WINDOWING_MODE_FREEFORM, targetBounds)
                    }
                    resizeTask(settled.taskId, left, top, right, bottom)
                }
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
                    resizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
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
            resizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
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

        // Final safe fallback: launch HOME intent without killing app state.
        runCommand(
            arrayOf(
                "am", "start",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.HOME",
                "-f", "0x10000000"
            )
        )
    }

    private fun closeTask(taskId: Int) {
        if (taskId < 0) return
        val atm = ensureActivityTaskManager() ?: return
        val method = removeTaskMethod ?: return
        runCatching {
            method.invoke(atm, taskId)
        }.onFailure { err ->
            Log.w(TAG, "removeTask failed for task=$taskId", err)
        }
    }

    private fun setSystemCursorVisibility(visible: Boolean) {
        val im = ensureInputManager() ?: return
        val method = setPointerIconTypeMethod ?: return
        val iconType = if (visible) PointerIcon.TYPE_ARROW else PointerIcon.TYPE_NULL
        runCatching {
            method.invoke(im, iconType)
        }.onFailure { err ->
            Log.w(TAG, "setPointerIconType($iconType) failed", err)
        }
    }

    private fun injectMouseHover(x: Float, y: Float, displayId: Int) {
        synchronized(inputLock) {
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
        synchronized(inputLock) {
            dispatchPrimaryClickLocked(x, y, displayId)
        }
    }

    private fun injectDoubleClick(x: Float, y: Float, displayId: Int) {
        synchronized(inputLock) {
            dispatchPrimaryClickLocked(x, y, displayId)
            SystemClock.sleep(DOUBLE_CLICK_GAP_MS)
            dispatchPrimaryClickLocked(x, y, displayId)
        }
    }

    private fun dispatchPrimaryClickLocked(x: Float, y: Float, displayId: Int) {
        val downTime = SystemClock.uptimeMillis()
        val downInjected = dispatchMotionEvent(
            downTime = downTime,
            eventTime = downTime,
            action = MotionEvent.ACTION_DOWN,
            x = x,
            y = y,
            buttonState = MotionEvent.BUTTON_PRIMARY,
            pressure = 1f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
        if (setActionButtonMethod != null) {
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime),
                action = MotionEvent.ACTION_BUTTON_PRESS,
                x = x,
                y = y,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                pressure = 1f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId,
                actionButton = MotionEvent.BUTTON_PRIMARY
            )
        }
        SystemClock.sleep(CLICK_HOLD_MS)
        if (setActionButtonMethod != null) {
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
                actionButton = MotionEvent.BUTTON_PRIMARY
            )
        }
        val upTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L)
        val upInjected = dispatchMotionEvent(
            downTime = downTime,
            eventTime = upTime,
            action = MotionEvent.ACTION_UP,
            x = x,
            y = y,
            buttonState = 0,
            pressure = 0f,
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
            displayId = displayId
        )
        if (!downInjected || !upInjected) {
            runCommand(arrayOf("input", "tap", x.roundToInt().toString(), y.roundToInt().toString()))
        }
    }

    private fun injectSecondaryClick(x: Float, y: Float, displayId: Int) {
        synchronized(inputLock) {
            val downTime = SystemClock.uptimeMillis()
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = downTime,
                action = MotionEvent.ACTION_DOWN,
                x = x,
                y = y,
                buttonState = MotionEvent.BUTTON_SECONDARY,
                pressure = 1f,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
                displayId = displayId
            )
            if (setActionButtonMethod != null) {
                dispatchMotionEvent(
                    downTime = downTime,
                    eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime),
                    action = MotionEvent.ACTION_BUTTON_PRESS,
                    x = x,
                    y = y,
                    buttonState = MotionEvent.BUTTON_SECONDARY,
                    pressure = 1f,
                    source = InputDevice.SOURCE_MOUSE,
                    toolType = MotionEvent.TOOL_TYPE_MOUSE,
                    displayId = displayId,
                    actionButton = MotionEvent.BUTTON_SECONDARY
                )
            }
            SystemClock.sleep(CLICK_HOLD_MS)
            if (setActionButtonMethod != null) {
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
                    actionButton = MotionEvent.BUTTON_SECONDARY
                )
            }
            dispatchMotionEvent(
                downTime = downTime,
                eventTime = SystemClock.uptimeMillis().coerceAtLeast(downTime + 1L),
                action = MotionEvent.ACTION_UP,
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

    private fun injectDragEvent(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        displayId: Int
    ) {
        synchronized(inputLock) {
            val now = SystemClock.uptimeMillis()
            val effectiveDownTime = if (downTime in 1L..now) downTime else now
            val isReleased = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            val buttonState = if (isReleased) 0 else MotionEvent.BUTTON_PRIMARY
            val pressure = if (isReleased) 0f else 1f
            dispatchMotionEvent(
                downTime = effectiveDownTime,
                eventTime = now,
                action = action,
                x = x,
                y = y,
                buttonState = buttonState,
                pressure = pressure,
                source = InputDevice.SOURCE_MOUSE,
                toolType = MotionEvent.TOOL_TYPE_MOUSE,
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
        synchronized(inputLock) {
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
        synchronized(inputLock) {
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
        val physical = PHYSICAL_DENSITY_REGEX.find(output)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0
        val overrideDpi = OVERRIDE_DENSITY_REGEX.find(output)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0
        return physical to overrideDpi
    }

    private fun applyDisplayDensity(arg: String, seq: Long) {
        synchronized(densityLock) {
            if (latestDensitySeq.get() != seq) return
            val safeArg = if (arg == "reset") {
                "reset"
            } else {
                arg.toIntOrNull()?.coerceIn(160, 640)?.toString() ?: return
            }
            val exitCode = runCommand(arrayOf("cmd", "window", "density", safeArg))
            if (exitCode != 0) {
                runCommand(arrayOf("wm", "density", safeArg))
            }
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
            val taskId = readIntField(task, "taskId") ?: readIntField(task, "id") ?: continue
            val isVisible = readBooleanField(task, "isVisible") ?: true
            val config = readFieldValue(task, "configuration") as? Configuration
            // Never read TaskInfo.bounds directly; it was removed on modern Android releases.
            val windowConfig = config?.let { extractWindowConfiguration(it) }
            val bounds = windowConfig?.let { invokeRectMethod(it, "getBounds") } ?: Rect()
            val windowingMode = windowConfig?.let { invokeIntMethod(it, "getWindowingMode") } ?: 0
            val activityType = windowConfig?.let { invokeIntMethod(it, "getActivityType") } ?: 0
            val topComponent = (readFieldValue(task, "topActivity") as? ComponentName)
                ?: (readFieldValue(task, "baseActivity") as? ComponentName)
                ?: (readFieldValue(task, "realActivity") as? ComponentName)

            snapshots.add(
                TaskSnapshot(
                    taskId = taskId,
                    bounds = bounds,
                    windowingMode = windowingMode,
                    activityType = activityType,
                    isVisible = isVisible,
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

    private fun buildWindowingModeBundle(windowingMode: Int, bounds: Rect? = null): Bundle {
        val options = ActivityOptions.makeBasic()
        val setter = setLaunchWindowingModeMethod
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
            setLaunchWindowingModeMethod = findMethodSafe(
                ActivityOptions::class.java,
                "setLaunchWindowingMode",
                Int::class.javaPrimitiveType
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
        return runCatching {
            config.javaClass.getMethod("getWindowConfiguration").invoke(config)
        }.getOrNull() ?: readFieldValue(config, "windowConfiguration")
    }

    private fun readFieldValue(target: Any, name: String): Any? =
        findField(target.javaClass, name)?.let { field ->
            runCatching { field.get(target) }.getOrNull()
        }

    private fun readIntField(target: Any, name: String): Int? =
        findField(target.javaClass, name)?.let { field ->
            runCatching { field.getInt(target) }.getOrNull()
        }

    private fun readBooleanField(target: Any, name: String): Boolean? =
        findField(target.javaClass, name)?.let { field ->
            runCatching { field.getBoolean(target) }.getOrNull()
        }

    private fun invokeIntMethod(target: Any, name: String): Int? =
        runCatching {
            target.javaClass.getMethod(name).invoke(target) as? Int
        }.getOrNull()

    private fun invokeRectMethod(target: Any, name: String): Rect? =
        runCatching {
            target.javaClass.getMethod(name).invoke(target) as? Rect
        }.getOrNull()

    private fun findField(clazz: Class<*>, name: String): Field? {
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
        val packageName: String?,
        val className: String? = null
    ) {
        val isHomeOrRecents: Boolean
            get() = activityType == ACTIVITY_TYPE_HOME || activityType == ACTIVITY_TYPE_RECENTS
    }
}
