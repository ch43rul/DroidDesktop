package com.canvalite.desktop.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvaConfigTest {

    @Test
    fun `desktop user agent contains linux desktop chrome without mobile or wv`() {
        val ua = CanvaConfig.formatDesktopUserAgent("132.0.6834.12")
        assertTrue(ua.contains("X11; Linux x86_64"))
        assertTrue(ua.contains("Chrome/132.0.0.0"))
        assertFalse(ua.contains("Mobile"))
        assertFalse(ua.contains("; wv"))
    }

    @Test
    fun `canva, oauth, and verification challenge domains are allowed in canva workspace`() {
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://www.canva.com/design/DA123/edit"))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://static.canva.com/app.js"))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://accounts.google.com/o/oauth2/v2/auth"))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://auth.canva.com/login"))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://challenges.cloudflare.com/cdn-cgi/challenge-platform"))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://www.google.com/recaptcha/api2/anchor"))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("blob:https://www.canva.com/1234-5678"))
        assertTrue(CanvaConfig.isAuthOrChallengeHost("https://auth.canva.com/login"))
        assertTrue(CanvaConfig.isAuthOrChallengeHost("https://challenges.cloudflare.com/turnstile"))
        assertFalse(CanvaConfig.isAuthOrChallengeHost("https://www.canva.com/projects"))
    }

    @Test
    fun `desktop browser workspace allows arbitrary http and https hosts while blocking mobile app redirects`() {
        assertFalse(CanvaConfig.isUrlAllowedInWebView("https://example.com", allowAllHosts = false))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://example.com", allowAllHosts = true))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("https://www.youtube.com/watch?v=123", allowAllHosts = true))
        assertTrue(CanvaConfig.isUrlAllowedInWebView("http://localhost:8080", allowAllHosts = true))
        assertFalse(CanvaConfig.isUrlAllowedInWebView("intent://design/#Intent;package=com.canva.editor;end", allowAllHosts = true))
        assertFalse(CanvaConfig.isUrlAllowedInWebView("canva://open", allowAllHosts = true))
        assertFalse(CanvaConfig.isUrlAllowedInWebView("javascript:alert(1)", allowAllHosts = true))
    }

    @Test
    fun `strict auth check distinguishes google search from recaptcha and oauth`() {
        assertFalse(CanvaConfig.isStrictAuthOrChallengeHost("https://www.google.com/search?q=canva"))
        assertTrue(CanvaConfig.isStrictAuthOrChallengeHost("https://www.google.com/recaptcha/api2/anchor"))
        assertTrue(CanvaConfig.isStrictAuthOrChallengeHost("https://accounts.google.com/signin"))
        assertTrue(CanvaConfig.isStrictAuthOrChallengeHost("https://challenges.cloudflare.com/cdn-cgi/challenge-platform"))
    }

    @Test
    fun `normalizeInputUrlOrSearch formats domains, URLs, blanks, and Google queries`() {
        assertEquals(CanvaConfig.DEFAULT_BROWSER_URL, CanvaConfig.normalizeInputUrlOrSearch("   "))
        assertEquals("https://youtube.com", CanvaConfig.normalizeInputUrlOrSearch("youtube.com"))
        assertEquals("https://github.com/trending", CanvaConfig.normalizeInputUrlOrSearch("https://github.com/trending"))
        assertEquals("http://localhost:3000", CanvaConfig.normalizeInputUrlOrSearch("HTTP://localhost:3000"))
        assertEquals(
            "https://www.google.com/search?q=desain+poster+modern",
            CanvaConfig.normalizeInputUrlOrSearch("desain poster modern")
        )
    }

    @Test
    fun `mobile app redirects are blocked cleanly`() {
        assertTrue(CanvaConfig.isMobileAppRedirect("intent://design/#Intent;package=com.canva.editor;end"))
        assertTrue(CanvaConfig.isMobileAppRedirect("canva://open"))
        assertTrue(CanvaConfig.isMobileAppRedirect("https://play.google.com/store/apps/details?id=com.canva.editor"))
        assertFalse(CanvaConfig.isUrlAllowedInWebView("intent://open"))
    }

    @Test
    fun `ad tracker domains are blocked without blocking auth telemetry`() {
        assertTrue(CanvaConfig.isTrackerUrl("https://ad.doubleclick.net/pixel"))
        assertTrue(CanvaConfig.isTrackerUrl("https://analytics.tiktok.com/i18n/pixel/events.js"))
        assertFalse(CanvaConfig.isTrackerUrl("https://www.canva.com/projects"))
        assertFalse(CanvaConfig.isTrackerUrl("https://challenges.cloudflare.com/turnstile"))
    }

    @Test
    fun `host extraction handles ports and paths`() {
        assertEquals("www.canva.com", CanvaConfig.extractHost("https://www.canva.com:443/projects?a=1"))
        assertEquals(null, CanvaConfig.extractHost("javascript:void(0)"))
    }
}
