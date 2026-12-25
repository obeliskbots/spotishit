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

package com.music.spotui.playcount

import com.music.spotui.connect.ConnectCommand
import com.music.spotui.connect.ConnectResult
import com.music.spotui.connect.ConnectSnapshot

/** The hidden page as [SongMirror] and Spotify Catchup use it; [PlayCountPage] is the real one. */
internal interface MirrorPage {
    val loaded: Boolean

    /** Whether the page's player can take commands. */
    val ready: Boolean

    /** Sends [command] (with [args]) to the page's player. Ignored until the page is ready. */
    fun run(command: String, args: Map<String, Any?> = emptyMap())
    fun setLeaveOutAds(on: Boolean)
    fun destroy()
}

/** Time and later work on the main thread. */
internal interface MainThread {
    /** Milliseconds since the phone started. */
    fun elapsed(): Long

    /** The time of day in milliseconds, which the page's reports use. */
    fun clock(): Long
    fun postDelayed(task: Runnable, delayMs: Long)
    fun removeCallbacks(task: Runnable)
}

/** What [SongMirror] needs of the phone, of Spotishit's player and of Spotify Connect. Main thread. */
internal interface MirrorHost : MainThread {
    /** The hidden page, loaded: [held] when there is one already. */
    fun openPage(held: MirrorPage?): MirrorPage

    /** Whether there can be a page: the account is signed in and the phone's WebView is new enough. */
    fun pageAllowed(): Boolean

    /** The song Spotishit plays, or null before the player is known. */
    fun currentSnapshot(): ConnectSnapshot?

    /** Tells the mirror about Spotishit's player at once, as a tick does. */
    fun sampleLocal()

    /** The speed Spotishit's player plays at. */
    fun localSpeed(): Float

    /** Whether Spotishit's player loads a song that is to play. */
    fun localLoading(): Boolean
    fun resumeLocal()

    /** Whether the phone is in a call, which takes the sound from Spotishit. */
    fun inCall(): Boolean

    /** Whether Spotishit is on screen. */
    fun onScreen(): Boolean

    /** Asks Spotify to start a song on the page's [device]; [done] follows on the main thread. */
    fun start(
        device: String,
        trackId: String,
        positionMs: Long,
        list: MirrorList?,
        options: PageOptions?,
        done: (ConnectResult) -> Unit,
    )

    /** Has Spotishit's player follow a change that another Spotify app asked of the page. */
    fun follow(command: ConnectCommand)

    /** Has Spotishit's player run a Spotify Connect command that reached the page, except a start of [ignoreTrackId]. */
    fun runCommand(dealerText: String, ignoreTrackId: String?)

    /** Whether the account last named another device as its active one. */
    fun playsElsewhere(): Boolean

    /** [SongMirror.holds] changed, or the page's device left. */
    fun holdsChanged()
    fun log(line: String)
}

/** Spotify Catchup as [SongMirror] sees it: it follows every listen and borrows the page while nothing plays. */
internal interface PageBorrower {
    /** See [CatchupRecorder.onLocal]. */
    fun onLocal(
        snapshot: ConnectSnapshot,
        trackId: String?,
        skipReason: String?,
        restarted: Boolean,
        pageCounting: Boolean,
        pageStarting: Boolean,
        pagePlay: Int,
        pageRefused: Boolean,
    )

    /** Whether the page has played [trackId], the song Spotishit plays now, long enough for Spotify to have this listen. */
    fun isCounted(trackId: String): Boolean

    /** The lent page became ready or got its device. */
    fun onPageReadyChanged()
    fun onPageState(state: PlayCountPage.PageState)
    fun onPageCommand(dealerText: String)
    fun onPageRefused()
    fun onPageGone()
}
