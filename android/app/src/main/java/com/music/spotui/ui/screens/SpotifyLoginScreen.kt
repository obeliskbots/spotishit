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
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Message
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyAuth
import com.music.spotui.R
import com.music.spotui.auth.SocialLoginWebViewSupport
import com.music.spotui.auth.SpotifyLoginTransport
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.lyrics.ResourceWeb
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.DiscoBall
import com.music.spotui.ui.onboarding.FitOrScroll
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.OnboardingFrame
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.SignatureBackdrop
import com.music.spotui.ui.onboarding.pressScale
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.theme.AppTitle
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Close
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/** Accent colour (#E22134) used for the login buttons, progress indicator and error state. */
private const val LOGIN_ACCENT = 0xFFE22134L

/** Solid background behind the login WebView, the status bar and the welcome overlay. */
private const val LOGIN_BACKGROUND = 0xFF0B0507L



/** Secondary text colour on the login and welcome screens. */
private const val LOGIN_SUBTLE_TEXT = 0xFFDCC0C5


/** Opaque black in ARGB form (the framework MEASURED_STATE_MASK value). */
private const val MEASURED_STATE_BLACK = -0x1000000

/** Number of automatic reloads after a host-resolution failure of the login page. */
private const val LOGIN_DNS_AUTO_RETRIES = 3

/** Delays before each automatic reload after a host-resolution failure, in milliseconds. */
private val LOGIN_DNS_RETRY_DELAYS_MS = longArrayOf(1500L, 3000L, 6000L)

/** WebView error code for a host that does not resolve (ERROR_HOST_LOOKUP). */
private const val ERROR_HOST_LOOKUP = -2

/**
 * Spotify login. Opens on a native sign-in chooser (Email & Password first, then a one-time email
 * code, then Google on Spotify’s website). On a new install a finished
 * sign-in continues to the setup screen; otherwise it opens Home.
 * The WebView polls the cookie store for `sp_dc` once sign-in completes and exchanges it for an
 * access token.
 */
@Composable
fun SpotifyLoginScreen(navController: NavController) {
    val scope = rememberCoroutineScope()
    val activity = LocalContext.current as Activity

    // Attaches the player, reloads its login state, shows the launch overlay and opens Home.
    val navigateToHome: () -> Unit = {
        SpotifyWebPlayer.attach(activity)
        SpotifyWebPlayer.refreshLogin()
        if (OnboardingState.needsSetup(activity)) {
            // A new install continues with the permissions and setup screens, which open Home.
            navController.navigate(Routes.Permissions.route) {
                popUpTo(Routes.Login.route) { inclusive = true }
            }
        } else {
            showHomeLaunchOverlay(activity)
            navController.navigate(Routes.Home.route) {
                popUpTo(Routes.Login.route) { inclusive = true }
            }
        }
    }

    SpotifySignInFlow(
        onSession = { spDc, spKey, progress ->
            finishLogin(spDc, spKey, activity, scope, progress, onSuccess = navigateToHome)
        },
    )
}

/**
 * Hooks the sign-in flow hands to the code that stores a captured session, so that code can
 * report its progress on the flow's own loading screen.
 */
internal class SignInProgress(
    /** Keeps the loading screen up while true. */
    val setProcessing: (Boolean) -> Unit,
    /** Text under the spinner, or the error text when [setError] is true. */
    val setStatus: (String) -> Unit,
    /** Shows the status as an error with a Back to sign-in button. */
    val setError: (Boolean) -> Unit,
    /** Lets the flow read the session cookie again, for example after a failed attempt. */
    val release: () -> Unit,
)

