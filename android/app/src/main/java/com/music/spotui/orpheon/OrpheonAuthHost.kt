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
import android.app.Application
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewRenderProcess
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.webkit.ProfileStore
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.music.spotui.stream.Lang
import org.json.JSONObject
import java.lang.ref.WeakReference
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import java.util.Locale

/**
 * Hosts the sign-in and verification pages that Orpheon extensions open with
 * `myspoti.auth.open` (the `webview.auth` action).
 *
 * A request marked hidden loads out of sight: the page is laid out at the screen's size and runs
 * normally, but nothing of it is drawn. Many verification pages finish on their own and navigate
 * to the extension's callback address within a few seconds; the listener then sees nothing. When
 * the callback has not been reached after [HIDDEN_MS], the same page (not reloaded) is shown in a
 * panel over the app's current screen, so the listener can complete whatever it asks for. A
 * request that is not hidden is shown at once. A page that does not reach its callback within
 * [TIMEOUT_MS] is closed and reported as `timeout`. Requests the app starts on its own (not at
 * the listener's request) can stay hidden throughout and use a shorter time limit.
 *
 * A hidden page an extension opens on its own ([Request.askFirst]) is not put in front of the
 * listener unannounced: when it needs them, a notice offers it ("Run check") and the page is
 * shown only after that tap, or at once when the listener used that extension's settings,
 * accepted one of its pages or completed one in the last [ENGAGED_MS]. A page the listener does
 * not take up within [ASK_WAIT_MS] is closed as `closed`, as if they had closed it.
 *
 * Each extension gets its own WebView profile where the system WebView supports profiles, so its
 * cookies and site storage are kept apart from other extensions and from the app's own pages,
 * and persist between requests. A profile other than the default one runs in a renderer process
 * of its own, which Chromium keeps alive after the page's WebView is destroyed; that renderer is
 * ended when the page ends, because no other WebView uses it and it holds about 120 MB. The `X-Requested-With` header, which would otherwise carry the
 * app's package name on every request, is not sent where the WebView allows turning it off.
 *
 * One page is open at a time. The result is delivered to the extension's `auth` event through
 * [OrpheonRuntime.deliverAuth] as `{id, url}` on success or `{id, error}` with `closed`,
 * `timeout`, `interaction` (a page that stays hidden needs the listener) or
 * `network: <description>`.
 *
 * The flow follows the extension authentication host of Revera (GPL-3.0, derived from Myspoti),
 * written again for this app's views; see NOTICE.md.
 */
object OrpheonAuthHost {
    private const val TAG = "OrpheonAuth"

    /** Time a hidden page has to reach its callback before it is shown. */
    const val HIDDEN_MS = 8_000L

    /** Time any page has to reach its callback before it is closed. */
    const val TIMEOUT_MS = 180_000L

    /** Script bridge offered to pages that hand over the callback address instead of navigating. */
    private const val BRIDGE_NAME = "SpotiflacGrant"

    /** Time after a listener action for an extension during which its pages are shown at once. */
    const val ENGAGED_MS = 3L * 60L * 1_000L

    /** How long the notice offering a page stays up. */
    private const val ASK_NOTICE_MS = 10_000L

    /** How long a page offered by a notice waits for the listener before it is closed. */
    const val ASK_WAIT_MS = 30_000L

    /** Last listener action per extension (elapsed realtime), see [noteListenerAction]. */
    private val engagedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Bridge message a page sends when it waits for the listener (for example a check box). */
    private const val INTERACTIVE_MESSAGE = "spotishit:interactive"

    /**
     * Time a sandboxed extension's result page stays open after its callback, so a request the
     * page started (for example Cloudflare's clearance exchange) can store its cookies first.
     */
    private const val EXTENSION_RESULT_SETTLE_MS = 3_000L

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var session: Session? = null

    @Volatile
    private var resumed: WeakReference<Activity> = WeakReference(null)
    private var watching = false

    /**
     * One request from an extension, as validated by the engine. Sandboxed extensions use the same
     * page host for their verification pages: [documentStartScript] then runs in the page's own
     * origin before its scripts (it passes the page's result to the callback bridge), and
     * [onResult] receives the result instead of an Orpheon `auth` event.
     */
    data class Request(
        val extensionId: String,
        val extensionName: String,
        val requestId: String,
        val url: String,
        val callback: String,
        val hidden: Boolean,
        val documentStartScript: String? = null,
        val onResult: ((Map<String, Any?>) -> Unit)? = null,
        /** Time a hidden page waits before it is shown; null keeps it hidden until it ends. */
        val revealAfterMs: Long? = HIDDEN_MS,
        /** Time the page has to reach its callback before it is closed as `timeout`. */
        val timeoutMs: Long = TIMEOUT_MS,
        /** When a hidden page needs the listener, a notice offers it before it is shown. */
        val askFirst: Boolean = false,
    )

