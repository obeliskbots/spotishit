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

package com.music.spotui.stream

/**
 * What gestures, media buttons and the shuffle and like controls ask of the playback service. The
 * service registers itself with [Tune] and [com.music.spotui.play.LikeBus] while it runs.
 */
interface PlaybackCommands {
    /**
     * Next or Previous as the listener's choice, like the notification's buttons. Previous can start
     * the current song again (see [com.music.spotui.play.PreviousSong]).
     */
    fun skip(forward: Boolean)

    /** Plays the song before the current one, however long that has played: the choice of a swipe or of another device. */
    fun previousSong()

    /** Likes the current song, or removes the like. */
    fun handleSystemLike()

    /** Switches shuffle, or smart shuffle when [smart] is true. */
    fun handleSystemShuffle(smart: Boolean)

    /** Publishes the notification's buttons again after their state changed. */
    fun refreshSystemMediaButtons()
}