/**
 * The Spotify sign-in flow shared by the main login and by "Add a Spotify account": the native
 * chooser, the Spotify sign-in page, and the branded loading and error screens. The main login
 * also offers Spotify’s Google web sign-in.
 *
 * The flow uses the WebView cookie store of the process it runs in. Once Spotify sets `sp_dc` the
 * page is cleared and [onSession] receives the cookie values. [title], [subtitle], [badge] and
 * [signUpLabel] change the chooser's text. When [onClose] is set the chooser shows a close button
 * and Back on the chooser calls it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
@Composable
internal fun SpotifySignInFlow(
    onSession: (spDc: String, spKey: String, progress: SignInProgress) -> Unit,
    title: String = "Connect Spotify",
    subtitle: String = "Sign in to bring your playlists, likes and Home into Spotishit.",
    badge: String? = null,
    signUpLabel: String = "Don't have an account? Sign up",
    onClose: (() -> Unit)? = null,
    allowGoogleSignIn: Boolean = true,
) {
    // A sign-in in progress (chooser, web page, code entry, token exchange) is not saved.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "sign-in")

    var isProcessing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var hasError by remember { mutableStateOf(false) }
    var chooserVisible by remember { mutableStateOf(true) }
    var transitionMessage by remember { mutableStateOf<String?>(null) }
    var loginLoadError by remember { mutableStateOf<String?>(null) }
    var loginDnsRetryCount by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var containerRef by remember { mutableStateOf<FrameLayout?>(null) }
    var popupWebView by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(SpotifyAuth.LOGIN_URL) }
    var canGoBack by remember { mutableStateOf(false) }
    var pendingGoogleClick by remember { mutableStateOf(false) }

    val mainFrameFailed = remember { AtomicBoolean(false) }
    val tokenFetchStarted = remember { AtomicBoolean(false) }

    // Keep the loading overlay from lingering if the sign-in page stalls.
    LaunchedEffect(transitionMessage) {
        if (transitionMessage != null) {
            delay(15_000L)
            if (!isProcessing) transitionMessage = null
        }
    }

    val dismissPopup: () -> Unit = {
        val popup = popupWebView
        if (popup != null) {
            containerRef?.removeView(popup)
            runCatching {
                popup.stopLoading()
                popup.destroy()
            }
            ResourceWeb.released(popup)
            popupWebView = null
        }
    }

    // Destroy the sign-in WebView and release it from ResourceWeb when leaving this screen so its
    // Chromium renderer process is not kept alive after sign-in completes.
    DisposableEffect(Unit) {
        onDispose {
            dismissPopup()
            val webView = webViewRef
            webViewRef = null
            containerRef?.removeAllViews()
            containerRef = null
            if (webView != null) {
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.destroy()
                }
                ResourceWeb.released(webView)
            }
        }
    }

    val returnToChooser: () -> Unit = {
        dismissPopup()
        transitionMessage = null
        pendingGoogleClick = false
        chooserVisible = true
    }

    val startEmailCodeLogin: () -> Unit = {
        chooserVisible = false
        loginLoadError = null
        pendingGoogleClick = false
        transitionMessage = "Opening Spotify email sign-in…"
        webViewRef?.loadUrl(SpotifyAuth.LOGIN_URL)
    }

    val startPasswordLogin: () -> Unit = {
        chooserVisible = false
        loginLoadError = null
        pendingGoogleClick = false
        transitionMessage = "Opening Email & Password sign-in…"
        webViewRef?.loadUrl(SpotifyAuth.PASSWORD_LOGIN_URL)
    }

    val startSignup: () -> Unit = {
        chooserVisible = false
        loginLoadError = null
        pendingGoogleClick = false
        transitionMessage = "Opening Spotify sign-up…"
        webViewRef?.loadUrl(SpotifyAuth.SIGNUP_URL)
    }

    val startGoogleLogin: () -> Unit = {
        chooserVisible = false
        loginLoadError = null
        pendingGoogleClick = true
        transitionMessage = "Opening Google sign-in…"
        webViewRef?.loadUrl(SpotifyAuth.LOGIN_URL)
    }

    val blockGoogleNavigation: (Uri?) -> Boolean = { uri ->
        if (!allowGoogleSignIn && SocialLoginWebViewSupport.isGoogleSignInUrl(uri?.host, uri?.path)) {
            returnToChooser()
            true
        } else {
            false
        }
    }

    val goBack: () -> Unit = {
        if (popupWebView != null) {
            dismissPopup()
        } else if (webViewRef?.canGoBack() == true) {
            pendingGoogleClick = false
            webViewRef?.goBack()
        } else {
            returnToChooser()
        }
    }

    BackHandler(enabled = !chooserVisible && !isProcessing, onBack = goBack)

    BackHandler(enabled = onClose != null && chooserVisible && !isProcessing) {
        onClose?.invoke()
    }

    val progress = remember {
        SignInProgress(
            setProcessing = { isProcessing = it },
            setStatus = { statusMessage = it },
            setError = { hasError = it },
            release = { tokenFetchStarted.set(false) },
        )
    }

    // Immediate sp_dc check invoked on Spotify navigations and from the fast poll loop.
    val checkSessionCookieNow: () -> Unit = {
        if (!tokenFetchStarted.get()) {
            val spDc = extractCookie("sp_dc")
            if (!spDc.isNullOrBlank() && tokenFetchStarted.compareAndSet(false, true)) {
                val spKey = extractCookie("sp_key").orEmpty()
                dismissPopup()
                transitionMessage = null
                pendingGoogleClick = false
                chooserVisible = false
                isProcessing = true
                hasError = false
                statusMessage = "Connecting…"
                webViewRef?.stopLoading()
                webViewRef?.loadUrl("about:blank")
                onSession(spDc, spKey, progress)
            }
        }
    }

    // Fast poll for the sp_dc cookie as a safety net alongside navigation-triggered checks.
    LaunchedEffect(Unit) {
        while (true) {
            com.music.spotui.ui.components.visibleDelay(250L)
            checkSessionCookieNow()
        }
    }

    Box(modifier = LookUi.bgd(Modifier.fillMaxSize(), Color(LOGIN_BACKGROUND).value.toLong(), null, 2, null)) {
        AndroidView(
            modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 48.dp),
            factory = { ctx ->
                val container = FrameLayout(ctx).also { containerRef = it }
                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                val view = WebView(ctx).also { webView ->
                    // Register the view with the lyrics resource tracker before it loads anything.
                    ResourceWeb.foreign(webView)
                    webViewRef = webView
                    webView.setBackgroundColor(AndroidColor.rgb(5, 8, 6))
                    SocialLoginWebViewSupport.configureForOAuth(webView)
                    SpotifyLoginTransport(webView).install()
                    webView.settings.apply {
                        loadWithOverviewMode = false
                        useWideViewPort = false
                    }
                    webView.webViewClient = LoginPageClient(
                        mainFrameFailed = mainFrameFailed,
                        dnsRetryCount = { loginDnsRetryCount },
                        setDnsRetryCount = { loginDnsRetryCount = it },
                        setLoadError = { loginLoadError = it },
                        currentWebView = { webViewRef },
                        allowGoogleSignIn = allowGoogleSignIn,
                        blockGoogleNavigation = blockGoogleNavigation,
                        onUrlChanged = { url, back ->
                            if (!url.isNullOrBlank()) currentUrl = url
                            canGoBack = back
                            if (url?.contains("spotify.com", ignoreCase = true) == true) {
                                checkSessionCookieNow()
                            }
                        },
                        onPageLoaded = { targetView, url ->
                            if (!tokenFetchStarted.get() && !chooserVisible) {
                                val uri = Uri.parse(url)
                                if (pendingGoogleClick && uri.host == "accounts.spotify.com" &&
                                    uri.path?.endsWith("/login") == true
                                ) {
                                    pendingGoogleClick = false
                                    clickSpotifyGoogleLogin(targetView) { transitionMessage = null }
                                } else {
                                    transitionMessage = null
                                }
                            }
                        },
                    )
                    webView.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                            Timber.tag("SpotifyLogin")
                                .d("web console: ${message.message()} (${message.lineNumber()})")
                            return true
                        }

                        override fun onCreateWindow(
                            parent: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: Message?,
                        ): Boolean {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            dismissPopup()
                            val popup = WebView(ctx).apply {
                                ResourceWeb.foreign(this)
                                setBackgroundColor(AndroidColor.rgb(5, 8, 6))
                                SocialLoginWebViewSupport.configureForOAuth(this)
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        popupView: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        if (request?.isForMainFrame == true && blockGoogleNavigation(request.url)) {
                                            return true
                                        }
                                        return when (val action = SocialLoginWebViewSupport.resolveNavigationAction(request?.url)) {
                                            SocialLoginWebViewSupport.NavigationAction.Allow -> false
                                            is SocialLoginWebViewSupport.NavigationAction.LoadFallback -> {
                                                if (!blockGoogleNavigation(Uri.parse(action.url))) {
                                                    popupView?.loadUrl(action.url)
                                                }
                                                true
                                            }
                                            SocialLoginWebViewSupport.NavigationAction.Block -> true
                                        }
                                    }

                                    override fun onPageStarted(popupView: WebView?, url: String?, favicon: Bitmap?) {
                                        if (url != null && blockGoogleNavigation(Uri.parse(url))) return
                                        if (!url.isNullOrBlank()) currentUrl = url
                                        transitionMessage = null
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onCloseWindow(window: WebView?) {
                                        dismissPopup()
                                    }
                                }
                            }
                            popupWebView = popup
                            container.addView(
                                popup,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                ),
                            )
                            transport.webView = popup
                            resultMsg.sendToTarget()
                            return true
                        }

                        override fun onCloseWindow(window: WebView?) {
                            dismissPopup()
                        }
                    }
                    cookieManager.flush()
                    webView.loadUrl(SpotifyAuth.LOGIN_URL)
                }
                container.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                container
            },
        )

        // The sign-in header shows navigation and the active provider.
        Row(
            modifier = LookUi.bgd(
                Modifier.fillMaxWidth().statusBarsPadding().height(48.dp),
                Color(LOGIN_BACKGROUND).value.toLong(), null, 2, null,
            ).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (!isProcessing && !chooserVisible) {
                TextButton(
                    onClick = goBack,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = if (popupWebView != null || canGoBack) "← Back" else "← Methods",
                        color = Color(LOGIN_SUBTLE_TEXT),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(8.dp))
            }

            Text(
                text = if (isProcessing) {
                    statusMessage.ifBlank { "Connecting your music…" }
                } else {
                    SocialLoginWebViewSupport.displayOriginLabel(currentUrl)
                },
                color = if (hasError) Color(LOGIN_ACCENT) else Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.size(8.dp))
        }

        // Cover page transitions and session exchange with the same loading overlay.
        val activeTransition = transitionMessage
        val showLoadingOverlay = !chooserVisible && (isProcessing || activeTransition != null)
        if (showLoadingOverlay) {
            SignatureBackdrop(intensity = 0.8f)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DiscoBall(size = 84.dp, spinning = !hasError)
                Spacer(modifier = Modifier.height(28.dp))
                if (!hasError) {
                    CircularProgressIndicator(
                        color = BrandRedHot,
                        trackColor = Color.White.copy(alpha = 0.08f),
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }
                Text(
                    text = if (isProcessing) {
                        statusMessage.ifBlank { "Connecting your music…" }
                    } else {
                        activeTransition.orEmpty()
                    },
                    color = if (hasError) Color(LOGIN_ACCENT) else Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                if (hasError) {
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(
                        onClick = {
                            hasError = false
                            isProcessing = false
                            transitionMessage = null
                            chooserVisible = true
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(LOGIN_ACCENT),
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) {
                        Text("Back to sign-in", fontWeight = FontWeight.Bold)
                    }
                } else if (!isProcessing) {
                    Spacer(modifier = Modifier.height(28.dp))
                    TextButton(onClick = returnToChooser) {
                        Text("Cancel", color = Color(LOGIN_SUBTLE_TEXT), fontSize = 13.sp)
                    }
                }
            }
        }

        val loadError = loginLoadError
        if (!chooserVisible && loadError != null) {
            Column(
                modifier = LookUi.bgd(Modifier.fillMaxSize(), Color(LOGIN_BACKGROUND).value.toLong(), null, 2, null)
                    .padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = loadError,
                    color = Color.White,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = {
                        loginDnsRetryCount = 0
                        loginLoadError = null
                        webViewRef?.loadUrl(SpotifyAuth.LOGIN_URL)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(LOGIN_ACCENT),
                        contentColor = Color.Black,
                    ),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) {
                    Text("Try Again", fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(onClick = {
                    loginLoadError = null
                    chooserVisible = true
                }) {
                    Text("Choose another sign-in method", color = Color(LOGIN_SUBTLE_TEXT))
                }
            }
        }

        // Display the native sign-in methods above the web page.
        AnimatedVisibility(
            visible = chooserVisible && !isProcessing,
            enter = fadeIn(animationSpec = tween(320)) + scaleIn(animationSpec = tween(380), initialScale = 0.97f),
            exit = fadeOut(animationSpec = tween(220)) + scaleOut(animationSpec = tween(260), targetScale = 1.03f),
        ) {
            SignInChooserOverlay(
                title = title,
                subtitle = subtitle,
                badge = badge,
                signUpLabel = signUpLabel,
                onClose = onClose,
                onGoogle = startGoogleLogin.takeIf { allowGoogleSignIn },
                onEmailCode = startEmailCodeLogin,
                onEmailPassword = startPasswordLogin,
                onSignUp = startSignup,
            )
        }

    }
}

/** Sign-in methods for the current Spotify account flow. */
@Composable
private fun SignInChooserOverlay(
    title: String,
    subtitle: String,
    badge: String?,
    signUpLabel: String,
    onClose: (() -> Unit)?,
    onGoogle: (() -> Unit)?,
    onEmailCode: () -> Unit,
    onEmailPassword: () -> Unit,
    onSignUp: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        SignatureBackdrop()
        val heading: @Composable (ball: Dp) -> Unit = { ball ->
            DiscoBall(size = ball, modifier = Modifier.riseIn(0, 10.dp))
            if (badge != null) {
                Text(
                    text = Lang.t(badge).uppercase(),
                    color = BrandRedHot,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.4.sp,
                    modifier = Modifier
                        .riseIn(60)
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(BrandRedHot.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            Text(
                text = Lang.t(title),
                color = Color.White,
                fontFamily = AppTitle,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.riseIn(90),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = Lang.t(subtitle),
                color = BrandMuted,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.riseIn(170),
            )
        }
        // On short landscape screens the heading stays on the left and the choices on the right;
        // elsewhere both share one column at a readable width. Short windows scroll.
        OnboardingFrame(
            horizontalPadding = 26.dp,
            art = { side, height ->
                if (side) {
                    // The ball shrinks on very short screens so the title and subtitle stay in view;
                    // the column scrolls if they still do not fit.
                    FitOrScroll(modifier = Modifier.fillMaxWidth().weight(1f), centred = true) {
                        heading((height * 0.22f).coerceIn(56.dp, 88.dp))
                    }
                }
            },
        ) { side, _ ->
            FitOrScroll(
                modifier = Modifier.fillMaxWidth().weight(1f),
                centred = side,
            ) {
                if (!side) {
                    Spacer(modifier = Modifier.height(32.dp))
                    heading(88.dp)
                    Spacer(modifier = Modifier.height(34.dp))
                }
                GlowButton(
                    text = Lang.t("Continue with email & password"),
                    onClick = onEmailPassword,
                    leading = {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    },
                    modifier = Modifier.riseIn(260, 28.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                GhostButton(
                    text = Lang.t("Email me a sign-in code"),
                    onClick = onEmailCode,
                    leading = {
                        Icon(Icons.Filled.Email, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    },
                    modifier = Modifier.riseIn(340, 28.dp),
                )

                if (onGoogle != null) {
                    Spacer(modifier = Modifier.height(24.dp))
                    GoogleIconButton(
                        label = Lang.t("Sign in with Google"),
                        onClick = onGoogle,
                        modifier = Modifier.riseIn(420, 20.dp),
                    )
                }

                Spacer(modifier = Modifier.height(26.dp))
                TextButton(onClick = onSignUp, modifier = Modifier.riseIn(640)) {
                    Text(
                        text = Lang.t(signUpLabel),
                        color = BrandMuted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                // Devices that never update their system WebView, such as many car head units, can
                // get an error page from the sign-in site instead of the form.
                val context = LocalContext.current
                val oldWebView = remember { SocialLoginWebViewSupport.outdatedWebViewMajor(context) }
                if (oldWebView != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = Lang.t("Android System WebView on this device is out of date") + " (" + oldWebView + "). " +
                            Lang.t("If sign-in shows an error, update Android System WebView or Google Chrome and try again."),
                        color = BrandFaint,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.riseIn(700),
                    )
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
        if (onClose != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .safeDrawingPadding()
                    .padding(10.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onClose),
            ) {
                Icon(Icons.Filled.Close, contentDescription = Lang.t("Close"), tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Round white button carrying the four-colour Google mark, with its label beside it. */
@Composable
private fun GoogleIconButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .pressScale(interaction, 0.94f)
            .clip(RoundedCornerShape(50))
            .background(Color.White)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(36.dp).clip(CircleShape).background(Color.White),
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_google_g),
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = label, color = Color(0xFF1F1F1F), fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Page callbacks for the login WebView. Tracks whether the login page has loaded,
 * retries host-resolution failures, and applies the sign-in options for the current flow.
 */
private class LoginPageClient(
    private val mainFrameFailed: AtomicBoolean,
    private val dnsRetryCount: () -> Int,
    private val setDnsRetryCount: (Int) -> Unit,
    private val setLoadError: (String?) -> Unit,
    private val currentWebView: () -> WebView?,
    private val onUrlChanged: (String?, Boolean) -> Unit,
    private val allowGoogleSignIn: Boolean,
    private val blockGoogleNavigation: (Uri?) -> Boolean,
    private val onPageLoaded: (WebView, String) -> Unit,
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val uri = request?.url ?: return false
        if (request.isForMainFrame && blockGoogleNavigation(uri)) return true
        return when (val action = SocialLoginWebViewSupport.resolveNavigationAction(uri)) {
            is SocialLoginWebViewSupport.NavigationAction.LoadFallback -> {
                if (!blockGoogleNavigation(Uri.parse(action.url))) view?.loadUrl(action.url)
                true
            }
            SocialLoginWebViewSupport.NavigationAction.Block -> true
            SocialLoginWebViewSupport.NavigationAction.Allow -> false
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        mainFrameFailed.set(false)
        if (url != null && blockGoogleNavigation(Uri.parse(url))) {
            mainFrameFailed.set(true)
            view?.stopLoading()
            return
        }
        onUrlChanged(url, view?.canGoBack() == true)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        if (mainFrameFailed.get()) return
        setDnsRetryCount(0)
        setLoadError(null)
        onUrlChanged(url, view?.canGoBack() == true)
        if (view != null && url != null) {
            injectSpotishitLoginTheme(view, url, allowGoogleSignIn)
            onPageLoaded(view, url)
        }
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        if (request == null || !request.isForMainFrame) return
        mainFrameFailed.set(true)
        Timber.tag("SpotifyLogin").w(
            "Login page failed: ${error?.errorCode} ${error?.description}",
        )
        if (error != null && error.errorCode == ERROR_HOST_LOOKUP) {
            val attempt = dnsRetryCount() + 1
            setDnsRetryCount(attempt)
            if (attempt <= LOGIN_DNS_AUTO_RETRIES) {
                setLoadError("Spotify's login address did not resolve. Retrying… ($attempt/$LOGIN_DNS_AUTO_RETRIES)")
                view?.postDelayed({
                    if (currentWebView() === view) view.loadUrl(SpotifyAuth.LOGIN_URL)
                }, LOGIN_DNS_RETRY_DELAYS_MS[attempt - 1])
                return
            }
            setLoadError(
                "Spotify's login address could not be resolved. Check your VPN, Private DNS, or network, then try again.",
            )
            return
        }
        setLoadError("Spotify's login page could not load. Check your connection and try again.")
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

/** Waits for Spotify’s login button to render before opening its Google web flow. */
private fun clickSpotifyGoogleLogin(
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

/**
 * Reads a cookie for https://open.spotify.com from the WebView cookie store.
 * Returns null when the cookie is absent or blank.
 */
private fun extractCookie(name: String): String? {
    val allCookies = CookieManager.getInstance().getCookie("https://open.spotify.com") ?: return null
    return allCookies.split(";")
        .mapNotNull {
            val parts = it.trim().split("=", limit = 2)
            if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
        }
        .firstOrNull { it.first == name && it.second.isNotBlank() }
        ?.second
}

/**
 * Exchanges the `sp_dc` (and `sp_key`) cookies for an access token. The cookie values are
 * stored in [SpotifySession] first. Token requests are attempted up to three times, with
 * an 800 ms pause between attempts. On success the token is installed on [Spotify], the
 * status shows "Success!" for 300 ms, and [onSuccess] runs. Otherwise the status reports
 * the last error and the flow may read the cookie again.
 */
private fun finishLogin(
    spDc: String,
    spKey: String,
    activity: Activity,
    scope: CoroutineScope,
    progress: SignInProgress,
    onSuccess: () -> Unit,
) {
    scope.launch(Dispatchers.IO) {
        SpotifySession.setSession(activity, spDc, spKey)
        var lastError: Throwable? = null
        repeat(LOGIN_TOKEN_ATTEMPTS) { attempt ->
            val result = SpotifyAuth.fetchAccessToken(spDc, spKey)
            result.onSuccess { token ->
                // Installed only while this cookie is still the stored session. When another
                // sign-in replaced it meanwhile, or a session change is in progress, this attempt
                // counts as failed and success is not reported.
                val installed = com.music.spotui.data.api.SpotifyTokenProvider.installSessionToken(
                    activity, spDc, token.accessToken, token.accessTokenExpirationTimestampMs,
                )
                if (!installed) {
                    lastError = IllegalStateException("the signed-in session changed during sign-in")
                    if (attempt < LOGIN_TOKEN_ATTEMPTS - 1) delay(800)
                    return@repeat
                }
                withContext(Dispatchers.Main) { progress.setStatus("Success!") }
                delay(300)
                withContext(Dispatchers.Main) { onSuccess() }
                return@launch
            }.onFailure { e ->
                lastError = e
                Timber.e(e, "Spotify token fetch failed (attempt ${attempt + 1})")
                if (attempt < LOGIN_TOKEN_ATTEMPTS - 1) delay(800)
            }
        }
        withContext(Dispatchers.Main) {
            progress.setStatus("Login failed: ${lastError?.message ?: "unknown error"}")
            progress.setError(true)
        }
        progress.release()
    }
}

/** Number of access token requests made before the login is reported as failed. */
private const val LOGIN_TOKEN_ATTEMPTS = 3

/**
 * Shows a short full-screen splash over the decor view while Home opens. The overlay
 * fades in and out and then closes with a circular reveal. It is removed if the window
 * is not yet laid out.
 */
private fun showHomeLaunchOverlay(activity: Activity) {
    val viewGroup = activity.window.decorView as? ViewGroup ?: return
    val density = activity.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()

    val frame = FrameLayout(activity).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(AndroidColor.rgb(99, 13, 32), AndroidColor.rgb(18, 5, 9), MEASURED_STATE_BLACK),
        )
        isClickable = true
        elevation = dp(40).toFloat()
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = android.view.Gravity.CENTER
        alpha = 0f
        scaleX = 0.82f
        scaleY = 0.82f
    }
    val icon = ImageView(activity).apply {
        setImageResource(activity.applicationInfo.icon)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    column.addView(
        icon,
        LinearLayout.LayoutParams(dp(116), dp(116)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL },
    )
    val title = TextView(activity).apply {
        Lang.setText(this, "Spotishit")
        setTextColor(AndroidColor.WHITE)
        textSize = 30f
        gravity = android.view.Gravity.CENTER
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    column.addView(
        title,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            topMargin = dp(20)
        },
    )
    val subtitle = TextView(activity).apply {
        Lang.setText(this, "Loading your experience…")
        setTextColor(AndroidColor.rgb(227, 188, 195))
        textSize = 14f
        gravity = android.view.Gravity.CENTER
    }
    column.addView(
        subtitle,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            topMargin = dp(5)
        },
    )
    frame.addView(
        column,
        FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER),
    )
    viewGroup.addView(frame)
    frame.post {
        column.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(360L).start()
        icon.animate().rotationBy(8f).scaleX(1.05f).scaleY(1.05f).setDuration(520L).start()
        frame.postDelayed({ hideHomeLaunchOverlay(frame, viewGroup, column) }, 2100L)
    }
}

/** Fades out the launch overlay's content and reveals Home with a circular animation. */
private fun hideHomeLaunchOverlay(frame: FrameLayout, viewGroup: ViewGroup, column: LinearLayout) {
    if (!frame.isAttachedToWindow || frame.width == 0 || frame.height == 0) {
        viewGroup.removeView(frame)
        return
    }
    column.animate().alpha(0f).scaleX(1.28f).scaleY(1.28f).setDuration(430L).start()
    val reveal = ViewAnimationUtils.createCircularReveal(
        frame,
        frame.width / 2,
        frame.height / 2,
        Math.hypot(frame.width.toDouble(), frame.height.toDouble()).toFloat(),
        0f,
    )
    reveal.duration = 720L
    reveal.addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) {
            if (frame.parent === viewGroup) viewGroup.removeView(frame)
        }
    })
    reveal.start()
}

