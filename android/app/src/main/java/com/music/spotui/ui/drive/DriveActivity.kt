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
package com.music.spotui.ui.drive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveStore
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.SpotuiTheme

/** The offer to connect Google Drive ([DrivePage]), over the app of those who used it before it could. */
class DriveActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Lang.layOut(this, base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        setContent { SpotuiTheme { DrivePage(onDone = ::finish, onLater = ::finish) } }
    }

    companion object {
        /** Opens the page for a listener who wants to put songs into Drive. */
        fun open(context: Context) {
            val intent = Intent(context, DriveActivity::class.java)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        /** How long the first screen of the app is shown before the offer covers it. */
        private const val INTRO_AFTER_MS = 900L

        /** Whether the offer still has to be shown on this phone. */
        @JvmStatic
        fun introDue(context: Context): Boolean =
            !DriveStore.introShown(context) && !Drive.connected(context) && Lang.chosen(context) && Drive.available(context)

        /** Shows the offer once to those who used the app before it could connect to Drive. */
        @JvmStatic
        fun introduce(activity: Activity) {
            if (!introDue(activity)) return
            activity.window.decorView.postDelayed({
                if (!activity.isFinishing && !activity.isDestroyed && activity.hasWindowFocus() && introDue(activity)) {
                    activity.startActivity(Intent(activity, DriveActivity::class.java))
                }
            }, INTRO_AFTER_MS)
        }
    }
}
