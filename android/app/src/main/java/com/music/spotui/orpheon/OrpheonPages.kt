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
package com.music.spotui.orpheon

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.music.spotui.lyrics.ResourceWeb
import com.music.spotui.stream.Lang
import com.music.spotui.threads.Workers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/**
 * The extension's own page (the `webview.page` action): the `page` hook answers `{ title?, html }`
 * and Spotishit shows that HTML in a locked WebView.
 *
 * The page has no file or content access, no storage and no cookies; links and new windows do
 * nothing. Everything it loads is fetched by Spotishit itself: GET requests over https to the
 * hosts the extension's `network` action lists, never a local or Spotify address, without
 * cookies. A Content-Security-Policy that says the same is placed before the page's own HTML.
 * The page's only bridge is `MyspotiPage.postMessage(text)`, which reaches the extension's
 * `message` hook (as parsed JSON when the text is JSON); the hook's answer, and anything the
 * extension sends with `myspoti.page.post(data)`, arrives in the page as a `message` event.
 */
object OrpheonPages {
    private const val TAG = "OrpheonPage"
    internal const val EXTRA_ID = "orpheon_extension_id"

    /** Largest page the `page` hook may answer. */
    const val MAX_HTML = 512 * 1024

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var open: WeakReference<OrpheonPageActivity> = WeakReference(null)

    /** Opens [extensionId]'s page. */
    fun open(context: Context, extensionId: String) {
        val intent = Intent(context, OrpheonPageActivity::class.java)
            .putExtra(EXTRA_ID, extensionId.removePrefix(OrpheonRuntime.PROVIDER_PREFIX))
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Sends [data] to [extensionId]'s page when it is open. Returns false when it is not. */
    fun post(extensionId: String, data: Any?): Boolean {
        val page = open.get()?.takeIf { it.extensionId == extensionId && !it.isFinishing } ?: return false
        main.post { page.deliver(data) }
        return true
    }

    internal fun opened(activity: OrpheonPageActivity) {
        open = WeakReference(activity)
    }

    internal fun closed(activity: OrpheonPageActivity) {
        if (open.get() === activity) open = WeakReference(null)
    }

    /** What the `page` hook answered: a title and the HTML. */
    data class Content(val title: String, val html: String)

    /** Reads the `page` hook's answer; null when it is not `{ html }`. */
    fun parse(answer: Any?, fallbackTitle: String): Content? {
        val map = answer as? Map<*, *> ?: return null
        val html = map["html"] as? String ?: return null
        if (html.length > MAX_HTML) return null
        val title = (map["title"] as? String)?.trim()?.take(40)?.ifBlank { null } ?: fallbackTitle
        return Content(title, html)
    }

    /**
     * Whether the page may load [url] with [method]: GET over https, to a host the extension's
     * `network` action lists (`*` allows any public host), never a local or Spotify address.
     */
    fun allows(url: String, method: String, manifest: OrpheonManifest): Boolean {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.scheme != "https" || !method.equals("GET", ignoreCase = true)) return false
        if (isLocalHost(host) || isSpotifyHost(host)) return false
        return manifest.hostAllowed(host)
    }

    /** The Content-Security-Policy placed at the top of every page. */
    fun csp(manifest: OrpheonManifest): String {
        val listed = manifest.networkHosts
        val hosts = when {
            "*" in listed -> "https:"
            else -> listed.filter { !isSpotifyHost(it.removePrefix("*.")) }.joinToString(" ") { "https://$it" }
        }
        return "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: $hosts; " +
            "media-src data: $hosts; font-src data: $hosts; connect-src $hosts; frame-src 'none'; " +
            "form-action 'none'; base-uri 'none'"
    }

    /** [html] with the [csp] first, so it applies before anything of the page. */
    fun wrap(html: String, csp: String): String =
        "<meta http-equiv=\"Content-Security-Policy\" content=\"${csp.replace("\"", "")}\">\n$html"

    internal fun isSpotifyHost(host: String): Boolean =
        host == "spotify.com" || host.endsWith(".spotify.com") || host == "spotifycdn.com" || host.endsWith(".spotifycdn.com")

    internal val pageClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(com.music.spotui.net.SharedHttp.offlineGate)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    internal val log = TAG
}

