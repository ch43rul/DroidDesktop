package com.droiddesktop.launcher.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import com.droiddesktop.launcher.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Lifecycle state of the Shizuku privileged shell bridge.
 */
enum class ShizukuConnectionState {
    DISCONNECTED,
    BINDER_READY_NO_PERMISSION,
    CONNECTING,
    CONNECTED,
    PERMISSION_DENIED
}

/**
 * Client-side manager for binding [DroidDesktopShellService] via Shizuku and dispatching
 * every Binder transaction sequentially off the Main Thread so input events preserve exact
 * `DOWN -> MOVE -> UP` ordering without risking ANRs.
 */
class ShizukuBridge(context: Context) {

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val binderExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DroidDesktop-ShizukuBinder").apply { isDaemon = true }
    }

    private val _connectionState = MutableStateFlow(ShizukuConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ShizukuConnectionState> = _connectionState.asStateFlow()

    @Volatile
    private var service: IDroidDesktopShellService? = null
    @Volatile
    private var isDestroyed = false
    @Volatile
    private var listenersRegistered = false
    @Volatile
    private var isBindingOrBound = false
    @Volatile
    private var rebindAttempt = 0

    val isReady: Boolean
        get() = service != null && _connectionState.value == ShizukuConnectionState.CONNECTED

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, DroidDesktopShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix(SERVICE_PROCESS_SUFFIX)
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val reconnectRunnable = Runnable {
        if (!isDestroyed) {
            bindServiceIfReady()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (isDestroyed) return@OnBinderReceivedListener
        evaluateBinderAndBind()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        isBindingOrBound = false
        mainHandler.removeCallbacks(reconnectRunnable)
        _connectionState.value = ShizukuConnectionState.DISCONNECTED
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (isDestroyed || requestCode != REQUEST_CODE_SHIZUKU) {
                return@OnRequestPermissionResultListener
            }
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                rebindAttempt = 0
                bindServiceIfReady()
            } else {
                _connectionState.value = ShizukuConnectionState.PERMISSION_DENIED
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (isDestroyed) return
            if (binder != null && binder.pingBinder()) {
                service = IDroidDesktopShellService.Stub.asInterface(binder)
                isBindingOrBound = true
                rebindAttempt = 0
                mainHandler.removeCallbacks(reconnectRunnable)
                _connectionState.value = ShizukuConnectionState.CONNECTED
            } else {
                service = null
                isBindingOrBound = false
                scheduleReconnect()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            isBindingOrBound = false
            if (!isDestroyed) {
                scheduleReconnect()
            }
        }
    }

    fun start() {
        if (isDestroyed) return
        if (!listenersRegistered) {
            runCatching {
                Shizuku.addBinderReceivedListener(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
                listenersRegistered = true
            }.onFailure { err ->
                Log.w(TAG, "Failed registering Shizuku listeners", err)
            }
        }
        evaluateBinderAndBind()
    }

    fun requestPermission() {
        if (isDestroyed) return
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            _connectionState.value = ShizukuConnectionState.DISCONNECTED
            return
        }
        val preV11 = runCatching { Shizuku.isPreV11() }.getOrDefault(true)
        if (preV11) {
            _connectionState.value = ShizukuConnectionState.PERMISSION_DENIED
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            bindServiceIfReady()
            return
        }
        val deniedPermanently = runCatching {
            Shizuku.shouldShowRequestPermissionRationale()
        }.getOrDefault(false)
        if (deniedPermanently) {
            _connectionState.value = ShizukuConnectionState.PERMISSION_DENIED
            return
        }
        runCatching {
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
        }.onFailure { err ->
            Log.w(TAG, "Shizuku.requestPermission failed", err)
            _connectionState.value = ShizukuConnectionState.PERMISSION_DENIED
        }
    }

    fun enableFreeformSettings() {
        dispatch { svc -> svc.enableFreeformSettings() }
    }

    fun getVisibleTasksRaw(onResult: (IntArray) -> Unit) {
        dispatchWithResult(fallback = { IntArray(0) }, onResult = onResult) { svc ->
            svc.visibleTasksRaw ?: IntArray(0)
        }
    }

    fun getVisibleTaskPackages(onResult: (Array<String>) -> Unit) {
        dispatchWithResult(fallback = { emptyArray() }, onResult = onResult) { svc ->
            svc.visibleTaskPackages ?: emptyArray()
        }
    }

    fun launchComponentInFreeform(
        packageName: String,
        className: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        dispatch { svc ->
            svc.launchComponentInFreeform(packageName, className, left, top, right, bottom)
        }
    }

    fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int) {
        dispatch { svc -> svc.resizeTask(taskId, left, top, right, bottom) }
    }

    fun setTaskWindowingMode(taskId: Int, windowingMode: Int) {
        dispatch { svc -> svc.setTaskWindowingMode(taskId, windowingMode) }
    }

    fun focusTask(taskId: Int) {
        dispatch { svc -> svc.focusTask(taskId) }
    }

    fun minimizeTask(taskId: Int) {
        dispatch { svc -> svc.minimizeTask(taskId) }
    }

    fun closeTask(taskId: Int) {
        dispatch { svc -> svc.closeTask(taskId) }
    }

    fun setSystemCursorVisibility(visible: Boolean) {
        dispatch { svc -> svc.setSystemCursorVisibility(visible) }
    }

    fun injectMouseHover(x: Float, y: Float, displayId: Int = Display.DEFAULT_DISPLAY) {
        dispatch { svc -> svc.injectMouseHover(x, y, displayId) }
    }

    fun injectPrimaryClick(x: Float, y: Float, displayId: Int = Display.DEFAULT_DISPLAY) {
        dispatch { svc -> svc.injectPrimaryClick(x, y, displayId) }
    }

    fun injectSecondaryClick(x: Float, y: Float, displayId: Int = Display.DEFAULT_DISPLAY) {
        dispatch { svc -> svc.injectSecondaryClick(x, y, displayId) }
    }

    fun injectDragEvent(
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        displayId: Int = Display.DEFAULT_DISPLAY
    ) {
        dispatch { svc -> svc.injectDragEvent(action, x, y, downTime, displayId) }
    }

    fun injectScroll(
        x: Float,
        y: Float,
        vDelta: Float,
        hDelta: Float,
        displayId: Int = Display.DEFAULT_DISPLAY
    ) {
        dispatch { svc -> svc.injectScroll(x, y, vDelta, hDelta, displayId) }
    }

    fun injectKeyEvent(
        keyCode: Int,
        action: Int,
        metaState: Int,
        displayId: Int = Display.DEFAULT_DISPLAY
    ) {
        dispatch { svc -> svc.injectKeyEvent(keyCode, action, metaState, displayId) }
    }

    fun getCurrentImeId(onResult: (String?) -> Unit) {
        dispatchWithResult(fallback = { null }, onResult = onResult) { svc ->
            svc.currentImeId
        }
    }

    fun setActiveIme(imeId: String) {
        dispatch { svc -> svc.setActiveIme(imeId) }
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        mainHandler.removeCallbacks(reconnectRunnable)

        if (listenersRegistered) {
            runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
            runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
            runCatching { Shizuku.removeRequestPermissionResultListener(permissionResultListener) }
            listenersRegistered = false
        }

        val currentService = service
        val wasBound = isBindingOrBound
        service = null
        isBindingOrBound = false
        _connectionState.value = ShizukuConnectionState.DISCONNECTED

        if (wasBound) {
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }.onFailure { err ->
                Log.w(TAG, "unbindUserService failed during destroy", err)
            }
        }

        if (currentService != null) {
            runCatching {
                binderExecutor.execute {
                    runCatching { currentService.destroy() }
                }
            }
        }

        binderExecutor.shutdown()
    }

    private fun evaluateBinderAndBind() {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            _connectionState.value = ShizukuConnectionState.DISCONNECTED
            return
        }
        val granted = runCatching {
            !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            bindServiceIfReady()
        } else {
            _connectionState.value = ShizukuConnectionState.BINDER_READY_NO_PERMISSION
        }
    }

    private fun bindServiceIfReady() {
        if (isDestroyed || service != null) return
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            _connectionState.value = ShizukuConnectionState.DISCONNECTED
            return
        }
        val granted = runCatching {
            !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            _connectionState.value = ShizukuConnectionState.BINDER_READY_NO_PERMISSION
            return
        }

        _connectionState.value = ShizukuConnectionState.CONNECTING
        isBindingOrBound = true
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure { err ->
            isBindingOrBound = false
            Log.w(TAG, "bindUserService failed", err)
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (isDestroyed) return
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            _connectionState.value = ShizukuConnectionState.DISCONNECTED
            return
        }
        val granted = runCatching {
            !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            _connectionState.value = ShizukuConnectionState.BINDER_READY_NO_PERMISSION
            return
        }

        _connectionState.value = ShizukuConnectionState.CONNECTING
        val shift = min(rebindAttempt, MAX_BACKOFF_SHIFT)
        val delayMs = min(BASE_REBIND_DELAY_MS shl shift, MAX_REBIND_DELAY_MS)
        rebindAttempt = (rebindAttempt + 1).coerceAtMost(MAX_BACKOFF_SHIFT + 1)
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun dispatch(block: (IDroidDesktopShellService) -> Unit) {
        if (isDestroyed || binderExecutor.isShutdown) return
        val svc = service ?: return
        runCatching {
            binderExecutor.execute {
                runCatching {
                    block(svc)
                }.onFailure { err ->
                    Log.w(TAG, "Shizuku binder call failed", err)
                    handlePossibleRemoteDisconnect(err)
                }
            }
        }
    }

    private fun <T> dispatchWithResult(
        fallback: () -> T,
        onResult: (T) -> Unit,
        block: (IDroidDesktopShellService) -> T
    ) {
        if (isDestroyed || binderExecutor.isShutdown) {
            mainHandler.post { onResult(fallback()) }
            return
        }
        val svc = service
        if (svc == null) {
            mainHandler.post { onResult(fallback()) }
            return
        }
        val queued = runCatching {
            binderExecutor.execute {
                val result = runCatching {
                    block(svc)
                }.onFailure { err ->
                    Log.w(TAG, "Shizuku binder query failed", err)
                    handlePossibleRemoteDisconnect(err)
                }.getOrElse { fallback() }
                mainHandler.post { onResult(result) }
            }
        }.isSuccess
        if (!queued) {
            mainHandler.post { onResult(fallback()) }
        }
    }

    private fun handlePossibleRemoteDisconnect(error: Throwable) {
        val current = service
        val alive = current != null && runCatching { current.asBinder().isBinderAlive }.getOrDefault(false)
        if (!alive && !isDestroyed) {
            service = null
            isBindingOrBound = false
            mainHandler.post { scheduleReconnect() }
        }
    }

    private companion object {
        const val TAG = "ShizukuBridge"
        const val SERVICE_PROCESS_SUFFIX = "desktop_shell"
        const val REQUEST_CODE_SHIZUKU = 4201
        const val BASE_REBIND_DELAY_MS = 500L
        const val MAX_REBIND_DELAY_MS = 16_000L
        const val MAX_BACKOFF_SHIFT = 5
    }
}
