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
package com.music.spotui.accounts

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.music.spotui.stream.Lang
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.BrandRed
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.DiscoBall
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.SignatureBackdrop
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.screens.SignInProgress
import com.music.spotui.ui.screens.SpotifySignInFlow
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.SpotuiTheme
import kotlinx.coroutines.delay

/**
 * Signs in to one more Spotify account for [SpotifyAccountPool].
 *
 * It shares the main login's email and password, one-time email code, and sign-up screens, and runs in the
 * `:spotishit_accounts` process, whose web view storage is separate from the main library session
 * and from the playback account. Every sign-in starts from an empty cookie store; once Spotify sets
 * its session cookie the value is passed to [AccountPoolProvider] with the ticket the main process
 * issued, and the cookie store is emptied again.
 */
class AccountSignInActivity : ComponentActivity() {
    /** The account that was just added, shown on the closing screen. */
    private class Added(val name: String?, val count: Int)

    private var ready by mutableStateOf(false)
    private var added by mutableStateOf<Added?>(null)
    private val main = Handler(Looper.getMainLooper())
    private var finished = false
    private lateinit var ticket: String
    private var number = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = AndroidColor.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = AndroidColor.TRANSPARENT
        ticket = intent?.getStringExtra(EXTRA_TICKET).orEmpty()
        number = intent?.getIntExtra(EXTRA_NUMBER, 1)?.coerceAtLeast(1) ?: 1
        if (ticket.isBlank() || !isAccountProcess()) {
            finish()
            return
        }
        // This process skips the app's start-up work, so the interface language is loaded here.
        runCatching { Lang.init(applicationContext) }
        setContent { SpotuiTheme { Screen() } }
        clearSession { ready = true }
    }

    private fun isAccountProcess(): Boolean =
        Build.VERSION.SDK_INT < 28 || android.app.Application.getProcessName().endsWith(PROCESS_SUFFIX)

    private fun clearSession(then: () -> Unit) {
        runCatching { WebStorage.getInstance().deleteAllData() }
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            main.post(then)
        }
    }

    /** Hands the captured session to the main process and reports the answer on the flow. */
    private fun save(spDc: String, spKey: String, progress: SignInProgress) {
        progress.setStatus(Lang.t("Adding this account…"))
        Thread {
            val result = runCatching {
                contentResolver.call(
                    AccountPoolProvider.URI,
                    AccountPoolProvider.METHOD_ADD,
                    null,
                    Bundle().apply {
                        putString(AccountPoolProvider.EXTRA_TICKET, ticket)
                        putString(AccountPoolProvider.EXTRA_SP_DC, spDc)
                        putString(AccountPoolProvider.EXTRA_SP_KEY, spKey)
                    },
                )
            }.getOrNull()
            main.post {
                // The session now lives in Spotishit's encrypted store, or was refused; either way
                // the browser copy is removed so the next attempt starts signed out.
                clearSession {
                    if (finished) return@clearSession
                    if (result?.getBoolean(AccountPoolProvider.RESULT_OK) == true) {
                        setResult(Activity.RESULT_OK)
                        added = Added(
                            name = result.getString(AccountPoolProvider.RESULT_NAME),
                            count = result.getInt(AccountPoolProvider.RESULT_COUNT, number),
                        )
                    } else {
                        progress.setStatus(
                            Lang.t(
                                result?.getString(AccountPoolProvider.RESULT_MESSAGE)
                                    ?: "This account couldn't be saved. Please try again.",
                            ),
                        )
                        progress.setError(true)
                        progress.release()
                    }
                }
            }
        }.start()
    }

    private fun close() {
        if (finished) return
        finished = true
        finish()
    }

    override fun onDestroy() {
        finished = true
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
        if (isFinishing) {
            // Nothing of the sign-in stays in this process's browser storage.
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
            }
        }
    }

    @Composable
    private fun Screen() {
        Box(Modifier.fillMaxSize().background(BrandNight)) {
            if (ready) {
                SpotifySignInFlow(
                    onSession = ::save,
                    title = "Add an account",
                    subtitle = "Use the email address linked to your Spotify account.",
                    badge = Lang.t("Extra account {}").replace("{}", number.toString()),
                    signUpLabel = "Need one? Make a free account",
                    onClose = ::close,
                    allowGoogleSignIn = false,
                )
            } else {
                SignatureBackdrop()
            }
            AnimatedVisibility(
                visible = added != null,
                enter = fadeIn(tween(320)) + scaleIn(tween(420), initialScale = 0.96f),
                exit = fadeOut(tween(200)),
            ) {
                val done = added ?: return@AnimatedVisibility
                AddedScreen(done)
            }
        }
    }

    /** The closing screen: a lit check on the mirror ball, the account's name and what it unlocks. */
    @Composable
    private fun AddedScreen(done: Added) {
        BackHandler { close() }
        LaunchedEffect(done) {
            delay(4_000)
            close()
        }
        val pop = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            delay(260)
            pop.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessLow))
        }
        Box(Modifier.fillMaxSize().background(BrandNight)) {
            SignatureBackdrop(intensity = 1f)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp),
            ) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    DiscoBall(size = 112.dp, modifier = Modifier.riseIn(0, 12.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .offset(x = 6.dp, y = 6.dp)
                            .scale(pop.value)
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(BrandRedHot, BrandRed)))
                            .border(3.dp, BrandNight, CircleShape),
                    ) {
                        Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    Lang.t("You're in"),
                    color = Color.White,
                    fontFamily = AppTitle,
                    fontWeight = FontWeight.Black,
                    fontSize = 32.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.riseIn(80),
                )
                if (!done.name.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        done.name,
                        color = BrandMuted,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.riseIn(130),
                    )
                }
                Spacer(Modifier.height(20.dp))
                val unlockedSpread = done.count >= SpotifyAccountPool.SPREAD_MIN_ADDED
                Pill(
                    text = if (done.count == 1) {
                        Lang.t("1 extra account taking turns")
                    } else {
                        Lang.t("{} extra accounts taking turns").replace("{}", done.count.toString())
                    },
                    lit = true,
                    modifier = Modifier.riseIn(190),
                )
                Spacer(Modifier.height(10.dp))
                Pill(
                    text = if (unlockedSpread) {
                        Lang.t("Prefetching unlocked")
                    } else {
                        Lang.t("Add {} more to unlock prefetching")
                            .replace("{}", (SpotifyAccountPool.SPREAD_MIN_ADDED - done.count).coerceAtLeast(1).toString())
                    },
                    lit = unlockedSpread,
                    locked = !unlockedSpread,
                    modifier = Modifier.riseIn(240),
                )
                Spacer(Modifier.height(34.dp))
                GlowButton(text = Lang.t("Done"), onClick = { close() }, modifier = Modifier.riseIn(300, 20.dp))
            }
        }
    }

    @Composable
    private fun Pill(text: String, lit: Boolean, modifier: Modifier = Modifier, locked: Boolean = false) {
        val glow by animateFloatAsState(if (lit) 1f else 0f, tween(500, easing = FastOutSlowInEasing), label = "pill")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.06f + 0.04f * glow))
                .border(1.dp, BrandRedHot.copy(alpha = 0.15f + 0.45f * glow), RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Icon(
                if (locked) Icons.Filled.Lock else Icons.Filled.Check,
                null,
                tint = if (locked) BrandMuted else BrandRedHot,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }

    companion object {
        /** Suffix of the process this activity runs in. */
        const val PROCESS_SUFFIX = ":spotishit_accounts"
        private const val EXTRA_TICKET = "ticket"
        private const val EXTRA_NUMBER = "number"

        /** Starts a sign-in for one more account. */
        @JvmStatic
        fun start(context: Context) {
            val ticket = SpotifyAccountPool.beginSignIn(context)
            val intent = Intent(context, AccountSignInActivity::class.java)
                .putExtra(EXTRA_TICKET, ticket)
                .putExtra(EXTRA_NUMBER, SpotifyAccountPool.addedCount() + 1)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        /** True when the current process is the account sign-in process. */
        @JvmStatic
        fun isAccountProcess(processName: String): Boolean = processName.endsWith(PROCESS_SUFFIX)
    }
}
