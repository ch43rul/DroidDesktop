package com.droiddesktop.launcher.daemon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemSettingsPolicyTest {

    @Test
    fun allowsReadForApprovedSystemSecureGlobalKeysOnly() {
        assertTrue(SystemSettingsPolicy.isAllowedRead("system", "screen_off_timeout"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("system", "screen_brightness_mode"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("system", "screen_brightness"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("system", "accelerometer_rotation"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("system", "time_12_24"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("system", "font_scale"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("secure", "ui_night_mode"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("global", "wifi_on"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("global", "bluetooth_on"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("global", "airplane_mode_on"))
        assertTrue(SystemSettingsPolicy.isAllowedRead("global", "mobile_data"))

        assertFalse(SystemSettingsPolicy.isAllowedRead("secure", "android_id"))
        assertFalse(SystemSettingsPolicy.isAllowedRead("global", "adb_enabled"))
        assertFalse(SystemSettingsPolicy.isAllowedRead("unknown", "wifi_on"))
        assertFalse(SystemSettingsPolicy.isAllowedRead("system", "screen_brightness;rm -rf /"))
    }

    @Test
    fun validatesWriteBoundsAndRejectsInjectionOrUnlistedKeys() {
        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "screen_off_timeout", "60000"))
        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "screen_off_timeout", "15000"))
        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "screen_off_timeout", "1800000"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_off_timeout", "1000"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_off_timeout", "9999999"))

        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "screen_brightness", "128"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_brightness", "0"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_brightness", "300"))

        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "time_12_24", "24"))
        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "time_12_24", "12"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "time_12_24", "18"))

        assertTrue(SystemSettingsPolicy.isAllowedWrite("system", "font_scale", "1.15"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "font_scale", "0.20"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "font_scale", "3.00"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "font_scale", "NaN"))

        assertTrue(SystemSettingsPolicy.isAllowedWrite("global", "mobile_data", "1"))
        assertTrue(SystemSettingsPolicy.isAllowedWrite("global", "mobile_data", "0"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("global", "mobile_data", "2"))

        assertTrue(SystemSettingsPolicy.isAllowedWrite("global", "stay_on_while_plugged_in", "7"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("global", "stay_on_while_plugged_in", "1;id"))

        // Read-only radio flags must go through CMD_SET_RADIO, not raw settings write.
        assertFalse(SystemSettingsPolicy.isAllowedWrite("global", "wifi_on", "1"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("global", "bluetooth_on", "1"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("global", "airplane_mode_on", "1"))

        // Shell metacharacters are strictly rejected.
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_brightness_mode", "1;reboot"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_brightness_mode", "1 | cat"))
        assertFalse(SystemSettingsPolicy.isAllowedWrite("system", "screen_brightness_mode", "1 && id"))
    }

    @Test
    fun validatesRadioAndImeArgumentsStrictly() {
        assertTrue(SystemSettingsPolicy.isAllowedRadio("wifi", "1"))
        assertTrue(SystemSettingsPolicy.isAllowedRadio("wifi", "0"))
        assertTrue(SystemSettingsPolicy.isAllowedRadio("bluetooth", "1"))
        assertTrue(SystemSettingsPolicy.isAllowedRadio("airplane", "0"))
        assertFalse(SystemSettingsPolicy.isAllowedRadio("nfc", "1"))
        assertFalse(SystemSettingsPolicy.isAllowedRadio("wifi", "2"))

        assertTrue(SystemSettingsPolicy.isValidImeId("com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"))
        assertTrue(SystemSettingsPolicy.isValidImeId("com.transsion.ime/.XosInputMethod"))
        assertFalse(SystemSettingsPolicy.isValidImeId(null))
        assertFalse(SystemSettingsPolicy.isValidImeId(""))
        assertFalse(SystemSettingsPolicy.isValidImeId("invalid_without_slash"))
        assertFalse(SystemSettingsPolicy.isValidImeId("com.bad/ime;reboot"))
        assertFalse(SystemSettingsPolicy.isValidImeId("com.bad/ime with spaces"))
    }
}
