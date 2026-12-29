package com.droiddesktop.launcher.input

import com.droiddesktop.launcher.tiling.PixelRect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Screen-space interactive target registered by DroidDesktop chrome overlays
 * (Taskbar, Start Menu, Control Panel, Context Menu, Window Titlebars, Desktop Icons).
 */
data class OverlayHitTarget(
    val id: String,
    val rect: PixelRect,
    val zLayer: Int = 0,
    val hoverContext: HoverContext = HoverContext.CLICKABLE,
    val onClick: (() -> Unit)? = null,
    val onClickAt: ((Float, Float) -> Unit)? = null,
    val onRightClick: ((Float, Float) -> Unit)? = null,
    val onDragStart: ((Float, Float) -> Unit)? = null,
    val onDragMove: ((Float, Float) -> Unit)? = null,
    val onDragEnd: ((Float, Float) -> Unit)? = null,
    val passThroughToApp: Boolean = false,
    val onBeforePassThroughAction: ((isClick: Boolean) -> Boolean)? = null
)

/**
 * Thread-safe hit-test registry mapping cursor screen coordinates to the highest
 * z-layered DroidDesktop chrome target before falling through to underlying Android apps.
 */
class OverlayHitTestRegistry {

    private data class Entry(
        val target: OverlayHitTarget,
        val sequence: Long
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val sequenceCounter = AtomicLong(0L)

    fun register(target: OverlayHitTarget) {
        entries[target.id] = Entry(
            target = target,
            sequence = sequenceCounter.incrementAndGet()
        )
    }

    fun unregister(id: String) {
        entries.remove(id)
    }

    fun unregisterByPrefix(prefix: String) {
        entries.keys.removeIf { it.startsWith(prefix) }
    }

    /**
     * Returns the matching [OverlayHitTarget] with the highest [OverlayHitTarget.zLayer]
     * (breaking ties in favor of the most recently registered target), or `null` if none match.
     */
    fun hitTest(x: Float, y: Float): OverlayHitTarget? {
        var winner: Entry? = null
        for (entry in entries.values) {
            if (!entry.target.rect.contains(x, y)) continue
            val current = winner
            if (current == null ||
                entry.target.zLayer > current.target.zLayer ||
                (entry.target.zLayer == current.target.zLayer && entry.sequence > current.sequence)
            ) {
                winner = entry
            }
        }
        return winner?.target
    }

    fun clear() {
        entries.clear()
    }
}
