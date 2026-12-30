package com.droiddesktop.launcher.daemon

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates Shizuku-free Wireless Debugging pairing, local `app_process` daemon bootstrap,
 * credential persistence, and authenticated loopback TCP RPC dispatch.
 */
class LocalShellDaemonBridge(private val context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var adbManagerInitialized = false
    private val adbManager: DroidDesktopAdbManager by lazy {
        adbManagerInitialized = true
        DroidDesktopAdbManager.getInstance(appContext)
    }

    val discovery: WirelessAdbDiscovery = WirelessAdbDiscovery(appContext)

    // Dedicated executors isolate slow ADB TLS handshakes from low-latency socket RPCs.
    // Ordering rule: adbExecutor may await socketExecutor, never the reverse.
    private val socketExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DroidDesktop-DaemonSocket").apply { isDaemon = true }
    }
    private val adbExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DroidDesktop-AdbBootstrap").apply { isDaemon = true }
    }

    private val socketLock = Any()
    private var activeSocket: Socket? = null
    private var activeReader: BufferedReader? = null
    private var activeWriter: BufferedWriter? = null

    private val pendingResizeByTask = ConcurrentHashMap<Int, IntArray>()
    private val resizeDrainScheduled = ConcurrentHashMap<Int, AtomicBoolean>()
    private val pendingHoverCommand = AtomicReference<String?>(null)
    private val hoverDrainScheduled = AtomicBoolean(false)
    private val lastSentPointerIcon = java.util.concurrent.atomic.AtomicInteger(Int.MIN_VALUE)

    @Volatile
    private var destroyed = false

    private val _connectionState = MutableStateFlow(DaemonConnectionState.DISCONNECTED)
    val connectionState: StateFlow<DaemonConnectionState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow("Daemon belum terhubung")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _isPaired = MutableStateFlow(prefs.getBoolean(KEY_PAIRED, false))
    val isPaired: StateFlow<Boolean> = _isPaired.asStateFlow()

    private val _developerModeStatus = MutableStateFlow(readDeveloperModeStatus())
    val developerModeStatus: StateFlow<DeveloperModeStatus> = _developerModeStatus.asStateFlow()

    val isReady: Boolean
        get() = _connectionState.value == DaemonConnectionState.CONNECTED

    /**
     * Checks saved daemon credentials first so DroidDesktop works offline / on mobile data
     * across disconnects without re-opening Wireless Debugging; falls back to background
     * ADB TLS bootstrap when already paired.
     */
    fun start() {
        if (destroyed) return
        refreshDeveloperModeStatus()
        if (isReady) return

        dispatchAdb {
            if (isReady || destroyed) return@dispatchAdb
            val savedPort = prefs.getInt(KEY_PORT, 0)
            val savedToken = prefs.getString(KEY_TOKEN, null).orEmpty()
            val paired = prefs.getBoolean(KEY_PAIRED, false)
            _isPaired.value = paired

            if (savedPort in 1..65535 && savedToken.isNotBlank()) {
                _connectionState.value = DaemonConnectionState.CONNECTING
                _statusMessage.value = "Menghubungkan ulang ke daemon lokal..."
                if (connectSavedDaemonBlocking(savedPort, savedToken)) {
                    _connectionState.value = DaemonConnectionState.CONNECTED
                    _statusMessage.value = "Daemon aktif di port $savedPort"
                    enableFreeformSettings()
                    return@dispatchAdb
                }
            }

            if (paired) {
                connectAndBootstrapDaemonInternal(
                    connectHost = null,
                    connectPort = null,
                    quietOnFailure = true,
                    onComplete = null
                )
            } else {
                _connectionState.value = DaemonConnectionState.DISCONNECTED
                _statusMessage.value = "Belum dipasangkan — buka Setup Pairing ADB Lokal"
            }
        }
    }

    fun refreshDeveloperModeStatus(): DeveloperModeStatus {
        val status = readDeveloperModeStatus()
        _developerModeStatus.value = status
        return status
    }

    fun pairWithCode(
        host: String = LOOPBACK_HOST,
        port: Int,
        pairingCode: String,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        val cleanHost = host.trim().ifEmpty { LOOPBACK_HOST }
        val cleanCode = pairingCode.trim().filterNot { it.isWhitespace() || it == '-' }
        if (port !in 1..65535 || cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            val msg = "Format port atau kode pairing 6 digit tidak valid"
            _connectionState.value = DaemonConnectionState.ERROR
            _statusMessage.value = msg
            postCallback(onComplete, false, msg)
            return
        }

        if (destroyed) {
            postCallback(onComplete, false, "Bridge daemon sudah ditutup")
            return
        }

        dispatchAdb {
            _connectionState.value = DaemonConnectionState.PAIRING
            _statusMessage.value = "Memasangkan ke $cleanHost:$port..."

            val pairedOk = runCatching {
                adbManager.pair(cleanHost, port, cleanCode)
            }.onFailure { err ->
                Log.w(TAG, "ADB pairing failed for $cleanHost:$port", err)
            }.getOrElse { err ->
                val msg = "Pairing gagal: ${err.message ?: err.javaClass.simpleName}"
                _connectionState.value = DaemonConnectionState.ERROR
                _statusMessage.value = msg
                postCallback(onComplete, false, msg)
                return@dispatchAdb
            }

            if (!pairedOk) {
                val msg = "Pairing ditolak. Periksa kode 6 digit & port pairing terbaru."
                _connectionState.value = DaemonConnectionState.ERROR
                _statusMessage.value = msg
                postCallback(onComplete, false, msg)
                return@dispatchAdb
            }

            prefs.edit().putBoolean(KEY_PAIRED, true).apply()
            _isPaired.value = true
            _statusMessage.value = "Pairing berhasil! Mengaktifkan daemon lokal..."

            val discoveredConnect = discovery.connectEndpoint.value
            connectAndBootstrapDaemonInternal(
                connectHost = discoveredConnect?.host ?: cleanHost,
                connectPort = discoveredConnect?.port,
                quietOnFailure = false,
                onComplete = onComplete
            )
        }
    }

    fun connectAndBootstrapDaemon(
        connectHost: String? = null,
        connectPort: Int? = null,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        if (destroyed) {
            postCallback(onComplete, false, "Bridge daemon sudah ditutup")
            return
        }
        dispatchAdb {
            connectAndBootstrapDaemonInternal(
                connectHost = connectHost,
                connectPort = connectPort,
                quietOnFailure = false,
                onComplete = onComplete
            )
        }
    }

    fun enableFreeformSettings() {
        dispatchCommand(DaemonProtocol.CMD_ENABLE_FREEFORM) { response ->
            if (response != null && response.startsWith(DaemonProtocol.RESP_OK)) {
                refreshDeveloperModeStatus()
            }
        }
    }

    fun getVisibleTasks(onResult: (List<DaemonTaskInfo>) -> Unit) {
        dispatchQuery(
            command = DaemonProtocol.CMD_GET_VISIBLE_TASKS,
            fallback = { emptyList() },
            parser = { response ->
                val prefix = DaemonProtocol.RESP_OK
                if (response.startsWith(prefix)) {
                    val payload = response.removePrefix(prefix).trim()
                    DaemonProtocol.decodeTaskList(payload)
                } else {
                    emptyList()
                }
            },
            onResult = onResult
        )
    }

    fun launchComponentInFreeform(
        pkg: String,
        cls: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val cleanPkg = pkg.trim()
        val cleanCls = cls.trim()
        if (cleanPkg.isEmpty() || cleanCls.isEmpty()) return
        dispatchCommand(
            "${DaemonProtocol.CMD_LAUNCH_FREEFORM} $cleanPkg $cleanCls $left $top $right $bottom"
        )
    }

    fun restoreComponentInFreeform(
        taskId: Int,
        pkg: String,
        cls: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val cleanPkg = pkg.trim()
        if (taskId < 0 && cleanPkg.isEmpty()) return
        val cleanCls = cls.trim().ifEmpty { "-" }
        dispatchCommand(
            "${DaemonProtocol.CMD_RESTORE_FREEFORM} $taskId $cleanPkg $cleanCls $left $top $right $bottom"
        )
    }

    fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (taskId < 0 || right <= left || bottom <= top || destroyed || socketExecutor.isShutdown || !isReady) return
        pendingResizeByTask[taskId] = intArrayOf(left, top, right, bottom)
        scheduleResizeDrain(taskId)
    }

    fun setTaskWindowingMode(taskId: Int, windowingMode: Int) {
        if (taskId < 0) return
        dispatchCommand("${DaemonProtocol.CMD_SET_WINDOWING_MODE} $taskId $windowingMode")
    }

    fun setTaskWindowingMode(taskId: Int, windowingMode: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (taskId < 0) return
        if (right > left && bottom > top) {
            dispatchCommand("${DaemonProtocol.CMD_SET_WINDOWING_MODE} $taskId $windowingMode $left $top $right $bottom")
        } else {
            setTaskWindowingMode(taskId, windowingMode)
        }
    }

    fun focusTask(taskId: Int) {
        if (taskId < 0) return
        dispatchCommand("${DaemonProtocol.CMD_FOCUS_TASK} $taskId")
    }

    fun focusTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int) {
        if (taskId < 0) return
        if (right > left && bottom > top) {
            dispatchCommand("${DaemonProtocol.CMD_FOCUS_TASK} $taskId $left $top $right $bottom")
        } else {
            focusTask(taskId)
        }
    }

    fun minimizeTask(taskId: Int) {
        if (taskId < 0) return
        dispatchCommand("${DaemonProtocol.CMD_MINIMIZE_TASK} $taskId")
    }

    fun closeTask(taskId: Int) {
        if (taskId < 0) return
        dispatchCommand("${DaemonProtocol.CMD_CLOSE_TASK} $taskId")
    }

    fun setSystemCursorVisibility(visible: Boolean) {
        lastSentPointerIcon.set(Int.MIN_VALUE)
        val flag = if (visible) "1" else "0"
        dispatchCommand("${DaemonProtocol.CMD_SET_SYSTEM_CURSOR} $flag")
    }

    fun setSystemPointerIcon(iconType: Int) {
        if (iconType !in DaemonProtocol.ALLOWED_POINTER_ICON_TYPES) return
        if (destroyed || socketExecutor.isShutdown || !isReady) return
        val prev = lastSentPointerIcon.getAndSet(iconType)
        if (prev == iconType) return
        dispatchCommand("${DaemonProtocol.CMD_SET_POINTER_ICON} $iconType")
    }

    fun injectMouseHover(x: Float, y: Float, displayId: Int = 0) {
        if (destroyed || socketExecutor.isShutdown || !isReady) return
        pendingHoverCommand.set("${DaemonProtocol.CMD_INJECT_HOVER} $x $y $displayId")
        scheduleHoverDrain()
    }

    fun injectPrimaryClick(x: Float, y: Float, displayId: Int = 0) {
        dispatchCommand("${DaemonProtocol.CMD_INJECT_CLICK} $x $y $displayId")
    }

    fun injectDoubleClick(x: Float, y: Float, displayId: Int = 0) {
        dispatchCommand("${DaemonProtocol.CMD_INJECT_DOUBLE_CLICK} $x $y $displayId")
    }

    fun injectSecondaryClick(x: Float, y: Float, displayId: Int = 0) {
        dispatchCommand("${DaemonProtocol.CMD_INJECT_RIGHT_CLICK} $x $y $displayId")
    }

    fun injectDragEvent(action: Int, x: Float, y: Float, downTime: Long, displayId: Int = 0) {
        dispatchCommand("${DaemonProtocol.CMD_INJECT_DRAG} $action $x $y $downTime $displayId")
    }

    fun injectScroll(x: Float, y: Float, vDelta: Float, hDelta: Float, displayId: Int = 0) {
        dispatchCommand("${DaemonProtocol.CMD_INJECT_SCROLL} $x $y $vDelta $hDelta $displayId")
    }

    fun injectKeyEvent(keyCode: Int, action: Int, metaState: Int, displayId: Int = 0) {
        dispatchCommand("${DaemonProtocol.CMD_INJECT_KEY} $keyCode $action $metaState $displayId")
    }

    fun getCurrentImeId(onResult: (String?) -> Unit) {
        dispatchQuery(
            command = DaemonProtocol.CMD_GET_IME,
            fallback = { null },
            parser = { response ->
                if (response.startsWith(DaemonProtocol.RESP_OK)) {
                    response.removePrefix(DaemonProtocol.RESP_OK).trim().ifEmpty { null }
                } else {
                    null
                }
            },
            onResult = onResult
        )
    }

    fun getForegroundHomePackage(onResult: (String?) -> Unit) {
        dispatchQuery(
            command = DaemonProtocol.CMD_GET_TOP_HOME,
            fallback = { null },
            parser = { response ->
                if (response.startsWith(DaemonProtocol.RESP_OK)) {
                    response.removePrefix(DaemonProtocol.RESP_OK).trim().ifEmpty { null }
                } else {
                    null
                }
            },
            onResult = onResult
        )
    }

    fun setActiveIme(imeId: String) {
        val target = imeId.trim()
        if (target.isEmpty()) return
        dispatchCommand("${DaemonProtocol.CMD_SET_IME} $target")
    }

    fun getDisplayDensity(onResult: (physicalDpi: Int, overrideDpi: Int) -> Unit) {
        dispatchQuery(
            command = DaemonProtocol.CMD_GET_DENSITY,
            fallback = { 0 to 0 },
            parser = { response ->
                if (response.startsWith(DaemonProtocol.RESP_OK)) {
                    val tokens = response.removePrefix(DaemonProtocol.RESP_OK).trim()
                        .split(WHITESPACE_REGEX)
                    val physical = tokens.getOrNull(0)?.toIntOrNull() ?: 0
                    val overrideDpi = tokens.getOrNull(1)?.toIntOrNull() ?: 0
                    physical to overrideDpi
                } else {
                    0 to 0
                }
            },
            onResult = { onResult(it.first, it.second) }
        )
    }

    fun setDisplayDensity(dpi: Int, onComplete: ((Boolean) -> Unit)? = null) {
        val arg = dpi.toString()
        if (!DensitySelfHealPolicy.isAllowedSetDensityArg(arg)) {
            if (onComplete != null) {
                mainHandler.post { onComplete(false) }
            }
            return
        }
        dispatchCommand("${DaemonProtocol.CMD_SET_DENSITY} $arg") { resp ->
            val ok = resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
            if (onComplete != null) {
                mainHandler.post { onComplete(ok) }
            }
        }
    }

    fun resetDisplayDensity(onComplete: ((Boolean) -> Unit)? = null) {
        dispatchCommand("${DaemonProtocol.CMD_SET_DENSITY} ${DensitySelfHealPolicy.RESET_ARG}") { resp ->
            val ok = resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
            if (onComplete != null) {
                mainHandler.post { onComplete(ok) }
            }
        }
    }

    fun resetDisplayDensitySync(timeoutMs: Long = CURSOR_RESTORE_TIMEOUT_MS): Boolean {
        if (destroyed || socketExecutor.isShutdown || !isReady) return false
        val cmd = "${DaemonProtocol.CMD_SET_DENSITY} ${DensitySelfHealPolicy.RESET_ARG}"
        val future = runCatching {
            socketExecutor.submit<String?> { sendLineSync(cmd) }
        }.getOrNull() ?: return false
        return runCatching {
            val resp = future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
        }.onFailure {
            future.cancel(true)
        }.getOrDefault(false)
    }

    fun setSystemCursorVisibilitySync(visible: Boolean, timeoutMs: Long = CURSOR_RESTORE_TIMEOUT_MS): Boolean {
        if (destroyed || socketExecutor.isShutdown || !isReady) return false
        val flag = if (visible) "1" else "0"
        val cmd = "${DaemonProtocol.CMD_SET_SYSTEM_CURSOR} $flag"
        val future = runCatching {
            socketExecutor.submit<String?> { sendLineSync(cmd) }
        }.getOrNull() ?: return false
        return runCatching {
            val resp = future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
        }.onFailure {
            future.cancel(true)
        }.getOrDefault(false)
    }

    fun setFastAnimations(enabled: Boolean) {
        val flag = if (enabled) "1" else "0"
        dispatchCommand("${DaemonProtocol.CMD_SET_FAST_ANIMATIONS} $flag")
    }

    fun setFastAnimationsSync(enabled: Boolean, timeoutMs: Long = CURSOR_RESTORE_TIMEOUT_MS): Boolean {
        if (destroyed || socketExecutor.isShutdown || !isReady) return false
        val flag = if (enabled) "1" else "0"
        val cmd = "${DaemonProtocol.CMD_SET_FAST_ANIMATIONS} $flag"
        val future = runCatching {
            socketExecutor.submit<String?> { sendLineSync(cmd) }
        }.getOrNull() ?: return false
        return runCatching {
            val resp = future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
        }.onFailure {
            future.cancel(true)
        }.getOrDefault(false)
    }

    fun setNavBarHidden(hidden: Boolean) {
        val flag = if (hidden) "1" else "0"
        dispatchCommand("${DaemonProtocol.CMD_SET_NAV_BAR_HIDDEN} $flag")
    }

    fun setNavBarHiddenSync(hidden: Boolean, timeoutMs: Long = CURSOR_RESTORE_TIMEOUT_MS): Boolean {
        if (destroyed || socketExecutor.isShutdown || !isReady) return false
        val flag = if (hidden) "1" else "0"
        val cmd = "${DaemonProtocol.CMD_SET_NAV_BAR_HIDDEN} $flag"
        val future = runCatching {
            socketExecutor.submit<String?> { sendLineSync(cmd) }
        }.getOrNull() ?: return false
        return runCatching {
            val resp = future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
        }.onFailure {
            future.cancel(true)
        }.getOrDefault(false)
    }

    /**
     * Synchronously resets all DroidDesktop system overrides (DPI, 4 freeform global flags,
     * animation scales, nav bar policy_control, system cursor, active freeform tasks, and IME)
     * so switching back to XOS Launcher leaves zero desktop artifacts behind.
     */
    fun prepareCleanExitSync(
        restoreImeId: String? = null,
        timeoutMs: Long = CLEAN_EXIT_TIMEOUT_MS
    ): Boolean {
        if (destroyed || socketExecutor.isShutdown || !isReady) return false
        val safeIme = restoreImeId?.takeIf { SystemSettingsPolicy.isValidImeId(it) }
        val cmd = if (safeIme != null) {
            "${DaemonProtocol.CMD_PREPARE_CLEAN_EXIT} $safeIme"
        } else {
            DaemonProtocol.CMD_PREPARE_CLEAN_EXIT
        }
        val future = runCatching {
            socketExecutor.submit<String?> { sendLineSync(cmd) }
        }.getOrNull() ?: return false
        return runCatching {
            val resp = future.get(timeoutMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS)
            resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
        }.onFailure {
            future.cancel(true)
        }.getOrDefault(false)
    }

    fun getSystemSetting(namespace: String, key: String, onResult: (String?) -> Unit) {
        if (!SystemSettingsPolicy.isAllowedRead(namespace, key)) {
            mainHandler.post { onResult(null) }
            return
        }
        dispatchQuery(
            command = "${DaemonProtocol.CMD_GET_SYS_SETTING} $namespace $key",
            fallback = { null },
            parser = { response ->
                if (response.startsWith(DaemonProtocol.RESP_OK)) {
                    response.removePrefix(DaemonProtocol.RESP_OK).trim().ifEmpty { null }
                } else {
                    null
                }
            },
            onResult = onResult
        )
    }

    fun setSystemSetting(
        namespace: String,
        key: String,
        value: String,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        if (!SystemSettingsPolicy.isAllowedWrite(namespace, key, value)) {
            if (onComplete != null) {
                mainHandler.post { onComplete(false) }
            }
            return
        }
        dispatchCommand("${DaemonProtocol.CMD_SET_SYS_SETTING} $namespace $key ${value.trim()}") { resp ->
            val ok = resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
            if (onComplete != null) {
                mainHandler.post { onComplete(ok) }
            }
        }
    }

    fun setRadioState(
        radio: String,
        enabled: Boolean,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val flag = if (enabled) "1" else "0"
        if (!SystemSettingsPolicy.isAllowedRadio(radio, flag)) {
            if (onComplete != null) {
                mainHandler.post { onComplete(false) }
            }
            return
        }
        dispatchCommand("${DaemonProtocol.CMD_SET_RADIO} $radio $flag") { resp ->
            val ok = resp != null && resp.startsWith(DaemonProtocol.RESP_OK)
            if (onComplete != null) {
                mainHandler.post { onComplete(ok) }
            }
        }
    }

    /**
     * Closes the local TCP socket without shutting down the remote daemon process so it can
     * be reconnected later without Wireless Debugging.
     */
    fun disconnectDaemon() {
        closeActiveSocket()
        if (_connectionState.value != DaemonConnectionState.DISCONNECTED) {
            _connectionState.value = DaemonConnectionState.DISCONNECTED
            _statusMessage.value = "Koneksi daemon ditutup"
        }
    }

    fun destroy() {
        if (destroyed) return
        if (isReady) {
            setSystemCursorVisibilitySync(visible = true, timeoutMs = CURSOR_RESTORE_TIMEOUT_MS)
            resetDisplayDensitySync(timeoutMs = CURSOR_RESTORE_TIMEOUT_MS)
            setFastAnimationsSync(enabled = false, timeoutMs = CURSOR_RESTORE_TIMEOUT_MS)
            setNavBarHiddenSync(hidden = false, timeoutMs = CURSOR_RESTORE_TIMEOUT_MS)
        }
        destroyed = true
        discovery.stopDiscovery()
        closeActiveSocket()
        socketExecutor.shutdownNow()
        adbExecutor.shutdownNow()
        if (adbManagerInitialized) {
            Thread({
                runCatching {
                    if (adbManager.isConnected) adbManager.disconnect()
                }
            }, "DroidDesktop-AdbClose").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun connectAndBootstrapDaemonInternal(
        connectHost: String?,
        connectPort: Int?,
        quietOnFailure: Boolean,
        onComplete: ((Boolean, String) -> Unit)?
    ) {
        if (destroyed) {
            postCallback(onComplete, false, "Bridge daemon sudah ditutup")
            return
        }

        _connectionState.value = DaemonConnectionState.CONNECTING
        _statusMessage.value = "Menghubungkan ke Wireless Debugging..."

        var pairingRequired = false
        var adbConnected = false

        // AbsAdbConnectionManager.connect() returns false if already connected.
        runCatching { adbManager.disconnect() }

        val explicitPort = connectPort?.takeIf { it in 1..65535 }
        if (explicitPort != null) {
            val targetHost = connectHost?.trim()?.takeIf { it.isNotEmpty() } ?: LOOPBACK_HOST
            adbConnected = runCatching {
                adbManager.connect(targetHost, explicitPort)
            }.onFailure { err ->
                if (err is AdbPairingRequiredException) pairingRequired = true
                Log.w(TAG, "Explicit ADB connect failed for $targetHost:$explicitPort", err)
            }.getOrDefault(false)
        }

        if (!adbConnected && !pairingRequired) {
            val discovered = discovery.connectEndpoint.value
            if (discovered != null && discovered.port in 1..65535) {
                runCatching { adbManager.disconnect() }
                adbConnected = runCatching {
                    adbManager.connect(discovered.host, discovered.port)
                }.onFailure { err ->
                    if (err is AdbPairingRequiredException) pairingRequired = true
                    Log.w(TAG, "Discovered ADB connect failed for ${discovered.host}:${discovered.port}", err)
                }.getOrDefault(false)
            }
        }

        if (!adbConnected && !pairingRequired) {
            runCatching { adbManager.disconnect() }
            adbConnected = runCatching {
                adbManager.autoConnect(appContext, AUTO_CONNECT_TIMEOUT_MS)
            }.onFailure { err ->
                if (err is AdbPairingRequiredException) pairingRequired = true
                Log.w(TAG, "ADB autoConnect failed", err)
            }.getOrDefault(false)
        }

        if (!adbConnected) {
            runCatching { adbManager.disconnect() }
            val msg = when {
                pairingRequired -> "Pairing diperlukan. Masukkan kode 6 digit dari Wireless Debugging."
                else -> "Daemon belum berjalan. Aktifkan Wireless Debugging untuk memulai."
            }
            _connectionState.value = if (quietOnFailure && !pairingRequired) {
                DaemonConnectionState.DISCONNECTED
            } else {
                DaemonConnectionState.ERROR
            }
            _statusMessage.value = msg
            postCallback(onComplete, false, msg)
            return
        }

        val port = findFreeDaemonPort()
        val token = generateRandomTokenHex()
        val apkPath = appContext.applicationInfo.sourceDir
        if (apkPath.isNullOrBlank()) {
            runCatching { adbManager.disconnect() }
            val msg = "Gagal menemukan lokasi APK untuk menjalankan daemon"
            _connectionState.value = DaemonConnectionState.ERROR
            _statusMessage.value = msg
            postCallback(onComplete, false, msg)
            return
        }

        _statusMessage.value = "Menjalankan daemon lokal di port $port..."
        val escapedApk = escapeShellSingleQuoted(apkPath)
        val escapedToken = escapeShellSingleQuoted(token)
        val bootstrapScript = buildString {
            append("if [ -f $PID_FILE_PATH ]; then kill \$(cat $PID_FILE_PATH) 2>/dev/null || true; rm -f $PID_FILE_PATH; fi\n")
            append("(trap '' HUP; CLASSPATH='$escapedApk' app_process /system/bin --nice-name=droiddesktop_daemon ")
            append(DAEMON_MAIN_CLASS)
            append(" --port $port --token '$escapedToken' ")
            append("</dev/null >$LOG_FILE_PATH 2>&1 & echo \$! > $PID_FILE_PATH)\n")
            append("sleep 0.4\n")
            append("echo $BOOTSTRAP_SENTINEL")
        }

        // Never abort before polling: Android 14 adbd / libadb may close the stream early even after launch.
        val bootstrapError = runCatching {
            adbManager.runInteractiveShellScript(
                script = bootstrapScript,
                sentinel = BOOTSTRAP_SENTINEL,
                timeoutMs = BOOTSTRAP_SHELL_TIMEOUT_MS
            )
            null
        }.getOrElse { err ->
            Log.w(TAG, "Transient error during ADB daemon bootstrap shell", err)
            err
        }

        val connected = pollAndConnectDaemon(port, token, DAEMON_POLL_TIMEOUT_MS)
        val logErrorLine = if (!connected && adbManager.isConnected) {
            readDaemonLogErrorLine()
        } else {
            null
        }
        // Always drop the temporary ADB TLS session once bootstrap attempt completes.
        runCatching { adbManager.disconnect() }

        if (connected) {
            prefs.edit()
                .putInt(KEY_PORT, port)
                .putString(KEY_TOKEN, token)
                .putBoolean(KEY_PAIRED, true)
                .apply()
            _isPaired.value = true
            _connectionState.value = DaemonConnectionState.CONNECTED
            val msg = "Daemon aktif di port $port"
            _statusMessage.value = msg
            enableFreeformSettings()
            postCallback(onComplete, true, msg)
        } else {
            if (logErrorLine != null) {
                Log.w(TAG, "Daemon failed to start on port $port; log: $logErrorLine")
            }
            val msg = when {
                logErrorLine != null -> "Daemon gagal start: $logErrorLine"
                bootstrapError != null && !isStreamClosedMessage(bootstrapError.message) -> {
                    val detail = (bootstrapError.message ?: bootstrapError.javaClass.simpleName)
                        .take(MAX_LOG_ERROR_CHARS)
                    "Daemon gagal di port $port: $detail"
                }
                else -> "Daemon gagal merespons di port $port"
            }
            _connectionState.value = DaemonConnectionState.ERROR
            _statusMessage.value = msg
            postCallback(onComplete, false, msg)
        }
    }

    private fun readDaemonLogErrorLine(): String? {
        val tailCmd = "tail -n 12 $LOG_FILE_PATH 2>/dev/null"
        val rawOutput = runCatching {
            adbManager.runShellCommand(tailCmd, LOG_READ_TIMEOUT_MS)
        }.getOrNull().orEmpty().ifBlank {
            runCatching {
                adbManager.runInteractiveShellScript(tailCmd, timeoutMs = LOG_READ_TIMEOUT_MS)
            }.getOrNull().orEmpty()
        }
        return extractMeaningfulLogLine(rawOutput)
    }

    private fun extractMeaningfulLogLine(rawOutput: String): String? {
        val lines = rawOutput.lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    line != "exit" &&
                    !line.contains("tail -n 12") &&
                    !line.endsWith(":/ $") &&
                    !line.endsWith(":/ #") &&
                    !line.endsWith(":/ $ exit") &&
                    !line.endsWith(":/ # exit") &&
                    !isStreamClosedMessage(line) &&
                    !SHELL_PROMPT_ONLY_REGEX.matches(line)
            }
            .toList()
        if (lines.isEmpty()) return null
        val preferred = lines.lastOrNull { line ->
            line.contains("exception", ignoreCase = true) ||
                line.contains("error", ignoreCase = true) ||
                line.contains("failed", ignoreCase = true) ||
                line.contains("unable", ignoreCase = true) ||
                line.contains("permission", ignoreCase = true) ||
                line.contains("denied", ignoreCase = true) ||
                line.contains("killed", ignoreCase = true) ||
                line.contains("fatal", ignoreCase = true) ||
                line.contains("not found", ignoreCase = true) ||
                line.contains("caused by", ignoreCase = true) ||
                line.contains("usage:", ignoreCase = true)
        } ?: lines.last()
        return if (preferred.length > MAX_LOG_ERROR_CHARS) {
            preferred.take(MAX_LOG_ERROR_CHARS - 3) + "..."
        } else {
            preferred
        }
    }

    private fun isStreamClosedMessage(message: String?): Boolean {
        val trimmed = message?.trim().orEmpty()
        return trimmed.equals("stream closed.", ignoreCase = true) ||
            trimmed.equals("stream closed", ignoreCase = true)
    }

    private fun pollAndConnectDaemon(port: Int, token: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!destroyed && System.currentTimeMillis() < deadline) {
            if (connectSavedDaemonBlocking(port, token)) {
                return true
            }
            try {
                Thread.sleep(DAEMON_POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    private fun connectSavedDaemonBlocking(port: Int, token: String): Boolean {
        if (destroyed || socketExecutor.isShutdown) return false
        return runCatching {
            socketExecutor.submit<Boolean> {
                openAndAuthenticateSocket(port, token)
            }.get(SOCKET_CONNECT_FUTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
    }

    private fun openAndAuthenticateSocket(port: Int, token: String): Boolean {
        var candidate: Socket? = null
        return try {
            candidate = Socket().apply {
                tcpNoDelay = true
                connect(InetSocketAddress(LOOPBACK_HOST, port), LOOPBACK_CONNECT_TIMEOUT_MS)
                soTimeout = HANDSHAKE_READ_TIMEOUT_MS
            }
            val reader = BufferedReader(
                InputStreamReader(candidate.getInputStream(), StandardCharsets.UTF_8)
            )
            val writer = BufferedWriter(
                OutputStreamWriter(candidate.getOutputStream(), StandardCharsets.UTF_8)
            )

            writer.write("${DaemonProtocol.CMD_AUTH} $token\n")
            writer.flush()
            val authResp = reader.readLine()?.trim()
            if (authResp != DaemonProtocol.RESP_OK) {
                runCatching { candidate.close() }
                return false
            }

            writer.write("${DaemonProtocol.CMD_PING}\n")
            writer.flush()
            val pingResp = reader.readLine()?.trim()
            if (pingResp != DaemonProtocol.RESP_PONG) {
                runCatching { candidate.close() }
                return false
            }

            candidate.soTimeout = COMMAND_READ_TIMEOUT_MS
            synchronized(socketLock) {
                closeActiveSocketLocked()
                activeSocket = candidate
                activeReader = reader
                activeWriter = writer
            }
            true
        } catch (_: Throwable) {
            runCatching { candidate?.close() }
            false
        }
    }

    private fun dispatchCommand(command: String, onResponse: ((String?) -> Unit)? = null) {
        if (destroyed || socketExecutor.isShutdown || !isReady) return
        runCatching {
            socketExecutor.execute {
                val resp = sendLineSync(command)
                onResponse?.invoke(resp)
            }
        }
    }

    private fun <T> dispatchQuery(
        command: String,
        fallback: () -> T,
        parser: (String) -> T,
        onResult: (T) -> Unit
    ) {
        if (destroyed || socketExecutor.isShutdown || !isReady) {
            mainHandler.post { onResult(fallback()) }
            return
        }
        val queued = runCatching {
            socketExecutor.execute {
                val response = sendLineSync(command)
                val parsed = if (response != null) {
                    runCatching { parser(response) }.getOrElse { fallback() }
                } else {
                    fallback()
                }
                mainHandler.post { onResult(parsed) }
            }
        }.isSuccess
        if (!queued) {
            mainHandler.post { onResult(fallback()) }
        }
    }

    private fun sendLineSync(command: String): String? {
        val writer: BufferedWriter
        val reader: BufferedReader
        synchronized(socketLock) {
            val s = activeSocket
            val w = activeWriter
            val r = activeReader
            if (s == null || s.isClosed || w == null || r == null) {
                markDisconnected()
                return null
            }
            writer = w
            reader = r
        }

        return try {
            writer.write(command)
            writer.write('\n'.code)
            writer.flush()
            val response = reader.readLine()
            if (response == null) {
                closeActiveSocket()
                markDisconnected()
            }
            response
        } catch (err: IOException) {
            Log.w(TAG, "Daemon socket I/O error on command '${command.substringBefore(' ')}'", err)
            closeActiveSocket()
            markDisconnected()
            null
        }
    }

    private fun scheduleResizeDrain(taskId: Int) {
        val flag = resizeDrainScheduled.computeIfAbsent(taskId) { AtomicBoolean(false) }
        if (!flag.compareAndSet(false, true)) return
        if (destroyed || socketExecutor.isShutdown || !isReady) {
            pendingResizeByTask.remove(taskId)
            flag.set(false)
            return
        }
        val queued = runCatching {
            socketExecutor.execute {
                try {
                    while (!destroyed && isReady) {
                        val rect = pendingResizeByTask.remove(taskId) ?: break
                        sendLineSync(
                            "${DaemonProtocol.CMD_RESIZE_TASK} $taskId ${rect[0]} ${rect[1]} ${rect[2]} ${rect[3]}"
                        )
                    }
                } finally {
                    flag.set(false)
                    if (!destroyed && !socketExecutor.isShutdown && isReady && pendingResizeByTask.containsKey(taskId)) {
                        scheduleResizeDrain(taskId)
                    }
                }
            }
        }.isSuccess
        if (!queued) {
            flag.set(false)
        }
    }

    private fun scheduleHoverDrain() {
        if (!hoverDrainScheduled.compareAndSet(false, true)) return
        if (destroyed || socketExecutor.isShutdown || !isReady) {
            pendingHoverCommand.set(null)
            hoverDrainScheduled.set(false)
            return
        }
        val queued = runCatching {
            socketExecutor.execute {
                try {
                    while (!destroyed && isReady) {
                        val command = pendingHoverCommand.getAndSet(null) ?: break
                        sendLineSync(command)
                    }
                } finally {
                    hoverDrainScheduled.set(false)
                    if (!destroyed && !socketExecutor.isShutdown && isReady && pendingHoverCommand.get() != null) {
                        scheduleHoverDrain()
                    }
                }
            }
        }.isSuccess
        if (!queued) {
            hoverDrainScheduled.set(false)
        }
    }

    private fun closeActiveSocket() {
        synchronized(socketLock) {
            closeActiveSocketLocked()
        }
    }

    private fun closeActiveSocketLocked() {
        pendingResizeByTask.clear()
        pendingHoverCommand.set(null)
        lastSentPointerIcon.set(Int.MIN_VALUE)
        runCatching { activeReader?.close() }
        runCatching { activeWriter?.close() }
        runCatching { activeSocket?.close() }
        activeReader = null
        activeWriter = null
        activeSocket = null
    }

    private fun markDisconnected() {
        if (!destroyed && _connectionState.value == DaemonConnectionState.CONNECTED) {
            _connectionState.value = DaemonConnectionState.DISCONNECTED
            _statusMessage.value = "Koneksi daemon terputus"
        }
    }

    private fun dispatchAdb(block: () -> Unit) {
        if (destroyed || adbExecutor.isShutdown) return
        runCatching {
            adbExecutor.execute {
                runCatching { block() }.onFailure { err ->
                    Log.w(TAG, "ADB executor task failed", err)
                }
            }
        }
    }

    private fun postCallback(callback: ((Boolean, String) -> Unit)?, ok: Boolean, message: String) {
        if (callback == null) return
        mainHandler.post { callback(ok, message) }
    }

    private fun readDeveloperModeStatus(): DeveloperModeStatus {
        val resolver = appContext.contentResolver
        val devEnabled = runCatching {
            Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        }.getOrDefault(false)
        val freeformEnabled = runCatching {
            Settings.Global.getInt(resolver, "enable_freeform_support", 0) != 0
        }.getOrDefault(false)
        val forceResizable = runCatching {
            Settings.Global.getInt(resolver, "force_resizable_activities", 0) != 0
        }.getOrDefault(false)
        val nonResizableMw = runCatching {
            Settings.Global.getInt(resolver, "enable_non_resizable_multi_window", 0) != 0
        }.getOrDefault(false)
        return DeveloperModeStatus(
            developerOptionsEnabled = devEnabled,
            freeformSupportEnabled = freeformEnabled,
            forceResizableEnabled = forceResizable,
            nonResizableMultiWindowEnabled = nonResizableMw
        )
    }

    private fun findFreeDaemonPort(): Int {
        val random = SecureRandom()
        val span = PORT_RANGE_END - PORT_RANGE_START + 1
        repeat(40) {
            val candidate = PORT_RANGE_START + random.nextInt(span)
            val available = runCatching {
                ServerSocket(candidate, 1, InetAddress.getByName(LOOPBACK_HOST)).use { true }
            }.getOrDefault(false)
            if (available) return candidate
        }
        return runCatching {
            ServerSocket(0, 1, InetAddress.getByName(LOOPBACK_HOST)).use { it.localPort }
        }.getOrDefault(PORT_RANGE_START)
    }

    private fun generateRandomTokenHex(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_DIGITS[v ushr 4]
            chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(chars)
    }

    private fun escapeShellSingleQuoted(value: String): String =
        value.replace("'", "'\"'\"'")

    companion object {
        private const val TAG = "LocalShellDaemonBridge"
        const val PREFS_NAME = "droiddesktop_daemon_prefs"
        private const val KEY_PORT = "daemon_port"
        private const val KEY_TOKEN = "daemon_token"
        private const val KEY_PAIRED = "has_paired"

        private const val LOOPBACK_HOST = "127.0.0.1"
        private const val PORT_RANGE_START = 38411
        private const val PORT_RANGE_END = 48411
        private const val PID_FILE_PATH = "/data/local/tmp/droiddesktop_daemon.pid"
        private const val LOG_FILE_PATH = "/data/local/tmp/droiddesktop_daemon.log"
        private const val BOOTSTRAP_SENTINEL = "DD_BOOT_DONE"
        private const val DAEMON_MAIN_CLASS = "com.droiddesktop.launcher.daemon.DroidDesktopDaemonMain"

        private const val AUTO_CONNECT_TIMEOUT_MS = 6000L
        private const val BOOTSTRAP_SHELL_TIMEOUT_MS = 6000L
        private const val DAEMON_POLL_TIMEOUT_MS = 5000L
        private const val DAEMON_POLL_INTERVAL_MS = 150L
        private const val LOG_READ_TIMEOUT_MS = 2000L
        private const val MAX_LOG_ERROR_CHARS = 90
        private const val LOOPBACK_CONNECT_TIMEOUT_MS = 1000
        private const val HANDSHAKE_READ_TIMEOUT_MS = 3000
        private const val COMMAND_READ_TIMEOUT_MS = 5000
        private const val SOCKET_CONNECT_FUTURE_TIMEOUT_MS = 4500L
        private const val CURSOR_RESTORE_TIMEOUT_MS = 250L
        private const val CLEAN_EXIT_TIMEOUT_MS = 2500L

        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
        private val SHELL_PROMPT_ONLY_REGEX = Regex("^\\S+\\s*[$#]$")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
