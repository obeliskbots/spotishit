/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The Best Part feature follows BitChord's "Best Part" button
 * (sharedUi/.../ui/player/PlayerControls.kt and app/.../ui/replay/year/BestParts.kt, commit
 * 06b6585), GPL-3.0, by Kushagra Singh and contributors. See NOTICE.md.
 */

package com.music.spotui.bestpart

import android.content.Context
import android.util.Log
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.replay.compat.LyricLine
import com.music.spotui.replay.ui.year.BestPart
import com.music.spotui.replay.ui.year.BestPartStart
import com.music.spotui.replay.ui.year.BestParts
import com.music.spotui.replay.ui.year.Heatmap
import com.music.spotui.youtube.YouTubeTrackMatch
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Where the best part of the playing song starts, for the "Skip to the best part" row in the
 * Now Playing menu.
 *
 * Two sources are asked, as in BitChord:
 *  1. YouTube's "Most replayed" curve of the song's YouTube Music upload ([YouTubeTrackMatch.song]).
 *     That upload is the recording itself, so a moment on its curve is the same moment in the
 *     track. A music video is used only when its length is within a few seconds of the track's,
 *     because a video with an added intro has a different timeline.
 *  2. The chorus in the song's synced lyrics (the first time the most repeated lines come round),
 *     from the same lyrics source as the lyrics screen.
 *
 * The curve wins when it shows a clear bump; otherwise the chorus is used. When neither has
 * anything to say there is no best part, and the menu row says so rather than guessing.
 */
object BestPartFinder {
    private const val TAG = "SpotishitBestPart"
    private const val LYRICS_TIMEOUT_MS = 6_000L
    private const val HEAT_TIMEOUT_MS = 12_000L

    /** The playing song. */
    data class Track(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
    )

    /** Starts worked out this run, by catalog track ID. A song without one is kept as null. */
    private val starts = ConcurrentHashMap<String, Result<BestPartStart?>>()

    /** What is already known about [trackId], without asking anything. */
    fun known(trackId: String): Result<BestPartStart?>? = starts[trackId]

    /**
     * Where [track]'s best part starts, or null when no source could place it. Always returns;
     * a source that does not answer in time is done without.
     */
    suspend fun startFor(context: Context, track: Track): BestPartStart? {
        if (track.trackId.isBlank() || track.title.isBlank()) return null
        starts[track.trackId]?.let { return it.getOrNull() }
        if (track.durationMs in 1 until BestPart.MIN_SONG_MS) return null
        val app = context.applicationContext
        val (heat, lines) = coroutineScope {
            val heat = async { withTimeoutOrNull(HEAT_TIMEOUT_MS) { heatFor(app, track) } }
            val lines = async { syncedLines(app, track) }
            heat.await() to lines.await()
        }
        val pick = BestPart.pick(heat, lines.orEmpty(), track.durationMs)
        val result = pick.takeIf { it.source != BestPartStart.Source.FALLBACK }
        Log.i(
            TAG,
            "best part for ${track.trackId}: ${result?.let { "${it.startMs} ms from ${it.source}" } ?: "none"} (curve=${heat != null}, lines=${lines?.size ?: 0})",
        )
        // A miss is remembered only when both sources answered; otherwise the next opening asks again.
        if (result != null || (lines != null && heat != null)) starts[track.trackId] = Result.success(result)
        return result
    }

    /** The replay curve of [track]'s YouTube upload, or null when there is none to trust. */
    private suspend fun heatFor(context: Context, track: Track): Heatmap? {
        val target = YouTubeTrackMatch.Target(track.trackId, track.title, track.artist, track.durationMs)
        YouTubeTrackMatch.song(context, target)?.let { song ->
            YouTubeHeat.curve(context, song.videoId)?.let { return it }
        }
        // A video counts only when it runs as long as the track, so its moments line up.
        val video = YouTubeTrackMatch.videoOfSameLength(context, target) ?: return null
        return YouTubeHeat.curve(context, video.videoId)
    }

    /** The song's synced lyric lines, or null when it has none or they did not arrive in time. */
    private suspend fun syncedLines(context: Context, track: Track): List<LyricLine>? =
        withTimeoutOrNull(LYRICS_TIMEOUT_MS) {
            try {
                val data = suspendCancellableCoroutine<JSONObject?> { continuation ->
                    SpicyData.request(
                        context,
                        "spotify:track:" + track.trackId,
                        track.title,
                        track.artist,
                        track.album,
                        track.durationMs,
                    ) { data, _, _ -> if (continuation.isActive) continuation.resume(data) }
                }
                BestParts.linesOf(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "No lyrics for ${track.trackId}: ${e.javaClass.simpleName}")
                null
            }
        }
}
