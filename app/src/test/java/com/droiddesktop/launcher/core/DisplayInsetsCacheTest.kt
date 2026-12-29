package com.droiddesktop.launcher.core

import com.droiddesktop.launcher.tiling.SystemSafeInsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayInsetsCacheTest {

    @Test
    fun rotation90AndRotation270StayIndependentForSameDimensions() {
        val cache = DisplayInsetsCache()
        val rot90Insets = SystemSafeInsets(left = 0, top = 72, right = 144, bottom = 0)
        val rot270Insets = SystemSafeInsets(left = 144, top = 72, right = 0, bottom = 0)

        cache.update(rotation = 1, widthPx = 2400, heightPx = 1080, rawInsets = rot90Insets)
        assertNull(cache.get(rotation = 3, widthPx = 2400, heightPx = 1080))
        assertEquals(rot90Insets, cache.get(rotation = 1, widthPx = 2400, heightPx = 1080))

        cache.update(rotation = 3, widthPx = 2400, heightPx = 1080, rawInsets = rot270Insets)
        assertEquals(rot90Insets, cache.get(rotation = 1, widthPx = 2400, heightPx = 1080))
        assertEquals(rot270Insets, cache.get(rotation = 3, widthPx = 2400, heightPx = 1080))
    }

    @Test
    fun transientZeroTopNeverClobbersPositiveCachedTop() {
        val cache = DisplayInsetsCache()
        val initial = SystemSafeInsets(left = 0, top = 84, right = 144, bottom = 0)
        val zeroTopFrame = SystemSafeInsets(left = 0, top = 0, right = 144, bottom = 0)

        assertEquals(initial, cache.update(rotation = 1, widthPx = 2400, heightPx = 1080, rawInsets = initial))
        val resolved = cache.update(rotation = 1, widthPx = 2400, heightPx = 1080, rawInsets = zeroTopFrame)

        assertEquals(84, resolved.top)
        assertEquals(144, resolved.right)
        assertEquals(initial, cache.get(rotation = 1, widthPx = 2400, heightPx = 1080))
    }

    @Test
    fun emptyInsetsDoNotCorruptExistingCache() {
        val cache = DisplayInsetsCache()
        val realInsets = SystemSafeInsets(left = 0, top = 72, right = 144, bottom = 0)
        val empty = SystemSafeInsets(0, 0, 0, 0)

        assertEquals(empty, cache.update(rotation = 1, widthPx = 2400, heightPx = 1080, rawInsets = empty))
        assertNull(cache.get(rotation = 1, widthPx = 2400, heightPx = 1080))

        cache.update(rotation = 1, widthPx = 2400, heightPx = 1080, rawInsets = realInsets)
        val afterEmpty = cache.update(rotation = 1, widthPx = 2400, heightPx = 1080, rawInsets = empty)
        assertEquals(realInsets, afterEmpty)
        assertEquals(realInsets, cache.get(rotation = 1, widthPx = 2400, heightPx = 1080))
    }

    @Test
    fun unknownRotationAndDimensionsAreIsolatedAndNegativesSanitized() {
        val cache = DisplayInsetsCache()
        val sanitized = cache.update(
            rotation = DisplayInsetsCache.UNKNOWN_ROTATION,
            widthPx = 1080,
            heightPx = 2400,
            rawInsets = SystemSafeInsets(left = -10, top = 64, right = -5, bottom = 128)
        )
        assertEquals(SystemSafeInsets(left = 0, top = 64, right = 0, bottom = 128), sanitized)
        assertNull(cache.get(rotation = 0, widthPx = 1080, heightPx = 2400))
        assertNull(cache.get(rotation = DisplayInsetsCache.UNKNOWN_ROTATION, widthPx = 2400, heightPx = 1080))
    }
}
