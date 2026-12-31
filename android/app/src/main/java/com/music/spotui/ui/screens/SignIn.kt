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

package com.music.spotui.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.material.icons.filled.Email
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyAuth
import com.music.spotui.auth.SocialLoginWebViewSupport
import com.music.spotui.auth.SpotifyLoginTransport
import com.music.spotui.lyrics.ResourceWeb
import com.music.spotui.stream.Lang
import java.util.concurrent.atomic.AtomicBoolean

/** The ways to sign in, each with its first page and the words shown while that opens. */
internal enum class SignInMethod(val url: String, val opening: String) {
    PASSWORD(SpotifyAuth.PASSWORD_LOGIN_URL, "Opening Email & Password sign-in…"),
    EMAIL_CODE(SpotifyAuth.LOGIN_URL, "Opening Spotify email sign-in…"),
    GOOGLE(SpotifyAuth.LOGIN_URL, "Opening Google sign-in…"),
    SIGN_UP(SpotifyAuth.SIGNUP_URL, "Opening Spotify sign-up…"),
}

/**
 * How far a sign-in is: the methods to choose from, the web page the chosen one opened in, and the
 * session that was found there, which [onSession] receives. Without [allowGoogle] no page of Google's
 * sign-in opens.
 */
@Stable
internal class SignIn(
    private val allowGoogle: Boolean,
    private val onSession: (spDc: String, spKey: String, progress: SignInProgress) -> Unit,
) {
    /** The methods are shown, over the page. */
    var choosing by mutableStateOf(true)
        private set

    /** A session was found and is being stored. [status] says how far that is or, when [failed], what went wrong. */
    var connecting by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var failed by mutableStateOf(false)
        private set

    /** What is being opened, until its page has loaded. */
    var opening by mutableStateOf<String?>(null)
        private set

    /** Why the page could not load. */
    var loadError by mutableStateOf<String?>(null)

    /** The address the page shows. */
    var address by mutableStateOf(SpotifyAuth.LOGIN_URL)
        private set
    var canGoBack by mutableStateOf(false)
        private set

    /** The number of pages made so far. Another number asks for a new page ([newPage]). */
    var pageNumber by mutableIntStateOf(0)
        private set

    private var popup by mutableStateOf<WebView?>(null)
    val popupOpen: Boolean get() = popup != null

    private var page: WebView? = null
    private var container: FrameLayout? = null

    /** The address of the chosen sign-in method, which a new page and every retry open. */
    var firstUrl = SpotifyAuth.LOGIN_URL
        private set

    /** How often the address of the page was looked up again since it was chosen. */
    var lookups = 0

    /** Set until the page of the chosen sign-in method has loaded: Back does not lead to pages from before it. */
    private var firstPage = false

    /** Set until the page has Google's button, which is then pressed. */
    private var googleChosen = false

    /** Set once a session was read, until it is released for another try. */
    private val sessionRead = AtomicBoolean(false)

    /** The session that was read last, and the one that could not be stored. That one is not read again by itself. */
    private var lastRead = ""
    private var refused: String? = null

    private val progress = SignInProgress(
        setProcessing = { connecting = it },
        setStatus = { status = it },
        setError = {
            failed = it
            if (it) refused = lastRead
        },
        release = { sessionRead.set(false) },
    )

    // ----------------------------------------------------------------------------------------
    // What the listener does

    fun start(method: SignInMethod) {
        choosing = false
        loadError = null
        googleChosen = method == SignInMethod.GOOGLE
        opening = method.opening
        open(method.url)
    }

    /** Opens [url] in the sign-in page, in a new one when the renderer of the last one has ended. */
    private fun open(url: String) {
        firstPage = true
        firstUrl = url
        lookups = 0
        val shown = page
        if (shown != null) shown.loadUrl(url) else pageNumber++
    }

    fun tryAgain() {
        loadError = null
        open(firstUrl)
    }

    /** Leaves the page that could not load for the methods. */
    fun chooseAnother() {
        loadError = null
        choosing = true
    }

    /** Back to the methods. */
    fun cancel() {
        closePopup()
        opening = null
        googleChosen = false
        choosing = true
    }

    /** Back to the methods after a session could not be stored. */
    fun startAgain() {
        failed = false
        connecting = false
        opening = null
        choosing = true
    }

    fun back() {
        if (popup != null) {
            closePopup()
        } else if (loadError != null || opening != null) {
            cancel()
        } else if (page?.canGoBack() == true) {
            googleChosen = false
            page?.goBack()
        } else {
            cancel()
        }
    }

    /** What was opening is shown, or takes too long to cover the page any further. */
    fun opened() {
        if (!connecting) opening = null
    }

    /** Hands over the session as soon as the page's cookies hold one. Asked on Spotify's pages and by the poll. */
    fun lookForSession() {
        if (sessionRead.get()) return
        val spDc = extractCookie("sp_dc")
        if (spDc.isNullOrBlank() || spDc == refused || !sessionRead.compareAndSet(false, true)) return
        lastRead = spDc
        val spKey = extractCookie("sp_key").orEmpty()
        closePopup()
        opening = null
        googleChosen = false
        choosing = false
        connecting = true
        failed = false
        status = Lang.t("Connecting…")
        page?.stopLoading()
        page?.loadUrl("about:blank")
        onSession(spDc, spKey, progress)
    }

    // ----------------------------------------------------------------------------------------
    // The web page

    /** A new page, which opens the address of the chosen method. */
    @SuppressLint("SetJavaScriptEnabled")
    fun newPage(context: Context): FrameLayout {
        val frame = FrameLayout(context).also { container = it }
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val view = WebView(context)
        // Register the view with the lyrics resource tracker before it loads anything.
        ResourceWeb.foreign(view)
        page = view
        view.setBackgroundColor(AndroidColor.rgb(5, 8, 6))
        SocialLoginWebViewSupport.configureForOAuth(view)
        SpotifyLoginTransport(view).install()
        view.settings.apply {
            loadWithOverviewMode = false
            useWideViewPort = false
        }
        view.webViewClient = LoginPageClient(this, allowGoogle)
        view.webChromeClient = LoginWindowClient(this)
        cookies.flush()
        view.loadUrl(firstUrl)
        frame.addView(view, wholeFrame())
        return frame
    }

    fun shows(view: WebView): Boolean = page === view

    /** The page shows [url] now and has pages before it when [back]. */
    fun moved(url: String?, back: Boolean) {
        if (!url.isNullOrBlank()) address = url
        canGoBack = back
        // Spotify leads there once it has accepted the listener, also with the session from before.
        if (url != null && Uri.parse(url).host == "open.spotify.com") refused = null
        if (url?.contains("spotify.com", ignoreCase = true) == true) lookForSession()
    }

    /** The page [url] has loaded in [view]. */
    fun loaded(view: WebView, url: String) {
        if (sessionRead.get() || choosing) return
        val uri = Uri.parse(url)
        if (googleChosen && uri.host == "accounts.spotify.com" && uri.path?.endsWith("/login") == true) {
            googleChosen = false
            clickSpotifyGoogleLogin(view) { opening = null }
        } else {
            opening = null
        }
        if (firstPage) {
            firstPage = false
            view.clearHistory()
            canGoBack = false
        }
    }

    /** Leaves for the methods when [uri] is Google's sign-in and that is not offered. */
    fun leavesForGoogle(uri: Uri?): Boolean {
        if (allowGoogle || !SocialLoginWebViewSupport.isGoogleSignInUrl(uri?.host, uri?.path)) return false
        cancel()
        return true
    }

    /** A page cannot be used after its renderer has ended; the next address opens in a new one. */
    fun lost(view: WebView) {
        closePopup()
        container?.removeView(view)
        ResourceWeb.released(view)
        view.destroy()
        page = null
        canGoBack = false
        googleChosen = false
        opening = null
        if (!connecting) loadError = Lang.t("Spotify's login page could not load. Check your connection and try again.")
    }

    /** Opens the window the page asked for with [request] over it. */
    fun openPopup(request: Message?): Boolean {
        val transport = request?.obj as? WebView.WebViewTransport ?: return false
        val frame = container ?: return false
        closePopup()
        val view = WebView(frame.context).apply {
            ResourceWeb.foreign(this)
            setBackgroundColor(AndroidColor.rgb(5, 8, 6))
            SocialLoginWebViewSupport.configureForOAuth(this)
            webViewClient = PopupClient(this@SignIn)
            webChromeClient = object : WebChromeClient() {
                override fun onCloseWindow(window: WebView?) = closePopup()
            }
        }
        popup = view
        frame.addView(view, wholeFrame())
        transport.webView = view
        request.sendToTarget()
        return true
    }

    /** The popup shows [url]. */
    fun popupMoved(url: String?) {
        if (!url.isNullOrBlank()) address = url
        opening = null
    }

    fun closePopup() {
        val view = popup ?: return
        container?.removeView(view)
        ResourceWeb.released(view)
        runCatching {
            view.stopLoading()
            view.destroy()
        }
        popup = null
    }

    /**
     * Releases the sign-in page from [ResourceWeb] and destroys it when the sign-in is left, so its
     * Chromium renderer process is not kept alive after sign-in completes. The release comes first
     * everywhere here: a destroyed WebView no longer names its renderer.
     */
    fun end() {
        closePopup()
        val view = page
        page = null
        container?.removeAllViews()
        container = null
        if (view != null) {
            ResourceWeb.released(view)
            runCatching {
                view.stopLoading()
                view.loadUrl("about:blank")
                view.destroy()
            }
        }
    }

    private fun wholeFrame() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
