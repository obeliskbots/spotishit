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

package com.music.spotui.di

import org.robolectric.util.ReflectionHelpers

/**
 * Lets [SongPlayer] forget the song that an earlier test of the same process left to be resumed. Play
 * would start that song, and its position would be taken for that of the next one.
 */
internal fun forgetEarlierSong() {
    val restorePoint = ReflectionHelpers.getStaticField<RestorePoint>(SongPlayer::class.java, "restorePoint")
    restorePoint.clearStart()
    restorePoint.query = null
    restorePoint.positionMs = 0L
    SongPlayer.currentRequest = ""
}
