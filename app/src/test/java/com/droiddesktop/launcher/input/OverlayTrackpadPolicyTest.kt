package com.droiddesktop.launcher.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayTrackpadPolicyTest {

    @Test
    fun captureDisabledWhenOverlayMissingOrTrackpadOff() {
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = false,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = false,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun captureAndCursorDisabledWhenOtgMouseConnectedOrOverlaysBlocking() {
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = true,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false,
                pairingOverlayOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = true,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false,
                pairingOverlayOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = true,
                pairingOverlayOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false,
                pairingOverlayOpen = true
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false,
                pairingOverlayOpen = true
            )
        )
    }

    @Test
    fun capturePreventsThirdPartyLockoutWhenDaemonOffline() {
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = false,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
        assertTrue(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = false,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun captureAndCursorEnabledAcrossAppsWhenDaemonReady() {
        assertTrue(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
        assertTrue(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun cursorRequiresOverlayPermissionAndActiveContext() {
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = false,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = false,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
        assertTrue(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                otgMouseConnected = false,
                daemonReady = false,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun interpolateDragPointsIncludesEndpointsAndIsMonotonic() {
        val pts = OverlayTrackpadPolicy.interpolateDragPoints(100f, 200f, 500f, 600f, steps = 8)
        assertEquals(9, pts.size)
        assertEquals(100f, pts.first().first, 0.001f)
        assertEquals(200f, pts.first().second, 0.001f)
        assertEquals(500f, pts.last().first, 0.001f)
        assertEquals(600f, pts.last().second, 0.001f)
        for (i in 1 until pts.size) {
            assertTrue(pts[i].first >= pts[i - 1].first)
            assertTrue(pts[i].second >= pts[i - 1].second)
        }
    }
}
