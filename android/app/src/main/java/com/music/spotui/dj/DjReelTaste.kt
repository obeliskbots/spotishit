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
package com.music.spotui.dj

import android.content.Context
import com.music.spotui.preview.ReelItem
import com.music.spotui.preview.ReelTaste

/** A song the Previews feed can ask the catalogue's recommendations for. */
data class ReelSeed(val id: String, val title: String, val artist: String)

/**
 * The DJ's listening model as the Previews feed reads it: artist affinity and closeness in the
 * artist graph, familiar and turned-down tracks, style tags, the songs to seed the feed with, and
 * the candidate songs the DJ has already gathered. Only the model is used; nothing here speaks or
 * shows the DJ.
 */
class DjReelTaste private constructor(
    private val taste: DjTaste,
    private val engine: DjEngine,
    private val explicit: Boolean,
) : ReelTaste {

    override fun artistAffinity(artist: String): Double = taste.artistAffinity(DjTrack.leadOf(artist))

    override fun discovery(artist: String): Double = taste.discoveryScore(DjTrack.leadOf(artist))

    override fun knownArtist(artist: String): Boolean = taste.knownArtist(DjTrack.leadOf(artist))

    override fun banned(id: String): Boolean = taste.banned(id)

    override fun tags(id: String): List<String> = engine.featuresOf(id)?.tags.orEmpty()

    override fun explicitOk(): Boolean = explicit

    /** Songs the listener plays a lot lately, most played first. */
    fun repeatSeeds(count: Int): List<ReelSeed> = seeds(taste.topTracks(true, count))

    /** Long-time favourite songs, strongest first. */
    fun favouriteSeeds(count: Int): List<ReelSeed> = seeds(taste.topTracks(false, count))

    private fun seeds(stats: List<DjTaste.Stat>): List<ReelSeed> = stats.mapNotNull { s ->
        val track = taste.catalog?.get(s.key) ?: return@mapNotNull null
        if (!track.usable() || taste.banned(track.sid)) return@mapNotNull null
        ReelSeed(track.sid, track.title, track.artist)
    }

    /** Tracks in the listener's Liked Songs as the DJ last stored them. */
    fun likedIds(): Set<String> = HashSet(taste.liked)

    /** Style tags the listener favours, strongest first. */
    fun topTags(count: Int): List<String> = taste.topTags(count)

    /**
     * Songs the DJ gathered from recommendations, artists and playlists that the listener has not
     * played, best first: close to favourite artists in the artist graph and high in their source.
     */
    fun discoveries(count: Int): List<ReelItem> {
        val wanted = DjPlanner.SRC_RADIO or DjPlanner.SRC_ARTIST or DjPlanner.SRC_AI or DjPlanner.SRC_PLAYLIST
        return engine.pool.values.asSequence()
            .filter { (it.sources and wanted) != 0 }
            .map { it.track }
            .filter { it.usable() && !taste.familiar(it.sid) && !taste.banned(it.sid) && (explicit || !it.explicit) }
            .map { t ->
                val lead = t.lead()
                val c = engine.pool[t.sid]
                t to (0.4 * (c?.sourceRank ?: 0.0) + 0.6 * taste.discoveryScore(lead) + 0.3 * taste.artistAffinity(lead))
            }
            .sortedByDescending { it.second }
            .take(count)
            .map { (t, _) -> t.toItem() }
            .toList()
    }

    /** Recommendations the DJ stored for [id] in the last two weeks, or an empty list. */
    fun storedRadio(id: String): List<ReelItem> {
        val file = engine.store.file("radio_$id.tsv")
        if (!file.isFile || System.currentTimeMillis() - file.lastModified() > STORED_RADIO_MS) return emptyList()
        return DjStore.read(file).mapNotNull { DjTrack.parse(it) }.filter { it.usable() }.map { it.toItem() }
    }

    /** Records that the listener turned down the track [id] by [artist], as a thumbs down in the DJ's model. */
    fun turnDown(id: String, artist: String) {
        if (!DjTrack.valid(id)) return
        val thumb = DjThumb(System.currentTimeMillis(), id, artist, false)
        engine.thumbs.add(thumb)
        DjStore.append(engine.store.file("thumbs.tsv"), thumb.line())
    }

    private fun DjTrack.toItem() = ReelItem(sid, title, artist, album, cover, durMs, explicit)

    companion object {
        private const val STORED_RADIO_MS = 14L * 24 * 60 * 60 * 1000

        /**
         * Loads the DJ's listening model, waiting up to [timeoutMs]. Call it off the main thread.
         * Returns null when the model cannot be loaded in time.
         */
        @JvmStatic
        fun load(context: Context, timeoutMs: Long): DjReelTaste? {
            val app = context.applicationContext
            val engine = DjEngine.get(app)
            val taste = engine.tasteForPlaylist(timeoutMs) ?: return null
            val explicit = runCatching { DjSettings(app).explicitOk() }.getOrDefault(true)
            return DjReelTaste(taste, engine, explicit)
        }
    }
}
