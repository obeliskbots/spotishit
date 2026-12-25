/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.music.spotui.ui.components.Haptics
import java.util.Locale

/**
 * Configures an Android [WebView] for third-party OAuth sign-in flows (Google, Facebook, and
 * Apple) used by Spotify's login page.
 *
 * Android WebView appends a `wv` user-agent token and an `X-Requested-With` package header by
 * default, which causes Google's OAuth endpoints to reject the request. This helper configures a
 * standard mobile Chrome user-agent derived from the system WebView version, clears the
 * `X-Requested-With` allowlist when supported by AndroidX WebKit, enables third-party cookies and
 * popup windows, and keeps external-app scheme redirects inside the web OAuth flow so the
 * resulting session cookie is stored in the WebView cookie jar.
 */
object SocialLoginWebViewSupport {

    private val CHROME_VERSION_REGEX = Regex("Chrome/([0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+)")
    private const val FALLBACK_CHROME_VERSION = "131.0.0.0"

    /** Decision returned by [resolveNavigationAction] for a main-frame URL load. */
    sealed class NavigationAction {
        /** Let the WebView load the URL normally. */
        data object Allow : NavigationAction()

        /** Redirect the WebView to a safe HTTPS fallback URL extracted from an intent URI. */
        data class LoadFallback(val url: String) : NavigationAction()

        /** Ignore the navigation so the OAuth flow remains inside the WebView. */
        data object Block : NavigationAction()
    }

    /**
     * Builds a standard mobile Chrome user-agent string from [defaultUserAgent], preserving the
     * installed Chromium version while omitting Android WebView markers (`; wv` and `Version/x.y`).
     */
    @JvmStatic
    fun buildMobileChromeUserAgent(defaultUserAgent: String?): String {
        val version = defaultUserAgent
            ?.let { CHROME_VERSION_REGEX.find(it)?.groupValues?.getOrNull(1) }
            ?: FALLBACK_CHROME_VERSION
        return "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version Mobile Safari/537.36"
    }

    /**
     * WebView versions below this Chrome major version are reported as out of date on the
     * sign-in chooser. Spotify's sign-in pages are built for current browsers, and an old system
     * WebView can show the page's own error message instead of the form.
     */
    const val OUTDATED_WEBVIEW_MAJOR = 100

    /** The Chrome major version of the installed system WebView, or null when it cannot be read. */
    fun webViewMajorVersion(context: Context): Int? {
        val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull() ?: return null
        return CHROME_VERSION_REGEX.find(defaultUa)?.groupValues?.getOrNull(1)
            ?.substringBefore('.')?.toIntOrNull()
    }

    /** The installed WebView's major version when it is below [OUTDATED_WEBVIEW_MAJOR], else null. */
    fun outdatedWebViewMajor(context: Context): Int? =
        webViewMajorVersion(context)?.takeIf { it < OUTDATED_WEBVIEW_MAJOR }

    /** Builds a clean mobile Chrome user-agent string for [context]. */
    @JvmStatic
    fun buildMobileChromeUserAgent(context: Context): String {
        val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
        return buildMobileChromeUserAgent(defaultUa)
    }

