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

package com.music.spotui.podcast

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.replay.PlaybackObserver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Remembers where the listener stopped in each podcast episode and which episodes are finished.
 * Free audiobook chapters are kept the same way, under their queue address.
 *
 * Progress is stored on this device (`spotishit_podcast_progress`). While an episode plays, the
 * position is saved every few seconds, so it survives a closed app. An episode counts as played
 * once less than [END_MARGIN_MS] (or 3 %) of it is left. The listening state the catalog reports
 * for the account is used for episodes that have no record here yet.
 */
object PodcastProgress {
    private const val PREFS = "spotishit_podcast_progress"
    private const val END_MARGIN_MS = 30_000L
    private const val MIN_RESUME_MS = 10_000L
    private const val REWIND_MS = 3_000L

    /** Two positions closer together than this are the same place, read at different moments. */
    private const val SAME_PLACE_MS = 20_000L

    /**
     * One episode's stored state. [positionMs] and [durationMs] (0 when not known yet) are those of
     * the audio that played. The publisher's file can hold advertisements its host added, so
     * [catalogMs] names the same place in the episode without them, which is the time of the
     * service's copy; it equals [positionMs] when none are known.
     */
    data class Entry(
        val positionMs: Long,
        val durationMs: Long,
        val played: Boolean,
        val updatedAt: Long,
        val catalogMs: Long = positionMs,
    ) {
        /** How much of the episode was heard, from 0 to 1. */
        val fraction: Float
            get() = when {
                played -> 1f
                durationMs <= 0 -> 0f
                else -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            }
    }

    private val _revision = MutableStateFlow(0)

    /** Increases whenever any episode's progress changes, so screens can redraw. */
    val revision: StateFlow<Int> = _revision

    private var appContext: Context? = null
    private var lastQuery = ""
    private var lastPosition = -1L

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The stored state of [episodeId], or null when nothing was recorded. */
    @JvmStatic
    fun entry(context: Context, episodeId: String): Entry? {
        val raw = prefs(context).getString(episodeId, null) ?: return null
        val parts = raw.split(',')
        if (parts.size < 4) return null
        val position = parts[0].toLongOrNull() ?: 0L
        return Entry(
            positionMs = position,
            durationMs = parts[1].toLongOrNull() ?: 0L,
            played = parts[2] == "1",
            updatedAt = parts[3].toLongOrNull() ?: 0L,
            catalogMs = parts.getOrNull(4)?.toLongOrNull() ?: position,
        )
    }

    private fun write(context: Context, episodeId: String, entry: Entry) {
        prefs(context).edit()
            .putString(
                episodeId,
                "${entry.positionMs},${entry.durationMs},${if (entry.played) 1 else 0},${entry.updatedAt},${entry.catalogMs}",
            )
            .apply()
        _revision.value = _revision.value + 1
    }

    /**
     * Uses the account's listening state from the catalog for an episode this device has no
     * record of. A local record always wins, because it is the most recent on this device.
     */
    @JvmStatic
    fun seed(context: Context, episodeId: String, positionMs: Long, durationMs: Long, played: Boolean) {
        if (episodeId.isBlank() || (positionMs <= 0L && !played)) return
        if (entry(context, episodeId) != null) return
        write(context, episodeId, Entry(positionMs, durationMs, played, 0L))
    }

    /**
     * Saves the position of [episodeId] and marks it played when it is near the end. [catalogMs] is
     * the same place in the service's copy, or null while the parts added to the file that plays
     * are not known: what was added before the place stored last for this file then still counts.
     */
    @JvmStatic
    @JvmOverloads
    fun save(context: Context, episodeId: String, positionMs: Long, durationMs: Long, catalogMs: Long? = positionMs) {
        if (episodeId.isBlank() || positionMs < 0L) return
        val previous = entry(context, episodeId)
        val length = if (durationMs > 0L) durationMs else previous?.durationMs ?: 0L
        val finished = length > 0L && (length - positionMs <= END_MARGIN_MS || positionMs >= length * 0.97)
        val played = finished || (previous?.played == true && positionMs < MIN_RESUME_MS)
        val addedBefore = previous
            ?.takeIf { it.durationMs == length && positionMs >= it.positionMs - SAME_PLACE_MS }
            ?.let { it.positionMs - it.catalogMs } ?: 0L
        val place = (catalogMs ?: (positionMs - addedBefore)).coerceAtLeast(0L)
        write(context, episodeId, Entry(positionMs, length, played, System.currentTimeMillis(), place))
    }

