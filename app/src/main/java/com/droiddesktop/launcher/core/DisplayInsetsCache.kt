package com.droiddesktop.launcher.core

import com.droiddesktop.launcher.tiling.SystemSafeInsets

/**
 * Pure JVM-testable inset cache keyed by `(rotation, widthPx, heightPx)`.
 *
 * - Distinguishes `ROTATION_90` vs `ROTATION_270` (where 3-button nav bar and cutout swap edges).
 * - Uses [UNKNOWN_ROTATION] (`-1`) when `Display.rotation` is unavailable.
 * - Resolves `top` (preserving a known positive cached `top` for the same key when `rawInsets.top == 0`)
 *   BEFORE storing into the cache so transient `top = 0` frames never clobber valid cached insets.
 * - Never stores all-zero empty readings.
 */
class DisplayInsetsCache {
    data class Key(
        val rotation: Int,
        val widthPx: Int,
        val heightPx: Int
    )

    private val entries = HashMap<Key, SystemSafeInsets>()

    @Synchronized
    fun update(
        rotation: Int,
        widthPx: Int,
        heightPx: Int,
        rawInsets: SystemSafeInsets
    ): SystemSafeInsets {
        val sanitized = sanitize(rawInsets)
        val key = Key(rotation, widthPx, heightPx)
        val existing = entries[key]
        if (!hasAnyInset(sanitized)) {
            return existing ?: sanitized
        }
        val resolvedTop = if (sanitized.top > 0) sanitized.top else existing?.top ?: 0
        val resolved = sanitized.copy(top = resolvedTop)
        entries[key] = resolved
        return resolved
    }

    @Synchronized
    fun get(rotation: Int, widthPx: Int, heightPx: Int): SystemSafeInsets? =
        entries[Key(rotation, widthPx, heightPx)]

    @Synchronized
    fun clear() {
        entries.clear()
    }

    companion object {
        const val UNKNOWN_ROTATION = -1

        fun hasAnyInset(insets: SystemSafeInsets): Boolean =
            insets.left > 0 || insets.top > 0 || insets.right > 0 || insets.bottom > 0

        private fun sanitize(insets: SystemSafeInsets): SystemSafeInsets = SystemSafeInsets(
            left = insets.left.coerceAtLeast(0),
            top = insets.top.coerceAtLeast(0),
            right = insets.right.coerceAtLeast(0),
            bottom = insets.bottom.coerceAtLeast(0)
        )
    }
}
