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

import java.util.Locale

/** What Spotify Catchup ([CatchupRecorder], [CatchupSender]) needs of the phone. Main thread. */
internal interface CatchupHost : MainThread {
    /** The saved plays. */
    val store: CatchupStore

    /** The "Spotify Catchup" setting. */
    fun enabled(): Boolean

    /** The signed-in account, or an empty text. */
    fun owner(): String

    /** The speed Spotishit's player plays at. */
    fun localSpeed(): Float

    /** Title, artist and cover of [trackId] while the player shows that track, or null. */
    fun songDetails(trackId: String): Triple<String, String, String>?

    /** Whether the phone has a connection to the internet. */
    fun online(): Boolean

    /**
     * What [CatchupRules.blocker] asks for. The phone adds the settings, the connection and the
     * battery to what the sender knows; [oldestAt] is when the oldest waiting play was heard.
     */
    fun conditions(
        manual: Boolean,
        otherDevicePlaying: Boolean,
        listening: Boolean,
        backedOff: Boolean,
        oldestAt: Long,
    ): CatchupRules.Conditions

    /** Asks Spotify whether another device plays on the account; [done] follows with null when it did not say. */
    fun otherDevicePlaying(done: (Boolean?) -> Unit)

    /** Whether [deviceId] is one of this phone's devices. */
    fun isOwnDevice(deviceId: String): Boolean

    /** Shows or removes the notification while plays are sent. */
    fun showService(on: Boolean)

    /** Brings the notification up to date, unless that was done less than [gapMs] ago. */
    fun updateService(gapMs: Long)

    /** Brings what the screens show up to date, unless that was done less than [gapMs] ago. */
    fun publish(gapMs: Long = 0L)

    /** Tells the listener, once, that a play was kept for later. */
    fun noticeSaved()

    fun log(line: String)
}

/** A length for the log. */
internal fun seconds(ms: Long): String = String.format(Locale.US, "%.1f s", ms / 1000f)
