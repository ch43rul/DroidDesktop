package com.canvalite.desktop.mouse

import com.canvalite.desktop.tabs.HitPane
import com.canvalite.desktop.tabs.SplitLayoutMath
import com.canvalite.desktop.tabs.SplitOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualMouseAndSplitMathTest {

    @Test
    fun `split geometry auto selects horizontal in landscape and hit tests cursor locally`() {
        val geom = SplitLayoutMath.computeGeometry(
            totalWidth = 1010f,
            totalHeight = 600f,
            isSplitActive = true,
            preference = SplitOrientation.AUTO,
            splitRatio = 0.5f,
            dividerThickness = 10f
        )
        assertEquals(SplitOrientation.HORIZONTAL, geom.orientation)
        assertEquals(500f, geom.primaryRect.width, 0.1f)
        assertEquals(500f, geom.secondaryRect!!.width, 0.1f)

        val leftHit = SplitLayoutMath.hitTest(geom, 120f, 300f)
        assertEquals(HitPane.PRIMARY, leftHit.pane)
        assertEquals(120f, leftHit.localX, 0.1f)

        val rightHit = SplitLayoutMath.hitTest(geom, 710f, 250f)
        assertEquals(HitPane.SECONDARY, rightHit.pane)
        assertEquals(200f, rightHit.localX, 0.1f)
        assertEquals(250f, rightHit.localY, 0.1f)
    }

    @Test
    fun `split geometry auto selects vertical in portrait`() {
        val geom = SplitLayoutMath.computeGeometry(
            totalWidth = 400f,
            totalHeight = 810f,
            isSplitActive = true,
            preference = SplitOrientation.AUTO,
            splitRatio = 0.5f,
            dividerThickness = 10f
        )
        assertEquals(SplitOrientation.VERTICAL, geom.orientation)
        val bottomHit = SplitLayoutMath.hitTest(geom, 150f, 610f)
        assertEquals(HitPane.SECONDARY, bottomHit.pane)
        assertEquals(200f, bottomHit.localY, 0.1f)
    }

    @Test
    fun `cursor clamping and acceleration stay bounded`() {
        assertEquals(0f, VirtualMouseMath.clampCoordinate(-50f, 1000f), 0.01f)
        assertEquals(999f, VirtualMouseMath.clampCoordinate(1500f, 1000f), 0.01f)

        val (slowDx, _) = VirtualMouseMath.applyPointerAcceleration(2f, 0f, 1.0f)
        val (fastDx, _) = VirtualMouseMath.applyPointerAcceleration(30f, 0f, 1.0f)
        assertTrue(fastDx / 30f > slowDx / 2f)

        val (ox, oy) = VirtualMouseMath.clampOverlayOffset(900f, 700f, 300, 200, 1000, 800)
        assertEquals(700f, ox, 0.01f)
        assertEquals(600f, oy, 0.01f)
    }
}