    /** Marks [episodeId] as played or not played. Marking it not played starts it from the top. */
    @JvmStatic
    fun setPlayed(context: Context, episodeId: String, played: Boolean, durationMs: Long = 0L) {
        val previous = entry(context, episodeId)
        val length = if (durationMs > 0L) durationMs else previous?.durationMs ?: 0L
        write(context, episodeId, Entry(if (played) length else 0L, length, played, System.currentTimeMillis()))
    }

    /**
     * Where playback of [episodeId] should start: the saved position minus a few seconds, or 0
     * when it was finished, barely started or the position is past the end. [durationMs] is the
     * length the catalog lists. [inFile] is true when the publisher's file plays next, and false
     * for the service's copy.
     */
    @JvmStatic
    @JvmOverloads
    fun resumePosition(context: Context, episodeId: String, durationMs: Long, inFile: Boolean = false): Long {
        val e = entry(context, episodeId) ?: return 0L
        if (e.played || e.positionMs < MIN_RESUME_MS) return 0L
        val listed = if (durationMs > 0L) durationMs else e.durationMs
        val length = if (inFile) maxOf(listed, e.durationMs) else listed
        val end = length - END_MARGIN_MS
        var place = if (inFile) e.positionMs else e.catalogMs
        // The place lies past the end of a copy that is shorter than the file it was reached in:
        // as much of the episode is left as was left in the file.
        if (length > 0L && place >= end) place -= (e.durationMs - length).coerceAtLeast(0L)
        if (length > 0L && place >= end) return 0L
        return (place - REWIND_MS).coerceAtLeast(0L)
    }

    /**
     * Where a start of [episodeId] begins: at [keptMs], the position kept for this start (a seek
     * made meanwhile, a restored session, a handover), or where the listener stopped when it is 0.
     * A kept position at the place stored here is converted when it was reached in the other copy;
     * any other one is used as it is. See [resumePosition] for [durationMs] and [inFile].
     */
    fun startPosition(context: Context, episodeId: String, keptMs: Long, durationMs: Long, inFile: Boolean): Long {
        if (keptMs <= 0L) return resumePosition(context, episodeId, durationMs, inFile)
        val e = entry(context, episodeId) ?: return keptMs
        val fromFile = kotlin.math.abs(keptMs - e.positionMs)
        val fromCopy = kotlin.math.abs(keptMs - e.catalogMs)
        if (minOf(fromFile, fromCopy) > SAME_PLACE_MS || (fromFile < fromCopy) == inFile) return keptMs
        val added = e.positionMs - e.catalogMs
        return (if (inFile) keptMs + added else keptMs - added).coerceAtLeast(1L)
    }

    /**
     * The key under which the position of [query] is stored: the episode id for a podcast
     * episode, the whole address for a free audiobook chapter ([com.music.spotui.audiobook.FreeAudiobooks]),
     * or null for anything else.
     */
    @JvmStatic
    fun progressKey(query: String?): String? = when {
        query == null -> null
        query.startsWith("episode:") -> query.removePrefix("episode:").substringBefore('?').takeIf { it.isNotBlank() }
        com.music.spotui.audiobook.FreeAudiobooks.isChapter(query) -> query.substringBefore('?')
        else -> null
    }

    /**
     * Starts saving the position of the episode that is playing: with the samples [PlaybackObserver]
     * takes while audio plays, and once when it stops. Nothing runs while playback is paused.
     */
    @JvmStatic
    fun track(context: Context) {
        appContext = context.applicationContext
        PlaybackObserver.addListener(listener)
    }

    private val listener = object : PlaybackObserver.Listener {
        override fun onSample(song: SongsModel, positionMs: Long, durationMs: Long) = saveNow()
        override fun onStopped() = saveNow()
    }

    /** Saves the place in the episode that is loaded, if one is and its place changed. Main thread. */
    internal fun saveNow() {
        val context = appContext ?: return
        val query = SongPlayer.currentRequest
        val id = progressKey(query) ?: return
        val position = SongPlayer.getCurrentPosition()
        // While another device's song is shown, the position is not that of the episode here.
        if (com.music.spotui.connect.RemoteFollow.active || position <= 0L) return
        if (query == lastQuery && position == lastPosition) return
        save(context, id, position, SongPlayer.getDuration(), InsertedAds.catalogPlace(id, position))
        lastQuery = query
        lastPosition = position
    }
}
