package com.canvalite.desktop.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.canvalite.desktop.config.CanvaConfig
import com.canvalite.desktop.tabs.ActivePane
import com.canvalite.desktop.tabs.TabItem
import com.canvalite.desktop.tabs.WorkspaceItem
import com.canvalite.desktop.tabs.WorkspaceKind
import com.canvalite.desktop.webview.CanvaWebView
import kotlin.math.roundToInt

/**
 * Minimalist slim single-row Apple Liquid Glass header strip (~40dp tall, 12dp subtle radius).
 * Designed to sit inside a LinearLayout ABOVE workspaceHost so it never overlaps WebView content.
 *
 * Single horizontal scrollable row + pinned right [▲] collapse button:
 * - [☰] drawer trigger
 * - Numbered workspace group chips (1, 2, 3... with 🎨 / 🌐 icons and >=2 tab count badges)
 * - Active workspace tab pills (Tab ×, +, Split, ⇄) or sleek collapsed group summary pill
 * - Inline URL/Search pill + Go (when DESKTOP_BROWSER workspace is active)
 */
class CollapsibleTabStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    var onSelectTab: ((Long) -> Unit)? = null
    var onCloseTab: ((Long) -> Unit)? = null
    var onSendToSplit: ((Long) -> Unit)? = null
    var onNewTab: (() -> Unit)? = null
    var onToggleSplit: (() -> Unit)? = null
    var onSwapSplit: (() -> Unit)? = null
    var onHideStrip: (() -> Unit)? = null
    var onOpenDrawer: (() -> Unit)? = null

    var onSelectWorkspace: ((Long) -> Unit)? = null
    var onCloseWorkspace: ((Long) -> Unit)? = null
    var onCreateWorkspace: ((WorkspaceKind) -> Unit)? = null
    var onNavigateUrl: ((String) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val stripHeightPx = (40 * dp).roundToInt()
    private val chipHeightPx = (28 * dp).roundToInt()

    private val islandContainer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = false
    }

    private val mainScrollView = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    private val scrollRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val workspacesContainer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val tabsContainer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val actionsContainer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val browserSection = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
    }

    private val urlInput: EditText
    private val btnSplitToggle: TextView
    private val btnSwapSplit: TextView

    private val collapsedGroupIds = mutableSetOf<Long>()
    private var activeWorkspaceKind: WorkspaceKind = WorkspaceKind.CANVA_STUDIO
    private var activeWorkspaceId: Long = -1L
    private var renderedWorkspaces: List<WorkspaceItem<CanvaWebView>> = emptyList()
    private var showNewWorkspaceOptions: Boolean = false
    private var lastSyncedUrl: String? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.TRANSPARENT)
        setPadding(0, 0, 0, 0)

        islandContainer.background = LiquidGlassTheme.createGlassSurface(
            context = context,
            cornerRadiusDp = 12f,
            bodyOpacity = 0.86f
        )
        LiquidGlassTheme.applyGlassElevation(islandContainer, 10f)
        islandContainer.setPadding(
            (6 * dp).roundToInt(),
            (4 * dp).roundToInt(),
            (6 * dp).roundToInt(),
            (4 * dp).roundToInt()
        )

        // 1. Tiny [☰] drawer trigger
        val btnDrawer = createIconChip(GlassIcon.MenuLines, "Control Center") {
            onOpenDrawer?.invoke()
        }
        scrollRow.addView(btnDrawer)
        scrollRow.addView(createSlimDivider())

        // 2. Numbered workspace group chips
        scrollRow.addView(workspacesContainer)
        scrollRow.addView(createSlimDivider())

        // 3. Slim tab pills + (+, Split, ⇄)
        scrollRow.addView(tabsContainer)

        val btnNew = createActionChip("+") { onNewTab?.invoke() }
        btnSplitToggle = createActionChip("Split", minWidthDp = 44f) { onToggleSplit?.invoke() }
        btnSwapSplit = createActionChip("⇄") { onSwapSplit?.invoke() }
        actionsContainer.addView(btnNew)
        actionsContainer.addView(btnSplitToggle)
        actionsContainer.addView(btnSwapSplit)
        scrollRow.addView(actionsContainer)

        // 4. Compact inline URL/Search pill + Go (shown only in DESKTOP_BROWSER workspace)
        browserSection.addView(createSlimDivider())
        urlInput = EditText(context).apply {
            hint = "URL / Cari..."
            textSize = 11f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.argb(150, 203, 213, 225))
            isSingleLine = true
            maxLines = 1
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            minWidth = (135 * dp).roundToInt()
            maxWidth = (220 * dp).roundToInt()
            minHeight = 0
            minimumHeight = 0
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSelectAllOnFocus(true)
            background = LiquidGlassTheme.createRecessedGlassTrack(context, cornerRadiusDp = 999f)
            setPadding((10 * dp).roundToInt(), 0, (10 * dp).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                marginEnd = (4 * dp).roundToInt()
            }
            setOnEditorActionListener { _, actionId, event ->
                val isEnter = event != null &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    isEnter
                ) {
                    submitAddressInput()
                    true
                } else {
                    false
                }
            }
        }
        val btnGo = createActionChip("Go", marginStartDp = 0f, minWidthDp = 32f) { submitAddressInput() }
        browserSection.addView(urlInput)
        browserSection.addView(btnGo)
        scrollRow.addView(browserSection)

        mainScrollView.addView(scrollRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        islandContainer.addView(mainScrollView, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // Fixed right [▲] hide toggle
        val btnHide = createIconChip(GlassIcon.CollapseUp, "Sembunyikan Bar", marginStartDp = 5f) {
            onHideStrip?.invoke()
        }
        islandContainer.addView(btnHide)

        addView(islandContainer, LayoutParams(LayoutParams.MATCH_PARENT, stripHeightPx))
        renderWorkspaceChips()
    }

    fun setIslandVisible(visible: Boolean, animate: Boolean = true) {
        islandContainer.animate().cancel()
        if (visible) {
            val wasGone = visibility != VISIBLE
            visibility = VISIBLE
            if (animate && wasGone) {
                islandContainer.alpha = 0f
                islandContainer.translationY = -16f * dp
                islandContainer.scaleX = 0.98f
                islandContainer.scaleY = 0.92f
                (islandContainer.background as? LiquidGlassDrawable)?.triggerLiquidPulse(1.05f)
                islandContainer.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(1.15f))
                    .start()
            } else {
                islandContainer.alpha = 1f
                islandContainer.translationY = 0f
                islandContainer.scaleX = 1f
                islandContainer.scaleY = 1f
            }
        } else {
            if (urlInput.hasFocus()) {
                urlInput.clearFocus()
                hideSoftKeyboard()
            }
            if (visibility == GONE) return
            if (animate) {
                islandContainer.animate()
                    .alpha(0f)
                    .translationY(-14f * dp)
                    .scaleX(0.98f)
                    .scaleY(0.92f)
                    .setDuration(160L)
                    .setInterpolator(DecelerateInterpolator(1.3f))
                    .withEndAction {
                        visibility = GONE
                        islandContainer.alpha = 1f
                        islandContainer.translationY = 0f
                        islandContainer.scaleX = 1f
                        islandContainer.scaleY = 1f
                    }
                    .start()
            } else {
                visibility = GONE
            }
        }
    }

    fun renderState(
        workspaces: List<WorkspaceItem<CanvaWebView>>,
        activeWorkspaceId: Long,
        currentUrl: String? = null
    ) {
        this.renderedWorkspaces = workspaces.toList()
        this.activeWorkspaceId = activeWorkspaceId

        val validGroupIds = this.renderedWorkspaces
            .filter { it.tabManager.tabs.size >= 2 }
            .mapTo(HashSet()) { it.id }
        collapsedGroupIds.retainAll(validGroupIds)

        val activeWs = this.renderedWorkspaces.firstOrNull { it.id == activeWorkspaceId }
            ?: this.renderedWorkspaces.firstOrNull()
        this.activeWorkspaceKind = activeWs?.kind ?: WorkspaceKind.CANVA_STUDIO

        renderWorkspaceChips()
        updateBrowserBarVisibility(currentUrl ?: activeWs?.tabManager?.getActiveTab()?.url)

        if (activeWs != null) {
            val tm = activeWs.tabManager
            renderTabs(
                tabs = tm.tabs,
                primaryTabId = tm.primaryTabId,
                secondaryTabId = tm.secondaryTabId,
                activePane = tm.activePane
            )
        } else {
            renderTabs(
                tabs = emptyList(),
                primaryTabId = -1L,
                secondaryTabId = null,
                activePane = ActivePane.PRIMARY
            )
        }
    }

    private fun toggleWorkspaceGroupCollapsed(workspaceId: Long) {
        if (!collapsedGroupIds.add(workspaceId)) {
            collapsedGroupIds.remove(workspaceId)
        }
    }

    private fun isWorkspaceGroupCollapsed(ws: WorkspaceItem<CanvaWebView>): Boolean {
        return ws.tabManager.tabs.size >= 2 && collapsedGroupIds.contains(ws.id)
    }

    private fun rerenderCurrentState() {
        val activeWs = renderedWorkspaces.firstOrNull { it.id == activeWorkspaceId }
            ?: renderedWorkspaces.firstOrNull()
        renderWorkspaceChips()
        updateBrowserBarVisibility(lastSyncedUrl ?: activeWs?.tabManager?.getActiveTab()?.url)
        if (activeWs != null) {
            val tm = activeWs.tabManager
            renderTabs(
                tabs = tm.tabs,
                primaryTabId = tm.primaryTabId,
                secondaryTabId = tm.secondaryTabId,
                activePane = tm.activePane
            )
        }
    }

    fun renderTabs(
        tabs: List<TabItem<CanvaWebView>>,
        primaryTabId: Long,
        secondaryTabId: Long?,
        activePane: ActivePane
    ) {
        val isSplit = secondaryTabId != null
        btnSplitToggle.text = if (isSplit) "Tutup" else "Split"
        btnSplitToggle.background = LiquidGlassTheme.createGlassPill(
            context,
            cornerRadiusDp = 999f,
            isSelected = isSplit,
            accentColor = if (isSplit) Color.parseColor("#38BDF8") else null
        )
        btnSwapSplit.visibility = if (isSplit) VISIBLE else GONE

        val activeAccent = workspaceAccentColor(activeWorkspaceKind)
        val activeWs = renderedWorkspaces.firstOrNull { it.id == activeWorkspaceId }
        val isCollapsedGroup = activeWs != null &&
            tabs.size >= 2 &&
            collapsedGroupIds.contains(activeWs.id)

        tabsContainer.removeAllViews()

        if (isCollapsedGroup && activeWs != null) {
            val defaultTabTitle = if (activeWorkspaceKind == WorkspaceKind.DESKTOP_BROWSER) "Web" else "Canva"
            val activeTabId = if (isSplit && activePane == ActivePane.SECONDARY) secondaryTabId else primaryTabId
            val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
            val activeTitle = activeTab?.title?.ifBlank { defaultTabTitle } ?: defaultTabTitle

            val summaryPill = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = false
                background = LiquidGlassTheme.createGlassPill(
                    context,
                    cornerRadiusDp = 999f,
                    isSelected = true,
                    accentColor = Color.parseColor("#38BDF8")
                )
                setPadding((8 * dp).roundToInt(), 0, (8 * dp).roundToInt(), 0)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                    marginEnd = (4 * dp).roundToInt()
                }
                contentDescription = "Bentangkan ${tabs.size} tab"
                LiquidGlassTheme.attachLiquidJellyPress(this)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    LiquidGlassTheme.animateLiquidMorph(this)
                    collapsedGroupIds.remove(activeWs.id)
                    rerenderCurrentState()
                }
            }

            if (isSplit) {
                summaryPill.addView(TextView(context).apply {
                    text = "1|2"
                    textSize = 9f
                    typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                    minHeight = 0
                    minimumHeight = 0
                    setTextColor(Color.parseColor("#0F172A"))
                    background = GradientDrawable().apply {
                        cornerRadius = 999f * dp
                        setColor(Color.WHITE)
                    }
                    setPadding((4.5f * dp).roundToInt(), 0, (4.5f * dp).roundToInt(), 0)
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = (4 * dp).roundToInt()
                    }
                })
            }

            summaryPill.addView(TextView(context).apply {
                text = activeTitle
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                includeFontPadding = false
                maxLines = 1
                maxWidth = (112 * dp).roundToInt()
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.WHITE)
            })

            summaryPill.addView(TextView(context).apply {
                text = "· ${tabs.size} ▸"
                textSize = 9.8f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                includeFontPadding = false
                maxLines = 1
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.argb(235, 186, 230, 253))
                setPadding((5 * dp).roundToInt(), 0, 0, 0)
            })

            tabsContainer.addView(summaryPill)
            return
        }

        for (tab in tabs) {
            val isPrimary = tab.id == primaryTabId
            val isSecondary = tab.id == secondaryTabId
            val isFocused = (isPrimary && (!isSplit || activePane == ActivePane.PRIMARY)) ||
                (isSecondary && activePane == ActivePane.SECONDARY)

            val chip = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = false
                background = LiquidGlassTheme.createGlassPill(
                    context,
                    cornerRadiusDp = 999f,
                    isSelected = isFocused || isPrimary || isSecondary,
                    accentColor = when {
                        isFocused -> Color.parseColor("#38BDF8")
                        isPrimary || isSecondary -> activeAccent
                        else -> null
                    }
                )
                setPadding((8 * dp).roundToInt(), 0, 0, 0)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                    marginEnd = (4 * dp).roundToInt()
                }
                LiquidGlassTheme.attachLiquidJellyPress(this)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    LiquidGlassTheme.animateLiquidMorph(this)
                    onSelectTab?.invoke(tab.id)
                }
            }

            if (isSplit && (isPrimary || isSecondary)) {
                val badge = TextView(context).apply {
                    text = if (isPrimary) "1" else "2"
                    textSize = 9f
                    typeface = Typeface.DEFAULT_BOLD
                    includeFontPadding = false
                    minHeight = 0
                    minimumHeight = 0
                    setTextColor(Color.parseColor("#0F172A"))
                    background = GradientDrawable().apply {
                        cornerRadius = 999f * dp
                        setColor(Color.WHITE)
                    }
                    setPadding((4.5f * dp).roundToInt(), 0, (4.5f * dp).roundToInt(), 0)
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = (4 * dp).roundToInt()
                    }
                }
                chip.addView(badge)
            }

            val defaultTabTitle = if (activeWorkspaceKind == WorkspaceKind.DESKTOP_BROWSER) "Web" else "Canva"
            val titleTv = TextView(context).apply {
                text = tab.title.ifBlank { defaultTabTitle }
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                includeFontPadding = false
                maxLines = 1
                maxWidth = (108 * dp).roundToInt()
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.WHITE)
            }
            chip.addView(titleTv)

            val splitIcon = TextView(context).apply {
                text = "◫"
                textSize = 10.5f
                gravity = Gravity.CENTER
                includeFontPadding = false
                isClickable = true
                isFocusable = false
                minWidth = (22 * dp).roundToInt()
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.argb(200, 226, 232, 240))
                setPadding((5 * dp).roundToInt(), 0, (2 * dp).roundToInt(), 0)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
                contentDescription = "Split Tab"
                LiquidGlassTheme.attachLiquidJellyPress(this)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onSendToSplit?.invoke(tab.id)
                }
            }
            chip.addView(splitIcon)

            val closeIcon = TextView(context).apply {
                text = "×"
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                isClickable = true
                isFocusable = false
                minWidth = (26 * dp).roundToInt()
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.argb(225, 226, 232, 240))
                setPadding((4 * dp).roundToInt(), 0, (6 * dp).roundToInt(), 0)
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
                contentDescription = "Tutup Tab"
                LiquidGlassTheme.attachLiquidJellyPress(this)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onCloseTab?.invoke(tab.id)
                }
            }
            chip.addView(closeIcon)

            tabsContainer.addView(chip)
        }
    }

    private fun renderWorkspaceChips() {
        workspacesContainer.removeAllViews()

        val listToShow = renderedWorkspaces
        if (listToShow.isEmpty()) {
            val fallbackChip = createWorkspaceChipView(
                groupNumber = 1,
                label = "🎨 Canva",
                tabCount = 1,
                desc = "Grup 1: Canva, 1 tab",
                selected = true,
                accentColor = workspaceAccentColor(WorkspaceKind.CANVA_STUDIO),
                canClose = false,
                onSelect = {},
                onClose = {}
            )
            workspacesContainer.addView(fallbackChip)
        } else {
            val canClose = listToShow.size > 1
            for ((idx, ws) in listToShow.withIndex()) {
                val groupNumber = idx + 1
                val isSelected = ws.id == activeWorkspaceId
                val tabCount = ws.tabManager.tabs.size
                val isGrouped = tabCount >= 2
                val isCollapsed = isSelected && isWorkspaceGroupCollapsed(ws)
                val icon = if (ws.kind == WorkspaceKind.CANVA_STUDIO) "🎨" else "🌐"
                val fallbackName = if (ws.kind == WorkspaceKind.CANVA_STUDIO) "Canva" else "Web"
                val shortName = ws.name.ifBlank { fallbackName }
                val label = if (isGrouped) {
                    if (isSelected) {
                        "$icon · $tabCount ${if (isCollapsed) "▸" else "▾"}"
                    } else {
                        "$icon · $tabCount"
                    }
                } else {
                    "$icon $shortName"
                }

                val chip = createWorkspaceChipView(
                    groupNumber = groupNumber,
                    label = label,
                    tabCount = tabCount,
                    desc = "Grup $groupNumber: $shortName, $tabCount tab",
                    selected = isSelected,
                    accentColor = workspaceAccentColor(ws.kind),
                    canClose = canClose,
                    onSelect = {
                        showNewWorkspaceOptions = false
                        if (isSelected) {
                            if (isGrouped) {
                                toggleWorkspaceGroupCollapsed(ws.id)
                                rerenderCurrentState()
                            } else {
                                renderWorkspaceChips()
                            }
                        } else {
                            onSelectWorkspace?.invoke(ws.id)
                        }
                    },
                    onClose = {
                        showNewWorkspaceOptions = false
                        onCloseWorkspace?.invoke(ws.id)
                    }
                )
                workspacesContainer.addView(chip)
            }
        }

        val addBtn = TextView(context).apply {
            text = if (showNewWorkspaceOptions) "×" else "+"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            minWidth = (26 * dp).roundToInt()
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            background = LiquidGlassTheme.createGlassPill(
                context,
                cornerRadiusDp = 999f,
                isSelected = showNewWorkspaceOptions,
                accentColor = if (showNewWorkspaceOptions) Color.parseColor("#38BDF8") else null
            )
            setPadding((7 * dp).roundToInt(), 0, (7 * dp).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                marginEnd = if (showNewWorkspaceOptions) (4 * dp).roundToInt() else 0
            }
            contentDescription = "Tambah Workspace"
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                showNewWorkspaceOptions = !showNewWorkspaceOptions
                renderWorkspaceChips()
            }
        }
        workspacesContainer.addView(addBtn)

        if (showNewWorkspaceOptions) {
            val addCanva = createWorkspaceMiniCreateChip("+🎨") {
                showNewWorkspaceOptions = false
                renderWorkspaceChips()
                onCreateWorkspace?.invoke(WorkspaceKind.CANVA_STUDIO)
            }
            val addBrowser = createWorkspaceMiniCreateChip("+🌐", last = true) {
                showNewWorkspaceOptions = false
                renderWorkspaceChips()
                onCreateWorkspace?.invoke(WorkspaceKind.DESKTOP_BROWSER)
            }
            workspacesContainer.addView(addCanva)
            workspacesContainer.addView(addBrowser)
        }
    }

    private fun createWorkspaceChipView(
        groupNumber: Int,
        label: String,
        tabCount: Int,
        desc: String,
        selected: Boolean,
        accentColor: Int,
        canClose: Boolean,
        onSelect: () -> Unit,
        onClose: () -> Unit
    ): LinearLayout {
        val badgeSizePx = (18 * dp).roundToInt()
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = false
            contentDescription = desc
            background = LiquidGlassTheme.createGlassPill(
                context,
                cornerRadiusDp = 999f,
                isSelected = selected,
                accentColor = if (selected) accentColor else null
            )
            setPadding(
                (5 * dp).roundToInt(),
                0,
                if (canClose) 0 else (7 * dp).roundToInt(),
                0
            )
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                marginEnd = (4 * dp).roundToInt()
            }
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                LiquidGlassTheme.animateLiquidMorph(this)
                onSelect()
            }
            if (canClose) {
                setOnLongClickListener {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    onClose()
                    true
                }
            }

            addView(TextView(context).apply {
                text = groupNumber.toString()
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                minWidth = 0
                minHeight = 0
                minimumHeight = 0
                setTextColor(if (selected) Color.parseColor("#0F172A") else Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (selected) {
                        setColor(Color.WHITE)
                    } else {
                        setColor(
                            Color.argb(
                                92,
                                Color.red(accentColor),
                                Color.green(accentColor),
                                Color.blue(accentColor)
                            )
                        )
                        setStroke((1 * dp).roundToInt().coerceAtLeast(1), Color.argb(145, 255, 255, 255))
                    }
                }
                layoutParams = LayoutParams(badgeSizePx, badgeSizePx).apply {
                    marginEnd = (4 * dp).roundToInt()
                }
            })

            addView(TextView(context).apply {
                text = label
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                includeFontPadding = false
                maxLines = 1
                if (tabCount < 2) {
                    maxWidth = (78 * dp).roundToInt()
                    ellipsize = TextUtils.TruncateAt.END
                }
                setTextColor(Color.WHITE)
            })

            if (canClose) {
                addView(TextView(context).apply {
                    text = "×"
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    isClickable = true
                    isFocusable = false
                    minWidth = (24 * dp).roundToInt()
                    minHeight = 0
                    minimumHeight = 0
                    setTextColor(Color.argb(215, 226, 232, 240))
                    setPadding((4 * dp).roundToInt(), 0, (6 * dp).roundToInt(), 0)
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
                    contentDescription = "Tutup Workspace"
                    LiquidGlassTheme.attachLiquidJellyPress(this)
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onClose()
                    }
                })
            }
        }
    }

    private fun createWorkspaceMiniCreateChip(
        label: String,
        last: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            background = LiquidGlassTheme.createGlassPill(
                context,
                cornerRadiusDp = 999f,
                isSelected = true,
                accentColor = Color.parseColor("#38BDF8")
            )
            setPadding((7 * dp).roundToInt(), 0, (7 * dp).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                marginEnd = if (last) 0 else (4 * dp).roundToInt()
            }
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }

    private fun updateBrowserBarVisibility(currentUrl: String?) {
        val isBrowser = activeWorkspaceKind == WorkspaceKind.DESKTOP_BROWSER
        browserSection.visibility = if (isBrowser) VISIBLE else GONE
        if (isBrowser && !urlInput.isFocused) {
            val clean = currentUrl?.takeUnless { it == "about:blank" } ?: ""
            if (clean != lastSyncedUrl) {
                lastSyncedUrl = clean
                urlInput.setText(clean)
            }
        }
    }

    private fun submitAddressInput() {
        val raw = urlInput.text?.toString().orEmpty()
        val normalized = CanvaConfig.normalizeInputUrlOrSearch(raw)
        lastSyncedUrl = normalized
        urlInput.setText(normalized)
        urlInput.clearFocus()
        hideSoftKeyboard()
        onNavigateUrl?.invoke(normalized)
    }

    private fun hideSoftKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(urlInput.windowToken, 0)
    }

    private fun workspaceAccentColor(kind: WorkspaceKind): Int {
        return when (kind) {
            WorkspaceKind.CANVA_STUDIO -> Color.parseColor("#7D2AE8")
            WorkspaceKind.DESKTOP_BROWSER -> Color.parseColor("#38BDF8")
        }
    }

    private fun createSlimDivider(): View {
        return View(context).apply {
            setBackgroundColor(Color.argb(46, 226, 232, 240))
            layoutParams = LayoutParams((1 * dp).roundToInt().coerceAtLeast(1), (18 * dp).roundToInt()).apply {
                marginStart = (5 * dp).roundToInt()
                marginEnd = (5 * dp).roundToInt()
            }
        }
    }

    private fun createIconChip(
        icon: GlassIcon,
        desc: String,
        marginStartDp: Float = 0f,
        onClick: () -> Unit
    ): FrameLayout {
        return FrameLayout(context).apply {
            isClickable = true
            isFocusable = false
            contentDescription = desc
            background = LiquidGlassTheme.createGlassPill(context, cornerRadiusDp = 999f, isSelected = false)
            layoutParams = LayoutParams(chipHeightPx, chipHeightPx).apply {
                if (marginStartDp > 0f) marginStart = (marginStartDp * dp).roundToInt()
            }
            val iconPx = (14 * dp).roundToInt()
            addView(
                GlassIconView(context, initialIcon = icon, defaultSizeDp = 14f),
                FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
            )
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }

    private fun createActionChip(
        label: String,
        marginStartDp: Float = 4f,
        minWidthDp: Float = 28f,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isSingleLine = true
            maxLines = 1
            ellipsize = null
            minWidth = (minWidthDp * dp).roundToInt()
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            background = LiquidGlassTheme.createGlassPill(context, cornerRadiusDp = 999f, isSelected = false)
            setPadding((8 * dp).roundToInt(), 0, (8 * dp).roundToInt(), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                if (marginStartDp > 0f) marginStart = (marginStartDp * dp).roundToInt()
            }
            LiquidGlassTheme.attachLiquidJellyPress(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }
}
