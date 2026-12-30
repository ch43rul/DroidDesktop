package com.droiddesktop.launcher.daemon

import com.droiddesktop.launcher.tiling.PixelRect

enum class DaemonConnectionState {
    DISCONNECTED,
    PAIRING,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class DeveloperModeStatus(
    val developerOptionsEnabled: Boolean,
    val freeformSupportEnabled: Boolean,
    val forceResizableEnabled: Boolean,
    val nonResizableMultiWindowEnabled: Boolean
) {
    val isFreeformReady: Boolean
        get() = developerOptionsEnabled && (freeformSupportEnabled || forceResizableEnabled)
}

data class DaemonTaskInfo(
    val taskId: Int,
    val packageName: String,
    val bounds: PixelRect,
    val windowingMode: Int,
    val isFocused: Boolean = false,
    val zOrderIndex: Int = 0
) {
    val isFreeform: Boolean
        get() = windowingMode == WINDOWING_MODE_FREEFORM

    companion object {
        const val WINDOWING_MODE_FREEFORM = 5
    }
}

data class PairingEndpoint(
    val host: String,
    val port: Int,
    val serviceName: String = ""
)

/**
 * Pure line-delimited protocol codec between LocalShellDaemonBridge and DroidDesktopDaemonMain
 * over localhost TCP (127.0.0.1:<port>) authenticated with a random 256-bit hex token.
 */
object DaemonProtocol {
    const val CMD_AUTH = "AUTH"
    const val CMD_PING = "PING"
    const val CMD_ENABLE_FREEFORM = "ENABLE_FREEFORM"
    const val CMD_GET_VISIBLE_TASKS = "GET_VISIBLE_TASKS"
    const val CMD_LAUNCH_FREEFORM = "LAUNCH_FREEFORM"
    const val CMD_RESTORE_FREEFORM = "RESTORE_FREEFORM"
    const val CMD_RESIZE_TASK = "RESIZE_TASK"
    const val CMD_SET_WINDOWING_MODE = "SET_WINDOWING_MODE"
    const val CMD_FOCUS_TASK = "FOCUS_TASK"
    const val CMD_MINIMIZE_TASK = "MINIMIZE_TASK"
    const val CMD_CLOSE_TASK = "CLOSE_TASK"
    const val CMD_SET_SYSTEM_CURSOR = "SET_SYSTEM_CURSOR"
    const val CMD_SET_POINTER_ICON = "SET_POINTER_ICON"
    const val CMD_INJECT_HOVER = "INJECT_HOVER"
    const val CMD_INJECT_CLICK = "INJECT_CLICK"
    const val CMD_INJECT_DOUBLE_CLICK = "INJECT_DOUBLE_CLICK"
    const val CMD_INJECT_RIGHT_CLICK = "INJECT_RIGHT_CLICK"
    const val CMD_INJECT_DRAG = "INJECT_DRAG"
    const val CMD_INJECT_SCROLL = "INJECT_SCROLL"
    const val CMD_INJECT_KEY = "INJECT_KEY"
    const val CMD_GET_IME = "GET_IME"
    const val CMD_SET_IME = "SET_IME"
    const val CMD_GET_TOP_HOME = "GET_TOP_HOME"
    const val CMD_GET_DENSITY = "GET_DENSITY"
    const val CMD_SET_DENSITY = "SET_DENSITY"
    const val CMD_SET_FAST_ANIMATIONS = "SET_FAST_ANIMATIONS"
    const val CMD_SET_NAV_BAR_HIDDEN = "SET_NAV_BAR_HIDDEN"
    const val CMD_PREPARE_CLEAN_EXIT = "PREPARE_CLEAN_EXIT"
    const val CMD_GET_SYS_SETTING = "GET_SYS_SETTING"
    const val CMD_SET_SYS_SETTING = "SET_SYS_SETTING"
    const val CMD_SET_RADIO = "SET_RADIO"
    const val CMD_SHUTDOWN = "SHUTDOWN"

    const val RESP_OK = "OK"
    const val RESP_PONG = "PONG"
    const val RESP_ERR = "ERR"

    val ALLOWED_POINTER_ICON_TYPES: Set<Int> = setOf(
        0, 1000, 1002, 1008, 1013, 1014, 1015, 1016, 1017, 1021
    )

    private val INVALID_PACKAGE_CHARS_REGEX = Regex("[,;\\r\\n]")

    fun encodeTaskList(tasks: List<DaemonTaskInfo>): String =
        tasks.joinToString(";") { t ->
            val focusedFlag = if (t.isFocused) 1 else 0
            "${t.taskId},${t.packageName.replace(INVALID_PACKAGE_CHARS_REGEX, "")},${t.bounds.left},${t.bounds.top},${t.bounds.right},${t.bounds.bottom},${t.windowingMode},$focusedFlag,${t.zOrderIndex}"
        }

    fun decodeTaskList(payload: String): List<DaemonTaskInfo> {
        if (payload.isBlank()) return emptyList()
        return payload.split(";").mapNotNull { entry ->
            val parts = entry.split(",")
            if (parts.size < 7) return@mapNotNull null
            val taskId = parts[0].trim().toIntOrNull() ?: return@mapNotNull null
            val pkg = parts[1].trim()
            val l = parts[2].trim().toIntOrNull() ?: return@mapNotNull null
            val t = parts[3].trim().toIntOrNull() ?: return@mapNotNull null
            val r = parts[4].trim().toIntOrNull() ?: return@mapNotNull null
            val b = parts[5].trim().toIntOrNull() ?: return@mapNotNull null
            val mode = parts[6].trim().toIntOrNull() ?: 0
            if (pkg.isBlank()) return@mapNotNull null
            val isFocused = parts.getOrNull(7)?.trim() == "1"
            val zOrderIndex = parts.getOrNull(8)?.trim()?.toIntOrNull() ?: 0
            DaemonTaskInfo(
                taskId = taskId,
                packageName = pkg,
                bounds = PixelRect(l, t, r, b),
                windowingMode = mode,
                isFocused = isFocused,
                zOrderIndex = zOrderIndex
            )
        }
    }
}
