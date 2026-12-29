package com.droiddesktop.launcher.daemon

import kotlin.math.roundToInt

enum class AppScalePreset(
    val label: String,
    val densityMultiplier: Float?
) {
    OFF("OFF", null),
    SCALE_50("50%", 0.65f),
    SCALE_25("25%", 0.52f),
    SCALE_15("15%", 0.42f),
    SCALE_10("10%", 0.34f);

    fun next(): AppScalePreset = when (this) {
        OFF -> SCALE_50
        SCALE_50 -> SCALE_25
        SCALE_25 -> SCALE_15
        SCALE_15 -> SCALE_10
        SCALE_10 -> OFF
    }

    companion object {
        fun fromName(raw: String?): AppScalePreset =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
    }
}

/**
 * Pure JVM-testable policy governing opt-in bounded `wm density` overrides and self-healing
 * resets of leftover global overrides.
 *
 * Only `"reset"` or an integer strictly inside [MIN_OVERRIDE_DPI]..[MAX_OVERRIDE_DPI] is allowed.
 */
object DensitySelfHealPolicy {
    const val KEY_DENSITY_HEALED_V026 = "density_self_heal_v026_done"
    const val RESET_ARG = "reset"
    const val MIN_OVERRIDE_DPI = 160
    const val MAX_OVERRIDE_DPI = 640
    private const val MIN_SCALE_PERCENT = 50
    private const val MAX_SCALE_PERCENT = 125

    private val PHYSICAL_DENSITY_REGEX = Regex(
        "^[ \\t]*Physical density:[ \\t]*(\\d+)[ \\t]*\\r?$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )
    private val OVERRIDE_DENSITY_REGEX = Regex(
        "^[ \\t]*Override density:[ \\t]*(\\d+)[ \\t]*\\r?$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )

    /**
     * Parses `cmd window density` / `wm density` output into `(physicalDpi, overrideDpi)`.
     * Missing or malformed values yield `0`.
     */
    fun parseDensityOutput(output: String): Pair<Int, Int> {
        if (output.isBlank()) return 0 to 0
        val physical = PHYSICAL_DENSITY_REGEX.findAll(output)
            .lastOrNull()
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0
        val overrideDpi = OVERRIDE_DENSITY_REGEX.findAll(output)
            .lastOrNull()
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0
        return physical to overrideDpi
    }

    /**
     * Returns `true` strictly once (before [KEY_DENSITY_HEALED_V026] is persisted) when the
     * system reports a valid physical DPI and a differing override DPI.
     */
    fun shouldSelfHealDensity(
        physicalDpi: Int,
        overrideDpi: Int,
        alreadyHealed: Boolean
    ): Boolean = !alreadyHealed && physicalDpi > 0 && overrideDpi > 0 && overrideDpi != physicalDpi

    /**
     * Computes a safe bounded target DPI for [scalePercent], or `null` when [physicalDpi] is
     * invalid or [scalePercent] is `100` (meaning native/reset density should be used).
     */
    fun computeTargetDpi(physicalDpi: Int, scalePercent: Int): Int? {
        if (physicalDpi <= 0) return null
        val clamped = scalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
        if (clamped == 100) return null
        return (physicalDpi * (clamped / 100f))
            .roundToInt()
            .coerceIn(MIN_OVERRIDE_DPI, MAX_OVERRIDE_DPI)
    }

    /**
     * Computes a safe bounded target DPI for an [AppScalePreset] step (`OFF -> 50% -> 25% -> 15% -> 10%`),
     * returning `null` when [preset] is [AppScalePreset.OFF] or [physicalDpi] is invalid.
     */
    fun computeTargetDpiForPreset(physicalDpi: Int, preset: AppScalePreset): Int? {
        val multiplier = preset.densityMultiplier ?: return null
        if (physicalDpi <= 0) return null
        return (physicalDpi * multiplier)
            .roundToInt()
            .coerceIn(MIN_OVERRIDE_DPI, MAX_OVERRIDE_DPI)
    }

    /**
     * Accepts `"reset"` or a decimal integer strictly inside [MIN_OVERRIDE_DPI]..[MAX_OVERRIDE_DPI].
     */
    fun isAllowedSetDensityArg(arg: String): Boolean {
        val trimmed = arg.trim()
        if (trimmed == RESET_ARG) return true
        if (trimmed.isEmpty() || !trimmed.all { it.isDigit() }) return false
        val parsed = trimmed.toIntOrNull() ?: return false
        return parsed in MIN_OVERRIDE_DPI..MAX_OVERRIDE_DPI
    }
}
