package com.droiddesktop.launcher.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopThemeModeTest {

    @Test
    fun strictlyTwoThemesWindows11AndLiquidGlass() {
        assertEquals(2, DesktopThemeMode.entries.size)
        assertEquals(listOf(DesktopThemeMode.WINDOWS_11, DesktopThemeMode.LIQUID_GLASS), DesktopThemeMode.entries)
    }

    @Test
    fun toggleSwitchesBetweenWindows11AndLiquidGlass() {
        assertEquals(DesktopThemeMode.LIQUID_GLASS, DesktopThemeMode.WINDOWS_11.toggle())
        assertEquals(DesktopThemeMode.WINDOWS_11, DesktopThemeMode.LIQUID_GLASS.toggle())
    }

    @Test
    fun fromNameParsesCaseInsensitivelyAndDefaultsToWindows11() {
        assertEquals(DesktopThemeMode.WINDOWS_11, DesktopThemeMode.fromName("WINDOWS_11"))
        assertEquals(DesktopThemeMode.WINDOWS_11, DesktopThemeMode.fromName("windows_11"))
        assertEquals(DesktopThemeMode.LIQUID_GLASS, DesktopThemeMode.fromName("LIQUID_GLASS"))
        assertEquals(DesktopThemeMode.LIQUID_GLASS, DesktopThemeMode.fromName("liquid_glass"))
        assertEquals(DesktopThemeMode.WINDOWS_11, DesktopThemeMode.fromName(null))
        assertEquals(DesktopThemeMode.WINDOWS_11, DesktopThemeMode.fromName("unknown"))
    }
}
