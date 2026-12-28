package com.canvalite.desktop.config

import java.net.URI
import java.net.URLEncoder
import java.util.Locale

object CanvaConfig {
    const val APP_NAME = "CanvaLite Desktop"
    const val TARGET_URL = "https://www.canva.com"
    const val PROJECTS_URL = "https://www.canva.com/projects"
    const val DEFAULT_BROWSER_URL = "https://www.google.com"

    val DESKTOP_WIDTH_PRESETS = listOf(1280, 1366, 1600, 1920)
    const val DEFAULT_DESKTOP_WIDTH = 1366

    val ALLOWED_CANVA_HOSTS = listOf(
        "canva.com",
        "canva.cn",
        "canva.site",
        "canva-static.com",
        "cloudfront.net"
    )

    val OAUTH_AND_CHALLENGE_HOSTS = listOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "appleid.apple.com",
        "login.microsoftonline.com",
        "login.live.com",
        "facebook.com",
        "m.facebook.com",
        "auth.canva.com",
        "canva.auth0.com",
        "challenges.cloudflare.com",
        "cloudflare.com",
        "hcaptcha.com",
        "recaptcha.net",
        "www.google.com",
        "gstatic.com",
        "arkoselabs.com",
        "funcaptcha.com",
        "stripe.com"
    )

    val STRICT_AUTH_AND_CHALLENGE_HOSTS = listOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "appleid.apple.com",
        "login.microsoftonline.com",
        "login.live.com",
        "auth.canva.com",
        "login.canva.com",
        "canva.auth0.com",
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "recaptcha.net",
        "arkoselabs.com",
        "funcaptcha.com"
    )

    // Block intrusive ad pixels without breaking Canva auth, Turnstile, or login telemetry
    val BLOCKED_TRACKER_HOSTS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "analytics.tiktok.com",
        "bat.bing.com",
        "hotjar.com"
    )

    /**
     * Uses standard Chrome Android "Desktop site" User-Agent so desktop layout is served
     * while staying consistent with the underlying Linux/Android WebView stack during
     * Cloudflare Turnstile / email verification checks.
     */
    fun formatDesktopUserAgent(chromeMajorVersion: String = "131"): String {
        val cleanMajor = chromeMajorVersion.trim().takeWhile { it.isDigit() }.ifEmpty { "131" }
        return "Mozilla/5.0 (X11; Linux x86_64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$cleanMajor.0.0.0 Safari/537.36"
    }

    fun normalizeInputUrlOrSearch(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return DEFAULT_BROWSER_URL
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("https://")) {
            return if (trimmed.startsWith("https://")) trimmed else "https://" + trimmed.substring(8)
        }
        if (lower.startsWith("http://")) {
            return if (trimmed.startsWith("http://")) trimmed else "http://" + trimmed.substring(7)
        }
        val hasWhitespace = trimmed.any { it.isWhitespace() }
        if (!hasWhitespace && !trimmed.contains("://")) {
            val hostPart = trimmed
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
            val isNonHttpScheme = lower.startsWith("javascript:") ||
                lower.startsWith("data:") ||
                lower.startsWith("blob:") ||
                lower.startsWith("about:") ||
                lower.startsWith("file:") ||
                lower.startsWith("intent:") ||
                lower.startsWith("canva:") ||
                lower.startsWith("market:")
            if (!isNonHttpScheme &&
                hostPart.contains('.') &&
                !hostPart.startsWith('.') &&
                !hostPart.endsWith('.') &&
                !hostPart.contains("..")
            ) {
                return "https://$trimmed"
            }
        }
        return "https://www.google.com/search?q=" + URLEncoder.encode(trimmed, "UTF-8")
    }

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = URI(url.trim())
            uri.host?.lowercase(Locale.US)?.trimEnd('.')
        } catch (_: Exception) {
            val lower = url.trim().lowercase(Locale.US)
            val withoutScheme = when {
                lower.startsWith("https://") -> lower.removePrefix("https://")
                lower.startsWith("http://") -> lower.removePrefix("http://")
                else -> return null
            }
            val authority = withoutScheme.substringBefore('/')
            val hostOnly = authority.substringBefore(':').substringAfterLast('@')
            hostOnly.ifBlank { null }
        }
    }

    private fun hostMatches(host: String, domain: String): Boolean {
        return host == domain || host.endsWith(".$domain")
    }

    fun isMobileAppRedirect(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.trim().lowercase(Locale.US)
        if (lower.startsWith("intent://") ||
            lower.startsWith("canva://") ||
            lower.startsWith("market://")
        ) {
            return true
        }
        val host = extractHost(lower) ?: return false
        return host == "play.google.com" && lower.contains("com.canva.editor")
    }

    fun isCanvaUrl(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        return ALLOWED_CANVA_HOSTS.any { hostMatches(host, it) }
    }

    fun isOAuthUrl(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        return OAUTH_AND_CHALLENGE_HOSTS.any { hostMatches(host, it) }
    }

    fun isAuthOrChallengeHost(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        if (host == "auth.canva.com" || host == "login.canva.com") return true
        return OAUTH_AND_CHALLENGE_HOSTS.any { hostMatches(host, it) }
    }

    fun isStrictAuthOrChallengeHost(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        if (host == "www.google.com") {
            val path = try {
                URI(url!!.trim()).path?.lowercase(Locale.US) ?: ""
            } catch (_: Exception) {
                ""
            }
            return path.startsWith("/recaptcha")
        }
        return STRICT_AUTH_AND_CHALLENGE_HOSTS.any { hostMatches(host, it) }
    }

    fun isUrlAllowedInWebView(url: String?, allowAllHosts: Boolean = false): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.trim().lowercase(Locale.US)
        if (isMobileAppRedirect(lower)) return false
        if (lower.startsWith("about:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("data:")
        ) {
            return true
        }
        if (allowAllHosts) {
            return lower.startsWith("http://") || lower.startsWith("https://")
        }
        return isCanvaUrl(lower) || isOAuthUrl(lower)
    }

    fun isTrackerUrl(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        return BLOCKED_TRACKER_HOSTS.any { hostMatches(host, it) }
    }
}
