package com.canvalite.desktop.webview

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast

class CanvaDownloadListener(
    private val context: Context,
    private val webViewProvider: () -> WebView?
) : DownloadListener {

    override fun onDownloadStart(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimetype: String,
        contentLength: Long
    ) {
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)

        if (url.startsWith("blob:", ignoreCase = true) || url.startsWith("data:", ignoreCase = true)) {
            if (url.startsWith("data:", ignoreCase = true)) {
                CanvaJsBridge(context).saveBase64Download(url, fileName, mimetype)
            } else {
                val escapedUrl = url.replace("'", "\\'")
                val escapedName = fileName.replace("'", "\\'")
                webViewProvider()?.evaluateJavascript(
                    "window.__canvaliteFetchBlob && window.__canvaliteFetchBlob('$escapedUrl', '$escapedName');",
                    null
                )
            }
            return
        }

        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimetype)
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
                addRequestHeader("User-Agent", userAgent)
                setTitle(fileName)
                setDescription("Mengunduh file dari CanvaLite Desktop")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "CanvaLite/$fileName"
                )
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(context, "Mengunduh $fileName...", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(
                context,
                "Gagal memulai unduhan: ${e.localizedMessage ?: "error"}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
