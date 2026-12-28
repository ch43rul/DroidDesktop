package com.canvalite.desktop.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.AttributeSet
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.canvalite.desktop.config.CanvaConfig
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

@SuppressLint("SetJavaScriptEnabled")
class CanvaWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : WebView(context, attrs) {

    companion object {
        private const val OTG_TRACKER_JS = """
            (function() {
              if (window.__canvaliteOtgTrackerInstalled) return;
              window.__canvaliteOtgTrackerInstalled = true;
              window.__canvaliteLastContextMenuTs = 0;
              window.__canvaliteLastWheelTs = window.__canvaliteLastWheelTs || 0;
              window.__canvaliteLastWheelDefaultPrevented = !!window.__canvaliteLastWheelDefaultPrevented;
              window.__canvaliteLastWheelCtrl = !!window.__canvaliteLastWheelCtrl;
              window.__canvaliteLastWheelCanceled = !!window.__canvaliteLastWheelCanceled;
              window.__canvaliteLastTrustedWheelTs = window.__canvaliteLastTrustedWheelTs || 0;
              window.__canvaliteLastTrustedWheelDefaultPrevented = !!window.__canvaliteLastTrustedWheelDefaultPrevented;
              window.__canvaliteLastTrustedWheelCtrl = !!window.__canvaliteLastTrustedWheelCtrl;
              window.__canvaliteLastTrustedCtrlWheelSeq = window.__canvaliteLastTrustedCtrlWheelSeq || 0;
              window.__canvaliteLastConsumedCtrlWheelSeq = window.__canvaliteLastConsumedCtrlWheelSeq || 0;
              window.addEventListener('contextmenu', function(e) {
                if (e && e.isTrusted) {
                  window.__canvaliteLastContextMenuTs = Date.now();
                }
              }, { capture: true, passive: true });
              if (!window.__canvaliteInputActivityTrackerInstalled) {
                window.__canvaliteInputActivityTrackerInstalled = true;
                window.__canvaliteLastTrustedPointerDragMoveTs = window.__canvaliteLastTrustedPointerDragMoveTs || 0;
                window.__canvaliteLastTrustedClickTs = window.__canvaliteLastTrustedClickTs || 0;
                window.__canvaliteLastTrustedClickWithModTs = window.__canvaliteLastTrustedClickWithModTs || 0;
                window.addEventListener('pointermove', function(e) {
                  if (e && e.isTrusted && ((e.buttons || 0) & 1) !== 0) {
                    window.__canvaliteLastTrustedPointerDragMoveTs = Date.now();
                  }
                }, { capture: true, passive: true });
                window.addEventListener('mousemove', function(e) {
                  if (e && e.isTrusted && ((e.buttons || 0) & 1) !== 0) {
                    window.__canvaliteLastTrustedPointerDragMoveTs = Date.now();
                  }
                }, { capture: true, passive: true });
                window.addEventListener('click', function(e) {
                  if (e && e.isTrusted) {
                    var clickNow = Date.now();
                    window.__canvaliteLastTrustedClickTs = clickNow;
                    if (e.ctrlKey || e.shiftKey || e.altKey) {
                      window.__canvaliteLastTrustedClickWithModTs = clickNow;
                    }
                  }
                }, { capture: true, passive: true });
              }
              if (!window.__canvaliteWheelTrackerInstalled) {
                window.__canvaliteWheelTrackerInstalled = true;
                window.addEventListener('wheel', function(e) {
                  var now = Date.now();
                  window.__canvaliteLastWheelTs = now;
                  window.__canvaliteLastWheelCtrl = !!(e && e.ctrlKey);
                  window.__canvaliteLastWheelDefaultPrevented = !!(e && e.defaultPrevented);
                  if (e && e.isTrusted) {
                    window.__canvaliteLastTrustedWheelTs = now;
                    window.__canvaliteLastTrustedWheelCtrl = !!(e && e.ctrlKey);
                    window.__canvaliteLastTrustedWheelDefaultPrevented = !!(e && e.defaultPrevented);
                    if (e.ctrlKey) {
                      window.__canvaliteLastTrustedCtrlWheelSeq = (window.__canvaliteLastTrustedCtrlWheelSeq || 0) + 1;
                    }
                    Promise.resolve().then(function() {
                      if (e.defaultPrevented) {
                        window.__canvaliteLastWheelDefaultPrevented = true;
                        window.__canvaliteLastTrustedWheelDefaultPrevented = true;
                        window.__canvaliteLastWheelCanceled = true;
                      }
                    });
                  }
                }, { capture: true, passive: true });
                window.addEventListener('wheel', function(e) {
                  var now = Date.now();
                  window.__canvaliteLastWheelTs = now;
                  window.__canvaliteLastWheelDefaultPrevented = !!(e && e.defaultPrevented);
                  window.__canvaliteLastWheelCtrl = !!(e && e.ctrlKey);
                  window.__canvaliteLastWheelCanceled = !!(e && e.defaultPrevented);
                  if (e && e.isTrusted) {
                    window.__canvaliteLastTrustedWheelTs = now;
                    window.__canvaliteLastTrustedWheelDefaultPrevented = !!(e && e.defaultPrevented);
                    window.__canvaliteLastTrustedWheelCtrl = !!(e && e.ctrlKey);
                  }
                }, { capture: false, passive: true });
              }
            })();
        """
    }

