package com.canvalite.desktop.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.canvalite.desktop.tabs.ActivePane
import com.canvalite.desktop.tabs.HitPane
import com.canvalite.desktop.tabs.SplitGeometry
import com.canvalite.desktop.tabs.SplitLayoutMath
import com.canvalite.desktop.tabs.SplitOrientation
import com.canvalite.desktop.webview.CanvaWebView
import kotlin.math.roundToInt

class SplitWorkspaceLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var splitOrientationPreference: SplitOrientation = SplitOrientation.AUTO
        set(value) {
            field = value
            requestLayout()
        }

    var splitRatio: Float = 0.5f
        private set

    var activePane: ActivePane = ActivePane.PRIMARY
        set(value) {
            field = value
            updateFocusBorders()
        }

    var onActivePaneChanged: ((ActivePane) -> Unit)? = null

    private var primaryWebView: CanvaWebView? = null
    private var secondaryWebView: CanvaWebView? = null
    private var isSplitActive: Boolean = false

    private val primaryContainer = FrameLayout(context)
    private val secondaryContainer = FrameLayout(context)
    private val primaryBorderOverlay = View(context)
    private val secondaryBorderOverlay = View(context)
    private val dividerView = FrameLayout(context)
    private val dividerHandle = View(context)

    private val dividerThicknessPx = (10 * resources.displayMetrics.density).roundToInt()
    private var lastGeometry: SplitGeometry? = null

    init {
        setBackgroundColor(Color.parseColor("#0B1220"))

        primaryBorderOverlay.isClickable = false
        primaryBorderOverlay.isFocusable = false
        secondaryBorderOverlay.isClickable = false
        secondaryBorderOverlay.isFocusable = false

        dividerView.setBackgroundColor(Color.parseColor("#1E293B"))
        dividerHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * resources.displayMetrics.density
            setColor(Color.parseColor("#64748B"))
        }
        dividerView.addView(
            dividerHandle,
            LayoutParams(
                (4 * resources.displayMetrics.density).roundToInt(),
                (40 * resources.displayMetrics.density).roundToInt(),
                Gravity.CENTER
            )
        )

        setupDividerDrag()

        addView(primaryContainer)
        addView(primaryBorderOverlay)
        addView(secondaryContainer)
        addView(secondaryBorderOverlay)
        addView(dividerView)

        secondaryContainer.visibility = GONE
        secondaryBorderOverlay.visibility = GONE
        dividerView.visibility = GONE
        updateFocusBorders()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDividerDrag() {
        dividerView.setOnTouchListener { _, event ->
            val geom = lastGeometry ?: return@setOnTouchListener false
            if (!isSplitActive) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val parentLoc = IntArray(2)
                    getLocationOnScreen(parentLoc)
                    val relX = event.rawX - parentLoc[0]
                    val relY = event.rawY - parentLoc[1]
                    val ratio = if (geom.orientation == SplitOrientation.HORIZONTAL) {
                        relX / width.coerceAtLeast(1).toFloat()
                    } else {
                        relY / height.coerceAtLeast(1).toFloat()
                    }
                    splitRatio = ratio.coerceIn(SplitLayoutMath.MIN_RATIO, SplitLayoutMath.MAX_RATIO)
                    requestLayout()
                    true
                }
                else -> false
            }
        }
    }

    fun bindPanes(primary: CanvaWebView, secondary: CanvaWebView?) {
        val nextSplit = secondary != null && secondary !== primary
        if (primaryWebView !== primary) {
            primaryContainer.removeAllViews()
            (primary.parent as? ViewGroup)?.removeView(primary)
            primaryContainer.addView(
                primary,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
            primaryWebView = primary
        }

        if (nextSplit && secondary != null) {
            if (secondaryWebView !== secondary) {
                secondaryContainer.removeAllViews()
                (secondary.parent as? ViewGroup)?.removeView(secondary)
                secondaryContainer.addView(
                    secondary,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                )
                secondaryWebView = secondary
            }
            secondaryContainer.visibility = VISIBLE
            secondaryBorderOverlay.visibility = VISIBLE
            dividerView.visibility = VISIBLE
        } else {
            secondaryContainer.removeAllViews()
            secondaryWebView = null
            secondaryContainer.visibility = GONE
            secondaryBorderOverlay.visibility = GONE
            dividerView.visibility = GONE
        }

        isSplitActive = nextSplit
        updateFocusBorders()
        requestLayout()
    }

    private fun updateFocusBorders() {
        val strokePx = (2 * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        if (!isSplitActive) {
            primaryBorderOverlay.background = null
            secondaryBorderOverlay.background = null
            return
        }
        primaryBorderOverlay.background = if (activePane == ActivePane.PRIMARY) {
            GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(strokePx, Color.parseColor("#38BDF8"))
            }
        } else {
            null
        }
        secondaryBorderOverlay.background = if (activePane == ActivePane.SECONDARY) {
            GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(strokePx, Color.parseColor("#38BDF8"))
            }
        } else {
            null
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isSplitActive && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val geom = lastGeometry
            if (geom != null) {
                val hit = SplitLayoutMath.hitTest(geom, ev.x, ev.y)
                if (hit.pane == HitPane.PRIMARY && activePane != ActivePane.PRIMARY) {
                    activePane = ActivePane.PRIMARY
                    onActivePaneChanged?.invoke(ActivePane.PRIMARY)
                } else if (hit.pane == HitPane.SECONDARY && activePane != ActivePane.SECONDARY) {
                    activePane = ActivePane.SECONDARY
                    onActivePaneChanged?.invoke(ActivePane.SECONDARY)
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    data class PaneTarget(
        val pane: ActivePane,
        val webView: CanvaWebView,
        val localPoint: PointF
    )

    fun resolvePaneAt(workspaceX: Float, workspaceY: Float): PaneTarget? {
        val geom = lastGeometry ?: return primaryWebView?.let {
            PaneTarget(ActivePane.PRIMARY, it, PointF(workspaceX, workspaceY))
        }
        val hit = SplitLayoutMath.hitTest(geom, workspaceX, workspaceY)
        return when (hit.pane) {
            HitPane.PRIMARY -> primaryWebView?.let {
                PaneTarget(ActivePane.PRIMARY, it, PointF(hit.localX, hit.localY))
            }
            HitPane.SECONDARY -> secondaryWebView?.let {
                PaneTarget(ActivePane.SECONDARY, it, PointF(hit.localX, hit.localY))
            }
            HitPane.NONE -> primaryWebView?.let {
                PaneTarget(ActivePane.PRIMARY, it, PointF(workspaceX, workspaceY))
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)

        val geom = SplitLayoutMath.computeGeometry(
            totalWidth = w.toFloat(),
            totalHeight = h.toFloat(),
            isSplitActive = isSplitActive,
            preference = splitOrientationPreference,
            splitRatio = splitRatio,
            dividerThickness = dividerThicknessPx.toFloat()
        )
        lastGeometry = geom

        val pW = geom.primaryRect.width.roundToInt()
        val pH = geom.primaryRect.height.roundToInt()
        primaryContainer.measure(
            MeasureSpec.makeMeasureSpec(pW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(pH, MeasureSpec.EXACTLY)
        )
        primaryBorderOverlay.measure(
            MeasureSpec.makeMeasureSpec(pW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(pH, MeasureSpec.EXACTLY)
        )

        val dRect = geom.dividerRect
        val sRect = geom.secondaryRect
        if (isSplitActive && dRect != null && sRect != null) {
            val dW = dRect.width.roundToInt()
            val dH = dRect.height.roundToInt()
            val handleLp = dividerHandle.layoutParams as LayoutParams
            val dp = resources.displayMetrics.density
            if (geom.orientation == SplitOrientation.HORIZONTAL) {
                handleLp.width = (4 * dp).roundToInt()
                handleLp.height = (44 * dp).roundToInt()
            } else {
                handleLp.width = (44 * dp).roundToInt()
                handleLp.height = (4 * dp).roundToInt()
            }
            dividerHandle.layoutParams = handleLp
            dividerView.measure(
                MeasureSpec.makeMeasureSpec(dW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(dH, MeasureSpec.EXACTLY)
            )

            val sW = sRect.width.roundToInt()
            val sH = sRect.height.roundToInt()
            secondaryContainer.measure(
                MeasureSpec.makeMeasureSpec(sW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(sH, MeasureSpec.EXACTLY)
            )
            secondaryBorderOverlay.measure(
                MeasureSpec.makeMeasureSpec(sW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(sH, MeasureSpec.EXACTLY)
            )
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val geom = lastGeometry ?: return
        primaryContainer.layout(
            geom.primaryRect.left.roundToInt(),
            geom.primaryRect.top.roundToInt(),
            geom.primaryRect.right.roundToInt(),
            geom.primaryRect.bottom.roundToInt()
        )
        primaryBorderOverlay.layout(
            geom.primaryRect.left.roundToInt(),
            geom.primaryRect.top.roundToInt(),
            geom.primaryRect.right.roundToInt(),
            geom.primaryRect.bottom.roundToInt()
        )

        val dRect = geom.dividerRect
        val sRect = geom.secondaryRect
        if (isSplitActive && dRect != null && sRect != null) {
            dividerView.layout(
                dRect.left.roundToInt(),
                dRect.top.roundToInt(),
                dRect.right.roundToInt(),
                dRect.bottom.roundToInt()
            )
            secondaryContainer.layout(
                sRect.left.roundToInt(),
                sRect.top.roundToInt(),
                sRect.right.roundToInt(),
                sRect.bottom.roundToInt()
            )
            secondaryBorderOverlay.layout(
                sRect.left.roundToInt(),
                sRect.top.roundToInt(),
                sRect.right.roundToInt(),
                sRect.bottom.roundToInt()
            )
        }
    }
}
