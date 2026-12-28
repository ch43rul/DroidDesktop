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
                accessibilityConnected = false,
                shizukuReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = false,
                accessibilityConnected = false,
                shizukuReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun captureDisabledWhenAccessibilityConnectedOrWizardOpen() {
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = true,
                shizukuReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = false,
                shizukuReady = true,
                desktopInForeground = true,
                setupWizardOpen = true
            )
        )
    }

    @Test
    fun capturePreventsThirdPartyLockoutWhenShizukuOffline() {
        assertFalse(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = false,
                shizukuReady = false,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
        assertTrue(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = false,
                shizukuReady = false,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun captureEnabledAcrossAppsWhenShizukuReadyWithoutAccessibility() {
        assertTrue(
            OverlayTrackpadPolicy.shouldCaptureOverlayTrackpad(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = false,
                shizukuReady = true,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
    }

    @Test
    fun cursorVisibilityFollowsAccessibilityOrOverlayPolicy() {
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = false,
                accessibilityConnected = true,
                shizukuReady = true,
                desktopInForeground = true,
                setupWizardOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = true,
                shizukuReady = true,
                desktopInForeground = true,
                setupWizardOpen = true
            )
        )
        assertTrue(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = false,
                trackpadEnabled = true,
                accessibilityConnected = true,
                shizukuReady = false,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
        assertTrue(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = false,
                shizukuReady = true,
                desktopInForeground = false,
                setupWizardOpen = false
            )
        )
        assertFalse(
            OverlayTrackpadPolicy.shouldShowCursorOverlay(
                overlayGranted = true,
                trackpadEnabled = true,
                accessibilityConnected = false,
                shizukuReady = false,
                desktopInForeground = false,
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
