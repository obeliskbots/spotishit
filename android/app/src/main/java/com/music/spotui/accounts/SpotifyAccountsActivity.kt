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
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.music.spotui.stream.Lang
import com.music.spotui.ui.accounts.AccountsScreen
import com.music.spotui.ui.theme.SpotuiTheme

/**
 * Hosts [AccountsScreen], where the listener adds, reviews and removes the extra Spotify
 * accounts that extensions can use. It is its own activity so Settings, the first-start
 * flow and in-app suggestions can all open it.
 */
class SpotifyAccountsActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Lang.layOut(this, base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        SpotifyAccountPool.install(this)
        val fromOnboarding = intent?.getBooleanExtra(EXTRA_ONBOARDING, false) == true
        setContent {
            SpotuiTheme {
                AccountsScreen(
                    fromOnboarding = fromOnboarding,
                    onAdd = { AccountSignInActivity.start(this) },
                    onClose = { finish() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SpotifyAccountPool.publish()
    }

    companion object {
        private const val EXTRA_ONBOARDING = "onboarding"

        internal fun intent(context: Context, onboarding: Boolean): Intent =
            Intent(context, SpotifyAccountsActivity::class.java).putExtra(EXTRA_ONBOARDING, onboarding)

        /** Opens the accounts screen. [onboarding] shows the first-start wording and a Not now action. */
        @JvmStatic
        @JvmOverloads
        fun open(context: Context, onboarding: Boolean = false) {
            val intent = intent(context, onboarding)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
