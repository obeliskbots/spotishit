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
package com.music.spotui.connect

import android.app.Activity
import android.content.Context
import android.view.View

/**
 * Core UI entry points for the mini-player Connect glyph and device picker.
 */
object ConnectUi {
    @JvmStatic
    @JvmOverloads
    fun miniIcon(context: Context, idleColor: Int = 0xffecf4f7.toInt()): View =
        ConnectIconView(context).apply {
            bind(idleColor)
        }

    @JvmStatic
    fun showDevices(activity: Activity) {
        ConnectSheet.show(activity)
    }
}