    /**
     * Records that the listener acted on [extensionId] (pressed one of its settings or accepted
     * one of its pages), so the pages it opens in the next [ENGAGED_MS] are shown without a notice.
     */
    @JvmStatic
    fun noteListenerAction(extensionId: String) {
        engagedAt[extensionId] = android.os.SystemClock.elapsedRealtime()
    }

    private fun engaged(extensionId: String): Boolean {
        val at = engagedAt[extensionId] ?: return false
        return android.os.SystemClock.elapsedRealtime() - at < ENGAGED_MS
    }

    /** Hands [payload] to whoever opened [request]. */
    private fun report(request: Request, payload: Map<String, Any?>) {
        val receiver = request.onResult
        if (receiver != null) {
            runCatching { receiver(payload) }.onFailure { Log.w(TAG, "${request.extensionId}: result handler failed", it) }
        } else {
            OrpheonRuntime.deliverAuth(request.extensionId, payload)
        }
    }

    /**
     * Starts following which screen is in front. Called when the app starts, so the first page
     * can be attached to the screen in front: a page opened before any screen change was seen
     * would otherwise run without a window and could not be shown.
     */
    fun install(application: Application) {
        main.post { watch(application) }
    }

    /** True while a page is open; a second `auth.open` is refused until it ends. */
    @JvmStatic
    fun busy(): Boolean = session != null

    /**
     * Opens [request]. Must be called on the main thread. Returns false when another page is
     * already open, in which case nothing is started.
     */
    fun open(context: Context, request: Request): Boolean {
        if (session != null) return false
        watch(context)
        val created = runCatching { Session(context.applicationContext, request) }.getOrElse { error ->
            Log.w(TAG, "${request.extensionId}: could not create the page: ${error.message}")
            report(request, mapOf("id" to request.requestId, "error" to "network: ${error.message ?: "WebView unavailable"}"))
            return true
        }
        session = created
        created.start()
        return true
    }

    /** Closes the page of [extensionId], if one is open, and reports it as closed. */
    fun cancel(extensionId: String) {
        main.post {
            val current = session ?: return@post
            if (current.request.extensionId == extensionId) current.finishWithError("closed")
        }
    }

    /**
     * Matches [url] against the declared [callback]. The callback may be followed by a query,
     * fragment or path; a callback that already ends in one of those separators matches any
     * address that starts with it.
     */
    @JvmStatic
    fun reachesCallback(url: String, callback: String): Boolean {
        if (callback.isEmpty() || !url.startsWith(callback)) return false
        if (url.length == callback.length) return true
        if (callback.last() in "?#/&=") return true
        return url[callback.length] in "?#/&"
    }

    private fun watch(context: Context) {
        if (watching) return
        val app = context.applicationContext as? Application ?: return
        watching = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumed = WeakReference(activity)
                session?.onActivityResumed(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                if (resumed.get() === activity) resumed = WeakReference(null)
            }

            override fun onActivityDestroyed(activity: Activity) {
                session?.onActivityDestroyed(activity)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
        // The activity that is in front when the first request arrives has already been resumed.
        currentActivityGuess(context)?.let { resumed = WeakReference(it) }
    }

    private fun currentActivityGuess(context: Context): Activity? {
        var current: Context? = context
        while (current is android.content.ContextWrapper) {
            if (current is Activity) return current.takeIf { !it.isFinishing && !it.isDestroyed }
            current = current.baseContext
        }
        return null
    }

    /**
     * A WebView that reports itself visible to Chromium while the page is out of sight, so its
     * timers and scripts run at normal speed. The framework still sees its real visibility, so a
     * hidden page is never drawn.
     */
    private class AuthWebView(context: Context) : WebView(context) {
        init {
            super.onWindowVisibilityChanged(View.VISIBLE)
        }

        override fun getVisibility(): Int = View.VISIBLE

        override fun getWindowVisibility(): Int = View.VISIBLE

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        }
    }

    /** One open page, from creation until its result is delivered. */
    private class Session(private val appContext: Context, val request: Request) {
        private val contextWrapper = MutableContextWrapper(appContext)
        val profileName = profileNameFor(request.extensionId)
        private val usesProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        /** True once the page's WebView runs in this extension's own profile, see [releaseRenderer]. */
        private var profileApplied = false
        private val webView: WebView = AuthWebView(contextWrapper)
        private var finished = false
        private var finishing = false
        private var shown = false

        /** Off-screen holder that keeps the hidden page attached to the current window. */
        private var hiddenHolder: FrameLayout? = null

        /** Panel shown over the current screen once the page needs the listener. */
        private var panel: ViewGroup? = null
        private var panelActivity: WeakReference<Activity> = WeakReference(null)
        private var backCallback: OnBackPressedCallback? = null

