package com.droiddesktop.launcher.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.droiddesktop.launcher.shader.GlassQualityPreset
import com.droiddesktop.launcher.shader.WallpaperMode
import com.droiddesktop.launcher.tiling.TilingLayoutMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException

private val Context.droidDesktopDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "droiddesktop_settings"
)

/**
 * Immutable snapshot of persisted DroidDesktop preferences.
 */
data class DroidDesktopSettings(
    val glassQualityPreset: GlassQualityPreset = GlassQualityPreset.BALANCED,
    val layoutMode: TilingLayoutMode = TilingLayoutMode.ADAPTIVE_MASTER_STACK,
    val trackpadEnabled: Boolean = false,
    val pointerSensitivity: Float = 1.45f,
    val pointerAcceleration: Float = 1.25f,
    val edgeScrollStripDp: Float = 32f,
    val wallpaperMode: WallpaperMode = WallpaperMode.LIQUID_MESH,
    val customWallpaperUri: String? = null,
    val pinnedPackages: List<String> = emptyList(),
    val desktopIconPositions: Map<String, Pair<Float, Float>> = emptyMap(),
    val keyboardScale: String = "STANDARD",
    val keyboardCustomWidthRatio: Float? = null,
    val keyboardCustomHeightRatio: Float? = null,
    val previousImeId: String? = null,
    val setupWizardDismissed: Boolean = false,
    val uiScalePercent: Int = SettingsStore.DEFAULT_UI_SCALE_PERCENT,
    val silentKeyboardEnabled: Boolean = true,
    val appDpiScalingEnabled: Boolean = false,
    val appScalePreset: String = com.droiddesktop.launcher.daemon.AppScalePreset.OFF.name,
    val hideNavBarEnabled: Boolean = false,
    val desktopThemeMode: com.droiddesktop.launcher.ui.theme.DesktopThemeMode =
        com.droiddesktop.launcher.ui.theme.DesktopThemeMode.WINDOWS_11
) {
    val uiScale: Float
        get() = uiScalePercent.coerceIn(
            SettingsStore.MIN_UI_SCALE_PERCENT,
            SettingsStore.MAX_UI_SCALE_PERCENT
        ) / 100f
}

/**
 * DataStore-backed settings repository exposing a hot [settingsFlow] and async setters.
 */
