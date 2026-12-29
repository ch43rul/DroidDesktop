package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect

/**
 * Pure Kotlin policy rules governing the invisible fullscreen trackpad overlay and cursor
 * visibility without AccessibilityService. Keeps every decision JVM unit-testable so
 * DroidDesktop never locks out touches on 3rd-party apps, hardware OTG mice, the Setup
 * Wizard, or the Wireless ADB pairing overlay.
 */
object OverlayTrackpadPolicy {

    /**
     * Determines whether the fullscreen transparent `TYPE_APPLICATION_OVERLAY` trackpad capture
     * view should intercept touches (touchable) vs stay pass-through (`FLAG_NOT_TOUCHABLE`).
     */
    fun shouldCaptureOverlayTrackpad(
        overlayGranted: Boolean,
        trackpadEnabled: Boolean,
        otgMouseConnected: Boolean,
        daemonReady: Boolean,
        desktopInForeground: Boolean,
        setupWizardOpen: Boolean,
        pairingOverlayOpen: Boolean = false
    ): Boolean {
        if (!overlayGranted || !trackpadEnabled || otgMouseConnected || setupWizardOpen || pairingOverlayOpen) {
            return false
        }
        return daemonReady || desktopInForeground
    }

    /**
     * Determines whether [LiquidCursorOverlay] should be rendered visibly on screen.
     */
    fun shouldShowCursorOverlay(
        overlayGranted: Boolean,
        trackpadEnabled: Boolean,
        otgMouseConnected: Boolean,
        daemonReady: Boolean,
        desktopInForeground: Boolean,
        setupWizardOpen: Boolean,
        pairingOverlayOpen: Boolean = false
    ): Boolean {
        if (!overlayGranted || !trackpadEnabled || otgMouseConnected || setupWizardOpen || pairingOverlayOpen) {
            return false
        }
        return daemonReady || desktopInForeground
    }

    /**
     * Computes the safe touch-capture rectangle for the invisible trackpad overlay so it never
     * covers the status bar, Android left/right Back-swipe edge gesture zones, or bottom
     * taskbar and system navigation bar.
     */
    fun computeSafeTrackpadRect(
        displayWidth: Int,
        displayHeight: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        sideInsetPx: Int = 0,
        leftInsetPx: Int = sideInsetPx,
        rightInsetPx: Int = sideInsetPx
    ): PixelRect {
        val safeW = displayWidth.coerceAtLeast(1)
        val safeH = displayHeight.coerceAtLeast(1)
        val safeLeftIn = leftInsetPx.coerceAtLeast(0)
        val safeRightIn = rightInsetPx.coerceAtLeast(0)
        val safeTopIn = topInsetPx.coerceAtLeast(0)
        val safeBottomIn = bottomInsetPx.coerceAtLeast(0)
        val leftLimit = if (safeLeftIn.toLong() + safeRightIn.toLong() < safeW.toLong()) {
            (safeW - 1).coerceAtLeast(0)
        } else {
            safeW / 3
        }
        val left = safeLeftIn.coerceIn(0, leftLimit)
        val right = (safeW - safeRightIn).coerceIn(left + 1, safeW.coerceAtLeast(left + 1))
        val topLimit = if (safeTopIn.toLong() + safeBottomIn.toLong() < safeH.toLong()) {
            (safeH - 1).coerceAtLeast(0)
        } else {
            safeH / 3
        }
        val top = safeTopIn.coerceIn(0, topLimit)
        val bottom = (safeH - safeBottomIn).coerceIn(top + 1, safeH.coerceAtLeast(top + 1))
        return PixelRect(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Generates smooth linear intermediate points from ([startX], [startY]) to ([endX], [endY])
     * including both endpoints so replayed drag gestures over `FLAG_NOT_TOUCHABLE` pass-through
     * register reliably in underlying 3rd-party apps.
     */
    fun interpolateDragPoints(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        steps: Int = 8
    ): List<Pair<Float, Float>> {
        val safeSteps = steps.coerceAtLeast(1)
        val points = ArrayList<Pair<Float, Float>>(safeSteps + 1)
        for (i in 0..safeSteps) {
            val t = i.toFloat() / safeSteps.toFloat()
            val x = startX + (endX - startX) * t
            val y = startY + (endY - startY) * t
            points.add(x to y)
        }
        return points
    }
}
