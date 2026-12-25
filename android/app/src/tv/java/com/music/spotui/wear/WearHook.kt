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
package com.music.spotui.wear

import android.app.Application

/** The TV build has no Wear OS bridge; the phone build's WearHook starts it. */
object WearHook {
    @Suppress("UNUSED_PARAMETER")
    fun start(app: Application) = Unit

    fun playbackChanged() = Unit

    fun watchPlays(): Boolean = false
}
