package com.canvalite.desktop.mouse

import android.view.KeyEvent
import kotlin.math.hypot
import kotlin.math.pow

enum class InputMode {
    TOUCH,
    TRACKPAD,
    OTG
}

data class ModifierState(
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val space: Boolean = false
) {
    fun toAndroidMetaState(): Int {
        var meta = 0
        if (ctrl) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (shift) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        if (alt) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        return meta
    }

    fun activeLabels(): List<String> = buildList {
        if (ctrl) add("Ctrl")
        if (shift) add("Shift")
        if (alt) add("Alt")
        if (space) add("Space")
    }
}

object VirtualMouseMath {
    fun clampCoordinate(value: Float, maxExclusive: Float): Float {
        if (maxExclusive <= 1f) return 0f
        return value.coerceIn(0f, maxExclusive - 1f)
    }

    fun applyPointerAcceleration(dx: Float, dy: Float, sensitivity: Float): Pair<Float, Float> {
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist < 0.01f) return 0f to 0f
        // Mild acceleration: slow drags stay sub-pixel accurate, fast swipes cover desktop width easily
        val accel = (1.0f + (dist / 24f).coerceAtMost(1.25f).pow(1.1f)) * sensitivity.coerceIn(0.4f, 3.0f)
        return (dx * accel) to (dy * accel)
    }

    fun clampOverlayOffset(x: Float, y: Float, viewW: Int, viewH: Int, parentW: Int, parentH: Int): Pair<Float, Float> {
        val maxX = (parentW - viewW).coerceAtLeast(0).toFloat()
        val maxY = (parentH - viewH).coerceAtLeast(0).toFloat()
        return x.coerceIn(0f, maxX) to y.coerceIn(0f, maxY)
    }
}
