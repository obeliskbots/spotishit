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

import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import com.metrolist.spotify.Spotify
import com.music.spotui.auth.SocialLoginWebViewSupport
import com.music.spotui.stream.Lang
import org.json.JSONObject
import timber.log.Timber

/**
 * Page callbacks for the login WebView. Tracks whether the login page has loaded,
 * retries host-resolution failures, and applies the sign-in options for the current flow.
 */
internal class LoginPageClient(private val signIn: SignIn, private val allowGoogle: Boolean) : WebViewClient() {
    private var mainFrameFailed = false

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val uri = request?.url ?: return false
        if (request.isForMainFrame && signIn.leavesForGoogle(uri)) return true
        return staysHere(signIn, view, uri)
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        mainFrameFailed = false
        if (url != null && signIn.leavesForGoogle(Uri.parse(url))) {
            mainFrameFailed = true
            view?.stopLoading()
            return
        }
        signIn.moved(url, view?.canGoBack() == true)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        if (mainFrameFailed) return
        signIn.lookups = 0
        signIn.loadError = null
        signIn.moved(url, view?.canGoBack() == true)
        if (view != null && url != null) {
            injectSpotishitLoginTheme(view, url, allowGoogle)
            signIn.loaded(view, url)
        }
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        if (request == null || !request.isForMainFrame) return
        mainFrameFailed = true
        Timber.tag("SpotifyLogin").w(
            "Login page failed: ${error?.errorCode} ${error?.description}",
        )
        if (error != null && error.errorCode == ERROR_HOST_LOOKUP) {
            val attempt = ++signIn.lookups
            if (attempt <= LOGIN_DNS_AUTO_RETRIES) {
                signIn.loadError = Lang.format("Spotify's login address did not resolve. Retrying… ({}/{})", attempt, LOGIN_DNS_AUTO_RETRIES)
                view?.postDelayed({
                    // Another page may have been opened since.
                    if (signIn.shows(view) && mainFrameFailed) view.loadUrl(signIn.firstUrl)
                }, LOGIN_DNS_RETRY_DELAYS_MS[attempt - 1])
                return
            }
            signIn.loadError = Lang.t(
                "Spotify's login address could not be resolved. Check your VPN, Private DNS, or network, then try again.",
            )
            return
        }
        signIn.loadError = Lang.t("Spotify's login page could not load. Check your connection and try again.")
    }

    /** Android ends the app with the page's renderer unless the page handles its loss. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        signIn.lost(view)
        return true
    }

    override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?,
    ) {
        val path = request?.url?.path ?: ""
        if ((request == null || !request.isForMainFrame) && !path.endsWith(".css")) return
        Timber.tag("SpotifyLogin").w(
            "Login resource HTTP ${errorResponse?.statusCode}: ${request?.url}",
        )
    }
}

/** Opens and closes the windows that the login page asks for. */
internal class LoginWindowClient(private val signIn: SignIn) : WebChromeClient() {
    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
        Timber.tag("SpotifyLogin")
            .d("web console: ${message.message()} (${message.lineNumber()})")
        return true
    }

    override fun onCreateWindow(parent: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean =
        signIn.openPopup(resultMsg)

    override fun onCloseWindow(window: WebView?) = signIn.closePopup()
}

/** The callbacks of a window that the login page opened, such as Google's. */
internal class PopupClient(private val signIn: SignIn) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        if (request?.isForMainFrame == true && signIn.leavesForGoogle(request.url)) return true
        return staysHere(signIn, view, request?.url)
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        if (url != null && signIn.leavesForGoogle(Uri.parse(url))) return
        signIn.popupMoved(url)
    }

    /** The sign-in page shares this renderer and reports its loss. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        signIn.closePopup()
        return true
    }
}

/** Whether [view] does not follow the link [uri] itself. A link to an app that names a web page opens that page. */
private fun staysHere(signIn: SignIn, view: WebView?, uri: Uri?): Boolean =
    when (val action = SocialLoginWebViewSupport.resolveNavigationAction(uri)) {
        SocialLoginWebViewSupport.NavigationAction.Allow -> false
        SocialLoginWebViewSupport.NavigationAction.Block -> true
        is SocialLoginWebViewSupport.NavigationAction.LoadFallback -> {
            if (!signIn.leavesForGoogle(Uri.parse(action.url))) view?.loadUrl(action.url)
            true
        }
    }

/** Waits for Spotify’s login button to render before opening its Google web flow. */
internal fun clickSpotifyGoogleLogin(
    view: WebView,
    attemptsRemaining: Int = 25,
    onResult: () -> Unit,
) {
    val script = """
        (function() {
          if (location.origin !== 'https://accounts.spotify.com') return 'LEFT_LOGIN';
          var selectors = ['[data-testid="google-login"]', 'a[href*="/login/google"]'];
          for (var i = 0; i < selectors.length; i++) {
            var el = document.querySelector(selectors[i]);
            if (el && !el.disabled) { el.click(); return 'CLICKED'; }
          }
          var buttons = document.querySelectorAll('button, a');
          for (var j = 0; j < buttons.length; j++) {
            var text = (buttons[j].innerText || buttons[j].textContent || '').trim().toLowerCase();
            if (text.indexOf('google') !== -1 && !buttons[j].disabled) {
              buttons[j].click();
              return 'CLICKED';
            }
          }
          return 'NOT_FOUND';
        })();
    """.trimIndent()
    view.evaluateJavascript(script) { raw ->
        if (raw == "\"NOT_FOUND\"" && attemptsRemaining > 1) {
            view.postDelayed({
                clickSpotifyGoogleLogin(view, attemptsRemaining - 1, onResult)
            }, 150L)
        } else {
            onResult()
        }
    }
}