class SettingsStore(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1)
    )
) {

    private val dataStore: DataStore<Preferences> = context.applicationContext.droidDesktopDataStore

    val settingsFlow: StateFlow<DroidDesktopSettings> = dataStore.data
        .catch { err ->
            if (err is IOException) {
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs -> prefs.toSettings() }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = DroidDesktopSettings()
        )

    fun setGlassQualityPreset(preset: GlassQualityPreset) {
        update { prefs -> prefs[Keys.GLASS_QUALITY_PRESET] = preset.name }
    }

    fun setLayoutMode(mode: TilingLayoutMode) {
        update { prefs -> prefs[Keys.LAYOUT_MODE] = mode.name }
    }

    fun setTrackpadEnabled(enabled: Boolean) {
        update { prefs -> prefs[Keys.TRACKPAD_ENABLED] = enabled }
    }

    fun setPointerSensitivity(value: Float) {
        update { prefs -> prefs[Keys.POINTER_SENSITIVITY] = value.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY) }
    }

    fun setPointerAcceleration(value: Float) {
        update { prefs -> prefs[Keys.POINTER_ACCELERATION] = value.coerceIn(MIN_ACCELERATION, MAX_ACCELERATION) }
    }

    fun setEdgeScrollStripDp(value: Float) {
        update { prefs -> prefs[Keys.EDGE_SCROLL_STRIP_DP] = value.coerceIn(MIN_EDGE_SCROLL_DP, MAX_EDGE_SCROLL_DP) }
    }

    fun setWallpaperMode(mode: WallpaperMode) {
        update { prefs -> prefs[Keys.WALLPAPER_MODE] = mode.name }
    }

    fun setCustomWallpaperUri(uri: String?) {
        update { prefs ->
            if (uri.isNullOrBlank()) {
                prefs.remove(Keys.CUSTOM_WALLPAPER_URI)
            } else {
                prefs[Keys.CUSTOM_WALLPAPER_URI] = uri
            }
        }
    }

    fun setPinnedPackages(packages: List<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        update { prefs -> prefs[Keys.PINNED_PACKAGES] = cleaned.joinToString(PACKAGE_DELIMITER) }
    }

    fun togglePinPackage(packageName: String) {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return
        update { prefs ->
            val current = decodePackages(prefs[Keys.PINNED_PACKAGES]).toMutableList()
            if (!current.remove(trimmed)) {
                current.add(trimmed)
            }
            prefs[Keys.PINNED_PACKAGES] = current.joinToString(PACKAGE_DELIMITER)
        }
    }

    fun saveDesktopIconPosition(key: String, x: Float, y: Float) {
        if (key.isBlank()) return
        update { prefs ->
            val positions = decodeIconPositions(prefs[Keys.DESKTOP_ICON_POSITIONS]).toMutableMap()
            positions[key] = x to y
            prefs[Keys.DESKTOP_ICON_POSITIONS] = encodeIconPositions(positions)
        }
    }

    fun resetDesktopIconPositions() {
        update { prefs -> prefs.remove(Keys.DESKTOP_ICON_POSITIONS) }
    }

    fun setKeyboardScale(scale: String) {
        val normalized = scale.trim().ifEmpty { "STANDARD" }
        update { prefs -> prefs[Keys.KEYBOARD_SCALE] = normalized }
    }

    fun setKeyboardCustomSizeRatio(widthRatio: Float?, heightRatio: Float?) {
        update { prefs ->
            if (widthRatio != null && widthRatio.isFinite() && widthRatio > 0f) {
                prefs[Keys.KEYBOARD_CUSTOM_WIDTH_RATIO] = widthRatio.coerceIn(0.20f, 1.0f)
            } else {
                prefs.remove(Keys.KEYBOARD_CUSTOM_WIDTH_RATIO)
            }
            if (heightRatio != null && heightRatio.isFinite() && heightRatio > 0f) {
                prefs[Keys.KEYBOARD_CUSTOM_HEIGHT_RATIO] = heightRatio.coerceIn(0.15f, 0.62f)
            } else {
                prefs.remove(Keys.KEYBOARD_CUSTOM_HEIGHT_RATIO)
            }
        }
    }

    fun setPreviousImeId(imeId: String?) {
        update { prefs ->
            if (imeId.isNullOrBlank()) {
                prefs.remove(Keys.PREVIOUS_IME_ID)
            } else {
                prefs[Keys.PREVIOUS_IME_ID] = imeId
            }
        }
    }

    fun setSetupWizardDismissed(dismissed: Boolean) {
        update { prefs -> prefs[Keys.SETUP_WIZARD_DISMISSED] = dismissed }
    }

    fun setUiScalePercent(percent: Int) {
        val clamped = percent.coerceIn(MIN_UI_SCALE_PERCENT, MAX_UI_SCALE_PERCENT)
        update { prefs -> prefs[Keys.UI_SCALE_PERCENT] = clamped }
    }

    fun setSilentKeyboardEnabled(enabled: Boolean) {
        update { prefs -> prefs[Keys.SILENT_KEYBOARD_ENABLED] = enabled }
    }

    fun setAppDpiScalingEnabled(enabled: Boolean) {
        update { prefs -> prefs[Keys.APP_DPI_SCALING_ENABLED] = enabled }
    }

    fun setAppScalePreset(preset: com.droiddesktop.launcher.daemon.AppScalePreset) {
        update { prefs ->
            prefs[Keys.APP_SCALE_PRESET] = preset.name
            prefs[Keys.APP_DPI_SCALING_ENABLED] = preset != com.droiddesktop.launcher.daemon.AppScalePreset.OFF
        }
    }

    fun setHideNavBarEnabled(enabled: Boolean) {
        update { prefs -> prefs[Keys.HIDE_NAV_BAR_ENABLED] = enabled }
    }

    fun setDesktopThemeMode(mode: com.droiddesktop.launcher.ui.theme.DesktopThemeMode) {
        update { prefs -> prefs[Keys.DESKTOP_THEME_MODE] = mode.name }
    }

    private fun update(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        scope.launch {
            dataStore.edit { prefs -> block(prefs) }
        }
    }

    private fun Preferences.toSettings(): DroidDesktopSettings {
        val presetName = this[Keys.GLASS_QUALITY_PRESET]
        val layoutName = this[Keys.LAYOUT_MODE]
        val wallpaperName = this[Keys.WALLPAPER_MODE]
        val appScalePresetName = com.droiddesktop.launcher.daemon.AppScalePreset
            .fromName(this[Keys.APP_SCALE_PRESET])
            .name
        val savedThemeRaw = this[Keys.DESKTOP_THEME_MODE]
        val desktopThemeMode = if (savedThemeRaw == null) {
            com.droiddesktop.launcher.ui.theme.DesktopThemeMode.WINDOWS_11
        } else {
            com.droiddesktop.launcher.ui.theme.DesktopThemeMode.fromName(savedThemeRaw)
        }
        return DroidDesktopSettings(
            glassQualityPreset = GlassQualityPreset.entries
                .firstOrNull { it.name == presetName } ?: GlassQualityPreset.BALANCED,
            layoutMode = TilingLayoutMode.entries
                .firstOrNull { it.name == layoutName } ?: TilingLayoutMode.ADAPTIVE_MASTER_STACK,
            trackpadEnabled = this[Keys.TRACKPAD_ENABLED] ?: false,
            pointerSensitivity = (this[Keys.POINTER_SENSITIVITY] ?: 1.35f)
                .coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
            pointerAcceleration = (this[Keys.POINTER_ACCELERATION] ?: 1.25f)
                .coerceIn(MIN_ACCELERATION, MAX_ACCELERATION),
            edgeScrollStripDp = (this[Keys.EDGE_SCROLL_STRIP_DP] ?: 32f)
                .coerceIn(MIN_EDGE_SCROLL_DP, MAX_EDGE_SCROLL_DP),
            wallpaperMode = WallpaperMode.entries
                .firstOrNull { it.name == wallpaperName } ?: WallpaperMode.LIQUID_MESH,
            customWallpaperUri = this[Keys.CUSTOM_WALLPAPER_URI],
            pinnedPackages = decodePackages(this[Keys.PINNED_PACKAGES]),
            desktopIconPositions = decodeIconPositions(this[Keys.DESKTOP_ICON_POSITIONS]),
            keyboardScale = this[Keys.KEYBOARD_SCALE] ?: "STANDARD",
            keyboardCustomWidthRatio = this[Keys.KEYBOARD_CUSTOM_WIDTH_RATIO]
                ?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.20f, 1.0f),
            keyboardCustomHeightRatio = this[Keys.KEYBOARD_CUSTOM_HEIGHT_RATIO]
                ?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.15f, 0.62f),
            previousImeId = this[Keys.PREVIOUS_IME_ID],
            setupWizardDismissed = this[Keys.SETUP_WIZARD_DISMISSED] ?: false,
            uiScalePercent = (this[Keys.UI_SCALE_PERCENT] ?: DEFAULT_UI_SCALE_PERCENT)
                .coerceIn(MIN_UI_SCALE_PERCENT, MAX_UI_SCALE_PERCENT),
            silentKeyboardEnabled = this[Keys.SILENT_KEYBOARD_ENABLED] ?: true,
            appDpiScalingEnabled = this[Keys.APP_DPI_SCALING_ENABLED] ?: false,
            appScalePreset = appScalePresetName,
            hideNavBarEnabled = this[Keys.HIDE_NAV_BAR_ENABLED] ?: false,
            desktopThemeMode = desktopThemeMode
        )
    }

    private fun decodePackages(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(PACKAGE_DELIMITER)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun encodeIconPositions(positions: Map<String, Pair<Float, Float>>): String {
        val json = JSONObject()
        for ((key, pair) in positions) {
            json.put(key, "${pair.first},${pair.second}")
        }
        return json.toString()
    }

    private fun decodeIconPositions(raw: String?): Map<String, Pair<Float, Float>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            val result = LinkedHashMap<String, Pair<Float, Float>>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optString(key)
                val parts = value.split(',')
                if (parts.size == 2) {
                    val x = parts[0].toFloatOrNull()
                    val y = parts[1].toFloatOrNull()
                    if (x != null && y != null && x.isFinite() && y.isFinite()) {
                        result[key] = x to y
                    }
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private object Keys {
        val GLASS_QUALITY_PRESET = stringPreferencesKey("glass_quality_preset")
        val LAYOUT_MODE = stringPreferencesKey("layout_mode")
        val TRACKPAD_ENABLED = booleanPreferencesKey("mouse_pad_mode_v2")
        val POINTER_SENSITIVITY = floatPreferencesKey("pointer_sensitivity")
        val POINTER_ACCELERATION = floatPreferencesKey("pointer_acceleration")
        val EDGE_SCROLL_STRIP_DP = floatPreferencesKey("edge_scroll_strip_dp")
        val WALLPAPER_MODE = stringPreferencesKey("wallpaper_mode")
        val CUSTOM_WALLPAPER_URI = stringPreferencesKey("custom_wallpaper_uri")
        val PINNED_PACKAGES = stringPreferencesKey("pinned_packages")
        val DESKTOP_ICON_POSITIONS = stringPreferencesKey("desktop_icon_positions")
        val KEYBOARD_SCALE = stringPreferencesKey("keyboard_scale")
        val KEYBOARD_CUSTOM_WIDTH_RATIO = floatPreferencesKey("keyboard_custom_width_ratio")
        val KEYBOARD_CUSTOM_HEIGHT_RATIO = floatPreferencesKey("keyboard_custom_height_ratio")
        val PREVIOUS_IME_ID = stringPreferencesKey("previous_ime_id")
        val SETUP_WIZARD_DISMISSED = booleanPreferencesKey("setup_wizard_dismissed")
        val UI_SCALE_PERCENT = intPreferencesKey("ui_scale_percent")
        val SILENT_KEYBOARD_ENABLED = booleanPreferencesKey("silent_keyboard_enabled")
        val APP_DPI_SCALING_ENABLED = booleanPreferencesKey("app_dpi_scaling_enabled")
        val APP_SCALE_PRESET = stringPreferencesKey("app_scale_preset_v1")
        val HIDE_NAV_BAR_ENABLED = booleanPreferencesKey("hide_nav_bar_enabled")
        val DESKTOP_THEME_MODE = stringPreferencesKey("desktop_theme_mode_v1")
    }

    companion object {
        const val MIN_UI_SCALE_PERCENT = 50
        const val MAX_UI_SCALE_PERCENT = 125
        const val DEFAULT_UI_SCALE_PERCENT = 100
        const val UI_SCALE_STEP_PERCENT = 5

        private const val PACKAGE_DELIMITER = "\n"
        const val MIN_SENSITIVITY = 0.2f
        const val MAX_SENSITIVITY = 4.0f
        const val MIN_ACCELERATION = 0.5f
        const val MAX_ACCELERATION = 3.0f
        private const val MIN_EDGE_SCROLL_DP = 12f
        private const val MAX_EDGE_SCROLL_DP = 80f
    }
}
