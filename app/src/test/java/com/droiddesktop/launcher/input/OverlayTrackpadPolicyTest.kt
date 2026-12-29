package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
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

    @Test
    fun computeSafeTrackpadRectExcludesSystemBarsAndSideGestureEdges() {
        val portrait = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 1080,
            displayHeight = 2400,
            topInsetPx = 108,
            bottomInsetPx = 220,
            sideInsetPx = 55
        )
        assertEquals(PixelRect(left = 55, top = 108, right = 1025, bottom = 2180), portrait)

        val landscape = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 2400,
            displayHeight = 1080,
            topInsetPx = 72,
            bottomInsetPx = 160,
            sideInsetPx = 60
        )
        assertEquals(PixelRect(left = 60, top = 72, right = 2340, bottom = 920), landscape)
    }

    @Test
    fun computeSafeTrackpadRectClampsOversizedNegativeAndTinyDisplays() {
        val oversized = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 900,
            displayHeight = 1200,
            topInsetPx = 9999,
            bottomInsetPx = 9999,
            sideInsetPx = 9999
        )
        assertEquals(300, oversized.left)
        assertEquals(301, oversized.right)
        assertEquals(400, oversized.top)
        assertEquals(401, oversized.bottom)

        val negative = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 1080,
            displayHeight = 2400,
            topInsetPx = -50,
            bottomInsetPx = -10,
            sideInsetPx = -20
        )
        assertEquals(PixelRect(left = 0, top = 0, right = 1080, bottom = 2400), negative)

        for (size in listOf(0, 1, 2, 3)) {
            val tiny = OverlayTrackpadPolicy.computeSafeTrackpadRect(
                displayWidth = size,
                displayHeight = size,
                topInsetPx = 40,
                bottomInsetPx = 40,
                sideInsetPx = 40
            )
            assertTrue("width must be >= 1 for size=$size", tiny.width >= 1)
            assertTrue("height must be >= 1 for size=$size", tiny.height >= 1)
        }
    }

    @Test
    fun computeSafeTrackpadRectSupportsAsymmetricNavBarAndCutoutInsets() {
        val rightNavBar = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 2400,
            displayHeight = 1080,
            topInsetPx = 72,
            bottomInsetPx = 128,
            leftInsetPx = 55,
            rightInsetPx = 144
        )
        assertEquals(PixelRect(left = 55, top = 72, right = 2256, bottom = 952), rightNavBar)

        val leftCutout = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 2400,
            displayHeight = 1080,
            topInsetPx = 64,
            bottomInsetPx = 120,
            leftInsetPx = 96,
            rightInsetPx = 55
        )
        assertEquals(PixelRect(left = 96, top = 64, right = 2345, bottom = 960), leftCutout)
    }

    @Test
    fun computeSafeTrackpadRectPreservesRealizableLeftAndTopInsetsAboveOneThird() {
        val largeLeft = OverlayTrackpadPolicy.computeSafeTrackpadRect(
            displayWidth = 599,
            displayHeight = 480,
            topInsetPx = 200,
            bottomInsetPx = 0,
            leftInsetPx = 200,
            rightInsetPx = 0
        )
        assertEquals(200, largeLeft.left)
        assertEquals(200, largeLeft.top)
        assertEquals(599, largeLeft.right)
        assertEquals(480, largeLeft.bottom)
    }
}
