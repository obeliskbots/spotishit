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
package com.music.spotui.cache

import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How often [betweenStarts] begins its work, and how long it waits for a song to start. */
private const val BEGINNINGS = 4
private const val START_MS = 8_000L

private const val LOOK_MS = 200L

/**
 * Runs [work], which nobody waits for, while no song is being started, because a start needs the
 * connection and often the same source. [work] is cancelled when one starts meanwhile and begins again
 * once that plays; the last of [BEGINNINGS] runs to its end.
 */
internal suspend fun <T : Any> betweenStarts(work: suspend () -> T): T {
    repeat(BEGINNINGS - 1) {
        startDone()
        val done = coroutineScope {
            val running = async { work() }
            val watch = launch {
                while (!SongPlayer.awaitingStart) delay(LOOK_MS)
                running.cancel()
            }
            running.join()
            watch.cancel()
            if (running.isCancelled) null else running.await()
        }
        if (done != null) return done
    }
    startDone()
    return work()
}

private suspend fun startDone() {
    withTimeoutOrNull(START_MS) { while (SongPlayer.awaitingStart) delay(LOOK_MS) }
}

/** What the listener does now, for background work that gives way to a song being started. */
internal class ListenerTurn {
    @Volatile
    private var lastInteractiveMs = 0L

    @Volatile
    private var currentSpotifyId: String? = null

    /** The listener started something; background work yields briefly. */
    fun touched() {
        lastInteractiveMs = System.currentTimeMillis()
    }

    /** The song [trackId] started playing. */
    fun plays(trackId: String) {
        currentSpotifyId = trackId
    }

    /** True for the song that was started last. */
    fun isCurrent(job: PrefetchJob): Boolean = job.trackId == currentSpotifyId

    /** True while a song other than that of [job] is being started. */
    fun startsAnother(job: PrefetchJob): Boolean = SongPlayer.awaitingStart && !isCurrent(job)

    /**
     * Waits while a tapped song is starting so speculative prefetch never contends with an
     * interactive playback request for extension workers or mobile bandwidth.
     */
    fun waitForTapStart() {
        var waited = 0
        while (waited < 80 && SongPlayer.awaitingStart) {
            Thread.sleep(100)
            waited++
        }
    }

    /** Waits while a tapped song is being prepared or immediately after a user tap. */
    fun waitForInteractive() {
        var waited = 0
        while (waited < 80 && (SongPlayer.awaitingStart || System.currentTimeMillis() - lastInteractiveMs < 1_200L)) {
            Thread.sleep(100)
            waited++
        }
    }
}
