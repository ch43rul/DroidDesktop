package com.canvalite.desktop.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.Keyframe
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.canvalite.desktop.mouse.InputMode
import com.canvalite.desktop.mouse.ModifierState
import com.canvalite.desktop.mouse.VirtualMouseMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dedicated grooved Liquid Glass scroll wheel scrubber with recessed slot,
 * animated horizontal tactile ridges (≡), and subtle directional chevrons (▴ / ▾).
 *
 * Emits horizontal/vertical wheel steps via [onScroll] following the VirtualMouseController
 * sign convention (drag up -> positive verticalSteps -> scroll page up).
 */
class ScrollWheelTrackView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    private val widthDp: Float = 34f,
    private val heightDp: Float = 58f
) : View(context, attrs) {

    var onScroll: ((hx: Float, vy: Float) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val grooveRect = RectF()
    private val upArrowPath = Path()
    private val downArrowPath = Path()

    private val grooveFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val grooveStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (0.9f * dp).coerceAtLeast(1f)
        color = Color.argb(65, 195, 224, 255)
    }
    private val ridgeShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.35f * dp).coerceAtLeast(1.4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val ridgeHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (0.95f * dp).coerceAtLeast(1f)
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.6f * dp).coerceAtLeast(1.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private var glassAlpha: Float = 0.64f
    private var ridgeOffsetPx: Float = 0f
    private var activeDirection: Int = 0 // 1 = up, -1 = down, 0 = idle
    private var cachedW: Int = -1
    private var cachedH: Int = -1

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var accX = 0f
    private var accY = 0f
    private var hapticAccY = 0f
    private var dragged = false

    init {
        isClickable = true
        isFocusable = false
        setGlassOpacity(glassAlpha)
        LiquidGlassTheme.applyGlassElevation(this, 12f)
        contentDescription = "Scroll Wheel"
    }

    fun setGlassOpacity(alphaValue: Float) {
        glassAlpha = alphaValue.coerceIn(0.25f, 0.96f)
        background = LiquidGlassTheme.createGlassSurface(
            context = context,
            cornerRadiusDp = 999f,
            bodyOpacity = glassAlpha
        )
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = (widthDp * dp).roundToInt()
        val desiredH = (heightDp * dp).roundToInt()
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        cachedW = w
        cachedH = h

        val hInset = (w * 0.21f).coerceAtLeast(4.5f * dp)
        val vInset = (h * 0.16f).coerceIn(9.5f * dp, 20f * dp)
        grooveRect.set(hInset, vInset, w - hInset, h - vInset)

        grooveFillPaint.shader = LinearGradient(
            0f, grooveRect.top, 0f, grooveRect.bottom,
            intArrayOf(
                Color.argb(195, 5, 9, 18),
                Color.argb(145, 13, 21, 36),
                Color.argb(180, 19, 30, 50)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        val cx = w * 0.5f
        val topY = vInset * 0.52f
        val botY = h - vInset * 0.52f
        val aw = (w * 0.095f).coerceIn(3.2f * dp, 4.6f * dp)
        val ah = aw * 0.68f

        upArrowPath.reset()
        upArrowPath.moveTo(cx - aw, topY + ah)
        upArrowPath.lineTo(cx, topY - ah * 0.5f)
        upArrowPath.lineTo(cx + aw, topY + ah)

        downArrowPath.reset()
        downArrowPath.moveTo(cx - aw, botY - ah)
        downArrowPath.lineTo(cx, botY + ah * 0.5f)
        downArrowPath.lineTo(cx + aw, botY - ah)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cachedW <= 0 || cachedH <= 0) return

        // Up / Down directional indicators
        arrowPaint.color = if (activeDirection > 0) {
            Color.parseColor("#38BDF8")
        } else {
            Color.argb(175, 226, 232, 240)
        }
        canvas.drawPath(upArrowPath, arrowPaint)

        arrowPaint.color = if (activeDirection < 0) {
            Color.parseColor("#38BDF8")
        } else {
            Color.argb(175, 226, 232, 240)
        }
        canvas.drawPath(downArrowPath, arrowPaint)

        // Recessed glass wheel well
        val grooveRadius = grooveRect.width() * 0.5f
        canvas.drawRoundRect(grooveRect, grooveRadius, grooveRadius, grooveFillPaint)
        canvas.drawRoundRect(grooveRect, grooveRadius, grooveRadius, grooveStrokePaint)

        // Cylindrical rolling horizontal wheel ridges (≡)
        val slotTop = grooveRect.top + 3.5f * dp
        val slotBot = grooveRect.bottom - 3.5f * dp
        val slotHeight = (slotBot - slotTop).coerceAtLeast(1f)
        val spacing = 5.4f * dp
        val padX = grooveRect.width() * 0.22f
        val lineStartX = grooveRect.left + padX
        val lineEndX = grooveRect.right - padX

        var phase = ridgeOffsetPx % spacing
        if (phase < 0f) phase += spacing

        var yPos = slotTop + phase
        while (yPos <= slotBot) {
            val norm = ((yPos - grooveRect.centerY()) / (slotHeight * 0.5f)).coerceIn(-1f, 1f)
            val cylWeight = cos(norm * (PI * 0.44)).toFloat().coerceIn(0.12f, 1f)
            val insetScale = (1f - abs(norm) * 0.22f)
            val halfSpan = (lineEndX - lineStartX) * 0.5f * insetScale
            val lx = grooveRect.centerX() - halfSpan
            val rx = grooveRect.centerX() + halfSpan

            ridgeShadowPaint.color = Color.argb((190 * cylWeight).roundToInt().coerceIn(20, 210), 4, 8, 16)
            canvas.drawLine(lx, yPos, rx, yPos, ridgeShadowPaint)

            val highlightColor = if (activeDirection != 0) {
                Color.argb((155 * cylWeight).roundToInt().coerceIn(20, 185), 125, 211, 252)
            } else {
                Color.argb((122 * cylWeight).roundToInt().coerceIn(18, 150), 224, 240, 255)
            }
            ridgeHighlightPaint.color = highlightColor
            canvas.drawLine(lx, yPos + 1.15f * dp, rx, yPos + 1.15f * dp, ridgeHighlightPaint)

            yPos += spacing
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val stepPx = 9.5f * dp
        val dragSlopPx = 3.5f * dp
        val hapticDetentPx = 14f * dp

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                accX = 0f
                accY = 0f
                hapticAccY = 0f
                dragged = false
                activeDirection = 0
                LiquidGlassTheme.triggerLiquidJellyDown(this)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastRawX
                val dy = event.rawY - lastRawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                accX += dx
                accY += dy
                hapticAccY += dy
                ridgeOffsetPx += dy * 0.72f

                if (!dragged && hypot((event.rawX - downRawX).toDouble(), (event.rawY - downRawY).toDouble()) > dragSlopPx) {
                    dragged = true
                }

                if (abs(dy) > 0.3f) {
                    activeDirection = if (dy < 0f) 1 else -1
                }

                if (abs(hapticAccY) >= hapticDetentPx) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    hapticAccY %= hapticDetentPx
                }

                val vSteps = -accY / stepPx
                val hSteps = accX / stepPx
                val emitH = if (abs(accX) < 5f * dp && abs(accY) > abs(accX) * 1.4f) 0f else hSteps
                if (abs(vSteps) >= 0.16f || abs(emitH) >= 0.16f) {
                    onScroll?.invoke(emitH, vSteps)
                    accX = 0f
                    accY = 0f
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                LiquidGlassTheme.triggerLiquidJellyRelease(this, withPulse = true)
                if (!dragged) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val tapUp = event.y < height * 0.48f
                    activeDirection = if (tapUp) 1 else -1
                    ridgeOffsetPx += if (tapUp) -6f * dp else 6f * dp
                    onScroll?.invoke(0f, if (tapUp) 1.5f else -1.5f)
                }
                postDelayed({
                    activeDirection = 0
                    invalidate()
                }, 140L)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                LiquidGlassTheme.triggerLiquidJellyRelease(this, withPulse = false)
                activeDirection = 0
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Floating Apple Liquid Glass Radial Bubble Hub (48dp draggable orb).
 *
 * Mount with FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT) inside rootFrame:
 * when collapsed, passes 100% of outside touches directly to the underlying canvas/trackpad.
 * On tap, blooms into a quadrant-adaptive polar arc menu of compact 44dp icon-only circular petals
 * across 3 sub-rings (Root, Mouse Tools, Keys) with staggered 20ms liquid jelly animations.
 */
class RadialLiquidHubView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    enum class RadialPage {
        ROOT,
        MOUSE_TOOLS,
        KEYS
    }

    var onOpenLeftDrawer: (() -> Unit)? = null
    var onSelectInputMode: ((InputMode) -> Unit)? = null
    var onToggleTopBar: (() -> Unit)? = null
    var onDragLockToggle: (() -> Unit)? = null
    var onRightClick: (() -> Unit)? = null
    var onScroll: ((Float, Float) -> Unit)? = null
    var onZoomCanvas: ((Float) -> Unit)? = null
    var onModifierToggle: ((ModifierState) -> Unit)? = null
    var onShortcutAction: ((String) -> Unit)? = null
    var onToggleKeyboard: (() -> Unit)? = null
    var onPositionChanged: ((Float, Float) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val bubbleSizePx = (48 * dp).roundToInt()
    private val petalSizePx = (44 * dp).roundToInt()

    private val scrimView = View(context)
    private val petalsContainer = FrameLayout(context)
    private val bubbleContainer = FrameLayout(context)
    private val modeIconView = GlassIconView(context, initialIcon = GlassIcon.TrackpadCross, defaultSizeDp = 17f)
    private val modeTagTv = TextView(context)
    private val workspaceDot = View(context)
    private val modifierDot = View(context)

    private var currentInputMode: InputMode = InputMode.TRACKPAD
    private var currentWorkspaceColor: Int = Color.parseColor("#7D2AE8")
    private var currentDragLocked: Boolean = false
    private var currentModifiers: ModifierState = ModifierState()
    private var currentTabCount: Int = 1
    private var currentIsSplit: Boolean = false
    private var currentTopBarVisible: Boolean = false

    private var currentPage: RadialPage = RadialPage.ROOT
    var isExpanded: Boolean = false
        private set

    private var requestedBubbleX: Float = -1f
    private var requestedBubbleY: Float = -1f
    private var hasPositionedBubble: Boolean = false

    private var bloomGeneration: Int = 0
    private val activePetalAnimators = mutableListOf<Animator>()
    private val activePetals = mutableListOf<View>()

    init {
        isClickable = false
        isFocusable = false
        clipChildren = false
        clipToPadding = false

        scrimView.setBackgroundColor(Color.argb(68, 6, 10, 20))
        scrimView.alpha = 0f
        scrimView.isClickable = false
        scrimView.visibility = GONE
        scrimView.setOnClickListener { collapse(animate = true) }

        petalsContainer.clipChildren = false
        petalsContainer.clipToPadding = false
        petalsContainer.isClickable = false
        petalsContainer.isFocusable = false
        petalsContainer.visibility = GONE

        buildCenterBubble()

        addView(scrimView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(petalsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(bubbleContainer, LayoutParams(bubbleSizePx, bubbleSizePx, Gravity.TOP or Gravity.START))

        refreshBubbleVisuals()
    }

    private fun buildCenterBubble() {
        bubbleContainer.isClickable = true
        bubbleContainer.isFocusable = false
        LiquidGlassTheme.applyGlassElevation(bubbleContainer, 20f)

        val centerStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = false
        }

        val iconSizePx = (17 * dp).roundToInt()
        modeIconView.strokeUnits = 2.1f
        centerStack.addView(
            modeIconView,
            LinearLayout.LayoutParams(iconSizePx, iconSizePx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (1 * dp).roundToInt()
            }
        )

        modeTagTv.apply {
            textSize = 7.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            letterSpacing = 0.05f
            setTextColor(Color.argb(240, 226, 232, 240))
        }
        centerStack.addView(modeTagTv)

        bubbleContainer.addView(
            centerStack,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        val dotSize = (8.5f * dp).roundToInt()
        bubbleContainer.addView(
            workspaceDot,
            LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                topMargin = (5 * dp).roundToInt()
                marginEnd = (5 * dp).roundToInt()
            }
        )

        val modSize = (6 * dp).roundToInt()
        modifierDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#38BDF8"))
            setStroke((1 * dp).roundToInt().coerceAtLeast(1), Color.WHITE)
        }
        modifierDot.visibility = GONE
        bubbleContainer.addView(
            modifierDot,
            LayoutParams(modSize, modSize, Gravity.TOP or Gravity.START).apply {
                topMargin = (6 * dp).roundToInt()
                marginStart = (6 * dp).roundToInt()
            }
        )

        setupBubbleDragAndTap()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubbleDragAndTap() {
        var downRawX = 0f
        var downRawY = 0f
        var origX = 0f
        var origY = 0f
        var moved = false

        bubbleContainer.setOnTouchListener { v, event ->
            val parentW = width.takeIf { it > 0 } ?: return@setOnTouchListener false
            val parentH = height.takeIf { it > 0 } ?: return@setOnTouchListener false
            val marginPx = 6f * dp

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    origX = bubbleContainer.x
                    origY = bubbleContainer.y
                    moved = false
                    LiquidGlassTheme.triggerLiquidJellyDown(v)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        val (cx, cy) = VirtualMouseMath.clampOverlayOffset(
                            origX + dx,
                            origY + dy,
                            bubbleSizePx,
                            bubbleSizePx,
                            parentW,
                            parentH
                        )
                        bubbleContainer.x = cx.coerceIn(marginPx, (parentW - bubbleSizePx - marginPx).coerceAtLeast(marginPx))
                        bubbleContainer.y = cy.coerceIn(marginPx, (parentH - bubbleSizePx - marginPx).coerceAtLeast(marginPx))
                        hasPositionedBubble = true
                        if (isExpanded) {
                            repositionOpenPetalsImmediate()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = true)
                    if (!moved) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        if (isExpanded) {
                            collapse(animate = true)
                        } else {
                            expand(RadialPage.ROOT)
                        }
                    } else {
                        hasPositionedBubble = true
                        requestedBubbleX = bubbleContainer.x
                        requestedBubbleY = bubbleContainer.y
                        if (isExpanded) {
                            repositionOpenPetalsImmediate()
                        }
                        onPositionChanged?.invoke(bubbleContainer.x, bubbleContainer.y)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    LiquidGlassTheme.triggerLiquidJellyRelease(v, withPulse = false)
                    if (moved) {
                        hasPositionedBubble = true
                        requestedBubbleX = bubbleContainer.x
                        requestedBubbleY = bubbleContainer.y
                        if (isExpanded) {
                            repositionOpenPetalsImmediate()
                        }
                        onPositionChanged?.invoke(bubbleContainer.x, bubbleContainer.y)
                    }
                    true
                }

                else -> false
            }
        }
    }

    fun setBubblePosition(x: Float, y: Float) {
        requestedBubbleX = x
        requestedBubbleY = y
        if (width > 0 && height > 0) {
            applyBubblePosition(width, height)
            if (isExpanded) {
                repositionOpenPetalsImmediate()
            }
        }
    }

    fun getBubbleX(): Float = bubbleContainer.x
    fun getBubbleY(): Float = bubbleContainer.y

    private fun applyBubblePosition(parentW: Int, parentH: Int) {
        if (parentW <= 0 || parentH <= 0) return
        val marginPx = 8f * dp
        val targetX = if (requestedBubbleX >= 0f) {
            requestedBubbleX
        } else {
            (parentW - bubbleSizePx - 16f * dp).coerceAtLeast(marginPx)
        }
        val targetY = if (requestedBubbleY >= 0f) {
            requestedBubbleY
        } else {
            (parentH - bubbleSizePx - 78f * dp).coerceAtLeast(marginPx)
        }
        val (cx, cy) = VirtualMouseMath.clampOverlayOffset(
            targetX,
            targetY,
            bubbleSizePx,
            bubbleSizePx,
            parentW,
            parentH
        )
        bubbleContainer.x = cx.coerceIn(marginPx, (parentW - bubbleSizePx - marginPx).coerceAtLeast(marginPx))
        bubbleContainer.y = cy.coerceIn(marginPx, (parentH - bubbleSizePx - marginPx).coerceAtLeast(marginPx))
        hasPositionedBubble = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        if (!hasPositionedBubble) {
            applyBubblePosition(w, h)
        } else {
            val marginPx = 6f * dp
            val (cx, cy) = VirtualMouseMath.clampOverlayOffset(
                bubbleContainer.x,
                bubbleContainer.y,
                bubbleSizePx,
                bubbleSizePx,
                w,
                h
            )
            bubbleContainer.x = cx.coerceIn(marginPx, (w - bubbleSizePx - marginPx).coerceAtLeast(marginPx))
            bubbleContainer.y = cy.coerceIn(marginPx, (h - bubbleSizePx - marginPx).coerceAtLeast(marginPx))
        }
        if (isExpanded) {
            post { if (isExpanded) repositionOpenPetalsImmediate() }
        }
    }

    fun syncState(
        inputMode: InputMode,
        workspaceColor: Int,
        isDragLocked: Boolean,
        modifiers: ModifierState,
        tabCount: Int,
        isSplit: Boolean,
        topBarVisible: Boolean
    ) {
        val modeChanged = currentInputMode != inputMode
        val wsChanged = currentWorkspaceColor != workspaceColor
        val dragChanged = currentDragLocked != isDragLocked

        currentInputMode = inputMode
        currentWorkspaceColor = workspaceColor
        currentDragLocked = isDragLocked
        currentModifiers = modifiers
        currentTabCount = tabCount
        currentIsSplit = isSplit
        currentTopBarVisible = topBarVisible

        refreshBubbleVisuals()
        if (modeChanged || wsChanged || dragChanged) {
            LiquidGlassTheme.animateLiquidMorph(bubbleContainer)
        }
        if (isExpanded) {
            refreshOpenPetalsState()
        }
    }

    private fun refreshBubbleVisuals() {
        val accent = when {
            currentDragLocked -> Color.parseColor("#38BDF8")
            else -> currentWorkspaceColor
        }
        bubbleContainer.background = LiquidGlassTheme.createGlassCircle(
            context = context,
            isSelected = isExpanded || currentDragLocked,
            accentColor = accent,
            bodyOpacity = if (isExpanded) 0.78f else 0.66f
        )

        if (isExpanded) {
            modeIconView.icon = GlassIcon.CloseX
            modeTagTv.text = when (currentPage) {
                RadialPage.ROOT -> "MENU"
                RadialPage.MOUSE_TOOLS -> "PAD"
                RadialPage.KEYS -> "KEYS"
            }
        } else {
            modeIconView.icon = when (currentInputMode) {
                InputMode.TOUCH -> GlassIcon.TouchFinger
                InputMode.TRACKPAD -> GlassIcon.TrackpadCross
                InputMode.OTG -> GlassIcon.OtgUsbPlug
            }
            modeTagTv.text = when (currentInputMode) {
                InputMode.TOUCH -> "SNT"
                InputMode.TRACKPAD -> "PAD"
                InputMode.OTG -> "OTG"
            }
        }

        modeIconView.iconTint = if (currentDragLocked) Color.parseColor("#7DD3FC") else Color.WHITE
        modeTagTv.setTextColor(
            if (currentDragLocked) Color.parseColor("#7DD3FC")
            else Color.argb(238, 226, 232, 240)
        )

        workspaceDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(currentWorkspaceColor)
            setStroke((1.3f * dp).roundToInt().coerceAtLeast(1), Color.argb(235, 255, 255, 255))
        }

        val hasMods = currentModifiers.ctrl || currentModifiers.shift || currentModifiers.alt || currentModifiers.space
        modifierDot.visibility = if (hasMods) VISIBLE else GONE
    }

    fun expand(page: RadialPage = RadialPage.ROOT) {
        currentPage = page
        isExpanded = true
        scrimView.visibility = VISIBLE
        scrimView.isClickable = true
        scrimView.animate().cancel()
        scrimView.animate().alpha(1f).setDuration(190L).setInterpolator(DecelerateInterpolator()).start()
        petalsContainer.visibility = VISIBLE
        refreshBubbleVisuals()
        rebuildAndBloomCurrentPage()
    }

    fun collapse(animate: Boolean = true) {
        if (!isExpanded && petalsContainer.visibility == GONE) return
        isExpanded = false
        bloomGeneration++
        val gen = bloomGeneration

        scrimView.isClickable = false
        cancelActivePetalAnimations()
        refreshBubbleVisuals()

        scrimView.animate().cancel()
        if (!animate || activePetals.isEmpty()) {
            scrimView.alpha = 0f
            scrimView.visibility = GONE
            petalsContainer.removeAllViews()
            activePetals.clear()
            petalsContainer.visibility = GONE
            return
        }

        scrimView.animate()
            .alpha(0f)
            .setDuration(170L)
            .withEndAction {
                if (gen == bloomGeneration && !isExpanded) {
                    scrimView.visibility = GONE
                }
            }
            .start()

        val cx = bubbleContainer.x + bubbleSizePx * 0.5f
        val cy = bubbleContainer.y + bubbleSizePx * 0.5f
        val count = activePetals.size
        var pendingDone = count

        activePetals.forEachIndexed { index, petal ->
            val lp = petal.layoutParams as? LayoutParams
            val restLeft = lp?.leftMargin?.toFloat() ?: petal.left.toFloat()
            val restTop = lp?.topMargin?.toFloat() ?: petal.top.toFloat()
            val pw = if (petal.width > 0) petal.width.toFloat() else petal.measuredWidth.toFloat()
            val ph = if (petal.height > 0) petal.height.toFloat() else petal.measuredHeight.toFloat()
            val dx = cx - (restLeft + pw * 0.5f)
            val dy = cy - (restTop + ph * 0.5f)

            val anim = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(petal, View.TRANSLATION_X, petal.translationX, dx),
                    ObjectAnimator.ofFloat(petal, View.TRANSLATION_Y, petal.translationY, dy),
                    ObjectAnimator.ofFloat(petal, View.SCALE_X, petal.scaleX, 0.2f),
                    ObjectAnimator.ofFloat(petal, View.SCALE_Y, petal.scaleY, 0.2f),
                    ObjectAnimator.ofFloat(petal, View.ALPHA, petal.alpha, 0f)
                )
                duration = 165L
                startDelay = ((count - 1 - index) * 12L).coerceAtLeast(0L)
                interpolator = AccelerateInterpolator(1.35f)
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        pendingDone--
                        if (pendingDone <= 0 && gen == bloomGeneration && !isExpanded) {
                            petalsContainer.removeAllViews()
                            activePetals.clear()
                            petalsContainer.visibility = GONE
                        }
                    }
                })
            }
            activePetalAnimators.add(anim)
            anim.start()
        }
    }

    private fun switchSubRing(nextPage: RadialPage) {
        currentPage = nextPage
        refreshBubbleVisuals()
        LiquidGlassTheme.animateLiquidMorph(bubbleContainer)
        rebuildAndBloomCurrentPage()
    }

    private fun measurePetals(views: List<View>) {
        views.forEach { v ->
            val lp = v.layoutParams
            val wSpec = if (lp != null && lp.width > 0) {
                MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY)
            } else {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            }
            val hSpec = if (lp != null && lp.height > 0) {
                MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
            } else {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            }
            v.measure(wSpec, hSpec)
        }
    }

    private fun repositionOpenPetalsImmediate() {
        if (!isExpanded || activePetals.isEmpty()) {
            if (isExpanded) rebuildAndBloomCurrentPage()
            return
        }
        val w = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (w <= 0 || h <= 0) return

        cancelActivePetalAnimations()
        measurePetals(activePetals)

        val cx = bubbleContainer.x + bubbleSizePx * 0.5f
        val cy = bubbleContainer.y + bubbleSizePx * 0.5f
        val positions = computePolarPetalPositions(activePetals, cx, cy, w.toFloat(), h.toFloat())

        activePetals.forEachIndexed { index, petal ->
            val pos = positions[index]
            val lp = (petal.layoutParams as? LayoutParams) ?: LayoutParams(
                petal.measuredWidth.coerceAtLeast(1),
                petal.measuredHeight.coerceAtLeast(1),
                Gravity.TOP or Gravity.START
            )
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = pos.left.roundToInt()
            lp.topMargin = pos.top.roundToInt()
            petal.layoutParams = lp
            petal.translationX = 0f
            petal.translationY = 0f
            petal.scaleX = 1f
            petal.scaleY = 1f
            petal.alpha = 1f
        }
    }

    private fun rebuildAndBloomCurrentPage() {
        bloomGeneration++
        cancelActivePetalAnimations()
        petalsContainer.removeAllViews()
        activePetals.clear()

        val w = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (!hasPositionedBubble && w > 0 && h > 0) {
            applyBubblePosition(w, h)
        }

        val specs = buildSpecsForPage(currentPage)
        val views = specs.map { spec -> spec.createView() }
        measurePetals(views)

        val cx = bubbleContainer.x + bubbleSizePx * 0.5f
        val cy = bubbleContainer.y + bubbleSizePx * 0.5f

        val positions = computePolarPetalPositions(views, cx, cy, w.toFloat(), h.toFloat())

        views.forEachIndexed { index, view ->
            val pos = positions[index]
            val vw = view.measuredWidth.coerceAtLeast(1)
            val vh = view.measuredHeight.coerceAtLeast(1)
            // Anchor resting polar coordinates with LayoutParams margins (NOT view.x/view.y before layout!)
            // so animating TRANSLATION_X/Y -> 0f always lands on (pos.left, pos.top).
            val lp = LayoutParams(vw, vh, Gravity.TOP or Gravity.START).apply {
                leftMargin = pos.left.roundToInt()
                topMargin = pos.top.roundToInt()
            }
            petalsContainer.addView(view, lp)
            activePetals.add(view)

            val petalCenterX = pos.left + vw * 0.5f
            val petalCenterY = pos.top + vh * 0.5f
            val startTx = cx - petalCenterX
            val startTy = cy - petalCenterY

            view.translationX = startTx
            view.translationY = startTy
            view.scaleX = 0.2f
            view.scaleY = 0.2f
            view.alpha = 0f

            val scaleXHolder = PropertyValuesHolder.ofKeyframe(
                View.SCALE_X,
                Keyframe.ofFloat(0f, 0.2f),
                Keyframe.ofFloat(0.68f, 1.06f),
                Keyframe.ofFloat(1f, 1.0f)
            )
            val scaleYHolder = PropertyValuesHolder.ofKeyframe(
                View.SCALE_Y,
                Keyframe.ofFloat(0f, 0.2f),
                Keyframe.ofFloat(0.68f, 1.06f),
                Keyframe.ofFloat(1f, 1.0f)
            )

            val bloom = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(view, View.TRANSLATION_X, startTx, 0f).apply {
                        interpolator = OvershootInterpolator(1.25f)
                    },
                    ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, startTy, 0f).apply {
                        interpolator = OvershootInterpolator(1.25f)
                    },
                    ObjectAnimator.ofPropertyValuesHolder(view, scaleXHolder, scaleYHolder).apply {
                        interpolator = DecelerateInterpolator(1.1f)
                    },
                    ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f).apply {
                        duration = 140L
                    }
                )
                duration = 280L
                startDelay = index * 20L
            }
            activePetalAnimators.add(bloom)
            bloom.start()
        }
    }

    private fun refreshOpenPetalsState() {
        val skyBlue = Color.parseColor("#38BDF8")
        activePetals.forEach { petal ->
            when (petal.tag) {
                "mode_touch" -> styleIconPetal(petal, currentInputMode == InputMode.TOUCH, currentWorkspaceColor)
                "mode_pad" -> styleIconPetal(petal, currentInputMode == InputMode.TRACKPAD, currentWorkspaceColor)
                "mode_otg" -> styleIconPetal(petal, currentInputMode == InputMode.OTG, currentWorkspaceColor)
                "top_bar" -> styleIconPetal(
                    petal,
                    currentTopBarVisible || currentIsSplit,
                    if (currentIsSplit) skyBlue else currentWorkspaceColor
                )
                "drag_lock" -> styleIconPetal(petal, currentDragLocked, skyBlue)
                "mod_shift" -> styleIconPetal(petal, currentModifiers.shift, skyBlue)
                "mod_ctrl" -> styleIconPetal(petal, currentModifiers.ctrl, skyBlue)
                "mod_alt" -> styleIconPetal(petal, currentModifiers.alt, skyBlue)
            }
        }
    }

    private fun cancelActivePetalAnimations() {
        activePetalAnimators.forEach { it.cancel() }
        activePetalAnimators.clear()
        activePetals.forEach { it.animate().cancel() }
    }

    private class PetalSpec(
        val createView: () -> View
    )

    private fun buildSpecsForPage(page: RadialPage): List<PetalSpec> {
        val skyBlue = Color.parseColor("#38BDF8")
        return when (page) {
            RadialPage.ROOT -> listOf(
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.TouchFinger,
                        contentDesc = "Mode Sentuh",
                        tag = "mode_touch",
                        selected = currentInputMode == InputMode.TOUCH,
                        accent = currentWorkspaceColor
                    ) {
                        onSelectInputMode?.invoke(InputMode.TOUCH)
                        collapse(animate = true)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.TrackpadCross,
                        contentDesc = "Mode X11 Pad",
                        tag = "mode_pad",
                        selected = currentInputMode == InputMode.TRACKPAD,
                        accent = currentWorkspaceColor
                    ) {
                        onSelectInputMode?.invoke(InputMode.TRACKPAD)
                        collapse(animate = true)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.OtgUsbPlug,
                        contentDesc = "Mode OTG",
                        tag = "mode_otg",
                        selected = currentInputMode == InputMode.OTG,
                        accent = currentWorkspaceColor
                    ) {
                        onSelectInputMode?.invoke(InputMode.OTG)
                        collapse(animate = true)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.MenuLines,
                        contentDesc = "Menu Control Center",
                        tag = "drawer",
                        selected = false,
                        accent = null
                    ) {
                        collapse(animate = true)
                        onOpenLeftDrawer?.invoke()
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.TopBarWindow,
                        contentDesc = if (currentTopBarVisible) "Sembunyikan Tab Bar" else "Tampilkan Tab Bar",
                        tag = "top_bar",
                        selected = currentTopBarVisible || currentIsSplit,
                        accent = if (currentIsSplit) skyBlue else currentWorkspaceColor
                    ) {
                        collapse(animate = true)
                        onToggleTopBar?.invoke()
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.MouseIcon,
                        contentDesc = "Alat Mouse",
                        tag = "sub_mouse",
                        selected = false,
                        accent = null
                    ) {
                        switchSubRing(RadialPage.MOUSE_TOOLS)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.CommandKey,
                        contentDesc = "Shortcut & Modifier",
                        tag = "sub_keys",
                        selected = false,
                        accent = null
                    ) {
                        switchSubRing(RadialPage.KEYS)
                    }
                }
            )

            RadialPage.MOUSE_TOOLS -> listOf(
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.DragTarget,
                        contentDesc = if (currentDragLocked) "Lepas Drag Lock" else "Aktifkan Drag Lock",
                        tag = "drag_lock",
                        selected = currentDragLocked,
                        accent = skyBlue
                    ) { v ->
                        onDragLockToggle?.invoke()
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.MouseRightClick,
                        contentDesc = "Klik Kanan",
                        tag = "right_click",
                        selected = false,
                        accent = null
                    ) {
                        collapse(animate = true)
                        onRightClick?.invoke()
                    }
                },
                PetalSpec {
                    ScrollWheelTrackView(context, widthDp = 34f, heightDp = 58f).apply {
                        layoutParams = LayoutParams((34 * dp).roundToInt(), (58 * dp).roundToInt())
                        contentDescription = "Scroll Wheel"
                        onScroll = { hx, vy -> this@RadialLiquidHubView.onScroll?.invoke(hx, vy) }
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.ZoomOut,
                        contentDesc = "Zoom Perkecil",
                        tag = "zoom_out",
                        selected = false,
                        accent = null
                    ) { v ->
                        onZoomCanvas?.invoke(-1.2f)
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.ZoomIn,
                        contentDesc = "Zoom Perbesar",
                        tag = "zoom_in",
                        selected = false,
                        accent = null
                    ) { v ->
                        onZoomCanvas?.invoke(1.2f)
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.BackArrow,
                        contentDesc = "Kembali",
                        tag = "back_root",
                        selected = false,
                        accent = null
                    ) {
                        switchSubRing(RadialPage.ROOT)
                    }
                }
            )

            RadialPage.KEYS -> listOf(
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.ShiftUp,
                        contentDesc = "Shift",
                        tag = "mod_shift",
                        selected = currentModifiers.shift,
                        accent = skyBlue
                    ) { v ->
                        val next = currentModifiers.copy(shift = !currentModifiers.shift)
                        currentModifiers = next
                        styleIconPetal(v, next.shift, skyBlue)
                        LiquidGlassTheme.animateLiquidMorph(v)
                        refreshBubbleVisuals()
                        onModifierToggle?.invoke(next)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.CtrlCaret,
                        contentDesc = "Ctrl",
                        tag = "mod_ctrl",
                        selected = currentModifiers.ctrl,
                        accent = skyBlue
                    ) { v ->
                        val next = currentModifiers.copy(ctrl = !currentModifiers.ctrl)
                        currentModifiers = next
                        styleIconPetal(v, next.ctrl, skyBlue)
                        LiquidGlassTheme.animateLiquidMorph(v)
                        refreshBubbleVisuals()
                        onModifierToggle?.invoke(next)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.AltOpt,
                        contentDesc = "Alt",
                        tag = "mod_alt",
                        selected = currentModifiers.alt,
                        accent = skyBlue
                    ) { v ->
                        val next = currentModifiers.copy(alt = !currentModifiers.alt)
                        currentModifiers = next
                        styleIconPetal(v, next.alt, skyBlue)
                        LiquidGlassTheme.animateLiquidMorph(v)
                        refreshBubbleVisuals()
                        onModifierToggle?.invoke(next)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.Undo,
                        contentDesc = "Undo",
                        tag = "sc_undo",
                        selected = false,
                        accent = null
                    ) { v ->
                        onShortcutAction?.invoke("undo")
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.Redo,
                        contentDesc = "Redo",
                        tag = "sc_redo",
                        selected = false,
                        accent = null
                    ) { v ->
                        onShortcutAction?.invoke("redo")
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.Copy,
                        contentDesc = "Copy",
                        tag = "sc_copy",
                        selected = false,
                        accent = null
                    ) { v ->
                        onShortcutAction?.invoke("copy")
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.Paste,
                        contentDesc = "Paste",
                        tag = "sc_paste",
                        selected = false,
                        accent = null
                    ) { v ->
                        onShortcutAction?.invoke("paste")
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.Delete,
                        contentDesc = "Delete",
                        tag = "sc_del",
                        selected = false,
                        accent = null
                    ) { v ->
                        onShortcutAction?.invoke("delete")
                        LiquidGlassTheme.animateLiquidMorph(v)
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.Keyboard,
                        contentDesc = "Keyboard",
                        tag = "kbd",
                        selected = false,
                        accent = null
                    ) {
                        collapse(animate = true)
                        onToggleKeyboard?.invoke()
                    }
                },
                PetalSpec {
                    createRadialIconPetal(
                        icon = GlassIcon.BackArrow,
                        contentDesc = "Kembali",
                        tag = "back_root",
                        selected = false,
                        accent = null
                    ) {
                        switchSubRing(RadialPage.ROOT)
                    }
                }
            )
        }
    }

    private fun createRadialIconPetal(
        icon: GlassIcon,
        contentDesc: String,
        tag: String,
        selected: Boolean,
        accent: Int?,
        onClick: (View) -> Unit
    ): FrameLayout {
        return FrameLayout(context).apply {
            this.tag = tag
            this.contentDescription = contentDesc
            isClickable = true
            isFocusable = false
            layoutParams = LayoutParams(petalSizePx, petalSizePx)

            val iconPx = (21 * dp).roundToInt()
            addView(
                GlassIconView(context, initialIcon = icon, defaultSizeDp = 21f),
                LayoutParams(iconPx, iconPx, Gravity.CENTER)
            )

            LiquidGlassTheme.applyGlassElevation(this, 12f)
            styleIconPetal(this, selected, accent)
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick(this)
            }
        }
    }

    private fun styleIconPetal(petal: View, selected: Boolean, accent: Int?) {
        val skyBlue = Color.parseColor("#38BDF8")
        petal.background = LiquidGlassTheme.createGlassCircle(
            context = context,
            isSelected = selected,
            accentColor = if (selected) accent ?: skyBlue else null,
            bodyOpacity = if (selected) 0.78f else 0.56f
        )
        if (petal is FrameLayout && petal.childCount > 0) {
            (petal.getChildAt(0) as? GlassIconView)?.iconTint =
                if (selected) Color.WHITE else Color.argb(242, 248, 250, 252)
        }
    }

    private data class PlacedRect(var left: Float, var top: Float, val width: Float, val height: Float)

    /**
     * Computes circular / polar arc coordinates around the center bubble (cx, cy).
     * Automatically adapts sweep direction away from all 4 screen edges & corners
     * and spills gracefully into concentric polar rings when near an edge or tight corner.
     */
    private fun computePolarPetalPositions(
        views: List<View>,
        cx: Float,
        cy: Float,
        screenW: Float,
        screenH: Float
    ): List<PlacedRect> {
        val n = views.size
        if (n == 0) return emptyList()

        val margin = 8f * dp
        val maxPetalW = views.maxOf { it.measuredWidth }.toFloat().coerceAtLeast(petalSizePx.toFloat())
        val maxPetalH = views.maxOf { it.measuredHeight }.toFloat().coerceAtLeast(petalSizePx.toFloat())
        val probeHalfW = maxPetalW * 0.5f
        val probeHalfH = maxPetalH * 0.5f

        val baseRadius = when {
            n <= 6 -> 68f * dp
            n <= 8 -> 72f * dp
            else -> 80f * dp
        }

        // Sample 72 polar angles (every 5 degrees) to find the longest contiguous on-screen arc
        val stepDeg = 5
        val steps = 360 / stepDeg
        val valid = BooleanArray(steps)
        for (i in 0 until steps) {
            val rad = Math.toRadians((i * stepDeg).toDouble())
            val px = cx + baseRadius * cos(rad).toFloat()
            val py = cy + baseRadius * sin(rad).toFloat()
            valid[i] = px - probeHalfW >= margin &&
                px + probeHalfW <= screenW - margin &&
                py - probeHalfH >= margin &&
                py + probeHalfH <= screenH - margin
        }

        val allValid = valid.all { it }
        val (arcStartDeg, arcSpanDeg, isFullCircle) = if (allValid) {
            Triple(-90f, 360f, true)
        } else {
            var bestStartIdx = -1
            var bestLen = 0
            for (start in 0 until steps) {
                if (!valid[start]) continue
                val prev = (start - 1 + steps) % steps
                if (valid[prev]) continue
                var len = 0
                while (len < steps && valid[(start + len) % steps]) {
                    len++
                }
                if (len > bestLen) {
                    bestLen = len
                    bestStartIdx = start
                }
            }

            if (bestStartIdx >= 0 && bestLen >= 6) {
                val validSpan = (bestLen * stepDeg).toFloat()
                val midDeg = bestStartIdx * stepDeg + validSpan * 0.5f
                val spanDeg = validSpan.coerceIn(78f, 300f)
                Triple(midDeg - spanDeg * 0.5f, spanDeg, false)
            } else {
                val toCenterAngle = Math.toDegrees(
                    atan2((screenH * 0.5f - cy).toDouble(), (screenW * 0.5f - cx).toDouble())
                ).toFloat()
                val span = 120f
                Triple(toCenterAngle - span * 0.5f, span, false)
            }
        }

        val maxSize = max(maxPetalW, maxPetalH)
        val minSpacingPx = max(50f * dp, maxSize + 6f * dp)
        val ringStep = 52f * dp

        val placed = ArrayList<PlacedRect>(n)
        var cursor = 0
        var ringIndex = 0

        while (cursor < n) {
            val remaining = n - cursor
            val radius = baseRadius + ringIndex * ringStep
            val arcRad = Math.toRadians(arcSpanDeg.toDouble()).toFloat()
            val arcLength = radius * arcRad
            val rawCapacity = if (ringIndex >= 2) {
                remaining
            } else {
                max(2, floor((arcLength / minSpacingPx).toDouble()).toInt())
            }
            val take = when {
                isFullCircle && ringIndex == 0 && remaining <= 10 -> remaining
                remaining - rawCapacity == 1 && remaining >= 4 -> (remaining + 1) / 2
                else -> min(rawCapacity, remaining)
            }

            val ringSpan = if (isFullCircle && ringIndex == 0 && take == n) 360f else arcSpanDeg
            val staggerOffset = if (ringIndex % 2 == 1 && !isFullCircle && take > 1) {
                (ringSpan / take) * 0.22f
            } else {
                0f
            }

            for (i in 0 until take) {
                val view = views[cursor + i]
                val vw = view.measuredWidth.toFloat().coerceAtLeast(petalSizePx.toFloat())
                val vh = view.measuredHeight.toFloat().coerceAtLeast(petalSizePx.toFloat())

                val angleDeg = if (isFullCircle && take == n) {
                    arcStartDeg + (360f / take) * i
                } else if (take == 1) {
                    arcStartDeg + ringSpan * 0.5f
                } else {
                    val effectiveSpan = (ringSpan - staggerOffset * 2f).coerceAtLeast(35f)
                    arcStartDeg + staggerOffset + effectiveSpan * (i.toFloat() / (take - 1).toFloat())
                }

                val rad = Math.toRadians(angleDeg.toDouble())
                val centerX = cx + radius * cos(rad).toFloat()
                val centerY = cy + radius * sin(rad).toFloat()
                val left = (centerX - vw * 0.5f).coerceIn(margin, (screenW - vw - margin).coerceAtLeast(margin))
                val top = (centerY - vh * 0.5f).coerceIn(margin, (screenH - vh - margin).coerceAtLeast(margin))
                placed.add(PlacedRect(left, top, vw, vh))
            }

            cursor += take
            ringIndex++
        }

        // Overlap-avoidance + center-bubble keepout relaxation pass
        val gap = 6f * dp
        val bubbleKeepoutHalf = bubbleSizePx * 0.5f + 7f * dp
        for (pass in 0 until 6) {
            for (i in 0 until placed.size) {
                val a = placed[i]
                for (j in i + 1 until placed.size) {
                    val b = placed[j]
                    val acx = a.left + a.width * 0.5f
                    val acy = a.top + a.height * 0.5f
                    val bcx = b.left + b.width * 0.5f
                    val bcy = b.top + b.height * 0.5f

                    val reqX = (a.width + b.width) * 0.5f + gap
                    val reqY = (a.height + b.height) * 0.5f + gap
                    val dx = bcx - acx
                    val dy = bcy - acy
                    val ox = reqX - abs(dx)
                    val oy = reqY - abs(dy)
                    if (ox > 0f && oy > 0f) {
                        if (ox < oy) {
                            val dir = if (abs(dx) < 0.5f) (if ((i + j) % 2 == 0) 1f else -1f) else (if (dx >= 0f) 1f else -1f)
                            val push = ox * 0.52f * dir
                            a.left = (a.left - push).coerceIn(margin, (screenW - a.width - margin).coerceAtLeast(margin))
                            b.left = (b.left + push).coerceIn(margin, (screenW - b.width - margin).coerceAtLeast(margin))
                        } else {
                            val dir = if (abs(dy) < 0.5f) (if ((i + j) % 2 == 0) 1f else -1f) else (if (dy >= 0f) 1f else -1f)
                            val push = oy * 0.52f * dir
                            a.top = (a.top - push).coerceIn(margin, (screenH - a.height - margin).coerceAtLeast(margin))
                            b.top = (b.top + push).coerceIn(margin, (screenH - b.height - margin).coerceAtLeast(margin))
                        }
                    }
                }

                // Keep every petal clear of the 48dp center bubble
                val acx0 = a.left + a.width * 0.5f
                val acy0 = a.top + a.height * 0.5f
                val bReqX = a.width * 0.5f + bubbleKeepoutHalf
                val bReqY = a.height * 0.5f + bubbleKeepoutHalf
                val bdx = acx0 - cx
                val bdy = acy0 - cy
                val boxOx = bReqX - abs(bdx)
                val boxOy = bReqY - abs(bdy)
                if (boxOx > 0f && boxOy > 0f) {
                    if (boxOx < boxOy) {
                        val push = boxOx * if (bdx >= 0f) 1f else -1f
                        a.left = (a.left + push).coerceIn(margin, (screenW - a.width - margin).coerceAtLeast(margin))
                    } else {
                        val push = boxOy * if (bdy >= 0f) 1f else -1f
                        a.top = (a.top + push).coerceIn(margin, (screenH - a.height - margin).coerceAtLeast(margin))
                    }
                }
            }
        }

        return placed
    }
}
