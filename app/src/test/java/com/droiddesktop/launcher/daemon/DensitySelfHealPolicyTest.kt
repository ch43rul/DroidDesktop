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
    fun isAllowedSetDensityArg_acceptsResetAndBoundedRangeOnly() {
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("reset"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("  reset  "))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("160"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("200"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("352"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("440"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg("640"))
        assertTrue(DensitySelfHealPolicy.isAllowedSetDensityArg(" 320 "))

        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg(""))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("159"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("641"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("-320"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("0"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("RESET"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("reset 320"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("320.5"))
        assertFalse(DensitySelfHealPolicy.isAllowedSetDensityArg("auto"))
    }

    @Test
    fun computeTargetDpi_handlesBoundsAndNeutralScale() {
        assertEquals(null, DensitySelfHealPolicy.computeTargetDpi(0, 80))
        assertEquals(null, DensitySelfHealPolicy.computeTargetDpi(-1, 80))
        assertEquals(null, DensitySelfHealPolicy.computeTargetDpi(440, 100))

        assertEquals(330, DensitySelfHealPolicy.computeTargetDpi(440, 75))
        assertEquals(220, DensitySelfHealPolicy.computeTargetDpi(440, 50))
        assertEquals(550, DensitySelfHealPolicy.computeTargetDpi(440, 125))
        assertEquals(160, DensitySelfHealPolicy.computeTargetDpi(300, 50))
        assertEquals(640, DensitySelfHealPolicy.computeTargetDpi(560, 125))
    }

    @Test
    fun appScalePreset_cyclesOff50_25_15_10_Off_withMonotonicTargetDpis() {
        assertEquals(AppScalePreset.OFF, AppScalePreset.fromName(null))
        assertEquals(AppScalePreset.OFF, AppScalePreset.fromName("unknown"))

        val seq = listOf(
            AppScalePreset.OFF,
            AppScalePreset.OFF.next(),
            AppScalePreset.SCALE_50.next(),
            AppScalePreset.SCALE_25.next(),
            AppScalePreset.SCALE_15.next(),
            AppScalePreset.SCALE_10.next()
        )
        assertEquals(
            listOf("OFF", "50%", "25%", "15%", "10%", "OFF"),
            seq.map { it.label }
        )

        assertEquals(null, DensitySelfHealPolicy.computeTargetDpiForPreset(480, AppScalePreset.OFF))
        assertEquals(null, DensitySelfHealPolicy.computeTargetDpiForPreset(0, AppScalePreset.SCALE_50))

        val dpis480 = listOf(
            DensitySelfHealPolicy.computeTargetDpiForPreset(480, AppScalePreset.SCALE_50)!!,
            DensitySelfHealPolicy.computeTargetDpiForPreset(480, AppScalePreset.SCALE_25)!!,
            DensitySelfHealPolicy.computeTargetDpiForPreset(480, AppScalePreset.SCALE_15)!!,
            DensitySelfHealPolicy.computeTargetDpiForPreset(480, AppScalePreset.SCALE_10)!!
        )
        assertEquals(listOf(312, 250, 202, 163), dpis480)
        assertTrue(dpis480.zipWithNext().all { (a, b) -> a > b })
        assertTrue(dpis480.all { DensitySelfHealPolicy.isAllowedSetDensityArg(it.toString()) })
    }
}