/** Shows one Orpheon extension's own page; see [OrpheonPages]. */
class OrpheonPageActivity : Activity() {
    internal var extensionId: String = ""
        private set
    private var webView: WebView? = null
    private var titleView: TextView? = null
    private var spinner: ProgressBar? = null
    private var manifest: OrpheonManifest? = null
    private val worker = Workers.single("orpheon-page")

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Lang.layOut(this, base)
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface", "RestrictedApi")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extensionId = intent.getStringExtra(OrpheonPages.EXTRA_ID).orEmpty()
        val pkg = OrpheonRuntime.packageForId(extensionId)
        if (pkg == null || !pkg.manifest.hasAction("webview.page")) {
            finish()
            return
        }
        manifest = pkg.manifest
        window.statusBarColor = Color.parseColor("#121212")
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(16), dp(6))
        }
        header.addView(TextView(this).apply {
            text = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) "→" else "←"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            contentDescription = com.music.spotui.stream.Lang.t("Back")
            setOnClickListener { finish() }
        })
        titleView = TextView(this).apply {
            text = pkg.manifest.name
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        spinner = ProgressBar(this).apply { isIndeterminate = true }
        header.addView(spinner, LinearLayout.LayoutParams(dp(22), dp(22)))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val view = WebView(this)
        ResourceWeb.foreign(view)
        view.setBackgroundColor(Color.parseColor("#121212"))
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(view.settings, emptySet()) }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.addJavascriptInterface(Bridge(), "MyspotiPage")
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                fetch(request)

            // Android ends the app with the page's renderer unless the page handles its loss.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish()
                return true
            }
        }
        root.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        webView = view
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        OrpheonPages.opened(this)
        load()
    }

    private fun load() {
        val engine = OrpheonRuntime.engineFor(extensionId)
        val name = manifest?.name.orEmpty()
        worker.execute {
            val answer = engine?.callHookValue("page", emptyMap<String, Any?>(), PAGE_TIMEOUT_MS, OrpheonEngine.PRIORITY_INTERACTIVE)
            val content = OrpheonPages.parse(answer, name)
            runOnUiThread {
                spinner?.visibility = android.view.View.GONE
                val view = webView ?: return@runOnUiThread
                if (content == null) {
                    titleView?.text = name
                    view.loadDataWithBaseURL(null, errorHtml(), "text/html", "utf-8", null)
                    return@runOnUiThread
                }
                titleView?.text = content.title
                val html = OrpheonPages.wrap(content.html, OrpheonPages.csp(manifest ?: return@runOnUiThread))
                view.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null)
            }
        }
    }

    private fun errorHtml(): String =
        "<html><body style=\"background:#121212;color:#bbb;font-family:sans-serif;padding:24px\">" +
            com.music.spotui.stream.Lang.t("This page could not be opened.") + "</body></html>"

    /** Fetches what the page may load; everything else gets an empty refusal. */
    private fun fetch(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url?.toString().orEmpty()
        if (url.startsWith(BASE_URL) && request.isForMainFrame) return null
        val m = manifest ?: return refused()
        if (!OrpheonPages.allows(url, request.method ?: "GET", m)) return refused()
        return runCatching {
            val builder = Request.Builder().url(url).get()
            request.requestHeaders?.forEach { (key, value) ->
                if (key.lowercase() in PASSED_HEADERS) builder.header(key, value)
            }
            OrpheonPages.pageClient.newCall(builder.build()).execute().use { response ->
                val body = response.body?.bytes() ?: ByteArray(0)
                val type = response.header("Content-Type").orEmpty()
                val mime = type.substringBefore(';').trim().ifBlank { "application/octet-stream" }
                val charset = Regex("charset=([^;]+)").find(type)?.groupValues?.get(1)?.trim()
                WebResourceResponse(mime, charset, response.code.coerceIn(200, 599), response.message.ifBlank { "OK" },
                    mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(body))
            }
        }.getOrElse {
            Log.i(OrpheonPages.log, "$extensionId: page request failed: ${it.message}")
            refused()
        }
    }

    private fun refused(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Sends [data] to the page as a `message` event. */
    internal fun deliver(data: Any?) {
        val view = webView ?: return
        val json = toJson(data)
        view.evaluateJavascript(
            "(function(){try{window.dispatchEvent(new MessageEvent('message',{data:$json}));}catch(e){}})();",
            null,
        )
    }

    private inner class Bridge {
        @JavascriptInterface
        fun postMessage(text: String?) {
            val raw = text.orEmpty()
            if (raw.length > MAX_MESSAGE) return
            val value: Any? = runCatching { fromJson(JSONTokener(raw).nextValue()) }.getOrNull() ?: raw
            val engine = OrpheonRuntime.engineFor(extensionId) ?: return
            runCatching {
                worker.execute {
                    val reply = engine.callHookValue("message", value, MESSAGE_TIMEOUT_MS, OrpheonEngine.PRIORITY_INTERACTIVE)
                    if (reply != null) runOnUiThread { deliver(reply) }
                }
            }
        }
    }

    override fun onDestroy() {
        OrpheonPages.closed(this)
        webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            ResourceWeb.released(it)
            it.destroy()
        }
        webView = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val BASE_URL = "https://orpheon-page.invalid/"
        const val PAGE_TIMEOUT_MS = 10_000L
        const val MESSAGE_TIMEOUT_MS = 10_000L
        const val MAX_MESSAGE = 256 * 1024
        val PASSED_HEADERS = setOf("accept", "accept-language", "range")

        fun toJson(value: Any?): String = when (value) {
            null -> "null"
            is String -> JSONObject.quote(value)
            is Number, is Boolean -> value.toString()
            is Map<*, *> -> JSONObject(value.entries.associate { it.key.toString() to jsonValue(it.value) }).toString()
            is List<*> -> JSONArray(value.map { jsonValue(it) }).toString()
            else -> JSONObject.quote(value.toString())
        }

        fun jsonValue(value: Any?): Any? = when (value) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject(value.entries.associate { it.key.toString() to jsonValue(it.value) })
            is List<*> -> JSONArray(value.map { jsonValue(it) })
            else -> value
        }

        fun fromJson(value: Any?): Any? = when (value) {
            is JSONObject -> value.keys().asSequence().associateWith { fromJson(value.opt(it)) }
            is JSONArray -> (0 until value.length()).map { fromJson(value.opt(it)) }
            JSONObject.NULL -> null
            else -> value
        }
    }
}
