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
package com.music.spotui.drive

import android.content.Context
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.PluginRoutes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * The played songs that a copy in Drive would help and that the phone cannot send as they are: those
 * that played compressed because their lossless source was slow or took no requests. A copy of each
 * is fetched from one of the other sources ([DriveTasks]), so that the song plays at once, and in the
 * quality asked for, the next time.
 */
internal object DriveWishes {
    /** The most songs that wait for a copy; the oldest ones give way. */
    private const val MOST = 200

    /** A song whose sources failed is asked for again after this time, and this often. */
    private val FAILED_MS = TimeUnit.MINUTES.toMillis(30)
    private const val TRIES = 5

    /** How long the listener waited for the songs that play now or played last. */
    private val waited = ConcurrentHashMap<String, Long>()

    /** When the songs that no source could give are looked for again, in milliseconds since the epoch. */
    private val resting = ConcurrentHashMap<String, Long>()

    /**
     * Leaves [song] alone until a source that pauses for another [pauseMs] is asked again. When none
     * pauses, its sources failed: the song is asked for again some time later, and let go after a few times.
     */
    fun rest(context: Context, song: SongsModel, pauseMs: Long) {
        val id = song.spotifyTrackId
        // The song may have been let go while it was fetched. One without a wish would never be asked for again.
        val text = prefs(context).getString(id, null) ?: return
        if (pauseMs <= 0L) {
            val wish = JSONObject(text)
            val failed = wish.optInt(FAILED) + 1
            if (failed >= TRIES) return remove(context, song)
            prefs(context).edit().putString(id, wish.put(FAILED, failed).toString()).apply()
        }
        resting[id] = System.currentTimeMillis() + if (pauseMs > 0L) pauseMs else FAILED_MS
    }

    /** Whether [song] is left alone at the moment. */
    fun rests(song: SongsModel): Boolean = (resting[song.spotifyTrackId] ?: 0L) > System.currentTimeMillis()

    /** The time until the first song that is left alone is asked for again, or null when there is none. */
    fun restMs(): Long? = resting.values.minOrNull()?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) }

    /** Notes that the listener waited [ms] for the song [trackId]. */
    fun waited(trackId: String, ms: Long) {
        if (waited.size > MOST) waited.clear()
        waited.merge(trackId, ms, ::maxOf)
    }

    /** Keeps [song] in mind, which [provider] played for a while, when it belongs in Drive. */
    fun songPlayed(context: Context, song: SongsModel, provider: String) {
        val waitedMs = maxOf(waited.remove(song.spotifyTrackId) ?: 0L, SlowSources.usualWaitMs(context, provider))
        if (!DriveDownloads.hasPlace(song) || DriveNotFound.contains(context, song.spotifyTrackId)) return
        val tier = PluginRoutes.playbackTier(context)
        val missed = SlowSources.missedLossless(context, song, provider)
        if (!missed || DriveDownloads.holds(context, song, tier)) return
        // A song with a source of its own plays from no other one.
        if (PluginRoutes.pinFor(context, song) != PluginRoutes.Pin.None) return
        val ms = maxOf(waitedMs, SlowSources.MISSED_MS)
        val wish = CachedSongIndex.toJson(song).put(WAITED, ms).put(PLAYED, System.currentTimeMillis()).put(TIER, tier)
        val held = prefs(context).all.keys
        if (held.size >= MOST && song.spotifyTrackId !in held) all(context).firstOrNull()?.let { remove(context, it.song) }
        prefs(context).edit().putString(song.spotifyTrackId, wish.toString()).apply()
    }

    /**
     * A song that a copy is wanted of, for which the listener waited [waitedMs]. It has the lossless [tier]
     * that it was not played in, or null when any copy as good as songs are played then will do.
     */
    data class Wish(val song: SongsModel, val waitedMs: Long, val tier: String? = null)

    fun any(context: Context): Boolean = prefs(context).all.isNotEmpty()

    /** Whether there is a song that is not left alone at the moment. */
    fun anyToFetch(context: Context): Boolean = all(context).any { !rests(it.song) }

    /** The songs, the one played first in front. */
    fun all(context: Context): List<Wish> = prefs(context).all.values
        .mapNotNull { text -> runCatching { JSONObject(text as String) }.getOrNull() }
        .sortedBy { it.optLong(PLAYED) }
        .mapNotNull { wish -> CachedSongIndex.fromJson(wish)?.let { Wish(it, wish.optLong(WAITED), wish.optString(TIER).ifEmpty { null }) } }

    fun remove(context: Context, song: SongsModel) {
        resting.remove(song.spotifyTrackId)
        prefs(context).edit().remove(song.spotifyTrackId).apply()
    }

    fun clear(context: Context) {
        resting.clear()
        prefs(context).edit().clear().apply()
    }

    private const val WAITED = "waitedMs"
    private const val PLAYED = "playedAt"
    private const val FAILED = "failed"
    private const val TIER = "tier"

    private fun prefs(context: Context) = context.getSharedPreferences("spotishit_drive_wishes", Context.MODE_PRIVATE)
}
