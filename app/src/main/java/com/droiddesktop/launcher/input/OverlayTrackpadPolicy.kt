package com.droiddesktop.launcher.input

/**
 * Pure Kotlin policy rules governing the 100% legal zero-Accessibility fallback mode
 * (`SYSTEM_ALERT_WINDOW` + Shizuku). Keeps every decision JVM unit-testable so DroidDesktop
 * never locks out touches on 3rd-party apps or blocks the Setup Wizard.
 */
object OverlayTrackpadPolicy {

    /**
     * Determines whether the fullscreen transparent `TYPE_APPLICATION_OVERLAY` trackpad capture
     * view should intercept touches (touchable) vs stay pass-through (`FLAG_NOT_TOUCHABLE`).
     */
    fun shouldCaptureOverlayTrackpad(
        overlayGranted: Boolean,
        trackpadEnabled: Boolean,
        accessibilityConnected: Boolean,
        shizukuReady: Boolean,
        desktopInForeground: Boolean,
        setupWizardOpen: Boolean
    ): Boolean {
        if (!overlayGranted || !trackpadEnabled || accessibilityConnected || setupWizardOpen) {
            return false
        }
        return shizukuReady || desktopInForeground
    }

    /**
     * Determines whether [LiquidCursorOverlay] should be rendered visibly on screen.
     */
    fun shouldShowCursorOverlay(
        overlayGranted: Boolean,
        trackpadEnabled: Boolean,
        accessibilityConnected: Boolean,
        shizukuReady: Boolean,
        desktopInForeground: Boolean,
        setupWizardOpen: Boolean
    ): Boolean {
        if (!trackpadEnabled || setupWizardOpen) {
            return false
        }
        if (accessibilityConnected) {
            return true
        }
        return overlayGranted && (shizukuReady || desktopInForeground)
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