    var desktopWidthPx: Int = CanvaConfig.DEFAULT_DESKTOP_WIDTH
        private set
    var currentScale: Float = resources.displayMetrics.density
        internal set
    var hasObservedScale: Boolean = false
        internal set
    var suppressLongPressContextMenu: Boolean = true
        set(value) {
            field = value
            isLongClickable = !value && !otgModeActive
        }
    var allowAllHosts: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                installOrRefreshDocumentStartScript()
            }
        }
    var otgModeActive: Boolean = false
        set(value) {
            field = value
            if (value) {
                suppressLongPressContextMenu = true
                isLongClickable = false
            } else {
                isLongClickable = !suppressLongPressContextMenu
            }
        }
    var externalCtrlDown: Boolean = false
    var onFirstMouseTapFocus: (() -> Unit)? = null
    var onOtgMiddleClickUrl: ((String) -> Unit)? = null
    var onOtgShortcutAction: ((String) -> Unit)? = null
    var onSoftKeyboardRequested: (() -> Unit)? = null

    internal var inheritedWidthPx: Int = 0
    internal var needsDocStartVerification: Boolean = false
    internal var didOneTimeDocStartReload: Boolean = false
    internal var lastAppliedRouteKey: String? = null

    private var docStartScriptRef: ScriptHandler? = null
    private var otgTrackerScriptRef: ScriptHandler? = null
    private val chromeMajor: String
    private var isWebViewDestroyed: Boolean = false
    private var pendingAutoFitRunnable: Runnable? = null
    private var pendingAutoFitRetryCount: Int = 0

    private var lastEventWasMouse: Boolean = false
    private var secondaryButtonDown: Boolean = false
    private var secondaryPressMs: Long = 0L
    private var pendingTouchBack: Boolean = false
    private var pendingTouchForward: Boolean = false
    private var pendingTouchMiddle: Boolean = false
    private var sideButtonHandledInPress: Boolean = false
    private var middleButtonHandledInPress: Boolean = false
    private var secondaryFallbackPostedInPress: Boolean = false
    private var pendingOtgRightClickRunnable: Runnable? = null
    private var physicalCtrlDown: Boolean = false
    private val suppressedKeyUpCodes = mutableSetOf<Int>()

    private var otgPrimaryDragActive: Boolean = false
    private var otgPrimaryDownTime: Long = 0L
    private var otgPrimaryDownX: Float = 0f
    private var otgPrimaryDownY: Float = 0f
    private var otgPrimaryMaxDist: Float = 0f
    private var otgPrimaryMoved: Boolean = false
    private var otgLastMoveX: Float = 0f
    private var otgLastMoveY: Float = 0f
    private var otgJsDragFallbackActive: Boolean = false
    private var otgJsDragFallbackProbePending: Boolean = false
    private var otgJsDragSeq: Int = 0
    private var lastOtgTrustedDragProbeMs: Long = 0L
    private var lastOtgJsDragMoveDispatchMs: Long = 0L
    private var lastOtgHoverJsMs: Long = 0L
    private var pendingOtgDragProbeRunnable: Runnable? = null
    private var pendingOtgLeftClickFallbackRunnable: Runnable? = null

    init {
        setBackgroundColor(Color.parseColor("#0B1220"))
        chromeMajor = detectChromeMajorVersion(context)
        configureDesktopSettings()
        addJavascriptInterface(
            CanvaJsBridge(context) { onSoftKeyboardRequested?.invoke() },
            "CanvaLiteNative"
        )
        setOnLongClickListener {
            suppressLongPressContextMenu || otgModeActive || lastEventWasMouse || otgPrimaryDragActive
        }
        isLongClickable = !suppressLongPressContextMenu && !otgModeActive
        installOrRefreshDocumentStartScript()
    }

    override fun performLongClick(): Boolean {
        if (lastEventWasMouse || otgModeActive || otgPrimaryDragActive || suppressLongPressContextMenu) {
            return true
        }
        return super.performLongClick()
    }

    override fun performLongClick(x: Float, y: Float): Boolean {
        if (lastEventWasMouse || otgModeActive || otgPrimaryDragActive || suppressLongPressContextMenu) {
            return true
        }
        return super.performLongClick(x, y)
    }

    private fun detectChromeMajorVersion(ctx: Context): String {
        val pkg = WebViewCompat.getCurrentWebViewPackage(ctx)
        val verName = pkg?.versionName ?: return "131"
        return verName.substringBefore('.').takeWhile { it.isDigit() }.ifEmpty { "131" }
    }

    private fun configureDesktopSettings() {
        val s = settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
        s.textZoom = 100
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = true
        s.mediaPlaybackRequiresUserGesture = false
        s.allowFileAccess = false
        s.allowContentAccess = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.userAgentString = CanvaConfig.formatDesktopUserAgent(chromeMajor)
        // Let useWideViewPort + loadWithOverviewMode + <meta name="viewport"> control scale without density-unaware locks
        setInitialScale(0)

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(this@CanvaWebView, true)
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            val metadata = UserAgentMetadata.Builder()
                .setPlatform("Linux")
                .setPlatformVersion("6.0.0")
                .setArchitecture("x86")
                .setBitness(64)
                .setMobile(false)
                .setModel("")
                .setWow64(false)
                .build()
            WebSettingsCompat.setUserAgentMetadata(s, metadata)
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
        }
    }

    fun computeAutoFitScale(): Float {
        val widthPx = when {
            width > 0 -> width
            inheritedWidthPx > 0 -> inheritedWidthPx
            else -> resources.displayMetrics.widthPixels
        }
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val widthDp = widthPx / density
        return (widthDp / desktopWidthPx.toFloat()).coerceIn(0.05f, 2.5f)
    }

    private fun currentCssScale(): Float {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        return (currentScale / density).coerceAtLeast(0.05f)
    }

    private fun isAuthOrChallengeForMode(targetUrl: String?): Boolean {
        return if (allowAllHosts) {
            CanvaConfig.isStrictAuthOrChallengeHost(targetUrl)
        } else {
            CanvaConfig.isAuthOrChallengeHost(targetUrl)
        }
    }

    fun setDesktopWidthPreset(widthPx: Int, reapplyAutoFit: Boolean = true) {
        if (isWebViewDestroyed) return
        desktopWidthPx = widthPx.coerceIn(1024, 2560)
        installOrRefreshDocumentStartScript()
        if (reapplyAutoFit) {
            applyAutoFit()
        } else {
            val currentUrl = url
            if (!currentUrl.isNullOrBlank() && currentUrl != "about:blank" && !isAuthOrChallengeForMode(currentUrl)) {
                val fitScale = computeAutoFitScale()
                val call = DesktopScriptInjection.buildViewportUpdateCall(desktopWidthPx, fitScale)
                evaluateJavascript(call, null)
            }
        }
    }

    fun applyAutoFit() {
        applyAutoFitInternal(resetRetries = true)
    }

    private fun applyAutoFitInternal(resetRetries: Boolean) {
        if (isWebViewDestroyed || isAuthOrChallengeForMode(url)) return
        if (resetRetries) {
            pendingAutoFitRetryCount = 0
        }
        pendingAutoFitRunnable?.let { removeCallbacks(it) }

        val fitScale = computeAutoFitScale()
        val call = DesktopScriptInjection.buildViewportUpdateCall(
            desktopWidthPx = desktopWidthPx,
            fitScale = fitScale,
            forceReplace = true
        )
        evaluateJavascript(call, null)

        val runnable = Runnable {
            verifyAndAlignViewport()
        }
        pendingAutoFitRunnable = runnable
        postDelayed(runnable, 140L)
    }

    private fun verifyAndAlignViewport() {
        if (isWebViewDestroyed || isAuthOrChallengeForMode(url)) return
        val currentFitScale = computeAutoFitScale()
        evaluateJavascript(
            "window.__canvaliteGetViewportMetrics ? window.__canvaliteGetViewportMetrics() : '';"
        ) { rawJson ->
            if (isWebViewDestroyed) return@evaluateJavascript
            val cleaned = decodeJsString(rawJson)
            if (!cleaned.isNullOrBlank()) {
                try {
                    val obj = JSONObject(cleaned)
                    val isCanva = obj.optBoolean("isCanvaHost", false)
                    val isAuth = obj.optBoolean("isAuth", false)
                    if (isAuth) return@evaluateJavascript

                    val innerWidth = obj.optDouble("innerWidth", 0.0).toFloat()
                    val vvWidth = obj.optDouble("vvWidth", 0.0).toFloat()
                    val vvScale = obj.optDouble("vvScale", 0.0).toFloat()

                    if (isCanva && innerWidth > 0f && innerWidth < desktopWidthPx - 40f) {
                        injectDesktopScriptNow()
                        evaluateJavascript(
                            DesktopScriptInjection.buildViewportUpdateCall(
                                desktopWidthPx = desktopWidthPx,
                                fitScale = currentFitScale,
                                forceReplace = true
                            ),
                            null
                        )
                        if (pendingAutoFitRetryCount < 3) {
                            pendingAutoFitRetryCount++
                            val retry = Runnable { verifyAndAlignViewport() }
                            pendingAutoFitRunnable = retry
                            postDelayed(retry, 180L)
                        }
                        return@evaluateJavascript
                    }

                    if (vvWidth > 40f && kotlin.math.abs(vvWidth - desktopWidthPx) > 24f) {
                        val ratioByScale = if (vvScale > 0.02f) {
                            currentFitScale / vvScale
                        } else {
                            vvWidth / desktopWidthPx.toFloat()
                        }
                        val ratio = ratioByScale.coerceIn(0.05f, 10.0f)
                        if (kotlin.math.abs(ratio - 1.0f) > 0.02f) {
                            zoomBy(ratio)
                            if (pendingAutoFitRetryCount < 2) {
                                pendingAutoFitRetryCount++
                                val settle = Runnable {
                                    if (!isWebViewDestroyed) {
                                        evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
                                        verifyAndAlignViewport()
                                    }
                                }
                                pendingAutoFitRunnable = settle
                                postDelayed(settle, 180L)
                            } else {
                                evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
                            }
                            return@evaluateJavascript
                        }
                    }
                    return@evaluateJavascript
                } catch (_: Exception) {
                }
            }

            if (!isAuthOrChallengeForMode(url) && hasObservedScale) {
                val ratio = (currentFitScale / currentCssScale()).coerceIn(0.05f, 10.0f)
                if (kotlin.math.abs(ratio - 1.0f) > 0.04f) {
                    zoomBy(ratio)
                }
            }
        }
    }

    private fun decodeJsString(rawJson: String?): String? {
        val trimmed = rawJson?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "\"\"") return null
        return try {
            JSONTokener(trimmed).nextValue() as? String
        } catch (_: Exception) {
            trimmed.removeSurrounding("\"").replace("\\\"", "\"")
        }
    }

    fun zoomViewportByFactor(factor: Float) {
        if (isWebViewDestroyed) return
        zoomBy(factor.coerceIn(0.5f, 2.0f))
    }

    fun zoomViewportToScale(targetCssScale: Float) {
        if (isWebViewDestroyed) return
        val clampedTarget = targetCssScale.coerceIn(0.05f, 4.0f)
        evaluateJavascript(
            "window.__canvaliteGetViewportMetrics ? window.__canvaliteGetViewportMetrics() : '';"
        ) { rawJson ->
            if (isWebViewDestroyed) return@evaluateJavascript
            val cleaned = decodeJsString(rawJson)
            val vvScale = if (!cleaned.isNullOrBlank()) {
                try {
                    JSONObject(cleaned).optDouble("vvScale", 0.0).toFloat()
                } catch (_: Exception) {
                    0f
                }
            } else {
                0f
            }
            val activeCssScale = if (vvScale > 0.02f) vvScale else currentCssScale()
            val ratio = (clampedTarget / activeCssScale).coerceIn(0.05f, 10.0f)
            zoomBy(ratio)
        }
    }

    fun injectDesktopScriptNow() {
        if (isWebViewDestroyed) return
        val script = DesktopScriptInjection.buildDocumentStartScript(
            desktopWidthPx = desktopWidthPx,
            fitScale = computeAutoFitScale(),
            chromeMajorVersion = chromeMajor,
            isDocumentStart = false,
            allowAllHosts = allowAllHosts
        )
        evaluateJavascript(script, null)
        evaluateJavascript(OTG_TRACKER_JS, null)
    }

    fun installOrRefreshDocumentStartScript() {
        if (isWebViewDestroyed) return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            docStartScriptRef?.remove()
            val script = DesktopScriptInjection.buildDocumentStartScript(
                desktopWidthPx = desktopWidthPx,
                fitScale = computeAutoFitScale(),
                chromeMajorVersion = chromeMajor,
                isDocumentStart = true,
                allowAllHosts = allowAllHosts
            )
            docStartScriptRef = WebViewCompat.addDocumentStartJavaScript(
                this,
                script,
                setOf("*")
            )
            otgTrackerScriptRef?.remove()
            otgTrackerScriptRef = WebViewCompat.addDocumentStartJavaScript(
                this,
                OTG_TRACKER_JS,
                setOf("*")
            )
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val isMouseSource = event.isFromSource(InputDevice.SOURCE_MOUSE) ||
            (event.pointerCount > 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
        val hasMouseButtons = otgModeActive && (event.buttonState and (
            MotionEvent.BUTTON_PRIMARY or
                MotionEvent.BUTTON_SECONDARY or
                MotionEvent.BUTTON_TERTIARY or
                MotionEvent.BUTTON_BACK or
                MotionEvent.BUTTON_FORWARD
            )) != 0
        val isContinuingOtgDrag = otgPrimaryDragActive &&
            event.actionMasked != MotionEvent.ACTION_DOWN &&
            (otgModeActive || isMouseSource)
        val isMouse = isMouseSource || hasMouseButtons || isContinuingOtgDrag

        if (isMouse) {
            lastEventWasMouse = true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (!hasFocus()) {
                        onFirstMouseTapFocus?.invoke()
                        requestFocus()
                    }
                    sideButtonHandledInPress = false
                    middleButtonHandledInPress = false
                    secondaryFallbackPostedInPress = false
                    pendingTouchBack = false
                    pendingTouchForward = false
                    pendingTouchMiddle = false

                    val btn = event.buttonState
                    if ((btn and MotionEvent.BUTTON_PRIMARY) == 0) {
                        if ((btn and MotionEvent.BUTTON_BACK) != 0) {
                            clearOtgPrimaryDragState(endJsDragIfActive = true)
                            pendingTouchBack = true
                            return true
                        }
                        if ((btn and MotionEvent.BUTTON_FORWARD) != 0) {
                            clearOtgPrimaryDragState(endJsDragIfActive = true)
                            pendingTouchForward = true
                            return true
                        }
                        if ((btn and MotionEvent.BUTTON_TERTIARY) != 0) {
                            clearOtgPrimaryDragState(endJsDragIfActive = true)
                            pendingTouchMiddle = true
                            return true
                        }
                        if ((btn and MotionEvent.BUTTON_SECONDARY) != 0) {
                            clearOtgPrimaryDragState(endJsDragIfActive = true)
                            secondaryButtonDown = true
                            secondaryPressMs = System.currentTimeMillis()
                            cancelPendingOtgRightClickFallback()
                            isLongClickable = false
                            super.dispatchTouchEvent(event)
                            return true
                        }
                    }

                    clearOtgPrimaryDragState(endJsDragIfActive = true)
                    cancelPendingOtgLeftClickFallback()
                    otgJsDragSeq++
                    otgPrimaryDragActive = true
                    otgPrimaryDownTime = SystemClock.uptimeMillis()
                    otgPrimaryDownX = event.x
                    otgPrimaryDownY = event.y
                    otgLastMoveX = event.x
                    otgLastMoveY = event.y
                    otgPrimaryMaxDist = 0f
                    otgPrimaryMoved = false
                    otgJsDragFallbackActive = false
                    otgJsDragFallbackProbePending = false
                    lastOtgTrustedDragProbeMs = 0L
                    lastOtgJsDragMoveDispatchMs = 0L
                    isLongClickable = false
                    return dispatchNormalizedPrimaryMouseEvent(event, MotionEvent.BUTTON_PRIMARY)
                }

                MotionEvent.ACTION_MOVE -> {
                    if (otgPrimaryDragActive) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        isLongClickable = false
                        val dist = hypot(
                            (event.x - otgPrimaryDownX).toDouble(),
                            (event.y - otgPrimaryDownY).toDouble()
                        ).toFloat()
                        if (dist > otgPrimaryMaxDist) {
                            otgPrimaryMaxDist = dist
                        }
                        otgLastMoveX = event.x
                        otgLastMoveY = event.y
                        val now = SystemClock.uptimeMillis()
                        val heldMs = now - otgPrimaryDownTime
                        val shouldEngageMove = otgPrimaryMoved || dist > 5f || (heldMs > 220L && dist > 1.5f)
                        val ctrl = (event.metaState and KeyEvent.META_CTRL_ON) != 0 || physicalCtrlDown || externalCtrlDown
                        val shift = (event.metaState and KeyEvent.META_SHIFT_ON) != 0
                        val alt = (event.metaState and KeyEvent.META_ALT_ON) != 0

                        val handled = dispatchNormalizedPrimaryMouseEvent(event, MotionEvent.BUTTON_PRIMARY)

                        if (shouldEngageMove) {
                            otgPrimaryMoved = true
                            if (otgJsDragFallbackActive) {
                                if (!isWebViewDestroyed && now - lastOtgJsDragMoveDispatchMs >= 16L) {
                                    lastOtgJsDragMoveDispatchMs = now
                                    val (curNx, curNy) = normalizeViewPoint(event.x, event.y)
                                    evaluateJavascript(
                                        String.format(
                                            Locale.US,
                                            "window.__canvaliteMouseDragMove && window.__canvaliteMouseDragMove(%.5f,%.5f,%b,%b,%b);",
                                            curNx, curNy, ctrl, shift, alt
                                        ),
                                        null
                                    )
                                }
                            } else if (!otgJsDragFallbackProbePending &&
                                now - lastOtgTrustedDragProbeMs >= 90L &&
                                !isWebViewDestroyed
                            ) {
                                otgJsDragFallbackProbePending = true
                                val seq = otgJsDragSeq
                                val (downNx, downNy) = normalizeViewPoint(otgPrimaryDownX, otgPrimaryDownY)
                                cancelPendingOtgDragProbe()
                                val probeRunnable = Runnable {
                                    pendingOtgDragProbeRunnable = null
                                    if (isWebViewDestroyed || !otgPrimaryDragActive || seq != otgJsDragSeq || otgJsDragFallbackActive) {
                                        otgJsDragFallbackProbePending = false
                                        return@Runnable
                                    }
                                    evaluateJavascript(
                                        "(function(){var t=window.__canvaliteLastTrustedPointerDragMoveTs||0;return (Date.now()-t<=35)?'trusted':'fallback';})();"
                                    ) { raw ->
                                        if (isWebViewDestroyed || seq != otgJsDragSeq) return@evaluateJavascript
                                        otgJsDragFallbackProbePending = false
                                        lastOtgTrustedDragProbeMs = SystemClock.uptimeMillis()
                                        if (decodeJsString(raw) == "fallback" && otgPrimaryDragActive && !otgJsDragFallbackActive) {
                                            otgJsDragFallbackActive = true
                                            val (curNx, curNy) = normalizeViewPoint(otgLastMoveX, otgLastMoveY)
                                            lastOtgJsDragMoveDispatchMs = SystemClock.uptimeMillis()
                                            val js = String.format(
                                                Locale.US,
                                                "(function(){if(window.__canvaliteMouseHover)window.__canvaliteMouseHover(%.5f,%.5f);if(window.__canvaliteMouseDragStart)window.__canvaliteMouseDragStart(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseDragMove)window.__canvaliteMouseDragMove(%.5f,%.5f,%b,%b,%b);})();",
                                                downNx, downNy,
                                                downNx, downNy, ctrl, shift, alt,
                                                curNx, curNy, ctrl, shift, alt
                                            )
                                            evaluateJavascript(js, null)
                                        }
                                    }
                                }
                                pendingOtgDragProbeRunnable = probeRunnable
                                postDelayed(probeRunnable, 14L)
                            }
                        }
                        return handled
                    }
                    if (otgModeActive || (event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0) {
                        isLongClickable = false
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (pendingTouchBack) {
                        pendingTouchBack = false
                        if (!sideButtonHandledInPress && canGoBack()) goBack()
                        isLongClickable = !suppressLongPressContextMenu && !otgModeActive
                        return true
                    }
                    if (pendingTouchForward) {
                        pendingTouchForward = false
                        if (!sideButtonHandledInPress && canGoForward()) goForward()
                        isLongClickable = !suppressLongPressContextMenu && !otgModeActive
                        return true
                    }
                    if (pendingTouchMiddle) {
                        pendingTouchMiddle = false
                        if (!middleButtonHandledInPress) {
                            dispatchOtgMiddleClickAt(event.x, event.y)
                        }
                        isLongClickable = !suppressLongPressContextMenu && !otgModeActive
                        return true
                    }
                    if (secondaryButtonDown) {
                        secondaryButtonDown = false
                        scheduleOtgRightClickFallback(event.x, event.y)
                        super.dispatchTouchEvent(event)
                        isLongClickable = !suppressLongPressContextMenu && !otgModeActive
                        return true
                    }
                    if (otgPrimaryDragActive) {
                        val wasJsDragActive = otgJsDragFallbackActive
                        val wasMoved = otgPrimaryMoved
                        val downTimeMs = otgPrimaryDownTime
                        val downX = otgPrimaryDownX
                        val downY = otgPrimaryDownY
                        val upX = event.x
                        val upY = event.y
                        val upDist = hypot((upX - downX).toDouble(), (upY - downY).toDouble()).toFloat()
                        val finalMaxDist = maxOf(otgPrimaryMaxDist, upDist)
                        val duration = SystemClock.uptimeMillis() - downTimeMs
                        val ctrl = (event.metaState and KeyEvent.META_CTRL_ON) != 0 || physicalCtrlDown || externalCtrlDown
                        val shift = (event.metaState and KeyEvent.META_SHIFT_ON) != 0
                        val alt = (event.metaState and KeyEvent.META_ALT_ON) != 0

                        otgPrimaryDragActive = false
                        otgPrimaryMoved = false
                        otgJsDragFallbackActive = false
                        otgJsDragFallbackProbePending = false
                        otgJsDragSeq++
                        cancelPendingOtgDragProbe()

                        val handled = dispatchNormalizedPrimaryMouseEvent(event, 0)
                        isLongClickable = !suppressLongPressContextMenu && !otgModeActive

                        if (wasJsDragActive) {
                            if (!isWebViewDestroyed) {
                                val (upNx, upNy) = normalizeViewPoint(upX, upY)
                                val js = String.format(
                                    Locale.US,
                                    "(function(){if(window.__canvaliteMouseDragMove)window.__canvaliteMouseDragMove(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseDragEnd)window.__canvaliteMouseDragEnd(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseHover)window.__canvaliteMouseHover(%.5f,%.5f);})();",
                                    upNx, upNy, ctrl, shift, alt,
                                    upNx, upNy, ctrl, shift, alt,
                                    upNx, upNy
                                )
                                evaluateJavascript(js, null)
                            }
                        } else if (duration < 320L && finalMaxDist < 16f) {
                            scheduleOtgLeftClickFallback(upX, upY, downTimeMs, ctrl, shift, alt)
                        } else if (wasMoved && finalMaxDist >= 16f) {
                            scheduleOtgFastDragRescueFallback(downX, downY, upX, upY, downTimeMs, ctrl, shift, alt)
                        }
                        return handled
                    }
                    val handled = super.dispatchTouchEvent(event)
                    isLongClickable = !suppressLongPressContextMenu && !otgModeActive
                    return handled
                }

                MotionEvent.ACTION_CANCEL -> {
                    pendingTouchBack = false
                    pendingTouchForward = false
                    pendingTouchMiddle = false
                    secondaryButtonDown = false
                    cancelPendingOtgRightClickFallback()
                    clearOtgPrimaryDragState(endJsDragIfActive = true)
                    val handled = super.dispatchTouchEvent(event)
                    isLongClickable = !suppressLongPressContextMenu && !otgModeActive
                    return handled
                }
            }
        } else if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastEventWasMouse = false
            clearOtgPrimaryDragState(endJsDragIfActive = true)
            isLongClickable = !suppressLongPressContextMenu && !otgModeActive
        } else if (otgModeActive) {
            isLongClickable = false
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val isMouse = event.isFromSource(InputDevice.SOURCE_MOUSE) ||
            (event.pointerCount > 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
        if (isMouse && (otgModeActive || event.deviceId > 0)) {
            lastEventWasMouse = true
            if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE && !otgPrimaryDragActive) {
                maybeMirrorOtgHoverJs(event.x, event.y)
            }
        }
        return super.onHoverEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val isMouse = event.isFromSource(InputDevice.SOURCE_MOUSE) ||
            (event.pointerCount > 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
        if (isMouse) {
            lastEventWasMouse = true
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE -> {
                    if ((otgModeActive || event.deviceId > 0) && !otgPrimaryDragActive) {
                        maybeMirrorOtgHoverJs(event.x, event.y)
                    }
                }

                MotionEvent.ACTION_BUTTON_PRESS -> {
                    if (!hasFocus()) {
                        onFirstMouseTapFocus?.invoke()
                        requestFocus()
                    }
                    when (event.actionButton) {
                        MotionEvent.BUTTON_BACK -> {
                            sideButtonHandledInPress = true
                            if (canGoBack()) goBack()
                            return true
                        }
                        MotionEvent.BUTTON_FORWARD -> {
                            sideButtonHandledInPress = true
                            if (canGoForward()) goForward()
                            return true
                        }
                        MotionEvent.BUTTON_TERTIARY -> {
                            middleButtonHandledInPress = true
                            dispatchOtgMiddleClickAt(event.x, event.y)
                            return true
                        }
                        MotionEvent.BUTTON_SECONDARY -> {
                            secondaryButtonDown = true
                            secondaryPressMs = System.currentTimeMillis()
                            secondaryFallbackPostedInPress = false
                            cancelPendingOtgRightClickFallback()
                            super.onGenericMotionEvent(event)
                            return true
                        }
                        MotionEvent.BUTTON_PRIMARY -> {
                            isLongClickable = false
                        }
                    }
                }

                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    when (event.actionButton) {
                        MotionEvent.BUTTON_BACK,
                        MotionEvent.BUTTON_FORWARD,
                        MotionEvent.BUTTON_TERTIARY -> return true
                        MotionEvent.BUTTON_SECONDARY -> {
                            secondaryButtonDown = false
                            scheduleOtgRightClickFallback(event.x, event.y)
                            super.onGenericMotionEvent(event)
                            return true
                        }
                    }
                }

                MotionEvent.ACTION_SCROLL -> {
                    val isPhysicalOrOtgMouse = otgModeActive || event.deviceId > 0
                    val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    val hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                    val isCtrl = (event.metaState and KeyEvent.META_CTRL_ON) != 0 || physicalCtrlDown || externalCtrlDown

                    val consumed = if (isCtrl && abs(vScroll) > 0.001f) {
                        dispatchScrollWithCtrlToSuper(event)
                    } else if (isPhysicalOrOtgMouse && isCtrl && (event.metaState and KeyEvent.META_CTRL_ON) == 0) {
                        dispatchScrollWithCtrlToSuper(event)
                    } else {
                        super.onGenericMotionEvent(event)
                    }

                    if (isPhysicalOrOtgMouse && (abs(vScroll) > 0.001f || abs(hScroll) > 0.001f)) {
                        val nx = (event.x / width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        val ny = (event.y / height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        val deltaY = -vScroll * 85f
                        val deltaX = hScroll * 85f
                        if (isCtrl && abs(vScroll) > 0.001f) {
                            val zoomIn = vScroll > 0f
                            postDelayed({
                                handleCtrlWheelZoomFallback(nx, ny, deltaX, deltaY, zoomIn)
                            }, 22L)
                        } else if (isCtrl || !consumed || abs(hScroll) > 0.001f) {
                            val dispatchWheel = {
                                if (!isWebViewDestroyed) {
                                    val js = String.format(
                                        Locale.US,
                                        "(function(){var t=window.__canvaliteLastTrustedWheelTs||0;if(Date.now()-t<35)return;window.__canvaliteLastWheelTs=0;if(window.__canvaliteWheelFallback)window.__canvaliteWheelFallback(%.5f,%.5f,%.2f,%.2f,%b);})();",
                                        nx, ny, deltaX, deltaY, isCtrl
                                    )
                                    evaluateJavascript(js, null)
                                }
                            }
                            if (!consumed) {
                                dispatchWheel()
                            } else {
                                postDelayed({ dispatchWheel() }, 20L)
                            }
                        }
                    }
                    return consumed || isPhysicalOrOtgMouse
                }
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun normalizeViewPoint(x: Float, y: Float): Pair<Float, Float> {
        val nx = (x / width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val ny = (y / height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        return nx to ny
    }

    private fun effectiveOtgMetaState(): Int {
        var meta = 0
        if (physicalCtrlDown || externalCtrlDown) {
            meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        return meta
    }

    private fun dispatchNormalizedPrimaryMouseEvent(
        event: MotionEvent,
        desiredPrimaryButtonState: Int
    ): Boolean {
        val hasMouseSource = event.isFromSource(InputDevice.SOURCE_MOUSE)
        val hasMouseTool = event.pointerCount > 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        val hasExpectedButton = (event.buttonState and MotionEvent.BUTTON_PRIMARY) == desiredPrimaryButtonState
        if (hasMouseSource && hasMouseTool && hasExpectedButton) {
            return super.dispatchTouchEvent(event)
        }
        val count = event.pointerCount.coerceAtLeast(1)
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().also {
                event.getPointerProperties(i, it)
                if (i == 0) {
                    it.toolType = MotionEvent.TOOL_TYPE_MOUSE
                }
            }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().also { event.getPointerCoords(i, it) }
        }
        val normalizedBtnState = if (desiredPrimaryButtonState != 0) {
            event.buttonState or MotionEvent.BUTTON_PRIMARY
        } else {
            event.buttonState and MotionEvent.BUTTON_PRIMARY.inv()
        }
        val normalized = MotionEvent.obtain(
            event.downTime,
            event.eventTime,
            event.action,
            count,
            props,
            coords,
            event.metaState or effectiveOtgMetaState(),
            normalizedBtnState,
            event.xPrecision,
            event.yPrecision,
            event.deviceId,
            event.edgeFlags,
            InputDevice.SOURCE_MOUSE,
            event.flags
        )
        return try {
            super.dispatchTouchEvent(normalized)
        } finally {
            normalized.recycle()
        }
    }

    private fun maybeMirrorOtgHoverJs(x: Float, y: Float) {
        if (isWebViewDestroyed || otgPrimaryDragActive) return
        val now = SystemClock.uptimeMillis()
        if (now - lastOtgHoverJsMs < 28L) return
        lastOtgHoverJsMs = now
        val (nx, ny) = normalizeViewPoint(x, y)
        evaluateJavascript(
            String.format(
                Locale.US,
                "window.__canvaliteMouseHover && window.__canvaliteMouseHover(%.5f, %.5f);",
                nx, ny
            ),
            null
        )
    }

    private fun cancelPendingOtgDragProbe() {
        pendingOtgDragProbeRunnable?.let { removeCallbacks(it) }
        pendingOtgDragProbeRunnable = null
    }

    private fun cancelPendingOtgLeftClickFallback() {
        pendingOtgLeftClickFallbackRunnable?.let { removeCallbacks(it) }
        pendingOtgLeftClickFallbackRunnable = null
    }

    private fun clearOtgPrimaryDragState(endJsDragIfActive: Boolean) {
        cancelPendingOtgDragProbe()
        val wasJsDrag = otgJsDragFallbackActive
        val lastX = otgLastMoveX
        val lastY = otgLastMoveY
        otgPrimaryDragActive = false
        otgPrimaryMoved = false
        otgJsDragFallbackActive = false
        otgJsDragFallbackProbePending = false
        otgJsDragSeq++
        if (endJsDragIfActive && wasJsDrag && !isWebViewDestroyed) {
            val (nx, ny) = normalizeViewPoint(lastX, lastY)
            val ctrl = physicalCtrlDown || externalCtrlDown
            evaluateJavascript(
                String.format(
                    Locale.US,
                    "window.__canvaliteMouseDragEnd && window.__canvaliteMouseDragEnd(%.5f,%.5f,%b,false,false);",
                    nx, ny, ctrl
                ),
                null
            )
        }
    }

    private fun scheduleOtgLeftClickFallback(
        x: Float,
        y: Float,
        downUptimeMs: Long,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean
    ) {
        if (isWebViewDestroyed) return
        cancelPendingOtgLeftClickFallback()
        val (nx, ny) = normalizeViewPoint(x, y)
        val runnable = Runnable {
            pendingOtgLeftClickFallbackRunnable = null
            if (isWebViewDestroyed || otgPrimaryDragActive) return@Runnable
            val pressAgeMs = (SystemClock.uptimeMillis() - downUptimeMs + 12L).coerceIn(30L, 160L)
            val js = String.format(
                Locale.US,
                "(function(){var now=Date.now(),t=window.__canvaliteLastTrustedClickTs||0;if(t>(now-%d))return 'trusted';if(window.__canvaliteMouseLeftClick)return window.__canvaliteMouseLeftClick(%.5f,%.5f,1,%b,%b,%b);return 'nohook';})();",
                pressAgeMs, nx, ny, ctrl, shift, alt
            )
            evaluateJavascript(js, null)
        }
        pendingOtgLeftClickFallbackRunnable = runnable
        postDelayed(runnable, 24L)
    }

    private fun scheduleOtgFastDragRescueFallback(
        downX: Float,
        downY: Float,
        upX: Float,
        upY: Float,
        downUptimeMs: Long,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean
    ) {
        if (isWebViewDestroyed) return
        val (downNx, downNy) = normalizeViewPoint(downX, downY)
        val (upNx, upNy) = normalizeViewPoint(upX, upY)
        val seq = otgJsDragSeq
        postDelayed({
            if (isWebViewDestroyed || otgPrimaryDragActive || seq != otgJsDragSeq) return@postDelayed
            val dragWindowMs = (SystemClock.uptimeMillis() - downUptimeMs + 20L).coerceIn(45L, 260L)
            val js = String.format(
                Locale.US,
                "(function(){var now=Date.now(),t=window.__canvaliteLastTrustedPointerDragMoveTs||0;if(t>(now-%d))return 'trusted';if(window.__canvaliteMouseDragStart)window.__canvaliteMouseDragStart(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseDragMove)window.__canvaliteMouseDragMove(%.5f,%.5f,%b,%b,%b);if(window.__canvaliteMouseDragEnd)window.__canvaliteMouseDragEnd(%.5f,%.5f,%b,%b,%b);return 'rescued';})();",
                dragWindowMs,
                downNx, downNy, ctrl, shift, alt,
                upNx, upNy, ctrl, shift, alt,
                upNx, upNy, ctrl, shift, alt
            )
            evaluateJavascript(js, null)
        }, 20L)
    }

    internal fun handleCtrlWheelZoomFallback(
        nx: Float,
        ny: Float,
        deltaX: Float,
        deltaY: Float,
        zoomIn: Boolean
    ) {
        if (isWebViewDestroyed) return
        val js = String.format(
            Locale.US,
            "(function(){var now=Date.now(),tTs=window.__canvaliteLastTrustedWheelTs||0,tCtrl=!!window.__canvaliteLastTrustedWheelCtrl,tPrev=!!window.__canvaliteLastTrustedWheelDefaultPrevented,tSeq=window.__canvaliteLastTrustedCtrlWheelSeq||0,cSeq=window.__canvaliteLastConsumedCtrlWheelSeq||0;if(tCtrl&&(now-tTs)<=45&&tSeq>cSeq){window.__canvaliteLastConsumedCtrlWheelSeq=cSeq+1;return tPrev?'canceled':'zoom_native';}if(window.__canvaliteWheelFallback){var r=window.__canvaliteWheelFallback(%.5f,%.5f,%.2f,%.2f,true);if(r==='canceled'||window.__canvaliteLastWheelCanceled)return 'canceled';}return 'zoom_native';})();",
            nx, ny, deltaX, deltaY
        )
        evaluateJavascript(js) { raw ->
            if (isWebViewDestroyed) return@evaluateJavascript
            if (decodeJsString(raw) == "zoom_native") {
                zoomViewportByFactor(if (zoomIn) 1.12f else 0.89f)
            }
        }
    }

    private fun dispatchScrollWithCtrlToSuper(event: MotionEvent): Boolean {
        val count = event.pointerCount.coerceAtLeast(1)
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().also { event.getPointerProperties(i, it) }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().also { event.getPointerCoords(i, it) }
        }
        val ctrlEvent = MotionEvent.obtain(
            event.downTime,
            event.eventTime,
            event.action,
            count,
            props,
            coords,
            event.metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON,
            event.buttonState,
            event.xPrecision,
            event.yPrecision,
            event.deviceId,
            event.edgeFlags,
            event.source,
            event.flags
        )
        return try {
            super.onGenericMotionEvent(ctrlEvent)
        } finally {
            ctrlEvent.recycle()
        }
    }

    private fun cancelPendingOtgRightClickFallback() {
        pendingOtgRightClickRunnable?.let { removeCallbacks(it) }
        pendingOtgRightClickRunnable = null
    }

    private fun scheduleOtgRightClickFallback(x: Float, y: Float) {
        if (isWebViewDestroyed || secondaryFallbackPostedInPress) return
        secondaryFallbackPostedInPress = true
        cancelPendingOtgRightClickFallback()
        val nx = (x / width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val ny = (y / height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val windowMs = (System.currentTimeMillis() - secondaryPressMs + 160L).coerceIn(220L, 4000L)
        val runnable = Runnable {
            pendingOtgRightClickRunnable = null
            if (isWebViewDestroyed) return@Runnable
            val js = String.format(
                Locale.US,
                "(function(){var now=Date.now(),last=window.__canvaliteLastContextMenuTs||0;if(last>0&&(now-last)<%d){window.__canvaliteLastContextMenuTs=0;return 'native';}if(window.__canvaliteMouseHover)window.__canvaliteMouseHover(%.5f,%.5f);if(window.__canvaliteRightClick)window.__canvaliteRightClick(%.5f,%.5f);return 'fallback';})();",
                windowMs, nx, ny, nx, ny
            )
            evaluateJavascript(js, null)
        }
        pendingOtgRightClickRunnable = runnable
        postDelayed(runnable, 35L)
    }

    private fun dispatchOtgMiddleClickAt(x: Float, y: Float) {
        val callback = onOtgMiddleClickUrl ?: return
        if (isWebViewDestroyed) return
        val nx = (x / width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val ny = (y / height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val js = String.format(
            Locale.US,
            "(function(){try{var vv=window.visualViewport;var cx=vv?(vv.offsetLeft+%.5f*vv.width):(%.5f*window.innerWidth);var cy=vv?(vv.offsetTop+%.5f*vv.height):(%.5f*window.innerHeight);var el=document.elementFromPoint(cx,cy);while(el&&el.shadowRoot&&el.shadowRoot.elementFromPoint){var d=el.shadowRoot.elementFromPoint(cx,cy);if(!d||d===el)break;el=d;}var link=el&&el.closest?el.closest('a[href]'):null;while(!link&&el){if(el.tagName==='A'&&el.href){link=el;break;}el=el.parentElement;}if(link&&link.href)return link.href;}catch(_){}return '';})();",
            nx, nx, ny, ny
        )
        evaluateJavascript(js) { raw ->
            if (isWebViewDestroyed) return@evaluateJavascript
            val resolved = decodeJsString(raw)?.trim() ?: return@evaluateJavascript
            if (resolved.startsWith("http://", ignoreCase = true) || resolved.startsWith("https://", ignoreCase = true)) {
                callback(resolved)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                physicalCtrlDown = true
            } else if (event.action == KeyEvent.ACTION_UP) {
                physicalCtrlDown = false
            }
        }

        if (hasFocus() && handleOtgKeyboardShortcut(event)) {
            return true
        }

        val handled = super.dispatchKeyEvent(event)
        if (!handled && hasFocus() && shouldKeepEditorKeyInWebView(event)) {
            return true
        }
        return handled
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val handled = super.onKeyDown(keyCode, event)
        if (!handled && hasFocus() && shouldKeepEditorKeyInWebView(event)) {
            return true
        }
        return handled
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val handled = super.onKeyUp(keyCode, event)
        if (!handled && hasFocus() && shouldKeepEditorKeyInWebView(event)) {
            return true
        }
        return handled
    }

    private fun handleOtgKeyboardShortcut(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            return suppressedKeyUpCodes.remove(keyCode)
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false

        val ctrl = event.isCtrlPressed || physicalCtrlDown || externalCtrlDown
        val alt = event.isAltPressed
        val shift = event.isShiftPressed

        val matched = when {
            keyCode == KeyEvent.KEYCODE_F5 && !ctrl && !alt -> {
                if (event.repeatCount == 0) reload()
                true
            }
            keyCode == KeyEvent.KEYCODE_R && ctrl && !alt -> {
                if (event.repeatCount == 0) reload()
                true
            }
            keyCode == KeyEvent.KEYCODE_T && ctrl && !alt && !shift -> {
                if (event.repeatCount == 0) onOtgShortcutAction?.invoke("new_tab")
                true
            }
            keyCode == KeyEvent.KEYCODE_W && ctrl && !alt && !shift -> {
                if (event.repeatCount == 0) onOtgShortcutAction?.invoke("close_tab")
                true
            }
            keyCode == KeyEvent.KEYCODE_TAB && ctrl && !alt -> {
                if (event.repeatCount == 0) onOtgShortcutAction?.invoke("next_tab")
                true
            }
            (keyCode == KeyEvent.KEYCODE_EQUALS || keyCode == KeyEvent.KEYCODE_PLUS || keyCode == KeyEvent.KEYCODE_NUMPAD_ADD) && ctrl && !alt -> {
                zoomViewportByFactor(1.14f)
                true
            }
            (keyCode == KeyEvent.KEYCODE_MINUS || keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT) && ctrl && !alt -> {
                zoomViewportByFactor(0.87f)
                true
            }
            (keyCode == KeyEvent.KEYCODE_0 || keyCode == KeyEvent.KEYCODE_NUMPAD_0) && ctrl && !alt && !shift -> {
                if (event.repeatCount == 0) applyAutoFit()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT && alt && !ctrl -> {
                if (event.repeatCount == 0 && canGoBack()) goBack()
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && alt && !ctrl -> {
                if (event.repeatCount == 0 && canGoForward()) goForward()
                true
            }
            else -> false
        }
        if (matched) {
            suppressedKeyUpCodes.add(keyCode)
        }
        return matched
    }

    private fun shouldKeepEditorKeyInWebView(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val ctrl = event.isCtrlPressed || physicalCtrlDown || externalCtrlDown
        val alt = event.isAltPressed
        return when (keyCode) {
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_SPACE -> true
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> !alt
            KeyEvent.KEYCODE_C,
            KeyEvent.KEYCODE_V,
            KeyEvent.KEYCODE_X,
            KeyEvent.KEYCODE_Z,
            KeyEvent.KEYCODE_Y,
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_D -> ctrl && !alt
            else -> false
        }
    }

    private fun resetTransientOtgInputState() {
        physicalCtrlDown = false
        secondaryButtonDown = false
        pendingTouchBack = false
        pendingTouchForward = false
        pendingTouchMiddle = false
        sideButtonHandledInPress = false
        middleButtonHandledInPress = false
        secondaryFallbackPostedInPress = false
        suppressedKeyUpCodes.clear()
        cancelPendingOtgRightClickFallback()
        cancelPendingOtgLeftClickFallback()
        clearOtgPrimaryDragState(endJsDragIfActive = !isWebViewDestroyed)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (!focused) {
            resetTransientOtgInputState()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            externalCtrlDown = false
            resetTransientOtgInputState()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isWebViewDestroyed && width > 0 && !url.isNullOrBlank() && url != "about:blank" && !isAuthOrChallengeForMode(url)) {
            post { applyAutoFit() }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isWebViewDestroyed && w > 0 && h > 0 && (w != oldw || h != oldh)) {
            if (w != oldw) {
                installOrRefreshDocumentStartScript()
                if (!isAuthOrChallengeForMode(url)) {
                    post { applyAutoFit() }
                }
            } else if (!url.isNullOrBlank() && url != "about:blank" && !isAuthOrChallengeForMode(url)) {
                post {
                    if (!isWebViewDestroyed) {
                        evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
                    }
                }
            }
        }
    }

    override fun destroy() {
        isWebViewDestroyed = true
        externalCtrlDown = false
        resetTransientOtgInputState()
        pendingAutoFitRunnable?.let { removeCallbacks(it) }
        pendingAutoFitRunnable = null
        docStartScriptRef?.remove()
        docStartScriptRef = null
        otgTrackerScriptRef?.remove()
        otgTrackerScriptRef = null
        onFirstMouseTapFocus = null
        onOtgMiddleClickUrl = null
        onOtgShortcutAction = null
        onSoftKeyboardRequested = null
        super.destroy()
    }
}