    /**
     * Applies OAuth-compatible settings to [webView]: JavaScript, DOM storage, third-party
     * cookies, popup window support, clean mobile Chrome user-agent, and empty `X-Requested-With`
     * header allowlist.
     */
    @SuppressLint("SetJavaScriptEnabled", "RestrictedApi")
    @JvmStatic
    fun configureForOAuth(webView: WebView) {
        Haptics.follow(webView)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            userAgentString = buildMobileChromeUserAgent(webView.context)
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            runCatching {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }
        }
    }

    /**
     * Returns true when [host] belongs to Spotify or one of the supported federated sign-in
     * providers (Google, Facebook/Meta, or Apple).
     */
    @JvmStatic
    fun isAllowedAuthHost(scheme: String?, host: String?): Boolean {
        if (!"https".equals(scheme, ignoreCase = true) || host.isNullOrBlank()) return false
        val normalized = host.lowercase(Locale.ROOT)
        return matchesDomain(normalized, "spotify.com") ||
            matchesDomain(normalized, "scdn.co") ||
            matchesDomain(normalized, "google.com") ||
            matchesDomain(normalized, "googleapis.com") ||
            matchesDomain(normalized, "gstatic.com") ||
            matchesDomain(normalized, "googleusercontent.com") ||
            matchesDomain(normalized, "youtube.com") ||
            matchesDomain(normalized, "facebook.com") ||
            matchesDomain(normalized, "fbcdn.net") ||
            matchesDomain(normalized, "messenger.com") ||
            matchesDomain(normalized, "meta.com") ||
            matchesDomain(normalized, "instagram.com") ||
            matchesDomain(normalized, "apple.com") ||
            matchesDomain(normalized, "icloud.com")
    }

    /** Identifies Google's sign-in pages and Spotify's entry points for Google sign-in. */
    internal fun isGoogleSignInUrl(host: String?, path: String?): Boolean =
        host.equals("accounts.google.com", ignoreCase = true) ||
            (host.equals("accounts.spotify.com", ignoreCase = true) &&
                (path?.split('/')?.windowed(2)?.any { (action, provider) ->
                    (action == "login" || action == "signup") && provider == "google"
                } == true))

    /**
     * Decides how the login WebView should handle a navigation to [uri].
     *
     * Standard `http` and `https` URLs are allowed. `intent://` URIs are inspected for an HTTPS
     * `browser_fallback_url` so that OAuth redirects stay inside the WebView instead of handing
     * off to an external app whose cookies cannot be read. Custom app schemes such as `fb://` or
     * `spotify://` are blocked for the same reason.
     */
    @JvmStatic
    fun resolveNavigationAction(uri: Uri?): NavigationAction {
        if (uri == null) return NavigationAction.Block
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return NavigationAction.Block
        if (scheme == "https" || scheme == "http" || scheme == "about") {
            return NavigationAction.Allow
        }
        if (scheme == "intent") {
            val fallback = extractIntentFallbackUrl(uri.toString())
            if (fallback != null) {
                return NavigationAction.LoadFallback(fallback)
            }
            return NavigationAction.Block
        }
        return NavigationAction.Block
    }

    /**
     * Extracts an `https://` `browser_fallback_url` parameter from an Android `intent://` URI, or
     * returns null when none is present.
     */
    @JvmStatic
    fun extractIntentFallbackUrl(intentUri: String): String? {
        val parsed = runCatching {
            Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
                .getStringExtra("browser_fallback_url")
        }.getOrNull()
        val candidate = parsed ?: extractFallbackFromRawIntent(intentUri) ?: return null
        val candidateUri = runCatching { Uri.parse(candidate) }.getOrNull() ?: return null
        return if ("https".equals(candidateUri.scheme, ignoreCase = true)) candidate else null
    }

    /** Pure string fallback parser for `S.browser_fallback_url=` when running in JVM unit tests. */
    internal fun extractFallbackFromRawIntent(intentUri: String): String? {
        val marker = "S.browser_fallback_url="
        val start = intentUri.indexOf(marker)
        if (start < 0) return null
        val valueStart = start + marker.length
        val end = intentUri.indexOf(';', valueStart).let { if (it < 0) intentUri.length else it }
        val encoded = intentUri.substring(valueStart, end)
        if (encoded.isEmpty()) return null
        return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
    }

    /** Returns a short header label describing the active sign-in provider for [url]. */
    @JvmStatic
    fun displayOriginLabel(url: String?): String {
        if (url.isNullOrBlank()) return "Continue with Spotify"
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.contains("accounts.google.com") -> "Continue with Google"
            lower.contains("facebook.com") || lower.contains("meta.com") -> "Continue with Facebook"
            lower.contains("appleid.apple.com") || lower.contains("idmsa.apple.com") -> "Continue with Apple"
            else -> "Continue with Spotify"
        }
    }

    private fun matchesDomain(host: String, domain: String): Boolean =
        host == domain || host.endsWith(".$domain")
}
