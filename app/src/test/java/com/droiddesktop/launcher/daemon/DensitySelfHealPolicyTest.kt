package com.droiddesktop.launcher.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DensitySelfHealPolicyTest {

    @Test
    fun parseDensityOutput_handlesPhysicalOverrideMissingAndMalformed() {
        assertEquals(
            440 to 352,
            DensitySelfHealPolicy.parseDensityOutput("Physical density: 440\nOverride density: 352\n")
        )
        assertEquals(
            480 to 528,
            DensitySelfHealPolicy.parseDensityOutput("physical density:   480\r\noverride density:\t528")
        )
        assertEquals(
            440 to 0,
            DensitySelfHealPolicy.parseDensityOutput("Physical density: 440\n")
        )
        assertEquals(0 to 0, DensitySelfHealPolicy.parseDensityOutput(""))
        assertEquals(0 to 0, DensitySelfHealPolicy.parseDensityOutput("   "))
        assertEquals(0 to 0, DensitySelfHealPolicy.parseDensityOutput("Error: window service unavailable"))
        assertEquals(0 to 0, DensitySelfHealPolicy.parseDensityOutput("Physical density: 440dpi\nOverride density: 352abc"))
        assertEquals(440 to 0, DensitySelfHealPolicy.parseDensityOutput("Physical density: 440\nOverride density: 352.5"))
        assertEquals(440 to 0, DensitySelfHealPolicy.parseDensityOutput("Physical density: 440\nOverride density: 1e3"))
        assertEquals(0 to 0, DensitySelfHealPolicy.parseDensityOutput("Not Physical density: 440\nFake Override density: 352"))
        assertEquals(
            440 to 352,
            DensitySelfHealPolicy.parseDensityOutput("Physical density: 440\nOverride density: 440\nOverride density: 352\n")
        )
    }

    @Test
    fun shouldSelfHealDensity_evaluatesFullTruthTable() {
        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(440, 352, alreadyHealed = true))
        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(440, 520, alreadyHealed = true))

        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(0, 352, alreadyHealed = false))
        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(440, 0, alreadyHealed = false))
        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(440, 440, alreadyHealed = false))
        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(-1, 352, alreadyHealed = false))
        assertFalse(DensitySelfHealPolicy.shouldSelfHealDensity(440, -1, alreadyHealed = false))

        assertTrue(DensitySelfHealPolicy.shouldSelfHealDensity(440, 352, alreadyHealed = false))
        assertTrue(DensitySelfHealPolicy.shouldSelfHealDensity(440, 550, alreadyHealed = false))
    }

    @Test
    fun isAllowedSetDensityArg_acceptsOnlyReset() {
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("reset"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("  reset  "))

        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg(""))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("320"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("440"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("480"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("RESET"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("reset 320"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("auto"))
    }
}
