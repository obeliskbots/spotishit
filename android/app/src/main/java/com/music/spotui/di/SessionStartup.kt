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

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.music.spotui.data.preferences.RestoredPlaybackSession
import com.music.spotui.data.preferences.hasStoredPlaybackSession
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.stream.PlaybackQueue
import java.util.concurrent.FutureTask

/**
 * The start-up restore of the stored playback session. The playback service (and with it the
 * widgets, media buttons and other devices it serves), the phone interface and the TV interface
 * all restore through [restore], so they share one decision about the stored session.
 *
 * [restore] runs on the main thread and reads the whole stored session, its queue included, before
 * it returns, as earlier builds read their single record. Every command that follows (Play, Next,
 * a queue edit, a shuffle change, a request from another device) therefore works on the complete
 * queue. Reading the session from the queue's own file at start-up took 3 to 11 ms for 50
 * entries, 8 to 14 ms for 106 entries and 31 to 57 ms for 1,444 entries on a Pixel 7a.
 *
 * When the queue file cannot be read, nothing is restored and the stored record and its queue
 * file stay in place for the next start (see [loadLastPlaybackSession]).
 *
 * All members are used on the main thread; only the reading that [begin] starts runs on another one.
 */
internal object SessionStartup {
    private const val TAG = "SessionStartup"

    /**
     * Begins to read the stored session on another thread and returns what restores it into [state].
     * The activity begins early and restores right before it composes its first page, so the mini
     * player has its song in the first picture and is not composed a second time for it. When the
     * read fails, nothing is restored here, and the page asks [restore] again.
     */
    fun begin(context: Context, state: CurrentSongState): () -> Unit {
        if (state.title.value.isNotBlank()) return {}
        val app = context.applicationContext
        val read = FutureTask { loadLastPlaybackSession(app) }
        Thread(read, "spotishit-session").start()
        return { restore(app, state) { read.get() } }
    }

    /** Restores the stored session into [state] when nothing is selected. */
    @JvmStatic
    fun restore(context: Context, state: CurrentSongState) {
        restore(context, state, load = ::loadLastPlaybackSession)
    }

    /** [restore] with its storage given, for tests. */
    internal fun restore(
        context: Context,
        state: CurrentSongState,
        load: (Context) -> RestoredPlaybackSession?,
    ) {
        if (state.title.value.isNotBlank()) return
        val started = SystemClock.elapsedRealtime()
        val restored = runCatching { load(context) }
            .onFailure { Log.w(TAG, "Stored session not read", it) }
            .getOrNull() ?: return
        apply(state, restored)
        Log.i(
            TAG,
            "Stored session restored in ${SystemClock.elapsedRealtime() - started} ms, " +
                "${state.queue.value.size} queue entries",
        )
    }

    /** What a Play may do when nothing is queued; see [playWithEmptyQueue]. */
    enum class EmptyQueuePlay {
        /** The stored session was read now and is selected, paused; Play resumes it. */
        RESUME,

        /** A session is stored but could not be read; it is kept and nothing is started. */
        KEEP,

        /** Nothing is stored, as on a first launch; a new list may be started. */
        NOTHING_STORED,
    }

    /**
     * Decides what a Play (the widget's play button) does when nothing is queued. An empty queue
     * is either a first launch or a stored session that could not be read at start-up, so the
     * stored session is read again first. A new list may start only when no session is stored,
     * so a Play never replaces a stored session that a later start can still read.
     */
    @JvmStatic
    fun playWithEmptyQueue(context: Context, state: CurrentSongState): EmptyQueuePlay {
        restore(context, state)
        return when {
            state.queue.value.isNotEmpty() -> EmptyQueuePlay.RESUME
            hasStoredPlaybackSession(context) -> EmptyQueuePlay.KEEP
            else -> EmptyQueuePlay.NOTHING_STORED
        }
    }

    /**
     * Puts [restored] into [state], paused: its queue, the selected row (the stored index when
     * that row still holds the song, otherwise the first row with the song) and the restore point
     * at the stored position.
     */
    private fun apply(state: CurrentSongState, restored: RestoredPlaybackSession) {
        val queue = restored.queue.ifEmpty { listOf(restored.song) }
        val index = restored.songIndex.takeIf { it in queue.indices && queue[it].id == restored.song.id }
            ?: queue.indexOfFirst { it.id == restored.song.id }.coerceAtLeast(0)
        state.restoreQueue(
            queue,
            SpotifyPlaybackContext.from(restored.spotifyContextKind, restored.spotifyContextId),
            restored.shuffle,
            restored.trackRepeat,
            fromSavedSession = true,
            details = restored.details,
        )
        state.updateSongState(
            restored.song.coverUri,
            restored.song.title,
            restored.song.singer,
            false,
            restored.song.id,
            index,
            restored.song.album,
        )
        PlaybackQueue.restored(state, restored.details.addedByHand)
        SongPlayer.setRestorePoint(restored.song.url, restored.positionMs)
    }
}
