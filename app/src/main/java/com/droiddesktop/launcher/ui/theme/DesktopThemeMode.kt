package com.droiddesktop.launcher.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The two desktop themes supported by DroidDesktop:
 * - [WINDOWS_11]: Authentic Windows 11 Dark Mica / Fluent UI with centered taskbar, Start Menu,
 *   Quick Settings flyout, Win11 caption controls, and Bloom wallpaper (using DroidDesktop's logo).
 * - [LIQUID_GLASS]: Translucent obsidian + prism-cyan Liquid Glass desktop aesthetic.
 */
enum class DesktopThemeMode(val displayName: String, val shortLabel: String) {
    WINDOWS_11("Windows 11", "Win 11"),
    LIQUID_GLASS("Liquid Glass", "Glass");

    fun toggle(): DesktopThemeMode = when (this) {
        WINDOWS_11 -> LIQUID_GLASS
        LIQUID_GLASS -> WINDOWS_11
    }

    companion object {
        fun fromName(raw: String?): DesktopThemeMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: WINDOWS_11
    }
}

/**
 * Authentic Windows 11 Dark Mica / Fluent 2 color tokens.
 */
object Win11Palette {
    val TaskbarBg = Color(0xEC1C1F26)
    val TaskbarBorderTop = Color(0x26FFFFFF)
    val FlyoutBg = Color(0xF5202020)
    val FlyoutFooterBg = Color(0xFA191919)
    val FlyoutBorder = Color(0x24FFFFFF)
    val CardBg = Color(0xFF2B2B2B)
    val CardBgElevated = Color(0xFF333333)
    val CardBorder = Color(0x18FFFFFF)
    val InputBg = Color(0xFF1F1F1F)
    val AccentBlue = Color(0xFF60CDFF)
    val AccentBlueDark = Color(0xFF0078D4)
    val OnAccent = Color(0xFF001B2E)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFBDBDBD)
    val TextMuted = Color(0xFF8C8C8C)
    val CloseRed = Color(0xFFE81123)
    val SidebarBg = Color(0xFF1B1B1B)
    val ContentBg = Color(0xFF202020)
    val HoverTile = Color(0x1AFFFFFF)
    val ActiveTileIndicator = Color(0xFF60CDFF)
    val InactiveTileIndicator = Color(0xFF8A8A8A)
}
