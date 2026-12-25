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

package com.music.spotui.ui.window

import android.content.res.Resources
import com.music.spotui.stream.Lang

/** What the app calls the device it runs on, in the words Spotify uses. */
object ThisDevice {
    /**
     * "This tablet" or "This phone", in the app's language. The display decides and not the window,
     * so a tablet keeps its name in split screen.
     */
    @JvmStatic
    fun name(): String =
        if (Resources.getSystem().configuration.smallestScreenWidthDp >= WIDE_DP) Lang.t("This tablet") else Lang.t("This phone")
}
