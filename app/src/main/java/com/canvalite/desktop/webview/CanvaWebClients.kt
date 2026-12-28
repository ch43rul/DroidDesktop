package com.canvalite.desktop.webview

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.canvalite.desktop.config.CanvaConfig
import java.io.ByteArrayInputStream

interface CanvaWebEventListener {
    fun onPageMetadataChanged(webView: CanvaWebView, title: String?, url: String?)
    fun onProgressChanged(webView: CanvaWebView, progress: Int)
    fun onOpenNewTab(childWebView: CanvaWebView)
    fun onOpenFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>,
        allowMultiple: Boolean
    )
    fun onExternalUrlBlockedOrOpened(url: String, isMobileRedirect: Boolean)
    fun onOpenUrlInNewTab(url: String) {}
}

class CanvaWebViewClient(
    private val context: Context,
    private val listener: CanvaWebEventListener,
    private val allowAllHosts: Boolean = false
) : WebViewClient() {

    private fun isAuthOrChallengeForMode(url: String?, effectiveAllowAll: Boolean): Boolean {
        return if (effectiveAllowAll) {
            CanvaConfig.isStrictAuthOrChallengeHost(url)
        } else {
            CanvaConfig.isAuthOrChallengeHost(url)
        }
    }

    private fun isDesktopTargetForMode(url: String?, effectiveAllowAll: Boolean): Boolean {
        if (url.isNullOrBlank()) return false
        if (effectiveAllowAll) {
            return (url.startsWith("http://", ignoreCase = true) ||
                url.startsWith("https://", ignoreCase = true)) &&
                !CanvaConfig.isStrictAuthOrChallengeHost(url)
        }
        return CanvaConfig.isCanvaUrl(url)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url.toString()
        if (CanvaConfig.isMobileAppRedirect(url)) {
            listener.onExternalUrlBlockedOrOpened(url, isMobileRedirect = true)
            return true
        }
        // Allow embedded iframes (Cloudflare Turnstile, reCAPTCHA, Canva login frames)
        if (!request.isForMainFrame) {
            return false
        }
        val effectiveAllowAll = allowAllHosts || (view is CanvaWebView && view.allowAllHosts)
        if (CanvaConfig.isUrlAllowedInWebView(url, effectiveAllowAll)) {
            return false
        }
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            openExternalBrowser(url)
            listener.onExternalUrlBlockedOrOpened(url, isMobileRedirect = false)
            return true
        }
        return true
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val url = request.url.toString()
        if (CanvaConfig.isTrackerUrl(url)) {
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                204,
                "No Content",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0))
            )
        }
        return super.shouldInterceptRequest(view, request)
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        if (view is CanvaWebView) {
            if (!url.isNullOrBlank() && url != "about:blank") {
                view.injectDesktopScriptNow()
            }
            listener.onPageMetadataChanged(view, view.title, url)
        }
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        if (view is CanvaWebView && !url.isNullOrBlank() && url != "about:blank") {
            listener.onPageMetadataChanged(view, view.title, url)
            val effectiveAllowAll = allowAllHosts || view.allowAllHosts
            val routeKey = try {
                Uri.parse(url).path ?: url
            } catch (_: Exception) {
                url
            }
            if (view.lastAppliedRouteKey != routeKey) {
                view.lastAppliedRouteKey = routeKey
                if (!isAuthOrChallengeForMode(url, effectiveAllowAll) && isDesktopTargetForMode(url, effectiveAllowAll)) {
                    view.postDelayed({
                        val currentUrl = view.url
                        if (!isAuthOrChallengeForMode(currentUrl, effectiveAllowAll)) {
                            view.applyAutoFit()
                        }
                    }, 220L)
                }
            }
        }
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        android.webkit.CookieManager.getInstance().flush()
        if (view is CanvaWebView) {
            if (url.isNullOrBlank() || url == "about:blank") {
                listener.onPageMetadataChanged(view, view.title, url)
                return
            }
            val effectiveAllowAll = allowAllHosts || view.allowAllHosts
            view.lastAppliedRouteKey = try {
                Uri.parse(url).path ?: url
            } catch (_: Exception) {
                url
            }
            val isAuth = isAuthOrChallengeForMode(url, effectiveAllowAll)
            if (!isAuth && view.needsDocStartVerification && !view.didOneTimeDocStartReload && isDesktopTargetForMode(url, effectiveAllowAll)) {
                view.evaluateJavascript(
                    "window.__canvaliteDocStartRan === true ? '1' : '0';"
                ) { res ->
                    val docStartOk = res?.contains("1") == true
                    view.needsDocStartVerification = false
                    if (!docStartOk && !view.didOneTimeDocStartReload) {
                        view.didOneTimeDocStartReload = true
                        view.installOrRefreshDocumentStartScript()
                        view.reload()
                        return@evaluateJavascript
                    }
                    view.injectDesktopScriptNow()
                    view.applyAutoFit()
                }
            } else {
                view.needsDocStartVerification = false
                view.injectDesktopScriptNow()
                if (!isAuth) {
                    view.applyAutoFit()
                }
            }
            listener.onPageMetadataChanged(view, view.title, url)
        }
    }

    override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
        super.onScaleChanged(view, oldScale, newScale)
        if (view is CanvaWebView) {
            view.currentScale = newScale
            view.hasObservedScale = true
        }
    }

    private fun openExternalBrowser(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }
}