        private val reveal = Runnable { needsListener() }

        /** The notice offering this page was shown. */
        private var offered = false

        /** The page waits for a screen to come forward before it can be offered. */
        private var offerWhenScreen = false

        private val unanswered = Runnable {
            if (finished || shown) return@Runnable
            Log.i(TAG, "${request.extensionId}: page ${request.requestId} was not taken up; closing it")
            finishWithError("closed")
        }
        private val timeout = Runnable {
            Log.i(TAG, "${request.extensionId}: page ${request.requestId} did not reach its callback in time")
            finishWithError("timeout")
        }

        init {
            configure(webView)
        }

        fun start() {
            Log.i(TAG, "${request.extensionId}: opening page ${request.requestId} hidden=${request.hidden} profile=$usesProfile")
            main.postDelayed(timeout, request.timeoutMs)
            if (request.hidden) {
                attachHidden(resumed.get())
                request.revealAfterMs?.let { main.postDelayed(reveal, it) }
            }
            webView.loadUrl(request.url, mapOf("Accept-Language" to acceptLanguage()))
            if (!request.hidden) show()
        }

        fun onActivityResumed(activity: Activity) {
            if (finished) return
            if (shown && panelActivity.get() !== activity) {
                detachPanel()
                attachPanel(activity)
            } else if (!shown && hiddenHolder?.parent == null) {
                attachHidden(activity)
            }
            if (!shown && offerWhenScreen) {
                offerWhenScreen = false
                needsListener()
            }
        }

