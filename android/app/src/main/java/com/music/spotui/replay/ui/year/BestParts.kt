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
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/ui/replay/year/BestParts.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.ui.year

import android.content.Context
import android.util.Log
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.getSpotifyCachedPath
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.replay.compat.LyricLine
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.compat.durationMillis
import com.music.spotui.stream.DownloadFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Songs' best parts ([BestPart]) for the Replay year story, and the audio each clip
 * plays from.
 *
 * BitChord combines YouTube's replay curve with synced lyrics. Spotishit tracks come from
 * the Spotify catalog, so only the lyrics half applies: the chorus is found from the
 * synced lyrics the lyrics screen already loads ([SpicyData]), and a track without
 * synced lyrics starts at [BestPart.fallbackMs].
 *
 * A clip plays only from audio already on this phone: a local file, a download or a saved
 * copy. The year story never starts a stream on its own, so a song with no copy is shown
 * without sound.
 */
object BestParts {

    /** Starts already worked out this run, so reopening the story doesn't ask twice. */
    private val starts = ConcurrentHashMap<String, BestPartStart>()

    /** Audio found on this phone for a track. */
    private val clipFiles = ConcurrentHashMap<String, String>()

    /** What is already known about [videoId], without asking anything. */
    fun known(videoId: String): BestPartStart? = starts[videoId]

    /** A file or content address this track's clip can play from, if one was found. */
    fun clipSource(videoId: String): String? = clipFiles[videoId]

    /**
     * Where [song]'s best part starts. Also looks for audio of [song] on this phone, so the
     * clip is ready when its slide opens. Always returns: at worst with the fallback start.
     */
    suspend fun startFor(context: Context, song: Song): BestPartStart {
        // A song without audio is looked for again: it may have been downloaded since.
        if (!clipFiles.containsKey(song.videoId)) {
            withContext(Dispatchers.IO) { findAudio(context, song) }?.let { clipFiles[song.videoId] = it }
        }
        starts[song.videoId]?.let { return it }
        val durationMs = song.durationMillis()
        val lines = syncedLines(context, song, durationMs).orEmpty()
        val result = BestPart.pick(null, lines, durationMs)
        if (result.source != BestPartStart.Source.FALLBACK) starts[song.videoId] = result
        return result
    }

    private fun findAudio(context: Context, song: Song): String? = runCatching {
        song.localUri?.let { return@runCatching it }
        val id = song.videoId
        getIndexedDownloadEntries(context).firstOrNull { it.first.spotifyTrackId == id }
            ?.second?.takeIf { DownloadFolder.present(context, it) }?.let { return@runCatching it }
        getSpotifyCachedPath(context, id)?.takeIf { File(it).isFile }
    }.getOrNull()

    private suspend fun syncedLines(context: Context, song: Song, durationMs: Long): List<LyricLine>? =
        withTimeoutOrNull(LYRICS_TIMEOUT_MS) {
            try {
                val data = suspendCancellableCoroutine<JSONObject?> { continuation ->
                    SpicyData.request(
                        context.applicationContext,
                        song.videoId,
                        song.title,
                        song.artist,
                        song.albumName.orEmpty(),
                        durationMs,
                    ) { data, _, _ -> if (continuation.isActive) continuation.resume(data) }
                }
                linesOf(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "no lyrics for ${song.videoId}: ${e.message}")
                null
            }
        }

    /** Converts Spotishit lyrics data to timed lines, or null when it has no line timing. */
    internal fun linesOf(data: JSONObject?): List<LyricLine>? {
        val mode = data?.optString("mode").orEmpty()
        if (mode != "Line" && mode != "Syllable") return null
        val lines = data?.optJSONArray("lines") ?: return null
        val out = ArrayList<LyricLine>(lines.length())
        for (i in 0 until lines.length()) {
            val line = lines.optJSONObject(i) ?: continue
            val start = line.optLong("start", -1)
            val text = line.optString("text").trim()
            out += LyricLine(timeMs = start, text = text, isGap = text.isEmpty())
        }
        return out.takeIf { list -> list.any { it.timeMs >= 0 && !it.isGap } }
    }

    private const val TAG = "ReplayBestPart"
    private const val LYRICS_TIMEOUT_MS = 6_000L
}
