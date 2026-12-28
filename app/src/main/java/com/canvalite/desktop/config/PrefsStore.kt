package com.canvalite.desktop.config

import android.content.Context
import android.content.pm.ActivityInfo
import com.canvalite.desktop.mouse.InputMode
import com.canvalite.desktop.tabs.SplitOrientation

enum class ScreenOrientationLock(val activityOrientation: Int, val label: String) {
    AUTO(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, "Auto"),
    LANDSCAPE(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, "Landscape"),
    PORTRAIT(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, "Portrait")
}

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("canvalite_desktop_prefs", Context.MODE_PRIVATE)

    var desktopWidthPx: Int
        get() = prefs.getInt("desktop_width_px", CanvaConfig.DEFAULT_DESKTOP_WIDTH)
        set(value) = prefs.edit().putInt("desktop_width_px", value).apply()

    var orientationLock: ScreenOrientationLock
        get() {
            val name = prefs.getString("orientation_lock", ScreenOrientationLock.AUTO.name)
            return ScreenOrientationLock.entries.firstOrNull { it.name == name } ?: ScreenOrientationLock.AUTO
        }
        set(value) = prefs.edit().putString("orientation_lock", value.name).apply()

    var splitOrientation: SplitOrientation
        get() {
            val name = prefs.getString("split_orientation", SplitOrientation.AUTO.name)
            return SplitOrientation.entries.firstOrNull { it.name == name } ?: SplitOrientation.AUTO
        }
        set(value) = prefs.edit().putString("split_orientation", value.name).apply()

    var inputMode: InputMode
        get() {
            val name = prefs.getString("input_mode", InputMode.TRACKPAD.name)
            return when (name) {
                InputMode.TOUCH.name -> InputMode.TOUCH
                InputMode.TRACKPAD.name -> InputMode.TRACKPAD
                InputMode.OTG.name -> InputMode.OTG
                "FULL_CURSOR" -> {
                    prefs.edit().putString("input_mode", InputMode.OTG.name).apply()
                    InputMode.OTG
                }
                else -> InputMode.entries.firstOrNull { it.name == name } ?: InputMode.TRACKPAD
            }
        }
        set(value) = prefs.edit().putString("input_mode", value.name).apply()

    var autoSwitchOtg: Boolean
        get() = prefs.getBoolean("auto_switch_otg", true)
        set(value) = prefs.edit().putBoolean("auto_switch_otg", value).apply()

    var cursorSensitivity: Float
        get() = prefs.getFloat("cursor_sensitivity", 1.45f).coerceIn(0.5f, 2.5f)
        set(value) = prefs.edit().putFloat("cursor_sensitivity", value.coerceIn(0.5f, 2.5f)).apply()

    var glassOpacity: Float
        get() = prefs.getFloat("pad_alpha", 0.68f).coerceIn(0.25f, 0.96f)
        set(value) = prefs.edit().putFloat("pad_alpha", value.coerceIn(0.25f, 0.96f)).apply()

    var showMiniMousePill: Boolean
        get() = prefs.getBoolean("show_mini_mouse_pill", true)
        set(value) = prefs.edit().putBoolean("show_mini_mouse_pill", value).apply()

    var padPosX: Float
        get() = prefs.getFloat("pad_pos_x", -1f)
        set(value) = prefs.edit().putFloat("pad_pos_x", value).apply()

    var padPosY: Float
        get() = prefs.getFloat("pad_pos_y", -1f)
        set(value) = prefs.edit().putFloat("pad_pos_y", value).apply()

    var pillPosX: Float
        get() = prefs.getFloat("pill_pos_x", -1f)
        set(value) = prefs.edit().putFloat("pill_pos_x", value).apply()

    var pillPosY: Float
        get() = prefs.getFloat("pill_pos_y", -1f)
        set(value) = prefs.edit().putFloat("pill_pos_y", value).apply()

    var showTabStrip: Boolean
        get() = prefs.getBoolean("show_tab_strip", false)
        set(value) = prefs.edit().putBoolean("show_tab_strip", value).apply()

    var showShortcutBar: Boolean
        get() = prefs.getBoolean("show_shortcut_bar", false)
        set(value) = prefs.edit().putBoolean("show_shortcut_bar", value).apply()
}
