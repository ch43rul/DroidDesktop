package com.canvalite.desktop.mouse

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.canvalite.desktop.ui.GlassIcon
import com.canvalite.desktop.ui.GlassIconView
import com.canvalite.desktop.ui.LiquidGlassTheme
import com.canvalite.desktop.ui.ScrollWheelTrackView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 4-quadrant adaptive L-shaped Apple Liquid Glass Touchpad + Vertical Scroll helper.
 *
 * Composed of two distinct docked Liquid Glass modules separated by a 6dp vertical gap:
 * - [clickBar]: 44dp-tall horizontal capsule `[ ⠿ | Kanan | Kiri | ✕ ]`
 *   - `Kanan`: rectangular touchpad button (12dp radius) -> `rightClick()`
 *   - `Kiri`: rectangular touchpad button (12dp radius) -> short tap (<240ms) `leftClick()`,
 *     long-press (>=260ms) toggles sticky Drag Lock (`Kiri · Drag`) with sky-blue highlight
 * - [scrollArm]: 46dp × 152dp ergonomic vertical [ScrollWheelTrackView] aligned flush to the
 *   right or left edge of [clickBar], above or below [clickBar] according to quadrant:
 *   Bottom-Right `_|`, Bottom-Left `|_`, Top-Right `‾|`, Top-Left `|‾`.
 *
 * Touches landing in the empty L-crook outside [clickBar] and [scrollArm] return `false` in
 * [dispatchTouchEvent] so Canva/WebView behind the empty space receives 100% of touches.
 */
class FloatingMousePadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var mouseController: VirtualMouseController? = null
    var onPositionChanged: ((Float, Float) -> Unit)? = null
    var onHideRequested: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val gapPx = (6f * dp).roundToInt()
    private val clickBarHeightPx = (44f * dp).roundToInt()
    private val scrollWidthDp = 46f
    private val scrollHeightDp = 152f

    private val clickBar: LinearLayout
    private val scrollArm: ScrollWheelTrackView
    private val rightBtn: TextView
    private lateinit var leftBtn: TextView
    private val hideBtn: FrameLayout
    private val hitRect = Rect()

    private var glassAlpha: Float = 0.72f
    private var lastDragLocked: Boolean = false
    private var dockClickBarTop: Boolean = false // false = bottom (`_|` / `|_`), true = top (`‾|` / `|‾`)
    private var dockScrollRight: Boolean = false // false = left (`|_` / `|‾`), true = right (`_|` / `‾|`)
    private var isDragging: Boolean = false
    private var isAdaptingBounds: Boolean = false

    // Custom touch tracking for Kiri short-tap (<240ms) vs long-press (>=260ms)
    private var leftDownActive = false
    private var leftLongPressTriggered = false
    private var leftCancelledByMove = false
    private var leftDownTimeMs = 0L
    private var leftDownRawX = 0f
    private var leftDownRawY = 0f

    private val leftHoldRunnable = Runnable {
        if (!leftDownActive || leftLongPressTriggered || leftCancelledByMove) return@Runnable
        leftLongPressTriggered = true
        leftBtn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val beforeLocked = lastDragLocked
        mouseController?.toggleDragLock()
        syncButtons()
        if (lastDragLocked == beforeLocked) {
            LiquidGlassTheme.triggerLiquidJellyRelease(leftBtn, withPulse = true)
        }
    }

    init {
        isClickable = false
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)

        clickBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = false
            setPadding((5 * dp).roundToInt(), (5 * dp).roundToInt(), (6 * dp).roundToInt(), (5 * dp).roundToInt())
            LiquidGlassTheme.applyGlassElevation(this, 16f)
        }

        val grip = TextView(context).apply {
            text = "⠿"
            textSize = 14f
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.argb(210, 240, 245, 255))
            layoutParams = LinearLayout.LayoutParams((30 * dp).roundToInt(), (34 * dp).roundToInt()).apply {
                marginEnd = (2 * dp).roundToInt()
            }
            isClickable = true
            contentDescription = "Geser Pad Mouse"
        }
        setupDrag(grip)
        setupDrag(clickBar)

        rightBtn = createTouchpadButton(label = "Kanan", desc = "Klik Kanan").apply {
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                mouseController?.rightClick()
            }
        }

        leftBtn = createTouchpadButton(label = "Kiri", desc = "Klik Kiri atau Tahan untuk Drag").apply {
            isLongClickable = false
        }
        setupLeftTouchpadButton(leftBtn)

        hideBtn = FrameLayout(context).apply {
            isClickable = true
            isFocusable = false
            contentDescription = "Sembunyikan Pad"
            background = LiquidGlassTheme.createGlassCircle(context, isSelected = false)
            layoutParams = LinearLayout.LayoutParams((32 * dp).roundToInt(), (32 * dp).roundToInt()).apply {
                marginEnd = 0
            }
            val iconPx = (14 * dp).roundToInt()
            addView(
                GlassIconView(context, initialIcon = GlassIcon.CloseX, defaultSizeDp = 14f).apply {
                    strokeUnits = 2.15f
                },
                LayoutParams(iconPx, iconPx, Gravity.CENTER)
            )
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onHideRequested?.invoke()
            }
        }

        clickBar.addView(grip)
        clickBar.addView(rightBtn)
        clickBar.addView(leftBtn)
        clickBar.addView(hideBtn)

        scrollArm = ScrollWheelTrackView(context, widthDp = scrollWidthDp, heightDp = scrollHeightDp).apply {
            onScroll = { hx, vy -> mouseController?.scroll(hx, vy) }
        }

        addView(clickBar, LayoutParams(LayoutParams.WRAP_CONTENT, clickBarHeightPx))
        addView(scrollArm, LayoutParams((scrollWidthDp * dp).roundToInt(), (scrollHeightDp * dp).roundToInt()))

        applyGlassOpacity(glassAlpha)
        syncButtons()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val inClickBar = isPointInChild(clickBar, ev.x, ev.y)
            val inScrollArm = isPointInChild(scrollArm, ev.x, ev.y)
            if (!inClickBar && !inScrollArm) {
                return false
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isPointInChild(child: View, x: Float, y: Float): Boolean {
        if (child.visibility != VISIBLE) return false
        child.getHitRect(hitRect)
        return hitRect.contains(x.roundToInt(), y.roundToInt())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspecW = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val barHSpec = MeasureSpec.makeMeasureSpec(clickBarHeightPx, MeasureSpec.EXACTLY)
        clickBar.measure(unspecW, barHSpec)

        val armWSpec = MeasureSpec.makeMeasureSpec((scrollWidthDp * dp).roundToInt(), MeasureSpec.EXACTLY)
        val armHSpec = MeasureSpec.makeMeasureSpec((scrollHeightDp * dp).roundToInt(), MeasureSpec.EXACTLY)
        scrollArm.measure(armWSpec, armHSpec)

        val totalW = max(clickBar.measuredWidth, scrollArm.measuredWidth)
        val totalH = scrollArm.measuredHeight + gapPx + clickBar.measuredHeight
        setMeasuredDimension(
            resolveSize(totalW, widthMeasureSpec),
            resolveSize(totalH, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val barW = clickBar.measuredWidth
        val barH = clickBar.measuredHeight
        val armW = scrollArm.measuredWidth
        val armH = scrollArm.measuredHeight
        val totalW = right - left
        val totalH = bottom - top

        val barLeft = ((totalW - barW) / 2).coerceAtLeast(0)
        val barTop = if (dockClickBarTop) 0 else (totalH - barH).coerceAtLeast(0)
        clickBar.layout(barLeft, barTop, barLeft + barW, barTop + barH)

        val armLeft = if (dockScrollRight) (totalW - armW).coerceAtLeast(0) else 0
        val armTop = if (dockClickBarTop) {
            (barH + gapPx).coerceAtMost((totalH - armH).coerceAtLeast(0))
        } else {
            0
        }
        scrollArm.layout(armLeft, armTop, armLeft + armW, armTop + armH)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { adaptToParentBounds() }
    }

    override fun onDetachedFromWindow() {
        leftBtn.removeCallbacks(leftHoldRunnable)
        leftDownActive = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            post { adaptToParentBounds() }
        }
    }

    override fun setX(x: Float) {
        super.setX(x)
        if (!isDragging && !isAdaptingBounds && width > 0 && height > 0) {
            adaptDockFromCurrentPosition()
        }
    }

    override fun setY(y: Float) {
        super.setY(y)
        if (!isDragging && !isAdaptingBounds && width > 0 && height > 0) {
            adaptDockFromCurrentPosition()
        }
    }

    fun adaptToParentBounds() {
        val parentView = parent as? View ?: return
        val pw = parentView.width
        val ph = parentView.height
        if (pw <= 0 || ph <= 0 || width <= 0 || height <= 0) return

        clampPositionToParent()
        val centerX = x + width * 0.5f
        val centerY = y + height * 0.5f
        setDockMode(
            clickBarTop = centerY < ph * 0.5f,
            scrollRight = centerX >= pw * 0.5f,
            animateMorph = false
        )
    }

    private fun clampPositionToParent() {
        val parentView = parent as? View ?: return
        val pw = parentView.width
        val ph = parentView.height
        if (pw <= 0 || ph <= 0 || width <= 0 || height <= 0) return

        isAdaptingBounds = true
        try {
            val margin = 4f * dp
            val maxX = (pw - width - margin).coerceAtLeast(0f)
            val maxY = (ph - height - margin).coerceAtLeast(0f)
            val minX = margin.coerceAtMost(maxX)
            val minY = margin.coerceAtMost(maxY)

            val clampedX = x.coerceIn(minX, maxX)
            val clampedY = y.coerceIn(minY, maxY)
            if (clampedX != x) super.setX(clampedX)
            if (clampedY != y) super.setY(clampedY)
        } finally {
            isAdaptingBounds = false
        }
    }

    private fun adaptDockFromCurrentPosition() {
        val parentView = parent as? View ?: return
        val pw = parentView.width
        val ph = parentView.height
        if (pw <= 0 || ph <= 0 || width <= 0 || height <= 0) return
        val centerX = x + width * 0.5f
        val centerY = y + height * 0.5f
        setDockMode(
            clickBarTop = centerY < ph * 0.5f,
            scrollRight = centerX >= pw * 0.5f,
            animateMorph = false
        )
    }

    private fun setDockMode(clickBarTop: Boolean, scrollRight: Boolean, animateMorph: Boolean) {
        if (dockClickBarTop == clickBarTop && dockScrollRight == scrollRight) return
        dockClickBarTop = clickBarTop
        dockScrollRight = scrollRight
        requestLayout()
        if (animateMorph) {
            LiquidGlassTheme.animateLiquidMorph(scrollArm)
        }
    }

    fun applyGlassOpacity(alphaValue: Float) {
        glassAlpha = alphaValue.coerceIn(0.25f, 0.96f)
        clickBar.background = LiquidGlassTheme.createGlassSurface(
            context,
            cornerRadiusDp = 999f,
            bodyOpacity = glassAlpha
        )
        scrollArm.setGlassOpacity(glassAlpha)
    }

    fun syncButtons() {
        val locked = mouseController?.dragLocked == true
        val changed = locked != lastDragLocked
        lastDragLocked = locked
        leftBtn.background = LiquidGlassTheme.createGlassPill(
            context,
            cornerRadiusDp = 12f,
            isSelected = locked,
            accentColor = if (locked) Color.parseColor("#38BDF8") else null
        )
        leftBtn.setTextColor(Color.WHITE)
        leftBtn.text = if (locked) "Kiri · Drag" else "Kiri"
        leftBtn.textSize = if (locked) 10.2f else 11.5f
        if (changed) {
            LiquidGlassTheme.animateLiquidMorph(leftBtn)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupLeftTouchpadButton(button: TextView) {
        val holdMoveSlop = maxOf(14f * dp, touchSlop * 1.5f)
        val boundsPad = 12f * dp

        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.removeCallbacks(leftHoldRunnable)
                    leftDownActive = true
                    leftLongPressTriggered = false
                    leftCancelledByMove = false
                    leftDownTimeMs = SystemClock.uptimeMillis()
                    leftDownRawX = event.rawX
                    leftDownRawY = event.rawY
                    LiquidGlassTheme.triggerLiquidJellyDown(v)
                    v.postDelayed(leftHoldRunnable, 260L)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (leftDownActive && !leftLongPressTriggered && !leftCancelledByMove) {
                        val movedDist = hypot(
                            (event.rawX - leftDownRawX).toDouble(),
                            (event.rawY - leftDownRawY).toDouble()
                        ).toFloat()
                        val outOfBounds = event.x < -boundsPad ||
                            event.x > v.width + boundsPad ||
                            event.y < -boundsPad ||
                            event.y > v.height + boundsPad
                        if (movedDist > holdMoveSlop || outOfBounds) {
                            leftCancelledByMove = true
                            v.removeCallbacks(leftHoldRunnable)
                            LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = false)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(leftHoldRunnable)
                    val wasActive = leftDownActive
                    leftDownActive = false
                    if (wasActive && !leftLongPressTriggered && !leftCancelledByMove) {
                        val elapsed = SystemClock.uptimeMillis() - leftDownTimeMs
                        if (elapsed >= 260L) {
                            leftLongPressTriggered = true
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val beforeLocked = lastDragLocked
                            mouseController?.toggleDragLock()
                            syncButtons()
                            if (lastDragLocked == beforeLocked) {
                                LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = true)
                            }
                        } else if (elapsed < 240L) {
                            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = true)
                            mouseController?.leftClick()
                            syncButtons()
                        } else {
                            LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = false)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(leftHoldRunnable)
                    val wasTriggered = leftLongPressTriggered
                    leftDownActive = false
                    leftLongPressTriggered = false
                    leftCancelledByMove = false
                    if (!wasTriggered) {
                        LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = false)
                    }
                    true
                }

                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDrag(handle: View) {
        var startRawX = 0f
        var startRawY = 0f
        var origX = 0f
        var origY = 0f

        handle.setOnTouchListener { v, event ->
            val parentView = parent as? View ?: return@setOnTouchListener false
            val pw = parentView.width
            val ph = parentView.height
            if (pw <= 0 || ph <= 0) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    startRawX = event.rawX
                    startRawY = event.rawY
                    origX = x
                    origY = y
                    isDragging = true
                    LiquidGlassTheme.triggerLiquidJellyDown(v)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val margin = 4f * dp
                    val maxX = (pw - width - margin).coerceAtLeast(0f)
                    val maxY = (ph - height - margin).coerceAtLeast(0f)
                    val minX = margin.coerceAtMost(maxX)
                    val minY = margin.coerceAtMost(maxY)

                    val nextX = (origX + (event.rawX - startRawX)).coerceIn(minX, maxX)
                    var nextY = origY + (event.rawY - startRawY)

                    val barH = clickBar.height.takeIf { it > 0 } ?: clickBarHeightPx
                    val armSpan = (height - barH).coerceAtLeast(0).toFloat()
                    val barTopInParent = nextY + if (dockClickBarTop) 0f else armSpan
                    val barCenterX = nextX + width * 0.5f
                    val barCenterY = barTopInParent + barH * 0.5f

                    // Hysteresis (0.45f/0.55f) on both X and Y keeps clickBar anchored under the finger across midlines
                    val nextScrollRight = when {
                        !dockScrollRight && barCenterX >= pw * 0.55f -> true
                        dockScrollRight && barCenterX < pw * 0.45f -> false
                        else -> dockScrollRight
                    }
                    var nextClickBarTop = dockClickBarTop
                    if (!dockClickBarTop && barCenterY < ph * 0.45f) {
                        nextClickBarTop = true
                        origY += armSpan
                        nextY += armSpan
                    } else if (dockClickBarTop && barCenterY > ph * 0.55f) {
                        nextClickBarTop = false
                        origY -= armSpan
                        nextY -= armSpan
                    }

                    setDockMode(
                        clickBarTop = nextClickBarTop,
                        scrollRight = nextScrollRight,
                        animateMorph = true
                    )

                    super.setX(nextX)
                    super.setY(nextY.coerceIn(minY, maxY))
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = false)
                    clampPositionToParent()
                    onPositionChanged?.invoke(x, y)
                    true
                }

                else -> false
            }
        }
    }

    private fun createTouchpadButton(label: String, desc: String): TextView {
        return TextView(context).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = 0
            minHeight = 0
            minimumHeight = 0
            contentDescription = desc
            setTextColor(Color.WHITE)
            background = LiquidGlassTheme.createGlassPill(context, cornerRadiusDp = 12f, isSelected = false)
            setPadding((4 * dp).roundToInt(), 0, (4 * dp).roundToInt(), 0)
            layoutParams = LinearLayout.LayoutParams((70 * dp).roundToInt(), (34 * dp).roundToInt()).apply {
                marginEnd = (5 * dp).roundToInt()
            }
        }
    }
}
