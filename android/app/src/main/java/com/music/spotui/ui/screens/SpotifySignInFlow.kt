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

import android.view.View
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import com.metrolist.spotify.Spotify
import com.music.spotui.R
import com.music.spotui.auth.SocialLoginWebViewSupport
import com.music.spotui.stream.Lang
import com.music.spotui.ui.HiddenUiRelease
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.DiscoBall
import com.music.spotui.ui.onboarding.FitOrScroll
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.OnboardingFrame
import com.music.spotui.ui.onboarding.SignatureBackdrop
import com.music.spotui.ui.onboarding.pressScale
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay

/** Accent colour (#E22134) used for the login buttons, progress indicator and error state. */
private const val LOGIN_ACCENT = 0xFFE22134L

/** Solid background behind the login WebView, the status bar and the welcome overlay. */
private const val LOGIN_BACKGROUND = 0xFF0B0507L

/** Secondary text colour on the login and welcome screens. */
private const val LOGIN_SUBTLE_TEXT = 0xFFDCC0C5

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
    HiddenUiRelease.KeepWhile(true, "sign-in")
    val signIn = remember { SignIn(allowGoogleSignIn, onSession) }
    // Keep the loading overlay from lingering if the sign-in page stalls.
    LaunchedEffect(signIn.opening) {
        if (signIn.opening != null) {
            delay(15_000L)
            signIn.opened()
        }
    }
    DisposableEffect(Unit) { onDispose(signIn::end) }
    BackHandler(enabled = !signIn.choosing && !signIn.connecting, onBack = signIn::back)
    BackHandler(enabled = onClose != null && signIn.choosing && !signIn.connecting) {
        onClose?.invoke()
    }
    // Fast poll for the sp_dc cookie as a safety net alongside navigation-triggered checks.
    LaunchedEffect(Unit) {
        while (true) {
            visibleDelay(250L)
            signIn.lookForSession()
        }
    }
    Box(modifier = Modifier.fillMaxSize().themedBackground(Color(LOGIN_BACKGROUND))) {
        key(signIn.pageNumber) { SignInPage(signIn) }
        SignInHeader(signIn)
        // Cover page transitions and session exchange with the same loading overlay.
        if (!signIn.choosing && (signIn.connecting || signIn.opening != null)) SignInUnderWay(signIn)
        if (!signIn.choosing) signIn.loadError?.let { error -> PageNotLoaded(signIn, error) }
        // Display the native sign-in methods above the web page.
        AnimatedVisibility(
            visible = signIn.choosing && !signIn.connecting,
            enter = fadeIn(animationSpec = tween(320)) + scaleIn(animationSpec = tween(380), initialScale = 0.97f),
            exit = fadeOut(animationSpec = tween(220)) + scaleOut(animationSpec = tween(260), targetScale = 1.03f),
        ) {
            SignInChooserOverlay(
                title = title,
                subtitle = subtitle,
                badge = badge,
                signUpLabel = signUpLabel,
                onClose = onClose,
                onGoogle = { signIn.start(SignInMethod.GOOGLE) }.takeIf { allowGoogleSignIn },
                onEmailCode = { signIn.start(SignInMethod.EMAIL_CODE) },
                onEmailPassword = { signIn.start(SignInMethod.PASSWORD) },
                onSignUp = { signIn.start(SignInMethod.SIGN_UP) },
            )
        }
    }
}

/** The web page of the sign-in below the header. */
@Composable
private fun SignInPage(signIn: SignIn) = AndroidView(
    modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 48.dp),
    factory = signIn::newPage,
    // Screen readers skip the page while the sign-in choices or the loading page cover it.
    update = { page ->
        val covered = signIn.choosing || signIn.connecting || signIn.opening != null
        page.importantForAccessibility = if (covered) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    },
)

/** The sign-in header shows navigation and the active provider. */
@Composable
private fun SignInHeader(signIn: SignIn) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().height(48.dp)
            .themedBackground(Color(LOGIN_BACKGROUND)).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (!signIn.connecting && !signIn.choosing) {
            TextButton(
                onClick = signIn::back,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(
                    text = Lang.t(if (signIn.popupOpen || signIn.canGoBack) "← Back" else "← Methods"),
                    color = Color(LOGIN_SUBTLE_TEXT),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        } else {
            Spacer(modifier = Modifier.size(8.dp))
        }

        Text(
            text = if (signIn.connecting) {
                signIn.status.ifBlank { Lang.t("Connecting your music…") }
            } else {
                SocialLoginWebViewSupport.displayOriginLabel(signIn.address)
            },
            color = if (signIn.failed) Color(LOGIN_ACCENT) else Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.size(8.dp))
    }
}

/** Says over the page that it opens, or that the session is being stored and what went wrong with it. */
@Composable
private fun SignInUnderWay(signIn: SignIn) {
    SignatureBackdrop(intensity = 0.8f)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DiscoBall(size = 84.dp, spinning = !signIn.failed)
        Spacer(modifier = Modifier.height(28.dp))
        if (!signIn.failed) {
            CircularProgressIndicator(
                color = BrandRedHot,
                trackColor = Color.White.copy(alpha = 0.08f),
                strokeWidth = 3.dp,
                modifier = Modifier.size(28.dp),
            )
            Spacer(modifier = Modifier.height(20.dp))
        }
        Text(
            text = if (signIn.connecting) {
                signIn.status.ifBlank { Lang.t("Connecting your music…") }
            } else {
                Lang.t(signIn.opening.orEmpty())
            },
            color = if (signIn.failed) Color(LOGIN_ACCENT) else Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        if (signIn.failed) {
            Spacer(modifier = Modifier.height(20.dp))
            Button(
                onClick = signIn::startAgain,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(LOGIN_ACCENT),
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text(Lang.t("Back to sign-in"), fontWeight = FontWeight.Bold)
            }
        } else if (!signIn.connecting) {
            Spacer(modifier = Modifier.height(28.dp))
            TextButton(onClick = signIn::cancel) {
                Text(Lang.t("Cancel"), color = Color(LOGIN_SUBTLE_TEXT), fontSize = 13.sp)
            }
        }
    }
}

/** Says why the page could not load, with a retry and the way back to the methods. */
@Composable
private fun PageNotLoaded(signIn: SignIn, error: String) {
    Column(
        modifier = Modifier.fillMaxSize().themedBackground(Color(LOGIN_BACKGROUND))
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = error,
            color = Color.White,
            fontSize = 16.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = signIn::tryAgain,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(LOGIN_ACCENT),
                contentColor = Color.Black,
            ),
            shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Text(Lang.t("Try Again"), fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.height(12.dp))
        TextButton(onClick = signIn::chooseAnother) {
            Text(Lang.t("Choose another sign-in method"), color = Color(LOGIN_SUBTLE_TEXT))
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
