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

/** Starts the Wear OS bridge in the phone build (the TV build has an empty one). */
object WearHook {
    fun start(app: Application) = WearBridge.start(app)

    /** Playback started or stopped, or the position jumped: the watch is told at once. */
    fun playbackChanged() = WearBridge.wake()

    /** True while a watch plays the phone's queue itself, for which it needs this app. */
    fun watchPlays(): Boolean = WearBridge.watchPlays
}
