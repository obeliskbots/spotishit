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
package com.music.spotui.extensions

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.music.spotui.lyrics.ResourceWeb
import com.music.spotui.orpheon.applyAuthBrowserIdentity
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Host-owned in-app browser sheet used by sandboxed extensions that declare a `signInUrl`.
 *
 * When navigation reaches `signInDoneUrlPrefix`, captured cookies for the extension's domain
 * are stored directly inside that extension's private [ExtensionStorage] folder and the
 * extension runtime is notified.
 */
class ExtensionSignInActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webView: WebView? = null
    private var extensionId: String = ""
    private var signInUrl: String = ""
    private var doneUrlPrefix: String = ""
    private var capture: String = ""
    private var completed = false
    private var doneButton: Button? = null
    private var pendingCompletionUrl: String? = null
    private val settleHandler = Handler(Looper.getMainLooper())
    private val finishAfterSettle = Runnable {
        val candidate = pendingCompletionUrl ?: return@Runnable
        pendingCompletionUrl = null
        if (!completed) checkAndCompleteIfSignedIn(candidate)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        extensionId = intent.getStringExtra(EXTRA_EXTENSION_ID).orEmpty()
        val displayName = intent.getStringExtra(EXTRA_EXTENSION_NAME).orEmpty().ifBlank { extensionId }
        signInUrl = intent.getStringExtra(EXTRA_SIGN_IN_URL).orEmpty()
        doneUrlPrefix = intent.getStringExtra(EXTRA_DONE_URL_PREFIX).orEmpty()
        capture = intent.getStringExtra(EXTRA_SIGN_IN_CAPTURE).orEmpty()
        val hint = intent.getStringExtra(EXTRA_SIGN_IN_HINT).orEmpty().trim()
        val youTube = YouTubeSignIn.applies(capture)

        if (extensionId.isBlank() || !signInUrl.startsWith("https://")) {
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 32, 24, 24)
            setBackgroundColor(Color.parseColor("#1C1C1E"))
        }
        val titleView = TextView(this).apply {
            text = "${Lang.t("Sign in")} · $displayName"
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val doneBtn = Button(this).apply {
            text = Lang.t("Done")
            setOnClickListener { if (youTube) finishOnYouTube() else captureCookiesAndFinish(webView?.url ?: signInUrl) }
            isEnabled = !youTube
        }
        doneButton = doneBtn
        val cancelBtn = Button(this).apply {
            text = Lang.t("Cancel")
            setOnClickListener { finish() }
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(doneBtn)
        bar.addView(cancelBtn)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (hint.isNotEmpty()) {
            val hintView = TextView(this).apply {
                text = Lang.t(hint)
                setTextColor(Color.parseColor("#E6E6E6"))
                textSize = 14f
                setPadding(32, 18, 32, 18)
                setBackgroundColor(Color.parseColor("#14361F"))
            }
            root.addView(hintView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val wv = WebView(this).apply {
            ResourceWeb.foreign(this)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            // Pages that return a one-time grant to the app can hand it to this bridge instead of
            // relying on a script-initiated custom-scheme navigation, which WebView drops.
            addGrantBridge(this)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    if (youTube) return false
                    if (doneUrlPrefix.isNotEmpty() && target.startsWith(doneUrlPrefix)) {
                        checkAndCompleteIfSignedIn(target)
                        // Once sign-in is complete the done page is not loaded, so a web app on that page
                        // cannot use an authorization code in the address before the extension does.
                        return completed
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val loaded = url.orEmpty()
                    if (youTube) return
                    if (doneUrlPrefix.isNotEmpty() && loaded.startsWith(doneUrlPrefix)) {
                        checkAndCompleteIfSignedIn(loaded)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    if (youTube) doneButton?.isEnabled = isDonePage(url)
                }

                // Android ends the app with the page's renderer unless the page handles its loss.
                // A result the page has already handed over is still passed on.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (webView !== view) return true
                    disposePage(view, rendererGone = true)
                    if (pendingCompletionUrl == null) finish()
                    return true
                }
            }
        }
        webView = wv
        applyAuthBrowserIdentity(wv, extensionId)
        installCapture(wv)
        root.addView(wv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        if (youTube && savedInstanceState == null) YouTubeSignIn.forgetCookies()
        wv.loadUrl(signInUrl)
    }

    /**
     * Adds a script to the sign-in page's own origin for extensions that declare how the page's
     * result reaches them (`signInCapture`):
     * - `turnstile`: the result of the page's verification widget, once the person has completed
     *   it, is sent to the grant bridge as `<done prefix>?token=<result>`. The page's own handler
     *   still runs, and the extension exchanges the result with its service.
     * - `bridge`: the page hands the full done address to the grant bridge itself (for example
     *   SpotiFLAC's verification page does after its widget finishes), so no script is injected.
     * - `storage:<key>`: the value the page stores under `<key>` in its local storage (for
     *   example a session it created after the person passed its check) is sent as
     *   `<done prefix>?session=<value>`.
     *
     * `youtube` adds no script: the person presses Done on YouTube Music (see [YouTubeSignIn]).
     */
    private fun installCapture(wv: WebView) {
        val script = captureScript(capture, doneUrlPrefix) ?: return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Log.w(TAG, "Sign-in for $extensionId needs a newer Android System WebView to pass its result on")
            return
        }
        val page = android.net.Uri.parse(signInUrl)
        val origin = "${page.scheme}://${page.host}"
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(wv, script, setOf(origin))
            Log.i(TAG, "Sign-in for $extensionId passes on the page's ${capture.substringBefore(':')} result")
        }.onFailure { Log.w(TAG, "Could not add the sign-in result script for $extensionId", it) }
    }

    /**
     * Adds the bridge the page reports its result to. Only the sign-in page's own site can reach it
     * where the WebView supports that; an older WebView gets the bridge every frame can reach.
     */
    private fun addGrantBridge(wv: WebView) {
        val origins = com.music.spotui.orpheon.orpheonBridgeOrigins(signInUrl)
        if (origins.isNotEmpty() && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val added = runCatching {
                WebViewCompat.addWebMessageListener(wv, "SpotiflacGrant", origins) { _, message, _, _, _ ->
                    message.data?.trim()?.takeIf { it.isNotEmpty() }?.let { completeFromBridge(it) }
                }
            }
            if (added.isSuccess) return
        }
        wv.addJavascriptInterface(GrantBridge(), "SpotiflacGrant")
    }

    private fun checkAndCompleteIfSignedIn(url: String) {
        if (completed) return
        val cookies = CookieManager.getInstance().getCookie(url).orEmpty()
        // Services that sign in with an authorization code return it in the query of the done address.
        // The extension exchanges that code itself, so such an address completes sign-in without cookies.
        val carriesAnswer = url.length > doneUrlPrefix.length && !android.net.Uri.parse(url).query.isNullOrBlank()
        if (holdsSession(cookies) || carriesAnswer) {
            captureCookiesAndFinish(url)
        }
    }

    private fun isDonePage(url: String?): Boolean =
        doneUrlPrefix.isNotEmpty() && url.orEmpty().startsWith(doneUrlPrefix)

    /** Stores the session of the YouTube Music page in front, or says that it has none. */
    private fun finishOnYouTube() {
        val page = webView ?: return
        page.evaluateJavascript(YouTubeSignIn.PAGE_STATE_JS) { state ->
            if (page !== webView || completed || isDestroyed) return@evaluateJavascript
            val url = page.url
            if (completed || isDestroyed || url == null || !isDonePage(url)) return@evaluateJavascript
            val identity = YouTubeSignIn.identity(CookieManager.getInstance().getCookie(url), state)
            if (identity == null) {
                AppNotice.warning(Lang.t("Not signed in"))
            } else {
                captureCookiesAndFinish(url, identity)
            }
        }
    }

    /** Receives the callback address from a verification page that uses the grant bridge. */
    private inner class GrantBridge {
        @JavascriptInterface
        fun postMessage(message: String?) {
            val value = message?.trim().orEmpty()
            if (value.isEmpty()) return
            runOnUiThread { completeFromBridge(value) }
        }
    }

    private fun completeFromBridge(message: String) {
        if (completed || YouTubeSignIn.applies(capture)) return
        val value = message.trim()
        val candidate = when {
            doneUrlPrefix.isNotEmpty() && value.startsWith(doneUrlPrefix) -> value
            doneUrlPrefix.isNotEmpty() && value.startsWith("grant=") ->
                doneUrlPrefix + (if ('?' in doneUrlPrefix) "&" else "?") + "cb_version=v2grant&" + value
            else -> return
        }
        if (capture.equals("turnstile", ignoreCase = true)) {
            // Let the page finish the request its verification widget starts (for example
            // Cloudflare's clearance exchange) before cookies are read.
            if (pendingCompletionUrl != null) return
            pendingCompletionUrl = candidate
            settleHandler.postDelayed(finishAfterSettle, TURNSTILE_SETTLE_MS)
        } else {
            checkAndCompleteIfSignedIn(candidate)
        }
    }

    private fun captureCookiesAndFinish(url: String, identity: String? = null) {
        if (completed) return
        completed = true
        pendingCompletionUrl = null
        settleHandler.removeCallbacks(finishAfterSettle)
        val cm = CookieManager.getInstance()
        val cookies = listOfNotNull(
            runCatching { cm.getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() },
            runCatching { cm.getCookie(signInUrl) }.getOrNull()?.takeIf { it.isNotBlank() },
        ).firstOrNull().orEmpty()

        val host = SpotishitPlugins.host
        if (host != null) {
            val broker = host.bundleRepository.storageBrokerFor(extensionId)
            if (cookies.isNotBlank()) broker.putString(ExtensionStorage.KEY_AUTH_COOKIES, cookies)
            if (identity != null) broker.putString(YouTubeSignIn.KEY_IDENTITY, identity)
            val userAgent = runCatching { webView?.settings?.userAgentString }.getOrNull().orEmpty()
            if (userAgent.isNotBlank()) broker.putString("spotishit.auth.user_agent", userAgent)
            broker.putString(ExtensionStorage.KEY_AUTH_DONE_URL, url)
            broker.reloadFromDisk()
            host.bindingManager.clearStatus(extensionId)
            host.dispatcher.forgetTrackMisses(extensionId)
            scope.launch { deliverSignIn(host, extensionId) }
        }
        setResult(RESULT_OK)
        finish()
    }

    private fun disposePage(page: WebView, rendererGone: Boolean) {
        if (webView !== page) return
        webView = null
        (page.parent as? ViewGroup)?.removeView(page)
        if (!rendererGone) {
            page.stopLoading()
            page.webViewClient = WebViewClient()
        }
        ResourceWeb.released(page)
        page.destroy()
    }

    override fun onDestroy() {
        settleHandler.removeCallbacks(finishAfterSettle)
        webView?.let { disposePage(it, rendererGone = false) }
        doneButton = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_EXTENSION_ID = "extension_id"
        const val EXTRA_EXTENSION_NAME = "extension_name"
        const val EXTRA_SIGN_IN_URL = "sign_in_url"
        const val EXTRA_DONE_URL_PREFIX = "done_url_prefix"
        const val EXTRA_SIGN_IN_CAPTURE = "sign_in_capture"
        const val EXTRA_SIGN_IN_HINT = "sign_in_hint"

        /** Cookie YouTube gives every visitor, signed in or not. */
        private const val VISITOR_COOKIE = "__Secure-ROLLOUT_TOKEN"

        /** True when the names in [cookies] (`name=value; ...`) include one of a signed-in session. */
        internal fun holdsSession(cookies: String): Boolean =
            cookies.split(';').map { it.substringBefore('=').trim() }.any { name ->
                name != VISITOR_COOKIE && (
                    name.endsWith("SID") ||
                        name.contains("session", ignoreCase = true) ||
                        name.contains("token", ignoreCase = true)
                    )
            }

        /** Time a verification page stays open after its result so its cookies can arrive. */
        private const val TURNSTILE_SETTLE_MS = 3_000L

        /**
         * The script that passes a sign-in page's result to the callback bridge, for a manifest's
         * `signInCapture` value, or null when the value names no supported result.
         */
        fun captureScript(capture: String?, doneUrlPrefix: String?): String? {
            val value = capture?.trim().orEmpty()
            val prefix = doneUrlPrefix?.trim().orEmpty()
            if (value.isEmpty() || prefix.isEmpty()) return null
            return when {
                value.equals(CAPTURE_TURNSTILE, ignoreCase = true) ->
                    TURNSTILE_CAPTURE_JS.replace("__DONE_PREFIX__", JSONObject.quote(prefix))
                value.equals(CAPTURE_BRIDGE, ignoreCase = true) -> null
                value.startsWith(CAPTURE_STORAGE_PREFIX, ignoreCase = true) -> {
                    val key = value.substring(CAPTURE_STORAGE_PREFIX.length).trim()
                    if (key.isEmpty() || key.length > 100) return null
                    STORAGE_CAPTURE_JS
                        .replace("__DONE_PREFIX__", JSONObject.quote(prefix))
                        .replace("__KEY__", JSONObject.quote(key))
                }
                else -> null
            }
        }

        /** True when the page's result is a verification widget's answer, which needs no account. */
        fun isAutomaticCheck(capture: String?): Boolean =
            capture?.trim().let {
                it.equals(CAPTURE_TURNSTILE, ignoreCase = true) || it.equals(CAPTURE_BRIDGE, ignoreCase = true)
            }

        /** True when the page hands its full done address to the bridge itself. */
        fun isBridgeCheck(capture: String?): Boolean =
            capture?.trim().equals(CAPTURE_BRIDGE, ignoreCase = true)

        private const val CAPTURE_TURNSTILE = "turnstile"
        private const val CAPTURE_BRIDGE = "bridge"
        private const val CAPTURE_STORAGE_PREFIX = "storage:"

        /**
         * Sends the value the sign-in page stores under a local storage key to the grant bridge,
         * when the page writes it or when a usable value from an earlier visit is already there.
         *
         * - A stored JSON object counts only when its `session` is not empty and its `expires`
         *   (seconds) is more than a minute away.
         * - A JSON Web Token (with or without JSON quotes around it) counts only when its payload
         *   can be read, names a user (`sub`), is not an anonymous session and, when it has an
         *   end time (`exp`), ends more than a minute from now.
         * - The values `null` and `undefined` never count.
         *
         * A value is forwarded only after it has stayed the same for a short settle time. A page
         * that creates an account often stores a first session and replaces it moments later,
         * for example after the account is confirmed; forwarding the first one closed the window
         * with a session the service then refused.
         */
        private const val STORAGE_CAPTURE_JS = """
(function () {
  var prefix = __DONE_PREFIX__;
  var key = __KEY__;
  var SETTLE_MS = 1500;
  var sent = false;
  var pending = null;
  var timer = null;
  function jwtPayload(text) {
    var parts = text.split('.');
    if (parts.length !== 3 || !parts[0] || !parts[1] || !parts[2]) return null;
    try {
      var b64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
      while (b64.length % 4) b64 += '=';
      var o = JSON.parse(atob(b64));
      return o && typeof o === 'object' ? o : null;
    } catch (e) { return null; }
  }
  function usable(value) {
    if (!value) return false;
    var text = String(value).trim();
    if (!text || text === 'null' || text === 'undefined') return false;
    var parsed;
    try { parsed = JSON.parse(text); } catch (e) { parsed = undefined; }
    if (parsed && typeof parsed === 'object') {
      if (!parsed.session) return false;
      if (parsed.expires && parsed.expires * 1000 < Date.now() + 60000) return false;
      return true;
    }
    if (typeof parsed === 'string') text = parsed.trim();
    if (!text) return false;
    if (/^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/.test(text)) {
      var claims = jwtPayload(text);
      if (!claims) return false;
      if (!claims.sub) return false;
      if (claims.is_anonymous === true || claims.role === 'anon') return false;
      if (claims.exp && claims.exp * 1000 < Date.now() + 60000) return false;
    }
    return true;
  }
  function send() {
    timer = null;
    try {
      var current = window.localStorage.getItem(key);
      if (sent || current !== pending || !usable(current) || !window.SpotiflacGrant) return;
      sent = true;
      window.SpotiflacGrant.postMessage(prefix + '?session=' + encodeURIComponent(String(current)));
    } catch (e) {}
  }
  function forward(value) {
    if (sent) return;
    if (timer) { clearTimeout(timer); timer = null; }
    if (!usable(value)) { pending = null; return; }
    pending = String(value);
    timer = setTimeout(send, SETTLE_MS);
  }
  try {
    var originalSet = Storage.prototype.setItem;
    Storage.prototype.setItem = function (k, v) {
      var result = originalSet.apply(this, arguments);
      try { if (this === window.localStorage && k === key) forward(window.localStorage.getItem(key)); } catch (e) {}
      return result;
    };
    var originalRemove = Storage.prototype.removeItem;
    Storage.prototype.removeItem = function (k) {
      var result = originalRemove.apply(this, arguments);
      try { if (this === window.localStorage && k === key) forward(null); } catch (e) {}
      return result;
    };
  } catch (e) {}
  function check() { try { forward(window.localStorage.getItem(key)); } catch (e) {} }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', check); else check();
})();
"""
        private const val TAG = "SpotishitSignIn"

        /**
         * Forwards the result of a Turnstile widget on the sign-in page to the grant bridge.
         *
         * On an ordinary sign-in page the page renders its own widget from `window.onTurnstile`
         * or `turnstile.render`; the script wraps the result callback so the token also reaches
         * the bridge, and reads the `cf-turnstile-response` field for pages that render the
         * widget another way. `window.turnstile` is never defined by the script, because the
         * widget script refuses to start when that property already exists.
         *
         * A Cloudflare interstitial challenge page needs different handling. It renders its own
         * widget to decide whether the visitor may load the site, and its script reads the widget
         * directly; wrapping that widget changes the page's own verification flow. The script
         * therefore detects the interstitial early (by its `_cf_chl_opt` variable or title) and
         * restores the untouched widget API. When the site's real page finishes loading without a
         * Turnstile widget of its own, the script reports the clearance once. This covers sites
         * such as the Ak1ra archive, where the clearance cookie from the interstitial is the
         * whole result.
         */
        private const val TURNSTILE_CAPTURE_JS = """
(function () {
  var prefix = __DONE_PREFIX__;
  var sent = false;
  var challenge = false;
  var rawOnload;
  var storedOnload;
  var readySince = 0;
  function forward(token) {
    try {
      if (!sent && token && window.SpotiflacGrant) {
        sent = true;
        window.SpotiflacGrant.postMessage(prefix + '?token=' + encodeURIComponent(String(token)));
      }
    } catch (e) {}
  }
  function hook(ts) {
    if (challenge || !ts || typeof ts.render !== 'function' || ts.render.__spotishit) return;
    var original = ts.render;
    ts.render = function (el, opts) {
      var o = Object.assign({}, opts || {});
      var done = o.callback;
      o.callback = function (token) {
        forward(token);
        if (typeof done === 'function') return done.apply(this, arguments);
      };
      return original.call(this, el, o);
    };
    ts.render.__spotishit = true;
    ts.render.__orig = original;
  }
  function looksLikeChallenge() {
    try { if (window._cf_chl_opt) return true; } catch (e) {}
    var title = (document.title || '').toLowerCase();
    if (title.indexOf('just a moment') >= 0 || title.indexOf('attention required') >= 0 ||
        title.indexOf('checking your browser') >= 0) return true;
    var text = '';
    try { text = (document.body && document.body.innerText || '').toLowerCase(); } catch (e) {}
    return text.indexOf('performing security verification') >= 0 ||
      text.indexOf('verify you are human') >= 0 ||
      text.indexOf('enable javascript and cookies to continue') >= 0;
  }
  function hasOwnWidget() {
    try {
      return !!document.querySelector('.cf-turnstile, [data-sitekey], ' +
        'script[src*="challenges.cloudflare.com/turnstile"], ' +
        'script[src*="challenge-platform"]');
    } catch (e) { return false; }
  }
  function disableHooks() {
    try {
      if (window.turnstile && window.turnstile.render && window.turnstile.render.__spotishit) {
        window.turnstile.render = window.turnstile.render.__orig;
      }
    } catch (e) {}
    try {
      if (rawOnload !== undefined) {
        Object.defineProperty(window, 'onTurnstile', {
          configurable: true, writable: true, enumerable: true, value: rawOnload
        });
      } else {
        delete window.onTurnstile;
      }
    } catch (e) {}
  }
  function markChallenge() {
    if (challenge) return;
    challenge = true;
    disableHooks();
  }
  function checkEarly() {
    if (!challenge && looksLikeChallenge()) markChallenge();
  }
  try {
    Object.defineProperty(window, 'onTurnstile', {
      configurable: true,
      get: function () { return storedOnload; },
      set: function (fn) {
        rawOnload = fn;
        if (challenge) { storedOnload = fn; return; }
        storedOnload = typeof fn === 'function'
          ? function () { if (!challenge) hook(window.turnstile); return fn.apply(this, arguments); }
          : fn;
      }
    });
  } catch (e) {}
  var earlyTimer = setInterval(checkEarly, 10);
  setTimeout(function () { clearInterval(earlyTimer); }, 5000);
  function tick() {
    if (sent) return;
    if (challenge || looksLikeChallenge()) { markChallenge(); return; }
    var loaded = document.readyState === 'complete' && document.body &&
      (document.body.innerText || '').trim().length >= 20;
    if (loaded && !hasOwnWidget()) {
      if (!readySince) readySince = Date.now();
      if (Date.now() - readySince >= 800) { forward('clearance'); return; }
    } else {
      readySince = 0;
    }
    hook(window.turnstile);
    var fields = document.querySelectorAll('input[name="cf-turnstile-response"]');
    for (var i = 0; i < fields.length; i++) {
      if (fields[i].value) { forward(fields[i].value); break; }
    }
  }
  setInterval(tick, 400);
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () { checkEarly(); tick(); });
  } else {
    checkEarly();
    tick();
  }
  setTimeout(function () { checkEarly(); tick(); }, 600);
})();
"""

        @Volatile
        internal var onAuthUpdated: ((String) -> Unit)? = null

        /**
         * Hands a sign-in result that was just stored to extension [id]. Only a running extension
         * hears about it, so one that is not running is started first: it then takes the result
         * as it starts and reports its new status, instead of at its next use. The store shows
         * the new state as soon as that status arrives.
         */
        internal suspend fun deliverSignIn(host: com.music.spotui.plugin.host.PluginHost, id: String) {
            if (!host.bindingManager.isBound(id)) {
                host.catalog.findById(id)?.let { plugin ->
                    runCatching { host.bindingManager.acquireSession(plugin, foreground = true) }
                        .onFailure { Log.w(TAG, "$id: could not start the extension after sign-in", it) }
                }
            }
            host.bindingManager.notifyHostAuthenticationChanged(
                serviceId = id,
                expiresAtEpochMs = 0L,
                signedOut = false,
            )
            onAuthUpdated?.invoke(id)
        }

        fun createIntent(
            context: Context,
            extensionId: String,
            extensionName: String,
            signInUrl: String,
            doneUrlPrefix: String?,
            capture: String? = null,
            hint: String? = null,
        ): Intent = Intent(context, ExtensionSignInActivity::class.java).apply {
            putExtra(EXTRA_EXTENSION_ID, extensionId)
            putExtra(EXTRA_EXTENSION_NAME, extensionName)
            putExtra(EXTRA_SIGN_IN_URL, signInUrl)
            putExtra(EXTRA_DONE_URL_PREFIX, doneUrlPrefix.orEmpty())
            putExtra(EXTRA_SIGN_IN_CAPTURE, capture.orEmpty())
            putExtra(EXTRA_SIGN_IN_HINT, hint.orEmpty())
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