        fun onActivityDestroyed(activity: Activity) {
            if (panelActivity.get() === activity) {
                detachPanel()
                // The page stays alive; it is shown again on the next screen that comes forward.
                resumed.get()?.takeIf { it !== activity }?.let { attachPanel(it) }
            }
            val holder = hiddenHolder
            if (holder != null && holder.context === activity) {
                (holder.parent as? ViewGroup)?.removeView(holder)
                holder.removeAllViews()
                hiddenHolder = null
                layoutDetached()
            }
        }

        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        private fun configure(view: WebView) {
            if (usesProfile) {
                runCatching {
                    ProfileStore.getInstance().getOrCreateProfile(profileName)
                    WebViewCompat.setProfile(view, profileName)
                    if (view === webView) profileApplied = true
                }.onFailure { Log.w(TAG, "WebView profile unavailable: ${it.message}") }
            }
            cookieManager(view).apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(view, true)
            }
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = true
            }
            applyAuthBrowserIdentity(view, request.extensionId)
            installAuthBrowserCompat(view)
            suppressRequestedWith(view)
            if (view === webView) {
                view.setBackgroundColor(Color.BLACK)
                addBridge(view)
                view.webViewClient = PageClient()
                view.webChromeClient = WindowClient()
                addStartScript(view)
            }
        }

        /**
         * Offers the callback bridge to the extension's own site only. With a WebView that supports
         * message listeners, frames from other origins (for example an embedded check widget)
         * do not get the object; older WebViews fall back to a page-wide script interface.
         */
        @SuppressLint("JavascriptInterface")
        private fun addBridge(view: WebView) {
            val rules = orpheonBridgeOrigins(request.url)
            if (rules.isNotEmpty() && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                val added = runCatching {
                    WebViewCompat.addWebMessageListener(view, BRIDGE_NAME, rules) { _, message, _, _, _ ->
                        onBridgeMessage(message.data)
                    }
                }
                if (added.isSuccess) return
                Log.w(TAG, "${request.extensionId}: message listener unavailable: ${added.exceptionOrNull()?.message}")
            }
            view.addJavascriptInterface(CallbackBridge(), BRIDGE_NAME)
        }

        /** Handles a message from the page's bridge on the main thread. */
        private fun onBridgeMessage(message: String?) {
            val value = message?.trim().orEmpty()
            if (value.isEmpty() || finished) return
            if (value == INTERACTIVE_MESSAGE) {
                onPageAsksListener()
                return
            }
            if (reached(value)) finishWithUrl(value)
        }

        /** Adds the request's document-start script to the page's own origin, when it has one. */
        private fun addStartScript(view: WebView) {
            val script = request.documentStartScript?.takeIf { it.isNotBlank() } ?: return
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                Log.w(TAG, "${request.extensionId}: this WebView cannot run the page's result script")
                return
            }
            val page = android.net.Uri.parse(request.url)
            val origin = "${page.scheme}://${page.host}"
            runCatching { WebViewCompat.addDocumentStartJavaScript(view, script, setOf(origin)) }
                .onFailure { Log.w(TAG, "${request.extensionId}: could not add the page's result script", it) }
        }

        private fun cookieManager(view: WebView): CookieManager =
            if (usesProfile) {
                runCatching { WebViewCompat.getProfile(view).cookieManager }.getOrNull() ?: CookieManager.getInstance()
            } else {
                CookieManager.getInstance()
            }

        /**
         * Keeps the hidden page attached to [activity]'s window, laid out at full size but moved
         * out of view and fully transparent, so the page runs as on screen without being seen.
         * With no screen in front the page is laid out without a window.
         */
        private fun attachHidden(activity: Activity?) {
            val decor = activity?.takeIf { !it.isFinishing && !it.isDestroyed }?.window?.decorView as? ViewGroup
            if (decor == null) {
                layoutDetached()
                return
            }
            detachFromParent()
            contextWrapper.baseContext = activity
            val holder = FrameLayout(activity).apply {
                translationX = OFFSCREEN_PX
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                isClickable = false
                isFocusable = false
            }
            holder.addView(webView, FrameLayout.LayoutParams(MATCH, MATCH))
            decor.addView(holder, FrameLayout.LayoutParams(MATCH, MATCH))
            hiddenHolder = holder
        }

        /** Lays the page out at the screen's size without a window. */
        private fun layoutDetached() {
            detachFromParent()
            contextWrapper.baseContext = appContext
            val metrics = appContext.resources.displayMetrics
            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)
            webView.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            webView.layout(0, 0, width, height)
        }

        private fun detachFromParent() {
            (webView.parent as? ViewGroup)?.removeView(webView)
            hiddenHolder?.let { (it.parent as? ViewGroup)?.removeView(it) }
            hiddenHolder = null
        }

        /**
         * The page reported that it waits for the listener: a page that may be shown is shown at
         * once; one that stays hidden ends as `interaction`, so its opener can offer it.
         */
        fun onPageAsksListener() {
            if (shown) return
            if (request.revealAfterMs != null) {
                needsListener()
            } else {
                finishWithError("interaction")
            }
        }

        /**
         * The page waits for the listener: it is shown, or for a page the extension opened on its
         * own, offered by a notice first unless the listener is using that extension right now.
         */
        private fun needsListener() {
            if (finished || shown) return
            if (!request.askFirst || engaged(request.extensionId)) {
                show()
                return
            }
            if (offered) return
            main.removeCallbacks(unanswered)
            if (resumed.get()?.takeIf { !it.isFinishing && !it.isDestroyed } == null) {
                // No screen is in front (the app is hidden or the screen is off). The page waits
                // for one as long as an offered page waits for the listener, not until its full
                // time limit, so a hidden page and its renderer do not stay open in the background.
                main.postDelayed(unanswered, ASK_WAIT_MS)
                offerWhenScreen = true
                return
            }
            offered = true
            Log.i(TAG, "${request.extensionId}: page ${request.requestId} needs the listener; offering it")
            // Only an extension in use offers its page; for one that works in the background the
            // request waits unanswered and the note stays in its debug journal.
            val text = Lang.t("{} needs a quick browser check").replaceFirst("{}", request.extensionName)
            com.music.spotui.extensions.ExtensionAttention.warn(request.extensionId, text) {
                AppNotice.show(text, AppNoticeKind.WARNING, ASK_NOTICE_MS, Lang.t("Run check")) {
                    noteListenerAction(request.extensionId)
                    main.post { show() }
                }
            }
            main.postDelayed(unanswered, ASK_WAIT_MS)
        }

        /** Shows the page over the screen in front, or on the next one that comes forward. */
        fun show() {
            if (finished || shown) return
            shown = true
            main.removeCallbacks(reveal)
            main.removeCallbacks(unanswered)
            Log.i(TAG, "${request.extensionId}: page ${request.requestId} needs the listener; showing it")
            val activity = resumed.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            if (activity != null) attachPanel(activity) else layoutDetached()
        }

        private fun attachPanel(activity: Activity) {
            if (finished || panel != null) return
            val decor = activity.window?.decorView as? ViewGroup ?: return
            detachFromParent()
            contextWrapper.baseContext = activity
            val density = activity.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).toInt()

            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#121212"))
                isClickable = true
                isFocusable = true
                fitsSystemWindows = false
            }
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), statusBarHeight(activity) + dp(6), dp(16), dp(6))
            }
            val close = TextView(activity).apply {
                text = "✕"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
                contentDescription = Lang.t("Close")
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { finishWithError("closed") }
            }
            val titles = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), 0, 0, 0)
            }
            titles.addView(TextView(activity).apply {
                text = request.extensionName
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            })
            titles.addView(TextView(activity).apply {
                text = Lang.t("Complete this page to continue")
                setTextColor(Color.parseColor("#B3FFFFFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 1
            })
            header.addView(close, LinearLayout.LayoutParams(WRAP, WRAP))
            header.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
            root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
            root.addView(webView, LinearLayout.LayoutParams(MATCH, 0, 1f).apply {
                bottomMargin = navigationBarHeight(activity)
            })
            decor.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
            root.bringToFront()
            panel = root
            panelActivity = WeakReference(activity)
            (activity as? ComponentActivity)?.let { component ->
                val callback = object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        if (webView.canGoBack()) webView.goBack() else finishWithError("closed")
                    }
                }
                component.onBackPressedDispatcher.addCallback(callback)
                backCallback = callback
            }
            webView.requestFocus()
        }

        private fun detachPanel() {
            backCallback?.remove()
            backCallback = null
            panel?.let { root ->
                root.removeView(webView)
                (root.parent as? ViewGroup)?.removeView(root)
            }
            panel = null
            panelActivity = WeakReference(null)
        }

        private fun reached(url: String?): Boolean =
            !url.isNullOrEmpty() && reachesCallback(url, request.callback)

        /** Handles an address the page navigates to; returns true when the page must not load it. */
        private fun intercept(url: String?): Boolean {
            if (url.isNullOrEmpty()) return false
            if (reached(url)) {
                finishWithUrl(url)
                return true
            }
            val scheme = url.substringBefore(':').lowercase(Locale.ROOT)
            return scheme != "https" && scheme != "http" && scheme != "about" && scheme != "blob" && scheme != "data"
        }

        fun finishWithUrl(url: String) {
            if (finished || finishing) return
            if (request.documentStartScript != null) {
                // Verification widgets hand their answer over before the page may have finished
                // the request that stores its session cookies (for example a Cloudflare
                // clearance). Keep the page alive briefly, then pass the result and cookies on.
                finishing = true
                Log.i(TAG, "${request.extensionId}: page ${request.requestId} reached its callback (shown=$shown); settling")
                main.removeCallbacks(reveal)
                main.removeCallbacks(unanswered)
                main.removeCallbacks(timeout)
                main.postDelayed({ completeWithUrl(url) }, EXTENSION_RESULT_SETTLE_MS)
                return
            }
            completeWithUrl(url)
        }

        private fun completeWithUrl(url: String) {
            if (finished) return
            Log.i(TAG, "${request.extensionId}: page ${request.requestId} reached its callback (shown=$shown)")
            // A page the listener completed counts as using the extension, so a page it opens
            // next (for example the check of its next source) is shown without a notice.
            if (shown) noteListenerAction(request.extensionId)
            val cm = cookieManager(webView)
            val cookies = runCatching { cm.getCookie(request.url) }.getOrNull().orEmpty()
            val userAgent = runCatching { webView.settings.userAgentString }.getOrNull().orEmpty()
            runCatching { cm.flush() }
            deliver(
                mapOf(
                    "id" to request.requestId,
                    "url" to url,
                    "cookies" to cookies,
                    "userAgent" to userAgent,
                ),
            )
        }

        fun finishWithError(error: String) {
            if (finished || finishing) return
            Log.i(TAG, "${request.extensionId}: page ${request.requestId} ended: $error (shown=$shown)")
            deliver(mapOf("id" to request.requestId, "error" to error))
        }

        private fun deliver(payload: Map<String, Any?>) {
            finished = true
            main.removeCallbacks(reveal)
            main.removeCallbacks(unanswered)
            main.removeCallbacks(timeout)
            detachPanel()
            detachFromParent()
            cookieManager(webView).flush()
            val renderer = if (profileApplied) runCatching { webView.webViewRenderProcess }.getOrNull() else null
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
            if (session === this) session = null
            renderer?.let { releaseRenderer(it, profileName) }
            report(request, payload)
        }

        private inner class PageClient : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                intercept(request.url?.toString())

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean = intercept(url)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (reached(url)) {
                    view.stopLoading()
                    finishWithUrl(url!!)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (reached(url)) finishWithUrl(url!!)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame || finished) return
                val failed = request.url?.toString().orEmpty()
                if (reached(failed)) {
                    finishWithUrl(failed)
                    return
                }
                finishWithError("network: ${error.description}")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "${this@Session.request.extensionId}: page renderer ended (crash=${detail.didCrash()})")
                if (!finished && !finishing) {
                    finished = true
                    main.removeCallbacks(reveal)
                    main.removeCallbacks(timeout)
                    detachPanel()
                    detachFromParent()
                    if (session === this@Session) session = null
                    report(this@Session.request, mapOf("id" to this@Session.request.requestId, "error" to "closed"))
                }
                return true
            }
        }

        /**
         * Pages that open their next step with `window.open` get a short-lived probe WebView that
         * only learns the address. The address then loads in the main page, or ends the request
         * when it is the callback.
         */
        private inner class WindowClient : WebChromeClient() {
            // Page console lines are logged (without the page's data) so a verification page
            // that never finishes can be diagnosed from logcat.
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                val text = message.message().orEmpty().take(300)
                Log.d(TAG, "${request.extensionId}: page console ${message.messageLevel()}: $text")
                return true
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val probe = WebView(contextWrapper)
                configure(probe)
                var handled = false
                fun take(url: String?) {
                    if (handled || url.isNullOrEmpty() || url == "about:blank") return
                    handled = true
                    main.post { runCatching { probe.stopLoading(); probe.destroy() } }
                    if (finished) return
                    if (reached(url)) {
                        finishWithUrl(url)
                    } else if (url.startsWith("https://") || url.startsWith("http://")) {
                        webView.loadUrl(url, mapOf("Accept-Language" to acceptLanguage()))
                    }
                }
                probe.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        take(request.url?.toString())
                        return true
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        take(url)
                    }
                }
                transport.webView = probe
                resultMsg.sendToTarget()
                return true
            }
        }

        /**
         * Script bridge for pages that hand over the callback address instead of navigating to
         * it. Only an address that matches the declared callback is accepted.
         */
        private inner class CallbackBridge {
            @JavascriptInterface
            fun postMessage(message: String?) {
                main.post { onBridgeMessage(message) }
            }
        }
    }

    /**
     * Ends [renderer], the process of a page that ran in the extension profile [profile], once the
     * page's WebView is destroyed. Renderers are never shared between profiles, so this ends no
     * other page; a page of the same profile that opened in the meantime keeps it. Cookies and
     * site storage live in the app's own process and were flushed before, so nothing is lost.
     */
    private fun releaseRenderer(renderer: WebViewRenderProcess, profile: String) {
        main.post {
            if (session?.profileName == profile) return@post
            runCatching { if (renderer.terminate()) Log.i(TAG, "$profile: page renderer released") }
                .onFailure { Log.w(TAG, "$profile: page renderer could not be released: ${it.javaClass.simpleName}") }
        }
    }

    private fun profileNameFor(extensionId: String): String =
        "orpheon-auth-" + extensionId.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9._-]"), "_")

    private fun suppressRequestedWith(view: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(view.settings, emptySet()) }
        }
    }

    private fun acceptLanguage(): String {
        val tag = runCatching { Lang.tag() }.getOrNull().orEmpty().ifBlank { Locale.getDefault().toLanguageTag() }
        val base = tag.substringBefore('-')
        return buildList {
            add(tag)
            if (base != tag && base.isNotBlank()) add("$base;q=0.9")
            if (!base.equals("en", ignoreCase = true)) add("en;q=0.8")
        }.joinToString(",")
    }

    private fun statusBarHeight(activity: Activity): Int {
        val insets = activity.window?.decorView?.rootWindowInsets ?: return 0
        @Suppress("DEPRECATION")
        return insets.systemWindowInsetTop
    }

    private fun navigationBarHeight(activity: Activity): Int {
        val insets = activity.window?.decorView?.rootWindowInsets ?: return 0
        @Suppress("DEPRECATION")
        return insets.systemWindowInsetBottom
    }

    private const val OFFSCREEN_PX = 100_000f
    private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
}

