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

package com.music.spotui.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.music.spotui.stream.Lang
import com.music.spotui.threads.Workers
import com.music.spotui.ui.theme.AppFonts

/**
 * Unpacks the chosen language and fonts as soon as the app was updated.
 *
 * Both are packed in the APK and kept unpacked in the code cache, which the system empties at every
 * update. The first start after an update would otherwise wait for them.
 */
class AfterUpdate : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val result = goAsync()
        Workers.background("spotishit-after-update").execute {
            try {
                runCatching {
                    AppUpdate.clean(app)
                    Lang.init(app)
                    AppFonts.face(app, weight = 400)
                    AppFonts.montserrat(app, weight = 400)
                }
            } finally {
                result.finish()
            }
        }
    }
}
