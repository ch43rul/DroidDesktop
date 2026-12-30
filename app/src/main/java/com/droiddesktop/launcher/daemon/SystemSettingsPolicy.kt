package com.droiddesktop.launcher.daemon

/**
 * Pure JVM-testable allowlist and validation policy for Android system settings, radio toggles,
 * and IME restoration arguments handled by [DroidDesktopDaemonMain].
 */
object SystemSettingsPolicy {

    const val NS_SYSTEM = "system"
    const val NS_SECURE = "secure"
    const val NS_GLOBAL = "global"

    const val RADIO_WIFI = "wifi"
    const val RADIO_BLUETOOTH = "bluetooth"
    const val RADIO_AIRPLANE = "airplane"

    private val ALLOWED_ANIM_SCALES = setOf("0", "0.0", "0.5", "1", "1.0", "1.5", "2", "2.0")
    private val ALLOWED_STAY_AWAKE = setOf("0", "3", "7")
    private val ALLOWED_NIGHT_MODES = setOf("0", "1", "2")
    private val ALLOWED_RADIOS = setOf(RADIO_WIFI, RADIO_BLUETOOTH, RADIO_AIRPLANE)
    private val IME_ID_REGEX = Regex("^[A-Za-z0-9._/\\$]{3,160}$")

    private val READABLE_KEYS: Map<String, Set<String>> = mapOf(
        NS_SYSTEM to setOf(
            "screen_off_timeout",
            "screen_brightness_mode",
            "screen_brightness",
            "accelerometer_rotation",
            "time_12_24",
            "font_scale"
        ),
        NS_SECURE to setOf(
            "ui_night_mode"
        ),
        NS_GLOBAL to setOf(
            "window_animation_scale",
            "transition_animation_scale",
            "animator_duration_scale",
            "stay_on_while_plugged_in",
            "adb_wifi_enabled",
            "mobile_data",
            "airplane_mode_on",
            "wifi_on",
            "bluetooth_on"
        )
    )

    fun isAllowedRead(namespace: String, key: String): Boolean =
        READABLE_KEYS[namespace]?.contains(key) == true

    fun isAllowedWrite(namespace: String, key: String, rawValue: String): Boolean {
        val value = rawValue.trim()
        if (value.isEmpty() || value.any { it.isWhitespace() || it == ';' || it == '|' || it == '&' }) {
            return false
        }
        return when (namespace) {
            NS_SYSTEM -> when (key) {
                "screen_off_timeout" -> value.toIntOrNull()?.let { it in 15_000..1_800_000 } == true
                "screen_brightness_mode" -> value == "0" || value == "1"
                "screen_brightness" -> value.toIntOrNull()?.let { it in 10..255 } == true
                "accelerometer_rotation" -> value == "0" || value == "1"
                "time_12_24" -> value == "12" || value == "24"
                "font_scale" -> value.toFloatOrNull()?.let { it.isFinite() && it in 0.85f..1.30f } == true
                else -> false
            }
            NS_SECURE -> when (key) {
                "ui_night_mode" -> value in ALLOWED_NIGHT_MODES
                else -> false
            }
            NS_GLOBAL -> when (key) {
                "window_animation_scale",
                "transition_animation_scale",
                "animator_duration_scale" -> value in ALLOWED_ANIM_SCALES
                "stay_on_while_plugged_in" -> value in ALLOWED_STAY_AWAKE
                "adb_wifi_enabled",
                "mobile_data" -> value == "0" || value == "1"
                else -> false
            }
            else -> false
        }
    }

    fun isAllowedRadio(radio: String, flag: String): Boolean =
        radio in ALLOWED_RADIOS && (flag == "0" || flag == "1")

    fun isValidImeId(imeId: String?): Boolean {
        if (imeId.isNullOrBlank()) return false
        val trimmed = imeId.trim()
        return trimmed.contains('/') && IME_ID_REGEX.matches(trimmed)
    }
}