/**
 * Origin rules for the callback bridge: the page's own origin and the other hosts of its site
 * (the same last two host labels), so a check that moves between the site's hosts still works.
 */
internal fun orpheonBridgeOrigins(url: String): Set<String> {
    val page = runCatching { java.net.URI(url) }.getOrNull() ?: return emptySet()
    val scheme = page.scheme?.lowercase(Locale.ROOT) ?: return emptySet()
    val host = page.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return emptySet()
    if (scheme != "https") return emptySet()
    val rules = linkedSetOf("https://$host")
    val labels = host.split('.')
    if (labels.size >= 2 && labels.none { it.all(Char::isDigit) }) {
        val site = labels.takeLast(2).joinToString(".")
        rules += "https://$site"
        rules += "https://*.$site"
    }
    return rules
}

/**
 * Returns a normal mobile browser user agent for verification pages, based on the WebView's
 * default [raw] user agent.
 *
 * WebView's default user agent marks the client as an embedded WebView (`; wv` and
 * `Version/4.0`). Some verification services answer that marker by repeating their check instead
 * of letting it finish. The page receives the same text as Chrome for Android sends; the text is
 * stored with the page's cookies and sent with later extension requests.
 */
internal fun authBrowserUserAgent(raw: String): String {
    val major = Regex("Chrome/(\\d+)").find(raw)?.groupValues?.get(1)
    if (major != null) {
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$major.0.0.0 Mobile Safari/537.36"
    }
    return raw.replace("; wv)", ")")
        .replace("Version/4.0 ", "")
        .trim()
}

