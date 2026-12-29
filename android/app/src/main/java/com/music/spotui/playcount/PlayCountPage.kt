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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * A hidden WebView that holds the Spotify Web Player for [PlayCountMirror]. It is signed in with
 * the account's stored `sp_dc` cookie, never shown, and kept at an inaudible volume by the page
 * script in `assets/playcount/page.js`. All calls are made on the main thread.
 *
 * Nothing of the page is ever seen, so its script keeps the Web Player from building its interface,
 * and the page does without the files that only the interface needs ([PageAdFilter]).
 *
 * While "Leave out advertisements" is on ([leaveOutAds]), the page also declines requests to the
 * tracker and advertising hosts that [PageAdFilter] names, the page script changes each
 * track-playback reply so a song leads to the next song rather than to an advertisement item, and
 * an advertisement item the player starts anyway is ended quickly, muted, so the page reaches the
 * real track.
 */
internal class PlayCountPage(
    private val context: Context,
    private val deviceName: String,
    private val listener: Listener,
) : MirrorPage {
    /** Events from the page, delivered on the main thread. */
    interface Listener {
        fun onPageReady()
        fun onPageDevice(id: String)
        fun onPageState(state: PageState)
        fun onPageCommand(dealerText: String)
        fun onPageGone(reason: String, signedOut: Boolean)

        /** Spotify refused the page the licence of a song (see [PlayCountRules.licenceRefused]). */
        fun onPageRefused()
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
        /** The page player's shuffle and repeat; null when not known. */
        val options: PageOptions? = null,
    ) {
        /** Where the page stands at wall-clock time [nowMs] while it plays at [rate]. */
        fun positionAt(nowMs: Long, rate: Float = 1f): Long =
            if (paused || buffering) positionMs else positionMs + ((nowMs - timestampMs).coerceAtLeast(0L) * rate).toLong()
    }

    private var view: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private var filter = PageAdFilter(rules(context))
    private val declinedHosts = HashSet<String>()

    /** Whether the page declines advertising and tracker requests. Set by [setLeaveOutAds]. */
    @Volatile
    var leaveOutAds: Boolean = true
        private set

    /** How many requests the page declined since it loaded. */
    @Volatile
    var declined: Int = 0
        private set

    /** The page script answered "ready": its player can take commands. */
    override var ready: Boolean = false
        private set

    override val loaded: Boolean get() = view != null

    /** Loads the Web Player with [spDc] (and [spKey]) as the account's session. */
    @SuppressLint("SetJavaScriptEnabled")
    fun load(spDc: String, spKey: String, leaveOutAds: Boolean) {
        if (view != null) return
        ready = false
        this.leaveOutAds = leaveOutAds
        declined = 0
        filter = PageAdFilter(rules(context))
        declinedHosts.clear()
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setCookie(ORIGIN, "sp_dc=$spDc; Domain=.spotify.com; Path=/; Secure; HttpOnly; SameSite=Lax")
        if (spKey.isNotBlank()) {
            cookies.setCookie(ORIGIN, "sp_key=$spKey; Domain=.spotify.com; Path=/; Secure; HttpOnly; SameSite=Lax")
        }
        cookies.flush()

        val web = HiddenWebView(context.applicationContext)
        // Registered so that releasing an idle lyrics WebView never ends the renderer this page
        // shares with it, and so that the renderer is ended once this page closes as well.
        com.music.spotui.lyrics.ResourceWeb.foreign(web)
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
        }.getOrDefault("")
            .replace("__DEVICE_NAME__", deviceName.replace("\\", "").replace("\"", ""))
            .replace("__SHORT_ADS__", if (leaveOutAds) "1" else "0")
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
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url?.toString() ?: return null
                if (PageAdFilter.isStyle(url)) {
                    // The site's files come from another host, so the reply names who may read it.
                    val headers = mapOf("Access-Control-Allow-Origin" to "*")
                    return WebResourceResponse("text/css", "utf-8", 200, "OK", headers, ByteArrayInputStream(ByteArray(0)))
                }
                if (!filter.declines(url, SystemClock.elapsedRealtime(), this@PlayCountPage.leaveOutAds)) return null
                declined++
                val host = request.url.host.orEmpty()
                main.post {
                    if (declinedHosts.add(host)) listener.onPageLog("declined requests to $host")
                }
                // Answered like a request the network refused, with an empty body.
                return WebResourceResponse("text/plain", "utf-8", 403, "Declined", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (PlayCountRules.licenceRefused(request.url?.toString().orEmpty(), errorResponse.statusCode)) listener.onPageRefused()
            }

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
    override fun run(command: String, args: Map<String, Any?>) {
        val web = view ?: return
        if (!ready) return
        val json = JSONObject(args).put("cmd", command).toString()
        web.evaluateJavascript("window.__spPlayCount && window.__spPlayCount.run($json)", null)
    }

    /** Turns "Leave out advertisements" on or off for the loaded page. */
    override fun setLeaveOutAds(on: Boolean) {
        leaveOutAds = on
        run("adMode", mapOf("on" to on))
    }

    /** Closes the page and frees its memory. Its device leaves Spotify Connect with it. */
    override fun destroy() {
        val web = view ?: return
        view = null
        ready = false
        runCatching {
            web.stopLoading()
            web.loadUrl("about:blank")
            com.music.spotui.lyrics.ResourceWeb.released(web)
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
            "queue" -> filter.noteQueue(message.optBoolean("ad"), SystemClock.elapsedRealtime())
            "state" -> {
                if (filter.noteItem(message.optBoolean("ad"), SystemClock.elapsedRealtime())) {
                    listener.onPageLog("an advertisement item held the page; advertising hosts are no longer declined on this page")
                }
                listener.onPageState(
                    PageState(
                        uri = message.optString("uri").takeIf { it.isNotBlank() && it != "null" },
                        ad = message.optBoolean("ad"),
                        paused = message.optBoolean("paused", true),
                        buffering = message.optBoolean("buffering"),
                        positionMs = message.optLong("positionMs"),
                        timestampMs = message.optLong("timestamp", System.currentTimeMillis()),
                        durationMs = message.optLong("durationMs"),
                        active = if (message.isNull("active") || !message.has("active")) null else message.optBoolean("active"),
                        options = if (!message.has("shuffle")) null else PageOptions(message.optBoolean("shuffle"), message.optInt("repeat")),
                    ),
                )
            }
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
        private const val FILTER_ASSET = "playcount/page-filter.txt"

        @Volatile
        private var cachedRules: PageAdFilter.Rules? = null

        /** The rule list of [PageAdFilter], read once from the app's assets. */
        private fun rules(context: Context): PageAdFilter.Rules = cachedRules ?: runCatching {
            context.assets.open(FILTER_ASSET).bufferedReader().use { PageAdFilter.parse(it.readText()) }
        }.getOrElse { PageAdFilter.Rules(emptyList(), emptyList(), emptyList()) }.also { cachedRules = it }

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