class CanvaWebChromeClient(
    private val context: Context,
    private val listener: CanvaWebEventListener,
    private val allowAllHosts: Boolean = false
) : WebChromeClient() {

    override fun onReceivedTitle(view: WebView?, title: String?) {
        super.onReceivedTitle(view, title)
        if (view is CanvaWebView) {
            listener.onPageMetadataChanged(view, title, view.url)
        }
    }

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        super.onProgressChanged(view, newProgress)
        if (view is CanvaWebView) {
            listener.onProgressChanged(view, newProgress)
        }
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams?
    ): Boolean {
        val accept = fileChooserParams?.acceptTypes ?: arrayOf("*/*")
        val multiple = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
        listener.onOpenFileChooser(filePathCallback, accept, multiple)
        return true
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val effectiveAllowAllHosts = allowAllHosts || (view is CanvaWebView && view.allowAllHosts)
        val childWebView = CanvaWebView(context)
        childWebView.allowAllHosts = effectiveAllowAllHosts
        childWebView.needsDocStartVerification = true
        if (view is CanvaWebView) {
            childWebView.inheritedWidthPx = view.width
            childWebView.suppressLongPressContextMenu = view.suppressLongPressContextMenu
            childWebView.setDesktopWidthPreset(view.desktopWidthPx, reapplyAutoFit = false)
        }

        var routed = false
        var oauthDialog: OAuthPopupDialog? = null

        fun isPopupAuthOrChallenge(url: String?): Boolean {
            return if (effectiveAllowAllHosts) {
                CanvaConfig.isStrictAuthOrChallengeHost(url)
            } else {
                CanvaConfig.isAuthOrChallengeHost(url)
            }
        }

        fun isPopupOAuthFlow(url: String?): Boolean {
            return if (effectiveAllowAllHosts) {
                CanvaConfig.isStrictAuthOrChallengeHost(url)
            } else {
                CanvaConfig.isOAuthUrl(url)
            }
        }

        fun shouldPromoteToTab(url: String?): Boolean {
            return if (effectiveAllowAllHosts) {
                CanvaConfig.isUrlAllowedInWebView(url, allowAllHosts = true)
            } else {
                CanvaConfig.isCanvaUrl(url)
            }
        }

        fun promoteChildToCanvaTab(targetUrl: String?, injectNow: Boolean) {
            childWebView.webViewClient = CanvaWebViewClient(context, listener, effectiveAllowAllHosts)
            childWebView.webChromeClient = CanvaWebChromeClient(context, listener, effectiveAllowAllHosts)
            childWebView.setDownloadListener(CanvaDownloadListener(context) { childWebView })
            // Re-install document-start script on the popup AwContents attached via WebViewTransport
            childWebView.installOrRefreshDocumentStartScript()
            if (injectNow && !targetUrl.isNullOrBlank() && targetUrl != "about:blank" && !isPopupAuthOrChallenge(targetUrl)) {
                childWebView.injectDesktopScriptNow()
            }
            listener.onOpenNewTab(childWebView)
            listener.onPageMetadataChanged(childWebView, childWebView.title, targetUrl)
            if (!isPopupAuthOrChallenge(targetUrl)) {
                childWebView.postDelayed({ childWebView.applyAutoFit() }, 180L)
            }
        }

        childWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                w: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                if (CanvaConfig.isMobileAppRedirect(url)) {
                    listener.onExternalUrlBlockedOrOpened(url, isMobileRedirect = true)
                    return true
                }
                if (!request.isForMainFrame) {
                    return false
                }
                if (!routed && url != "about:blank") {
                    routed = true
                    if (isPopupOAuthFlow(url)) {
                        oauthDialog = OAuthPopupDialog(context, childWebView) {
                            childWebView.destroy()
                        }.also { it.show() }
                        return false
                    }
                    if (shouldPromoteToTab(url)) {
                        promoteChildToCanvaTab(url, injectNow = false)
                        return false
                    }
                    if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (_: Exception) {
                        }
                        childWebView.destroy()
                        return true
                    }
                }
                return !CanvaConfig.isUrlAllowedInWebView(url, effectiveAllowAllHosts)
            }

            override fun shouldInterceptRequest(
                w: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                if (CanvaConfig.isTrackerUrl(request.url.toString())) {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        204,
                        "No Content",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(w, request)
            }

            override fun onPageStarted(w: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(w, url, favicon)
                if (url.isNullOrBlank() || url == "about:blank") return
                childWebView.installOrRefreshDocumentStartScript()
                if (!isPopupAuthOrChallenge(url)) {
                    childWebView.injectDesktopScriptNow()
                }
                if (!routed) {
                    routed = true
                    if (isPopupOAuthFlow(url)) {
                        oauthDialog = OAuthPopupDialog(context, childWebView) {
                            childWebView.destroy()
                        }.also { it.show() }
                    } else if (shouldPromoteToTab(url)) {
                        promoteChildToCanvaTab(url, injectNow = false)
                    }
                }
            }

            override fun onPageFinished(w: WebView, url: String?) {
                super.onPageFinished(w, url)
                if (!routed && !url.isNullOrBlank() && url != "about:blank" && shouldPromoteToTab(url) && !isPopupOAuthFlow(url)) {
                    routed = true
                    promoteChildToCanvaTab(url, injectNow = true)
                }
            }
        }

        childWebView.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                oauthDialog?.dismiss()
            }
        }

        transport.webView = childWebView
        resultMsg.sendToTarget()
        // resultMsg delivers popup AwContents asynchronously on the main looper; re-attach script right after swap
        childWebView.post {
            childWebView.installOrRefreshDocumentStartScript()
        }
        return true
    }
}
