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

import android.content.Context
import android.view.View

/**
 * The Connect mark of the mini player, which opens the [ConnectSheet].
 */
object ConnectUi {
    @JvmStatic
    @JvmOverloads
    fun miniIcon(context: Context, idleColor: Int = 0xffecf4f7.toInt(), activeColor: Int = 0xff1ed760.toInt()): View =
        ConnectIconView(context).apply {
            bind(idleColor, activeColor)
        }
}
