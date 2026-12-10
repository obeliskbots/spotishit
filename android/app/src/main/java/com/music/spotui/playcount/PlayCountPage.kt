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

package com.music.spotui.playcount

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * A hidden WebView that holds the Spotify Web Player for [PlayCountMirror]. It is signed in with
 * the account's stored `sp_dc` cookie, never shown, and kept at an inaudible volume by the page
 * script in `assets/playcount/page.js`. All calls are made on the main thread.
 */
class PlayCountPage(
    private val context: Context,
    private val deviceName: String,
    private val listener: Listener,
) {
    /** Events from the page, delivered on the main thread. */
    interface Listener {
        fun onPageReady()
        fun onPageDevice(id: String)
        fun onPageState(state: PageState)
        fun onPageCommand(dealerText: String)
        fun onPageGone(reason: String, signedOut: Boolean)
        fun onPageLog(line: String)
    }

    /** The page player's state as the page script reports it. */
    data class PageState(
        val uri: String?,
        val ad: Boolean,
        val paused: Boolean,
        val buffering: Boolean,
        val positionMs: Long,
        val timestampMs: Long,
        val durationMs: Long,
        /** Whether the page is Spotify Connect's active device; null when not known yet. */
        val active: Boolean?,
    ) {
        /** Where the page stands at wall-clock time [nowMs]. */
        fun positionAt(nowMs: Long): Long =
            if (paused || buffering) positionMs else positionMs + (nowMs - timestampMs).coerceAtLeast(0L)
    }

    private var view: WebView? = null

    /** The page script answered "ready": its player can take commands. */
    var ready: Boolean = false
        private set

    val loaded: Boolean get() = view != null

    /** Loads the Web Player with [spDc] (and [spKey]) as the account's session. */
    @SuppressLint("SetJavaScriptEnabled")
    fun load(spDc: String, spKey: String) {
        if (view != null) return
        ready = false
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setCookie(ORIGIN, "sp_dc=$spDc; Domain=.spotify.com; Path=/; Secure; HttpOnly; SameSite=Lax")
        if (spKey.isNotBlank()) {
            cookies.setCookie(ORIGIN, "sp_key=$spKey; Domain=.spotify.com; Path=/; Secure; HttpOnly; SameSite=Lax")
        }
        cookies.flush()

        val web = HiddenWebView(context.applicationContext)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            blockNetworkImage = true
            // The Web Player is offered to desktop browsers only, so the page is requested as one.
            userAgentString = desktopUserAgent(context)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            runCatching {
                val major = chromeMajor(context)
                WebSettingsCompat.setUserAgentMetadata(
                    web.settings,
                    UserAgentMetadata.Builder()
                        .setBrandVersionList(
                            listOf(
                                UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(major)
                                    .setFullVersion("$major.0.0.0").build(),
                                UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(major)
                                    .setFullVersion("$major.0.0.0").build(),
                            ),
                        )
                        .setFullVersion("$major.0.0.0")
                        .setPlatform("Windows")
                        .setPlatformVersion("10.0.0")
                        .setArchitecture("x86")
                        .setBitness(64)
                        .setMobile(false)
                        .setModel("")
                        .build(),
                )
            }
        }
        val script = runCatching {
            context.assets.open(SCRIPT_ASSET).bufferedReader().use { it.readText() }
        }.getOrDefault("").replace("__DEVICE_NAME__", deviceName.replace("\\", "").replace("\"", ""))
        WebViewCompat.addWebMessageListener(web, BRIDGE_NAME, setOf(ORIGIN)) { _, message, origin, isMainFrame, _ ->
            if (isMainFrame && origin.toString() == ORIGIN) message.data?.let(::onMessage)
        }
        WebViewCompat.addDocumentStartJavaScript(web, script, setOf(ORIGIN))
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                // Spotify's audio is protected with Widevine; nothing else is granted.
                val allowed = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (signInPage(url)) {
                    gone("the page asked to sign in", signedOut = true)
                    return true
                }
                // The page only ever needs Spotify's own pages.
                return url.scheme != "https" || !(url.host.orEmpty().let { it == "spotify.com" || it.endsWith(".spotify.com") })
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                ready = false
                if (url != null && signInPage(Uri.parse(url))) gone("the page asked to sign in", signedOut = true)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                gone("the page's renderer stopped", signedOut = false)
                return true
            }
        }
        view = web
        web.onResume()
        web.resumeTimers()
        web.loadUrl(START_URL)
        listener.onPageLog("page loading")
    }

    /** Sends [command] (with [args]) to the page player. Ignored until the page is ready. */
    fun run(command: String, args: Map<String, Any?> = emptyMap()) {
        val web = view ?: return
        if (!ready) return
        val json = JSONObject(args).put("cmd", command).toString()
        web.evaluateJavascript("window.__spPlayCount && window.__spPlayCount.run($json)", null)
    }

    /** Closes the page and frees its memory. Its device leaves Spotify Connect with it. */
    fun destroy() {
        val web = view ?: return
        view = null
        ready = false
        runCatching {
            web.stopLoading()
            web.loadUrl("about:blank")
            web.destroy()
        }
    }

    private fun gone(reason: String, signedOut: Boolean) {
        if (view == null) return
        destroy()
        listener.onPageGone(reason, signedOut)
    }

    private fun onMessage(text: String) {
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (message.optString("t")) {
            "ready" -> {
                ready = true
                listener.onPageReady()
            }
            "device" -> message.optString("id").takeIf { it.isNotBlank() }?.let(listener::onPageDevice)
            "state" -> listener.onPageState(
                PageState(
                    uri = message.optString("uri").takeIf { it.isNotBlank() && it != "null" },
                    ad = message.optBoolean("ad"),
                    paused = message.optBoolean("paused", true),
                    buffering = message.optBoolean("buffering"),
                    positionMs = message.optLong("positionMs"),
                    timestampMs = message.optLong("timestamp", System.currentTimeMillis()),
                    durationMs = message.optLong("durationMs"),
                    active = if (message.isNull("active") || !message.has("active")) null else message.optBoolean("active"),
                ),
            )
            "command" -> message.optString("text").takeIf { it.isNotBlank() }?.let(listener::onPageCommand)
            "log" -> listener.onPageLog(message.optString("m"))
            "error" -> listener.onPageLog("page error: " + message.optString("m"))
        }
    }

    private fun signInPage(url: Uri): Boolean {
        val host = url.host.orEmpty()
        val path = url.path.orEmpty()
        return host == "accounts.spotify.com" || path.startsWith("/login") || path.contains("/challenge")
    }

    /**
     * A WebView that is never attached to a window. It reports itself visible so the page keeps
     * running at normal speed and its media keeps playing; nothing of it is ever drawn.
     */
    private class HiddenWebView(context: Context) : WebView(context) {
        init {
            super.onWindowVisibilityChanged(View.VISIBLE)
        }

        override fun getVisibility(): Int = View.VISIBLE

        override fun getWindowVisibility(): Int = View.VISIBLE

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        }
    }

    companion object {
        private const val ORIGIN = "https://open.spotify.com"
        private const val START_URL = "https://open.spotify.com/preferences"
        private const val BRIDGE_NAME = "SpotishitPlayCount"
        private const val SCRIPT_ASSET = "playcount/page.js"

        /** Whether this WebView offers what the page needs (document-start scripts and messages). */
        @JvmStatic
        fun supported(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }.getOrDefault(false)

        private fun chromeMajor(context: Context): String {
            val ua = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault("")
            return Regex("Chrome/(\\d+)").find(ua)?.groupValues?.get(1) ?: "131"
        }

        private fun desktopUserAgent(context: Context): String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/${chromeMajor(context)}.0.0.0 Safari/537.36"
    }
}
