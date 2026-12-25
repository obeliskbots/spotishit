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

package com.music.spotui.lyrics.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LongState
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot

/**
 * The song position the lyrics are drawn at. It moves many times a second while the song plays.
 *
 * What is drawn uses values worked out from the position, which change only while the thing they
 * belong to moves (the time a line is drawn at, the row being sung, the shown second). They come
 * from [rememberClockValue]: they are worked out with a plain call on each move and published only
 * when they differ, so a frame in which nothing changes for a row costs that row no state tracking,
 * composition or drawing.
 */
@Stable
internal class LyricsClock(startMs: Long) {
    /** The current position. Nobody is told when it changes. */
    var positionMs: Long = startMs
        private set
    private val followers = ArrayList<Follower>()

    /** Moves the clock to [positionMs] and returns whether a value that follows it changed. */
    fun moveTo(positionMs: Long): Boolean {
        if (positionMs == this.positionMs) return false
        this.positionMs = positionMs
        var changed = false
        for (index in followers.indices) if (followers[index].update(positionMs)) changed = true
        return changed
    }

    /** A value that follows this clock for as long as it is remembered. */
    fun follow(value: ClockValue): LongState = Follower(value)

    private inner class Follower(private val rule: ClockValue) : LongState, RememberObserver {
        private val current = mutableLongStateOf(rule.at(positionMs))
        override val longValue: Long get() = current.longValue

        /** Works the value out for [positionMs] and returns whether it changed. */
        fun update(positionMs: Long): Boolean {
            val next = rule.at(positionMs)
            if (next == Snapshot.withoutReadObservation { current.longValue }) return false
            current.longValue = next
            return true
        }

        override fun onRemembered() {
            followers += this
            update(positionMs)
        }

        override fun onForgotten() {
            followers -= this
        }

        override fun onAbandoned() = Unit
    }
}

/** A whole number worked out from the song position. */
internal fun interface ClockValue {
    fun at(positionMs: Long): Long
}

/**
 * Remembers a value worked out from the position of [clock]. [value] must depend on nothing but the
 * position and [keys], which give a new value when they change.
 */
@Composable
internal fun rememberClockValue(clock: LyricsClock, vararg keys: Any?, value: ClockValue): LongState =
    remember(clock, *keys) { clock.follow(value) }
