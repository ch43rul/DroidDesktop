package com.canvalite.desktop.webview

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

class CanvaJsBridge(
    private val context: Context,
    private val onRequestKeyboard: (() -> Unit)? = null
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun requestSoftKeyboard() {
        mainHandler.post { onRequestKeyboard?.invoke() }
    }

    @JavascriptInterface
    fun saveBase64Download(dataUrl: String, suggestedName: String, mimeTypeHint: String) {
        try {
            val commaIdx = dataUrl.indexOf(',')
            val header = if (commaIdx > 0) dataUrl.substring(0, commaIdx) else ""
            val base64Payload = if (commaIdx > 0) dataUrl.substring(commaIdx + 1) else dataUrl
            val bytes = Base64.decode(base64Payload, Base64.DEFAULT)

            val parsedMime = header
                .substringAfter("data:", "")
                .substringBefore(";", "")
                .ifBlank { mimeTypeHint.ifBlank { "application/octet-stream" } }

            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(parsedMime)
            val sanitizedBase = suggestedName
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .ifBlank { "canva-export-${System.currentTimeMillis()}" }
            val finalFileName = if (ext != null && !sanitizedBase.contains('.')) {
                "$sanitizedBase.$ext"
            } else {
                sanitizedBase
            }

            saveBytesToDownloads(bytes, finalFileName, parsedMime)
            mainHandler.post {
                Toast.makeText(
                    context,
                    "Disimpan ke Downloads/CanvaLite: $finalFileName",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (e: Exception) {
            mainHandler.post {
                Toast.makeText(
                    context,
                    "Gagal menyimpan ekspor: ${e.localizedMessage ?: "error"}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun saveBytesToDownloads(bytes: ByteArray, fileName: String, mimeType: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/CanvaLite"
                )
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Cannot create MediaStore entry")
            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
            } ?: throw IllegalStateException("Cannot open output stream")
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "CanvaLite"
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { it.write(bytes) }
        }
    }
}