/**
 * Reads a cookie for https://open.spotify.com from the WebView cookie store.
 * Returns null when the cookie is absent or blank.
 */
internal fun extractCookie(name: String): String? {
    val allCookies = CookieManager.getInstance().getCookie("https://open.spotify.com") ?: return null
    return allCookies.split(";")
        .mapNotNull {
            val parts = it.trim().split("=", limit = 2)
            if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
        }
        .firstOrNull { it.first == name && it.second.isNotBlank() }
        ?.second
}

/** Number of automatic reloads after a host-resolution failure of the login page. */
private const val LOGIN_DNS_AUTO_RETRIES = 3

/** Delays before each automatic reload after a host-resolution failure, in milliseconds. */
private val LOGIN_DNS_RETRY_DELAYS_MS = longArrayOf(1500L, 3000L, 6000L)

/** WebView error code for a host that does not resolve (ERROR_HOST_LOOKUP). */
private const val ERROR_HOST_LOOKUP = -2

/** Stylesheet applied to Spotify's login page to match the Spotishit login screen. */
private const val LOGIN_THEME_CSS = ":root { color-scheme: dark; --spotishit-accent: #e22134; }\n" +
    "html, body {\n" +
    "  background: radial-gradient(circle at 50% -10%, #5a101d 0, #12060a 38%, #080304 100%) !important;\n" +
    "  color: #fff7f8 !important;\n" +
    "  font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif !important;\n" +
    "}\n" +
    "main, [data-testid='login-container'], [data-encore-id='backgroundBase'] {\n" +
    "  background: transparent !important;\n" +
    "}\n" +
    "form {\n" +
    "  background: rgba(38, 8, 14, .94) !important;\n" +
    "  border: 1px solid rgba(226, 33, 52, .30) !important;\n" +
    "  border-radius: 24px !important;\n" +
    "  box-shadow: 0 24px 70px rgba(0, 0, 0, .50) !important;\n" +
    "  padding: 24px !important;\n" +
    "}\n" +
    "input {\n" +
    "  background: #19080d !important;\n" +
    "  border-color: #7b4b55 !important;\n" +
    "  border-radius: 12px !important;\n" +
    "  color: #ffffff !important;\n" +
    "}\n" +
    "input:focus {\n" +
    "  border-color: var(--spotishit-accent) !important;\n" +
    "  box-shadow: 0 0 0 2px rgba(226, 33, 52, .24) !important;\n" +
    "  outline: none !important;\n" +
    "}\n" +
    "button[type='submit'], [data-testid='login-button'] {\n" +
    "  background: var(--spotishit-accent) !important;\n" +
    "  border-radius: 999px !important;\n" +
    "  color: #fff7f8 !important;\n" +
    "  font-weight: 800 !important;\n" +
    "  min-height: 52px !important;\n" +
    "  box-shadow: 0 10px 30px rgba(226, 33, 52, .30) !important;\n" +
    "}\n" +
    "a { color: #ff9ca9 !important; }\n" +
    "[role='alert'] { border-radius: 12px !important; }"

/**
 * Applies the Spotishit stylesheet to Spotify pages in the login WebView. Pages whose
 * URL does not contain "spotify.com" are left unchanged. The script also keeps the
 * document height equal to the window height.
 */
private fun injectSpotishitLoginTheme(view: WebView, url: String?, allowGoogleSignIn: Boolean) {
    val target = url ?: ""
    if (!target.contains("spotify.com", ignoreCase = true)) return
    val css = if (allowGoogleSignIn) LOGIN_THEME_CSS else LOGIN_THEME_CSS + """
        [data-testid="google-login"], [data-testid="google-signup"],
        a[href*="/login/google"], a[href*="accounts.google.com"] { display: none !important; }
    """.trimIndent()
    val script = """
        (function() {
          if (!/(^|\.)spotify\.com${'$'}/i.test(location.hostname)) return;
          var style = document.getElementById('spotishit-login-theme');
          if (!style) {
            style = document.createElement('style');
            style.id = 'spotishit-login-theme';
            (document.head || document.documentElement).appendChild(style);
          }
          style.textContent = ${JSONObject.quote(css)};
          document.documentElement.style.setProperty('color-scheme', 'dark');
          var fixLayout = function() {
            var h = window.innerHeight + 'px';
            var d = document.documentElement;
            d.style.setProperty('position', 'relative', 'important');
            d.style.setProperty('height', h, 'important');
            if (document.body) document.body.style.setProperty('height', h, 'important');
          };
          fixLayout();
          window.addEventListener('resize', fixLayout);
        })();
    """.trimIndent()
    view.evaluateJavascript(script, null)
}