/**
 * Gives verification pages the user agent and client hints of Chrome for Android. WebView's
 * own user agent and `Sec-CH-UA` brand mark the client as a WebView, which verification
 * services answer with a repeating check. The hints must describe the same browser as the
 * user agent string, so both are set together (and reach every frame, including the widget's
 * own origin). The brand list mirrors the installed Chrome: the browser brand, its GREASE
 * brand, and Chromium, each with its full version.
 */
internal fun applyAuthBrowserIdentity(view: WebView, extensionId: String) {
    val tag = "OrpheonAuth"
    val raw = view.settings.userAgentString.orEmpty()
    val version = Regex("Chrome/([0-9.]+)").find(raw)?.groupValues?.get(1).orEmpty()
    val major = version.substringBefore('.')
    view.settings.userAgentString = authBrowserUserAgent(raw)
    if (major.isBlank()) return
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
        Log.w(tag, "$extensionId: this WebView cannot set user agent hints")
        return
    }
    val release = Build.VERSION.RELEASE.orEmpty()
    val platformVersion = when {
        release.isBlank() -> ""
        release.count { it == '.' } >= 2 -> release
        release.count { it == '.' } == 1 -> "$release.0"
        else -> "$release.0.0"
    }
    val full = if (version.count { it == '.' } >= 3) version else "$major.0.0.0"
    runCatching {
        val brands = listOf(
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Google Chrome").setMajorVersion(major).setFullVersion(full).build(),
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Not/A)Brand").setMajorVersion("8").setFullVersion("8.0.0.0").build(),
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Chromium").setMajorVersion(major).setFullVersion(full).build(),
        )
        val metadata = UserAgentMetadata.Builder()
            .setBrandVersionList(brands)
            .setFullVersion(full)
            .setPlatform("Android")
            .setPlatformVersion(platformVersion)
            .setModel(Build.MODEL.orEmpty())
            .setMobile(true)
            .build()
        WebSettingsCompat.setUserAgentMetadata(view.settings, metadata)
    }.onFailure {
        Log.w(tag, "$extensionId: could not set user agent hints", it)
    }
}

