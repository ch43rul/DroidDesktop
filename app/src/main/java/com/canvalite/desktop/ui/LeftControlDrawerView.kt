package com.canvalite.desktop.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.canvalite.desktop.config.CanvaConfig
import com.canvalite.desktop.config.PrefsStore
import com.canvalite.desktop.config.ScreenOrientationLock
import com.canvalite.desktop.mouse.InputMode
import com.canvalite.desktop.tabs.SplitOrientation
import com.canvalite.desktop.tabs.WorkspaceItem
import com.canvalite.desktop.tabs.WorkspaceKind
import com.canvalite.desktop.webview.CanvaWebView
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Slide-left Apple Liquid Glass Control Center Drawer.
 * Never conflicts with vertical scrolling; closes cleanly via backdrop tap, X button, Back, or left horizontal swipe.
 */
class LeftControlDrawerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    enum class ZoomAction {
        AUTO_FIT,
        ZOOM_IN,
        ZOOM_OUT,
        SCALE_75,
        SCALE_100,
        SCALE_125
    }

    interface Callbacks {
        fun onDrawerVisibilityChanged(open: Boolean)
        fun onSelectInputMode(mode: InputMode)
        fun onToggleMiniMousePill(show: Boolean)
        fun onNavBack()
        fun onNavForward()
        fun onNavReload()
        fun onNavigateUrl(url: String)
        fun onToggleTabStrip()
        fun onNewTab()
        fun onToggleSplit()
        fun onSwapSplit()
        fun onDesktopWidthSelected(widthPx: Int)
        fun onZoomAction(action: ZoomAction)
        fun onOrientationChanged(lock: ScreenOrientationLock)
        fun onSplitOrientationChanged(pref: SplitOrientation)
        fun onPadConfigChanged()
        fun onResetPositions()
        fun onClearCache()
        fun onSelectWorkspace(workspaceId: Long) {}
        fun onCloseWorkspace(workspaceId: Long) {}
        fun onCreateWorkspace(kind: WorkspaceKind, openWithSplit: Boolean = false) {}
    }

    var callbacks: Callbacks? = null

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val scrimView = View(context)
    private val drawerPanel = LinearLayout(context)
    private val contentRoot = LinearLayout(context)

    private var prefsRef: PrefsStore? = null
    private var isSplitActiveRef: Boolean = false
    private var tabsVisibleRef: Boolean = false
    private var currentModeRef: InputMode = InputMode.TRACKPAD
    private var workspacesRef: List<WorkspaceItem<CanvaWebView>> = emptyList()
    private var activeWorkspaceIdRef: Long = -1L

    var isOpen: Boolean = false
        private set

    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var horizontalSwiping = false

    init {
        visibility = GONE

        scrimView.setBackgroundColor(Color.argb(95, 6, 10, 18))
        scrimView.alpha = 0f
        scrimView.setOnClickListener { close() }

        drawerPanel.orientation = LinearLayout.VERTICAL
        LiquidGlassTheme.applyGlassElevation(drawerPanel, 24f)

        val scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        contentRoot.orientation = LinearLayout.VERTICAL
        contentRoot.setPadding(
            (14 * dp).roundToInt(),
            (14 * dp).roundToInt(),
            (14 * dp).roundToInt(),
            (22 * dp).roundToInt()
        )
        scrollView.addView(contentRoot)
        drawerPanel.addView(
            scrollView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )

        addView(scrimView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(drawerPanel, LayoutParams((316 * dp).roundToInt(), LayoutParams.MATCH_PARENT, Gravity.START))
    }

    fun bindState(
        prefs: PrefsStore,
        currentMode: InputMode,
        isSplitActive: Boolean,
        tabsVisible: Boolean,
        workspaces: List<WorkspaceItem<CanvaWebView>> = workspacesRef,
        activeWorkspaceId: Long = activeWorkspaceIdRef
    ) {
        prefsRef = prefs
        currentModeRef = currentMode
        isSplitActiveRef = isSplitActive
        tabsVisibleRef = tabsVisible
        workspacesRef = workspaces
        activeWorkspaceIdRef = activeWorkspaceId
        rebuildContent()
    }

    fun open(
        prefs: PrefsStore,
        currentMode: InputMode,
        isSplitActive: Boolean,
        tabsVisible: Boolean,
        workspaces: List<WorkspaceItem<CanvaWebView>> = workspacesRef,
        activeWorkspaceId: Long = activeWorkspaceIdRef
    ) {
        bindState(prefs, currentMode, isSplitActive, tabsVisible, workspaces, activeWorkspaceId)

        val maxW = if (width > 0) (width * 0.84f).roundToInt() else (resources.displayMetrics.widthPixels * 0.84f).roundToInt()
        val drawerW = min((318 * dp).roundToInt(), maxW).coerceAtLeast((250 * dp).roundToInt())
        drawerPanel.layoutParams = (drawerPanel.layoutParams as LayoutParams).apply {
            width = drawerW
            topMargin = (8 * dp).roundToInt()
            bottomMargin = (8 * dp).roundToInt()
            marginStart = (8 * dp).roundToInt()
        }
        drawerPanel.background = LiquidGlassTheme.createGlassSurface(
            context,
            cornerRadiusDp = 26f,
            bodyOpacity = (prefs.glassOpacity + 0.14f).coerceAtMost(0.92f)
        )

        visibility = VISIBLE
        isOpen = true
        callbacks?.onDrawerVisibilityChanged(true)

        drawerPanel.translationX = -drawerW.toFloat() - 24f * dp
        scrimView.alpha = 0f
        drawerPanel.animate()
            .translationX(0f)
            .setDuration(260)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .start()
        scrimView.animate()
            .alpha(1f)
            .setDuration(240)
            .start()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        val targetX = -drawerPanel.width.toFloat().coerceAtLeast(320f * dp) - 24f * dp
        callbacks?.onDrawerVisibilityChanged(false)
        scrimView.animate().alpha(0f).setDuration(200).start()
        drawerPanel.animate()
            .translationX(targetX)
            .setDuration(220)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .withEndAction {
                visibility = GONE
            }
            .start()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeStartX = ev.rawX
                swipeStartY = ev.rawY
                horizontalSwiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - swipeStartX
                val dy = ev.rawY - swipeStartY
                // Only intercept deliberate left swipe (never interfere with vertical ScrollView scrolling!)
                if (dx < -touchSlop * 1.4f && abs(dx) > abs(dy) * 1.6f) {
                    horizontalSwiping = true
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isOpen) return false
        if (horizontalSwiping) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - swipeStartX).coerceAtMost(0f)
                    drawerPanel.translationX = dx
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - swipeStartX
                    horizontalSwiping = false
                    if (dx < -drawerPanel.width * 0.28f) {
                        close()
                    } else {
                        drawerPanel.animate().translationX(0f).setDuration(160).start()
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun rebuildContent() {
        val prefs = prefsRef ?: return
        contentRoot.removeAllViews()

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((2 * dp).roundToInt(), 0, 0, (12 * dp).roundToInt())
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "CanvaLite Studio"
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(context).apply {
            text = "Desktop Control Center · Geser kiri untuk tutup"
            textSize = 11f
            setTextColor(Color.argb(175, 203, 213, 225))
        })
        val closeBtn = createChip("✕", false) { close() }
        header.addView(titleCol)
        header.addView(closeBtn)
        contentRoot.addView(header)

        // 0. Prominent Workspaces Manager Card
        val workspaceCard = createGlassSection("Workspaces Manager")
        if (workspacesRef.isEmpty()) {
            workspaceCard.addView(createWorkspaceRow(
                icon = "🎨",
                title = "Canva Studio",
                subtitle = "Workspace aktif",
                selected = true,
                accentColor = Color.parseColor("#7D2AE8"),
                canClose = false,
                onSelect = { close() },
                onClose = {}
            ))
        } else {
            val canClose = workspacesRef.size > 1
            for ((idx, ws) in workspacesRef.withIndex()) {
                val groupNum = idx + 1
                val isSelected = ws.id == activeWorkspaceIdRef
                val isCanva = ws.kind == WorkspaceKind.CANVA_STUDIO
                val icon = if (isCanva) "🎨" else "🌐"
                val kindLabel = if (isCanva) "Canva Studio" else "Desktop Browser"
                val tabCount = ws.tabManager.tabs.size
                val splitTag = if (ws.tabManager.isSplitActive) " · Split" else ""
                val accent = if (isCanva) Color.parseColor("#7D2AE8") else Color.parseColor("#38BDF8")

                workspaceCard.addView(createWorkspaceRow(
                    icon = icon,
                    title = ws.name.ifBlank { kindLabel },
                    subtitle = "$groupNum · $kindLabel · $tabCount tab$splitTag",
                    selected = isSelected,
                    accentColor = accent,
                    canClose = canClose,
                    onSelect = {
                        callbacks?.onSelectWorkspace(ws.id)
                        close()
                    },
                    onClose = {
                        workspacesRef = workspacesRef.filterNot { it.id == ws.id }
                        if (activeWorkspaceIdRef == ws.id) {
                            activeWorkspaceIdRef = workspacesRef.firstOrNull()?.id ?: -1L
                        }
                        rebuildContent()
                        callbacks?.onCloseWorkspace(ws.id)
                    }
                ))
            }
        }
        workspaceCard.addView(createChipRow(listOf(
            Chip("+ Canva Split", false) {
                callbacks?.onCreateWorkspace(WorkspaceKind.CANVA_STUDIO, openWithSplit = true)
                close()
            },
            Chip("+ Browser Desktop", false) {
                callbacks?.onCreateWorkspace(WorkspaceKind.DESKTOP_BROWSER, openWithSplit = false)
                close()
            }
        )))
        contentRoot.addView(workspaceCard)

        // 1. Browser Quick Nav
        val navCard = createGlassSection("Navigasi Cepat")
        navCard.addView(createChipRow(listOf(
            Chip("◀", false) { callbacks?.onNavBack(); close() },
            Chip("▶", false) { callbacks?.onNavForward(); close() },
            Chip("↻", false) { callbacks?.onNavReload(); close() },
            Chip("⌂ Canva", false) { callbacks?.onNavigateUrl(CanvaConfig.TARGET_URL); close() },
            Chip("📁 Proyek", false) { callbacks?.onNavigateUrl(CanvaConfig.PROJECTS_URL); close() },
            Chip("🌐 Google", false) { callbacks?.onNavigateUrl(CanvaConfig.DEFAULT_BROWSER_URL); close() }
        )))
        contentRoot.addView(navCard)

        // 2. X11 Pad, Sentuh & OTG Desktop Input Mode
        val inputCard = createGlassSection("Mode Input (Sentuh · X11 Pad · OTG)")
        inputCard.addView(createChipRow(listOf(
            Chip("Sentuh", currentModeRef == InputMode.TOUCH) {
                callbacks?.onSelectInputMode(InputMode.TOUCH)
                currentModeRef = InputMode.TOUCH
                rebuildContent()
            },
            Chip("X11 Pad", currentModeRef == InputMode.TRACKPAD) {
                callbacks?.onSelectInputMode(InputMode.TRACKPAD)
                currentModeRef = InputMode.TRACKPAD
                rebuildContent()
            },
            Chip("OTG", currentModeRef == InputMode.OTG) {
                callbacks?.onSelectInputMode(InputMode.OTG)
                currentModeRef = InputMode.OTG
                rebuildContent()
            }
        )))
        inputCard.addView(TextView(context).apply {
            text = "• X11 Pad: Geser 1 jari = kursor · Tap = klik kiri · Tap+Geser = Select-Drag · Tahan 1dtk / Tap 2 jari = Klik Kanan · 2 jari = Scroll / Cubit Zoom\n" +
                "• Pill Mouse: Bar Kanan | Kiri (Tahan = Drag) | ✕ dengan scroll L vertikal adaptif di sisi atas/bawah sesuai posisi layar\n" +
                "• OTG: Mouse USB/Bluetooth fisik (klik tahan-geser, klik kanan, scroll wheel, Back/Forward) & keyboard laptop (Ctrl+±/0 zoom, Ctrl+W, F5)"
            textSize = 10.5f
            setTextColor(Color.argb(178, 203, 213, 225))
            setPadding(0, (6 * dp).roundToInt(), 0, (6 * dp).roundToInt())
        })
        inputCard.addView(createChipRow(listOf(
            Chip(if (prefs.showMiniMousePill) "Pill Mouse Mini: Tampil" else "Pill Mouse Mini: Sembunyi", prefs.showMiniMousePill) {
                val next = !prefs.showMiniMousePill
                prefs.showMiniMousePill = next
                callbacks?.onToggleMiniMousePill(next)
                rebuildContent()
            }
        )))
        contentRoot.addView(inputCard)

        // 3. Multi-Tab & Split View
        val tabCard = createGlassSection("Multi-Tab & Split View")
        val tabBtns = buildList {
            add(Chip(if (tabsVisibleRef) "Sembunyikan Tab" else "Tampilkan Tab", tabsVisibleRef) {
                callbacks?.onToggleTabStrip()
                tabsVisibleRef = !tabsVisibleRef
                rebuildContent()
            })
            add(Chip("+ Tab Baru", false) { callbacks?.onNewTab(); close() })
            add(Chip(if (isSplitActiveRef) "Tutup Split" else "Aktifkan Split", isSplitActiveRef) {
                callbacks?.onToggleSplit(); close()
            })
            if (isSplitActiveRef) {
                add(Chip("⇄ Tukar Panel", false) { callbacks?.onSwapSplit() })
            }
        }
        tabCard.addView(createChipRow(tabBtns))
        tabCard.addView(createSubLabel("Arah Split"))
        tabCard.addView(createChipRow(listOf(
            Chip("Auto", prefs.splitOrientation == SplitOrientation.AUTO) {
                prefs.splitOrientation = SplitOrientation.AUTO
                callbacks?.onSplitOrientationChanged(SplitOrientation.AUTO)
                rebuildContent()
            },
            Chip("Kiri | Kanan", prefs.splitOrientation == SplitOrientation.HORIZONTAL) {
                prefs.splitOrientation = SplitOrientation.HORIZONTAL
                callbacks?.onSplitOrientationChanged(SplitOrientation.HORIZONTAL)
                rebuildContent()
            },
            Chip("Atas / Bawah", prefs.splitOrientation == SplitOrientation.VERTICAL) {
                prefs.splitOrientation = SplitOrientation.VERTICAL
                callbacks?.onSplitOrientationChanged(SplitOrientation.VERTICAL)
                rebuildContent()
            }
        )))
        contentRoot.addView(tabCard)

        // 4. Desktop Resolution, Zoom & Orientation
        val displayCard = createGlassSection("Layar Desktop & Zoom")
        displayCard.addView(createSubLabel("Resolusi Lebar Desktop"))
        displayCard.addView(createChipRow(
            CanvaConfig.DESKTOP_WIDTH_PRESETS.map { wPx ->
                Chip("${wPx}px", prefs.desktopWidthPx == wPx) {
                    prefs.desktopWidthPx = wPx
                    callbacks?.onDesktopWidthSelected(wPx)
                    rebuildContent()
                }
            }
        ))
        displayCard.addView(createSubLabel("Zoom Tampilan"))
        displayCard.addView(createChipRow(listOf(
            Chip("Auto-Fit", false) { callbacks?.onZoomAction(ZoomAction.AUTO_FIT) },
            Chip("−", false) { callbacks?.onZoomAction(ZoomAction.ZOOM_OUT) },
            Chip("+", false) { callbacks?.onZoomAction(ZoomAction.ZOOM_IN) },
            Chip("75%", false) { callbacks?.onZoomAction(ZoomAction.SCALE_75) },
            Chip("100%", false) { callbacks?.onZoomAction(ZoomAction.SCALE_100) },
            Chip("125%", false) { callbacks?.onZoomAction(ZoomAction.SCALE_125) }
        )))
        displayCard.addView(createSubLabel("Orientasi"))
        displayCard.addView(createChipRow(
            ScreenOrientationLock.entries.map { lock ->
                Chip(lock.label, prefs.orientationLock == lock) {
                    prefs.orientationLock = lock
                    callbacks?.onOrientationChanged(lock)
                    rebuildContent()
                }
            }
        ))
        contentRoot.addView(displayCard)

        // 5. Sensitivity & Glass Appearance
        val glassCard = createGlassSection("Kalibrasi & Kaca")
        val sensLabel = createSubLabel("Sensitivitas Kursor: ${String.format("%.2fx", prefs.cursorSensitivity)}")
        glassCard.addView(sensLabel)
        glassCard.addView(SeekBar(context).apply {
            max = 200
            progress = ((prefs.cursorSensitivity - 0.5f) * 100f).roundToInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        prefs.cursorSensitivity = 0.5f + (progress / 100f)
                        sensLabel.text = "Sensitivitas Kursor: ${String.format("%.2fx", prefs.cursorSensitivity)}"
                        callbacks?.onPadConfigChanged()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        })

        val alphaLabel = createSubLabel("Opasitas Liquid Glass: ${(prefs.glassOpacity * 100).roundToInt()}%")
        glassCard.addView(alphaLabel)
        glassCard.addView(SeekBar(context).apply {
            max = 71
            progress = ((prefs.glassOpacity - 0.25f) * 100f).roundToInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        prefs.glassOpacity = 0.25f + (progress / 100f)
                        alphaLabel.text = "Opasitas Liquid Glass: ${(prefs.glassOpacity * 100).roundToInt()}%"
                        drawerPanel.background = LiquidGlassTheme.createGlassSurface(
                            context,
                            cornerRadiusDp = 26f,
                            bodyOpacity = (prefs.glassOpacity + 0.14f).coerceAtMost(0.92f)
                        )
                        callbacks?.onPadConfigChanged()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        })

        glassCard.addView(createChipRow(listOf(
            Chip("Reset Posisi", false) { callbacks?.onResetPositions(); close() },
            Chip("Bersihkan Cache", false) { callbacks?.onClearCache(); close() }
        )))
        contentRoot.addView(glassCard)
    }

    private fun createWorkspaceRow(
        icon: String,
        title: String,
        subtitle: String,
        selected: Boolean,
        accentColor: Int,
        canClose: Boolean,
        onSelect: () -> Unit,
        onClose: () -> Unit
    ): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = LiquidGlassTheme.createGlassPill(
                context = context,
                cornerRadiusDp = 16f,
                isSelected = selected,
                accentColor = if (selected) accentColor else null
            )
            setPadding((10 * dp).roundToInt(), (7 * dp).roundToInt(), (8 * dp).roundToInt(), (7 * dp).roundToInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * dp).roundToInt()
            }
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                LiquidGlassTheme.animateLiquidMorph(this)
                onSelect()
            }

            addView(TextView(context).apply {
                text = icon
                textSize = 15f
                setPadding(0, 0, (8 * dp).roundToInt(), 0)
            })

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(context).apply {
                text = title
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.WHITE)
            })
            col.addView(TextView(context).apply {
                text = subtitle
                textSize = 10f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.argb(190, 226, 232, 240))
            })
            addView(col)

            if (canClose) {
                addView(TextView(context).apply {
                    text = "×"
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(Color.argb(220, 226, 232, 240))
                    background = LiquidGlassTheme.createGlassPill(context, cornerRadiusDp = 999f, isSelected = false)
                    setPadding((8 * dp).roundToInt(), (3 * dp).roundToInt(), (8 * dp).roundToInt(), (3 * dp).roundToInt())
                    LiquidGlassTheme.attachLiquidJellyPress(this)
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onClose()
                    }
                })
            }
        }
    }

    private data class Chip(val label: String, val selected: Boolean, val onClick: () -> Unit)

    private fun createGlassSection(title: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = LiquidGlassTheme.createGlassSurface(context, cornerRadiusDp = 18f, bodyOpacity = 0.36f)
            setPadding((11 * dp).roundToInt(), (9 * dp).roundToInt(), (11 * dp).roundToInt(), (11 * dp).roundToInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (9 * dp).roundToInt()
            }
            addView(TextView(context).apply {
                text = title
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, (6 * dp).roundToInt())
            })
        }
    }

    private fun createSubLabel(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = 11f
            setTextColor(Color.argb(185, 203, 213, 225))
            setPadding(0, (7 * dp).roundToInt(), 0, (4 * dp).roundToInt())
        }
    }

    private fun createChipRow(options: List<Chip>): HorizontalScrollView {
        val wrapRow = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for (opt in options) {
            inner.addView(createChip(opt.label, opt.selected, opt.onClick))
        }
        wrapRow.addView(inner)
        return wrapRow
    }

    private fun createChip(label: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = LiquidGlassTheme.createGlassPill(
                context,
                cornerRadiusDp = 999f,
                isSelected = selected,
                accentColor = if (selected) Color.parseColor("#38BDF8") else null
            )
            setPadding((11 * dp).roundToInt(), (6 * dp).roundToInt(), (11 * dp).roundToInt(), (6 * dp).roundToInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (5 * dp).roundToInt()
            }
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }
}
