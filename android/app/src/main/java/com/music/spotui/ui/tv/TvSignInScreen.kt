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

package com.music.spotui.ui.tv

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.spotify.SpotifyAuth
import com.music.spotui.auth.SocialLoginWebViewSupport
import com.music.spotui.auth.SpotifyLoginTransport
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.lyrics.ResourceWeb
import com.music.spotui.ui.theme.AppTitle

/**
 * Signing in on the TV without a phone: Spotify's own email and password page, shown in a large
 * frame that the remote can move through (Up and Down move between the fields and buttons, Select
 * opens the on-screen keyboard). The welcome page with its other sign-in choices is not shown. The
 * web view is set up like the phone's sign-in screen ([SocialLoginWebViewSupport],
 * [SpotifyLoginTransport]).
 *
 * The page sets Spotify's session cookie when the sign-in succeeds; the screen stores it in
 * [SpotifySession] and calls [onSignedIn]. Any session left in the web view is cleared before the
 * page opens, so the account has to be entered again after a sign-out.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TvSignInScreen(onSignedIn: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val signedIn by rememberUpdatedState(onSignedIn)
    var ready by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var failed by remember { mutableStateOf(false) }
    val retryFocus = remember { FocusRequester() }

    BackHandler {
        val view = webView
        if (view != null && !failed && view.canGoBack()) view.goBack() else onBack()
    }

    // The session cookie appears once Spotify accepts the email and password.
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            com.music.spotui.ui.components.visibleDelay(700L)
            val spDc = spotifyCookie("sp_dc")
            if (!spDc.isNullOrBlank()) {
                SpotifySession.setSession(context, spDc, spotifyCookie("sp_key").orEmpty())
                webView?.stopLoading()
                signedIn()
                return@LaunchedEffect
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                ResourceWeb.released(this)
                destroy()
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.background())
            .padding(horizontal = TvDimens.screenPadding, vertical = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        Column(
            modifier = Modifier.width(300.dp).fillMaxHeight(),
            verticalArrangement = Arrangement.Center,
        ) {
            TvBrandMark()
            Spacer(Modifier.height(24.dp))
            Text(
                "Sign in to Spotify",
                color = Color.White,
                fontFamily = AppTitle,
                fontSize = 30.sp,
                fontWeight = FontWeight.Black,
            )
            Spacer(Modifier.height(24.dp))
            TvFocusPill(label = "Back", compact = true, onClick = onBack)
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF121212)),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        ResourceWeb.foreign(this)
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setBackgroundColor(android.graphics.Color.rgb(18, 18, 18))
                        // The same page setup as the phone's sign-in: a standard mobile browser
                        // user agent without the web view markers, and the sign-in requests sent
                        // through the platform HTTP stack, which Spotify's accounts service accepts.
                        SocialLoginWebViewSupport.configureForOAuth(this)
                        SpotifyLoginTransport(this).install()
                        settings.setSupportMultipleWindows(false)
                        settings.loadWithOverviewMode = false
                        settings.useWideViewPort = false
                        settings.textZoom = 125
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                when (val action = SocialLoginWebViewSupport.resolveNavigationAction(request.url)) {
                                    is SocialLoginWebViewSupport.NavigationAction.LoadFallback -> {
                                        view.loadUrl(action.url)
                                        true
                                    }
                                    SocialLoginWebViewSupport.NavigationAction.Block -> true
                                    SocialLoginWebViewSupport.NavigationAction.Allow -> false
                                }

                            override fun onPageFinished(view: WebView, url: String) {
                                super.onPageFinished(view, url)
                                // A clear focus outline, so the remote's position is visible.
                                view.evaluateJavascript(
                                    "(function(){if(document.getElementById('tv-focus'))return;" +
                                        "var s=document.createElement('style');s.id='tv-focus';" +
                                        "s.textContent='input:focus,button:focus,a:focus,[role=button]:focus{outline:3px solid #fff !important;outline-offset:3px !important}';" +
                                        "document.head.appendChild(s);" +
                                        "var f=document.querySelector('input');if(f)f.focus();})()",
                                    null,
                                )
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
                                if (request.isForMainFrame) failed = true
                            }

                            // Android ends the app with the page's renderer unless the page handles its loss.
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                onBack()
                                return true
                            }
                        }
                        webView = this
                        // A previous session must not sign the TV in again on its own.
                        CookieManager.getInstance().removeAllCookies {
                            WebStorage.getInstance().deleteAllData()
                            loadUrl(SpotifyAuth.PASSWORD_LOGIN_URL)
                            ready = true
                            requestFocus()
                        }
                    }
                },
            )
            if (failed) {
                LaunchedEffect(Unit) { runCatching { retryFocus.requestFocus() } }
                Column(
                    modifier = Modifier.fillMaxSize().background(Color(0xFF121212)).padding(48.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Spotify's login page could not load. Check your connection and try again.",
                        color = Color.White,
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                    )
                    TvFocusPill(
                        label = "Try again",
                        modifier = Modifier.focusRequester(retryFocus),
                        onClick = {
                            failed = false
                            webView?.loadUrl(SpotifyAuth.PASSWORD_LOGIN_URL)
                            webView?.requestFocus()
                        },
                    )
                }
            }
        }
    }
}

/** Reads a cookie Spotify sets for its web player domain, or null. */
private fun spotifyCookie(name: String): String? {
    val all = CookieManager.getInstance().getCookie("https://open.spotify.com") ?: return null
    return all.split(";")
        .map { it.trim().split("=", limit = 2) }
        .firstOrNull { it.size == 2 && it[0].trim() == name && it[1].isNotBlank() }
        ?.get(1)?.trim()
}

/**
 * Removes the signed-in Spotify session from this device: the stored session values and every
 * cookie and web storage entry the sign-in pages left, so the next sign-in asks for the account.
 * Clearing the session drops its access token and retires the account data held in memory, and
 * the signed-out login's offline catalog and queued like changes are removed
 * ([SpotifySession.logOut]); nothing of a later session is cleared, so a sign-in that starts
 * meanwhile keeps its token. [expected] is the account the screen showed when Log out was
 * chosen: when the session was replaced or signed in again since, nothing is cleared and null
 * is returned (H37). Returns the login that was retired, an empty string when nobody was signed
 * in, or null when the Log out was not made.
 */
internal fun tvSignOut(context: android.content.Context, expected: com.music.spotui.data.api.HomeCache.Scope? = null): String? {
    val owner = SpotifySession.logOut(context, "", expected) ?: return null
    runCatching {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
    }
    com.music.spotui.tvsync.PhoneStreamClient.clear()
    return owner
}
