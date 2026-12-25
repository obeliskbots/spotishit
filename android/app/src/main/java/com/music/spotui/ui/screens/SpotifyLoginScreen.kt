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

import android.app.Activity
import android.graphics.Color as AndroidColor
import android.graphics.drawable.GradientDrawable
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.Email
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyAuth
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.afterSignIn
import com.music.spotui.ui.onboarding.chooseModesAgain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Opaque black in ARGB form (the framework MEASURED_STATE_MASK value). */
private const val MEASURED_STATE_BLACK = -0x1000000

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
            // A new install continues with Google Drive, the permissions and the setup, which opens Home.
            navController.navigate(afterSignIn(activity)) {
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
        onClose = { chooseModesAgain(navController) },
    )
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
            progress.setStatus(Lang.format("Login failed: {}", lastError?.message ?: "unknown error"))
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