/**
 * Adds the browser compatibility scripts and touch helper to an authentication or verification
 * page.
 *
 * The document-start script fills the small browser differences between WebView and Chrome for
 * Android that verification widgets read (platform string, `window.chrome`, outer window size,
 * focus and visibility). The touch helper looks for a visible Cloudflare Turnstile widget and
 * taps its "Verify you are human" checkbox with a real touch event. Turnstile's widget sits in a
 * closed shadow root, so the page itself cannot reach the checkbox; a real touch on the widget's
 * left side reaches it through the normal browser input path. It only taps the checkbox control;
 * the page's own verification request and result handling stay unchanged.
 */
internal fun installAuthBrowserCompat(view: WebView) {
    installCloudflareCheckTap(view)
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    runCatching {
        WebViewCompat.addDocumentStartJavaScript(view, AUTH_BROWSER_COMPAT_JS, setOf("*"))
    }.onFailure {
        Log.w("OrpheonAuth", "could not add the browser compatibility script", it)
    }
}

private val AUTH_BROWSER_COMPAT_JS = """
(function () {
  'use strict';
  try {
    if (navigator.platform === 'Linux aarch64') {
      Object.defineProperty(Navigator.prototype, 'platform', {
        configurable: true,
        enumerable: true,
        get: function () { return 'Linux armv81'; }
      });
    }
  } catch (e) {}
  try {
    if (!window.chrome) {
      window.chrome = {
        csi: function () {
          return {
            onloadT: Date.now(),
            startE: Date.now() - 200,
            pageT: window.performance ? window.performance.now() : 0,
            tran: 15
          };
        },
        loadTimes: function () {
          var t = window.performance ? window.performance.now() / 1000 : 0;
          return {
            requestTime: t, startLoadTime: t, commitLoadTime: t,
            finishDocumentLoadTime: t, finishLoadTime: t, firstPaintTime: t,
            firstPaintAfterLoadTime: 0, navigationType: 'Other',
            wasFetchedViaSpdy: true, wasNpnNegotiated: true,
            npnNegotiatedProtocol: 'h2', wasAlternateProtocolAvailable: false,
            connectionInfo: 'h2'
          };
        }
      };
    }
  } catch (e) {}
  try {
    Object.defineProperty(window, 'outerWidth', {
      configurable: true,
      get: function () {
        return (window.screen && window.screen.width) || window.innerWidth;
      }
    });
    Object.defineProperty(window, 'outerHeight', {
      configurable: true,
      get: function () {
        return (window.screen && window.screen.height) || window.innerHeight;
      }
    });
  } catch (e) {}
  try {
    document.hasFocus = function () { return true; };
  } catch (e) {}
  try {
    Object.defineProperty(document, 'visibilityState', {
      configurable: true, get: function () { return 'visible'; }
    });
        Object.defineProperty(document, 'hidden', {
      configurable: true,
      get: function () { return false; }
    });
  } catch (e) {}
})();
""".trimIndent()

