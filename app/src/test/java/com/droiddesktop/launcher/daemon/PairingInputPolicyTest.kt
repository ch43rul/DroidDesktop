package com.droiddesktop.launcher.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingInputPolicyTest {

    @Test
    fun sanitizeDigits_stripsNonDigitsAndCapsLength() {
        assertEquals("123456", PairingInputPolicy.sanitizeDigits("123-456 789", 6))
        assertEquals("37845", PairingInputPolicy.sanitizeDigits("port:37845abc", 5))
        assertEquals("", PairingInputPolicy.sanitizeDigits("abcdef", 6))
        assertEquals("", PairingInputPolicy.sanitizeDigits("12345", 0))
    }

    @Test
    fun shouldBeFocusable_matchesStandbyVsActiveStates() {
        assertFalse(PairingInputPolicy.shouldBeFocusable(hasDiscoveredEndpoint = false, manualExpanded = false))
        assertTrue(PairingInputPolicy.shouldBeFocusable(hasDiscoveredEndpoint = true, manualExpanded = false))
        assertTrue(PairingInputPolicy.shouldBeFocusable(hasDiscoveredEndpoint = false, manualExpanded = true))
        assertTrue(PairingInputPolicy.shouldBeFocusable(hasDiscoveredEndpoint = true, manualExpanded = true))
    }

    @Test
    fun shouldAutoSubmit_validatesPortCodeBusyAndDeduplication() {
        assertTrue(PairingInputPolicy.shouldAutoSubmit("37845", "123456", isBusy = false, lastSubmittedKey = ""))
        assertTrue(PairingInputPolicy.shouldAutoSubmit(" 37845 ", "123456", isBusy = false, lastSubmittedKey = "37845:000000"))

        assertFalse(PairingInputPolicy.shouldAutoSubmit("37845", "123456", isBusy = true, lastSubmittedKey = ""))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("37845", "123456", isBusy = false, lastSubmittedKey = "37845:123456"))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("37845", "12345", isBusy = false, lastSubmittedKey = ""))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("37845", "1234567", isBusy = false, lastSubmittedKey = ""))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("37845", "12345a", isBusy = false, lastSubmittedKey = ""))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("", "123456", isBusy = false, lastSubmittedKey = ""))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("0", "123456", isBusy = false, lastSubmittedKey = ""))
        assertFalse(PairingInputPolicy.shouldAutoSubmit("65536", "123456", isBusy = false, lastSubmittedKey = ""))

        // Changing port or code allows immediate resubmission.
        assertTrue(PairingInputPolicy.shouldAutoSubmit("41234", "123456", isBusy = false, lastSubmittedKey = "37845:123456"))
        assertTrue(PairingInputPolicy.shouldAutoSubmit("37845", "654321", isBusy = false, lastSubmittedKey = "37845:123456"))
    }
}
