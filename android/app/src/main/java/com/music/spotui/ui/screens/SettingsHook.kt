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

import android.content.Context
import android.view.View
import androidx.navigation.NavController
import com.music.spotui.stream.SettingsHome

/**
 * Bridge between the Settings screen and the framework settings host.
 *
 * [SettingsHook] is the `Function1` given to `AndroidView`. In mode 0 the
 * argument is the [Context] from which the settings view is built; in mode 1
 * the argument is ignored and nothing happens. It is also a [Runnable]: mode
 * 2 performs the log-out action and mode 3 opens the managed browser.
 */
class SettingsHook(
    private val mode: Int,
    private val nav: NavController,
    private val fn0: (() -> Unit)?,
    private val context: Context?,
) : (Any?) -> Any?, Runnable {

    override fun invoke(target: Any?): Any? {
        if (mode == MODE_CREATE) {
            val ctx = target as Context
            val onMode2 = SettingsHook(MODE_LOGOUT, nav, fn0, ctx)
            val onMode3 = SettingsHook(MODE_BROWSER, nav, fn0, ctx)
            return SettingsHome.build(ctx, onMode2, onMode3, nav)
        }
        return Unit
    }

    override fun run() {
        if (mode == MODE_LOGOUT) {
            val ctx = context ?: return
            val callback = fn0 ?: ::logoutDefault
            logout(ctx, callback, nav)
        } else if (mode == MODE_BROWSER) {
            openBrowser()
        }
    }

    companion object {
        /** Builds the settings view from a [Context]. */
        const val MODE_CREATE = 0

        /** No-op update. */
        const val MODE_UPDATE = 1

        /** Performs the log-out action. */
        const val MODE_LOGOUT = 2

        /** Opens the managed browser. */
        const val MODE_BROWSER = 3
    }
}