/**
 * Finds a visible Cloudflare Turnstile widget in the page's main frame. Turnstile places its
 * widget beside the hidden `cf-turnstile-response` field and draws the checkbox about 28 CSS
 * pixels from the widget's left edge, centred vertically.
 */
private val CLOUDFLARE_TAP_LOOKUP_JS = """
(function () {
  try {
    var fields = document.querySelectorAll('input[name="cf-turnstile-response"]');
    for (var i = 0; i < fields.length; i++) {
      var field = fields[i];
      if (field.value) continue;
      var host = field.previousElementSibling;
      if (!host) continue;
      var rect = host.getBoundingClientRect();
      if (!rect || rect.width < 80 || rect.height < 30) continue;
      if (rect.bottom <= 0 || rect.top >= window.innerHeight ||
          rect.right <= 0 || rect.left >= window.innerWidth) continue;
      var style = window.getComputedStyle(host);
      if (style.display === 'none' || style.visibility === 'hidden' ||
          parseFloat(style.opacity || '1') < 0.05) continue;
      return {
        id: field.id || '',
        x: rect.left + 28,
        y: rect.top + rect.height / 2,
        innerWidth: window.innerWidth || 0,
        innerHeight: window.innerHeight || 0
      };
    }
  } catch (e) {}
  return null;
})()
""".trimIndent()

/**
 * Taps the Cloudflare Turnstile checkbox with a real touch event on the WebView. This reaches
 * the checkbox inside Turnstile's closed shadow root and produces the trusted pointer events a
 * verification widget expects. Polling runs while the page is attached and stops when it is
 * detached or destroyed.
 */
private fun installCloudflareCheckTap(view: WebView) {
    val poller = CloudflareCheckTap(view)
    view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            poller.start()
        }

        override fun onViewDetachedFromWindow(v: View) {
            poller.stop()
        }
    })
    if (view.isAttachedToWindow) poller.start()
}

private class CloudflareCheckTap(private val view: WebView) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var awaitingReply = false
    private var widgetId: String? = null
    private var tapsForWidget = 0
    private var lastTapAt = 0L

    private val poll = Runnable { pollOnce() }

    fun start() {
        if (running) return
        running = true
        handler.postDelayed(poll, FIRST_POLL_MS)
    }

    fun stop() {
        running = false
        awaitingReply = false
        handler.removeCallbacks(poll)
    }

    private fun pollOnce() {
        if (!running) return
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
            schedule()
            return
        }
        if (awaitingReply) {
            schedule()
            return
        }
        awaitingReply = true
        val width = view.width
        val height = view.height
        view.evaluateJavascript(CLOUDFLARE_TAP_LOOKUP_JS) { raw ->
            awaitingReply = false
            if (!running) return@evaluateJavascript
            onLookup(raw, width, height)
            schedule()
        }
    }

    private fun schedule() {
        if (!running) return
        handler.postDelayed(poll, POLL_MS)
    }

    private fun onLookup(raw: String?, width: Int, height: Int) {
        val text = raw?.trim().orEmpty()
        val widget = if (text.startsWith("{")) {
            runCatching { JSONObject(text) }.getOrNull()
        } else {
            null
        }
        if (widget == null) {
            widgetId = null
            tapsForWidget = 0
            return
        }
        val id = widget.optString("id")
        if (id != widgetId) {
            widgetId = id
            tapsForWidget = 0
        }
        if (tapsForWidget >= MAX_TAPS) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTapAt < TAP_GAP_MS) return
        val innerWidth = widget.optDouble("innerWidth", 0.0)
        val innerHeight = widget.optDouble("innerHeight", 0.0)
        if (innerWidth <= 0.0 || innerHeight <= 0.0) return
        val x = (widget.optDouble("x", 0.0) * width / innerWidth).toFloat()
        val y = (widget.optDouble("y", 0.0) * height / innerHeight).toFloat()
        if (x < 0f || y < 0f || x >= width || y >= height) return
        tapsForWidget += 1
        lastTapAt = now
        tap(x, y)
    }

    private fun tap(x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val sent = runCatching { view.dispatchTouchEvent(down) }.getOrDefault(false)
        if (!sent) {
            down.recycle()
            return
        }
        Log.d("OrpheonAuth", "tapped a Cloudflare checkbox")
        handler.postDelayed({
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            runCatching { view.dispatchTouchEvent(up) }
            down.recycle()
            up.recycle()
        }, TAP_PRESS_MS)
    }

    private companion object {
        const val FIRST_POLL_MS = 300L
        const val POLL_MS = 400L
        const val TAP_GAP_MS = 1_700L
        const val TAP_PRESS_MS = 60L
        const val MAX_TAPS = 6
    }
}
