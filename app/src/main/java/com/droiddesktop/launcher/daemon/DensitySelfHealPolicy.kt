package com.droiddesktop.launcher.daemon

/**
 * Pure JVM-testable policy governing one-time self-healing reset of any leftover global
 * `wm density` override written by DroidDesktop v0.2.5-alpha.
 *
 * v0.2.6+ never writes numeric DPI overrides; `CMD_SET_DENSITY` accepts only [RESET_ARG].
 */
object DensitySelfHealPolicy {
    const val KEY_DENSITY_HEALED_V026 = "density_self_heal_v026_done"
    const val RESET_ARG = "reset"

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
     * Only `"reset"` is accepted by `CMD_SET_DENSITY`; numeric DPI mutations are disabled.
     */
    fun isAllowedSetDensityArg(arg: String): Boolean = arg.trim() == RESET_ARG
}
