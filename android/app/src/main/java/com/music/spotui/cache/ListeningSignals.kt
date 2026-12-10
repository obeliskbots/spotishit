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

import android.content.Context
import android.util.JsonWriter
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Decayed scores ("frecency"): a value that grows with each event and halves every half-life.
 * A score is stored with the time it was last brought up to date, so reading or adding to it
 * only needs that pair.
 */
internal object Decay {
    fun at(score: Double, scoredAtMs: Long, nowMs: Long, halfLifeMs: Long): Double {
        if (score == 0.0) return 0.0
        val elapsed = (nowMs - scoredAtMs).coerceAtLeast(0L)
        return score * Math.pow(0.5, elapsed.toDouble() / halfLifeMs.toDouble())
    }
}

/**
 * The listening history the playback cache learns from, kept on the device only.
 *
 * For every song it keeps how often and how recently it was played, finished or skipped, and how
 * often it was on screen; for every playlist, album, artist page or Liked Songs ("context") it
 * keeps how often it was opened and played from, and the order of its songs at the last visit.
 * [affinity] turns these into one number per song that estimates how likely the song is to be
 * played soon. The cache keeps high-affinity songs and removes low-affinity ones first, and the
 * predictive cache downloads the songs with the highest affinity ahead of time.
 *
 * Data is stored as JSON in the app's files directory (`cache-signals.json`), saved a few seconds
 * after it changes. All public methods are thread-safe.
 */
object ListeningSignals {

    private const val TAG = "PlaybackCache"
    private const val FILE_NAME = "cache-signals.json"

    private val DAY = TimeUnit.DAYS.toMillis(1)

    /** Half-life of play scores: a song played every week keeps a high score. */
    internal val PLAY_HALF_LIFE = 14 * DAY
    /** Half-life of on-screen sightings, which matter only for the next few days. */
    internal val SEEN_HALF_LIFE = 3 * DAY
    /** Half-life of context visits and plays. */
    internal val CONTEXT_HALF_LIFE = 10 * DAY

    private const val MAX_TRACKS = 8000
    private const val MAX_CONTEXTS = 400
    private const val MAX_CONTEXT_TRACKS = 600
    private const val MAX_TRACK_CONTEXTS = 6

    /** Per-song record. Scores are stored with the time they were last updated. */
    internal data class Track(
        var playScore: Double = 0.0,
        var playAt: Long = 0L,
        var seenScore: Double = 0.0,
        var seenAt: Long = 0L,
        var plays: Int = 0,
        var completes: Int = 0,
        var skips: Int = 0,
        var lastPlayed: Long = 0L,
        var lastSeen: Long = 0L,
        val contexts: ArrayList<String> = ArrayList(2),
        /** The song's metadata as last seen, so a predicted song can be matched after a restart. */
        var song: SongsModel? = null,
    )

    /** Per-context record. */
    internal data class Ctx(
        var visitScore: Double = 0.0,
        var visitAt: Long = 0L,
        var playScore: Double = 0.0,
        var playAt: Long = 0L,
        var lastVisit: Long = 0L,
        var lastPlay: Long = 0L,
        var tracks: List<String> = emptyList(),
    )

    private val lock = Any()
    private val tracks = HashMap<String, Track>()
    private val contexts = HashMap<String, Ctx>()
    private val lastContextOpened = ArrayDeque<String>()

    /** The context of the last played song and its position, for resuming predictions. */
    private var lastPlayContext: String? = null
    private var lastPlayTrack: String? = null

    private var file: File? = null
    private val loaded = AtomicBoolean(false)
    private val dirty = AtomicBoolean(false)
    private val saver = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "spotishit-cache-signals").apply { isDaemon = true }
    }

    /**
     * Precomputed affinity per song id for callers that must not take [lock], such as the cache
     * evictor, which runs while the media cache holds its own lock.
     */
    @Volatile
    private var affinitySnapshot: Map<String, Double> = emptyMap()
    @Volatile
    private var snapshotAt = 0L

    /** Loads the stored history. Safe to call more than once; later calls do nothing. */
    fun initialize(context: Context) {
        if (!loaded.compareAndSet(false, true)) return
        val app = context.applicationContext ?: context
        val target = File(app.filesDir, FILE_NAME)
        file = target
        runCatching { load(target) }.onFailure { Log.w(TAG, "listening history not loaded: ${it.message}") }
        refreshSnapshot(System.currentTimeMillis())
    }

    // ------------------------------------------------------------------------------------
    // Events
    // ------------------------------------------------------------------------------------

    /** Remembers the metadata of [songs] that have a Spotify track id. */
    fun remember(songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        var changed = false
        synchronized(lock) {
            for (song in songs) {
                val id = song.spotifyTrackId.takeIf { it.length == 22 } ?: continue
                val track = tracks.getOrPut(id) { Track() }
                val known = track.song
                if (known == null || known.title != song.title || known.url != song.url || (known.durationMs <= 0 && song.durationMs > 0)) {
                    track.song = song.copy(addedAt = null)
                    changed = true
                }
            }
        }
        if (changed) markDirty()
    }

    /** The remembered metadata of the song with Spotify id [trackId], or null. */
    fun song(trackId: String): SongsModel? = synchronized(lock) { tracks[trackId]?.song }

    /**
     * Records that the user opened [contextId] showing [trackIds] in screen order. The context
     * becomes the likely source of the next play of any of these songs.
     */
    fun noteContextOpened(contextId: String, trackIds: List<String>, nowMs: Long = System.currentTimeMillis()) {
        if (contextId.isBlank()) return
        val ids = trackIds.filter { it.isNotBlank() }.distinct().take(MAX_CONTEXT_TRACKS)
        synchronized(lock) {
            val ctx = contexts.getOrPut(contextId) { Ctx() }
            // Re-opening within ten minutes is the same visit (for example returning from Now Playing).
            if (nowMs - ctx.lastVisit > 10 * 60_000L) {
                ctx.visitScore = Decay.at(ctx.visitScore, ctx.visitAt, nowMs, CONTEXT_HALF_LIFE) + 1.0
                ctx.visitAt = nowMs
            }
            ctx.lastVisit = nowMs
            if (ids.isNotEmpty()) ctx.tracks = ids
            lastContextOpened.remove(contextId)
            lastContextOpened.addFirst(contextId)
            while (lastContextOpened.size > 8) lastContextOpened.removeLast()
            for (id in ids) {
                val track = tracks.getOrPut(id) { Track() }
                if (track.contexts.firstOrNull() != contextId) {
                    track.contexts.remove(contextId)
                    track.contexts.add(0, contextId)
                    while (track.contexts.size > MAX_TRACK_CONTEXTS) track.contexts.removeAt(track.contexts.size - 1)
                }
            }
            trimLocked(nowMs)
        }
        markDirty()
    }

    /** Records that [trackIds] were on screen. Repeated sightings within 10 minutes count once. */
    fun noteSeen(trackIds: List<String>, nowMs: Long = System.currentTimeMillis()) {
        if (trackIds.isEmpty()) return
        synchronized(lock) {
            for (id in trackIds) {
                if (id.isBlank()) continue
                val track = tracks.getOrPut(id) { Track() }
                if (nowMs - track.lastSeen < 10 * 60_000L) continue
                track.seenScore = Decay.at(track.seenScore, track.seenAt, nowMs, SEEN_HALF_LIFE) + 1.0
                track.seenAt = nowMs
                track.lastSeen = nowMs
            }
        }
        markDirty()
    }

    /** Records that [trackId] started playing, attributed to the most recent context holding it. */
    fun notePlayStarted(trackId: String, nowMs: Long = System.currentTimeMillis()) {
        if (trackId.isBlank()) return
        synchronized(lock) {
            val track = tracks.getOrPut(trackId) { Track() }
            track.playScore = Decay.at(track.playScore, track.playAt, nowMs, PLAY_HALF_LIFE) + START_WEIGHT
            track.playAt = nowMs
            track.plays++
            track.lastPlayed = nowMs
            val ctxId = lastContextOpened.firstOrNull { id -> contexts[id]?.tracks?.contains(trackId) == true }
                ?: track.contexts.firstOrNull()
            if (ctxId != null) {
                contexts[ctxId]?.let { ctx ->
                    ctx.playScore = Decay.at(ctx.playScore, ctx.playAt, nowMs, CONTEXT_HALF_LIFE) + 1.0
                    ctx.playAt = nowMs
                    ctx.lastPlay = nowMs
                }
            }
            lastPlayContext = ctxId
            lastPlayTrack = trackId
        }
        markDirty()
    }

    /**
     * Records how a play of [trackId] ended. A song played past 70 % or to within 30 seconds of
     * its end counts as finished; one left before 30 % and in its first 40 seconds counts as
     * skipped and lowers the song's score.
     */
    fun notePlayEnded(trackId: String, positionMs: Long, durationMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (trackId.isBlank() || durationMs <= 0L) return
        val ratio = positionMs.toDouble() / durationMs.toDouble()
        val finished = ratio >= 0.7 || durationMs - positionMs <= 30_000L
        val skipped = !finished && ratio < 0.3 && positionMs < 40_000L
        synchronized(lock) {
            val track = tracks[trackId] ?: return
            val current = Decay.at(track.playScore, track.playAt, nowMs, PLAY_HALF_LIFE)
            track.playScore = when {
                finished -> {
                    track.completes++
                    current + COMPLETE_WEIGHT
                }
                skipped -> {
                    track.skips++
                    (current - SKIP_PENALTY).coerceAtLeast(0.0)
                }
                else -> current + PARTIAL_WEIGHT
            }
            track.playAt = nowMs
        }
        markDirty()
    }

    // ------------------------------------------------------------------------------------
    // Scores
    // ------------------------------------------------------------------------------------

    private const val START_WEIGHT = 0.4
    private const val COMPLETE_WEIGHT = 1.0
    private const val PARTIAL_WEIGHT = 0.3
    private const val SKIP_PENALTY = 0.6

    /**
     * Estimated likelihood that [trackId] is played soon, as a non-negative score. Typical
     * values: 0 for a song never seen, below 0.5 for a song only scrolled past, 1 to 3 for songs
     * early in a playlist the user opens often, and above 5 for songs played every few days.
     */
    fun affinity(trackId: String, nowMs: Long = System.currentTimeMillis()): Double = synchronized(lock) {
        affinityLocked(trackId, nowMs)
    }

    /** [affinity] from a snapshot at most a minute old, without locking. For the cache evictor. */
    fun affinityFast(trackId: String): Double {
        val now = System.currentTimeMillis()
        if (now - snapshotAt > 60_000L) saver.execute { refreshSnapshot(System.currentTimeMillis()) }
        return affinitySnapshot[trackId] ?: 0.0
    }

    private fun affinityLocked(trackId: String, nowMs: Long): Double {
        val track = tracks[trackId] ?: return 0.0
        return AffinityModel.score(
            playScore = Decay.at(track.playScore, track.playAt, nowMs, PLAY_HALF_LIFE),
            seenScore = Decay.at(track.seenScore, track.seenAt, nowMs, SEEN_HALF_LIFE),
            sinceLastPlayMs = if (track.lastPlayed > 0L) nowMs - track.lastPlayed else -1L,
            plays = track.plays,
            skips = track.skips,
            contextWeight = track.contexts.maxOfOrNull { ctxId ->
                val ctx = contexts[ctxId] ?: return@maxOfOrNull 0.0
                val index = ctx.tracks.indexOf(trackId)
                contextWeightLocked(ctx, nowMs) * AffinityModel.positionFactor(index)
            } ?: 0.0,
        )
    }

    private fun contextWeightLocked(ctx: Ctx, nowMs: Long): Double =
        Decay.at(ctx.visitScore, ctx.visitAt, nowMs, CONTEXT_HALF_LIFE) * 0.6 +
            Decay.at(ctx.playScore, ctx.playAt, nowMs, CONTEXT_HALF_LIFE) * 0.4

    /** A context's weight: how often it is opened and played from, decayed over ten days. */
    fun contextWeight(contextId: String, nowMs: Long = System.currentTimeMillis()): Double = synchronized(lock) {
        contexts[contextId]?.let { contextWeightLocked(it, nowMs) } ?: 0.0
    }

    /** Number of distinct visits [contextId] has had recently, decayed. */
    fun contextVisits(contextId: String, nowMs: Long = System.currentTimeMillis()): Double = synchronized(lock) {
        contexts[contextId]?.let { Decay.at(it.visitScore, it.visitAt, nowMs, CONTEXT_HALF_LIFE) } ?: 0.0
    }

    /** Returns the most-used playlists with at least two recent visits. */
    fun frequentPlaylists(nowMs: Long = System.currentTimeMillis()): List<String> = synchronized(lock) {
        contexts.entries.asSequence()
            .filter { (id, ctx) -> id.startsWith("playlist:") && Decay.at(ctx.visitScore, ctx.visitAt, nowMs, CONTEXT_HALF_LIFE) > 1.0 }
            .sortedByDescending { contextWeightLocked(it.value, nowMs) }
            .take(3)
            .map { it.key.removePrefix("playlist:") }
            .toList()
    }

    /** A song id and its predicted likelihood of being played soon. */
    data class Prediction(val trackId: String, val score: Double, val reason: String)

    /**
     * Songs the user is likely to play when they next open the app, highest score first:
     * the songs after the last one played in its context, the first songs of the contexts the
     * user opens most, and the songs with the highest play scores.
     */
    fun predictions(limit: Int, nowMs: Long = System.currentTimeMillis()): List<Prediction> = synchronized(lock) {
        val out = LinkedHashMap<String, Prediction>()
        fun offer(id: String, score: Double, reason: String) {
            if (score <= 0.0) return
            val existing = out[id]
            if (existing == null || existing.score < score) out[id] = Prediction(id, score, reason)
        }
        // Continuation of the last listening session.
        val lastCtx = lastPlayContext?.let { contexts[it] }
        val lastTrack = lastPlayTrack
        if (lastCtx != null && lastTrack != null) {
            val index = lastCtx.tracks.indexOf(lastTrack)
            if (index >= 0) {
                lastCtx.tracks.drop(index + 1).take(8).forEachIndexed { offset, id ->
                    offer(id, 6.0 / (1 + offset) + affinityLocked(id, nowMs), "continue")
                }
            }
        }
        // First songs of the contexts with the highest weight.
        contexts.entries
            .map { it to contextWeightLocked(it.value, nowMs) }
            .filter { it.second > 0.2 }
            .sortedByDescending { it.second }
            .take(6)
            .forEach { (entry, weight) ->
                entry.value.tracks.take(12).forEachIndexed { index, id ->
                    offer(id, weight * AffinityModel.positionFactor(index) + affinityLocked(id, nowMs) * 0.5, "context")
                }
            }
        // Songs with the highest play scores.
        tracks.entries
            .map { it.key to affinityLocked(it.key, nowMs) }
            .filter { it.second > 0.5 }
            .sortedByDescending { it.second }
            .take(limit)
            .forEach { (id, score) -> offer(id, score, "favorite") }
        out.values.sortedByDescending { it.score }.take(limit)
    }

    /** Clears the whole history. Used by "Clear playback cache" with the history option. */
    fun clear() {
        synchronized(lock) {
            tracks.clear()
            contexts.clear()
            lastContextOpened.clear()
            lastPlayContext = null
            lastPlayTrack = null
        }
        affinitySnapshot = emptyMap()
        markDirty()
    }

    /** Number of songs and contexts known, for Settings. */
    fun size(): Pair<Int, Int> = synchronized(lock) { tracks.size to contexts.size }

    // ------------------------------------------------------------------------------------
    // Storage
    // ------------------------------------------------------------------------------------

    private fun refreshSnapshot(nowMs: Long) {
        val snapshot = synchronized(lock) {
            val map = HashMap<String, Double>(tracks.size + (tracks.size / 3) + 16)
            for (id in tracks.keys) {
                val value = affinityLocked(id, nowMs)
                if (value > 0.0) map[id] = value
            }
            map
        }
        affinitySnapshot = snapshot
        snapshotAt = nowMs
    }

    /** Removes the least relevant songs and contexts once the history grows past its limits. */
    private fun trimLocked(nowMs: Long) {
        if (contexts.size > MAX_CONTEXTS) {
            val drop = contexts.entries.sortedBy { contextWeightLocked(it.value, nowMs) }
                .take(contexts.size - MAX_CONTEXTS).map { it.key }
            drop.forEach { contexts.remove(it) }
        }
        if (tracks.size > MAX_TRACKS) {
            val drop = tracks.keys.sortedBy { affinityLocked(it, nowMs) }.take(tracks.size - MAX_TRACKS)
            drop.forEach { tracks.remove(it) }
        }
    }

    /**
     * Delay before changed signals are written. The history file holds every remembered song, so
     * changes made while scrolling are collected into one write instead of one every few seconds.
     */
    private const val SAVE_DELAY_SECONDS = 20L

    private fun markDirty() {
        if (!dirty.compareAndSet(false, true)) return
        runCatching {
            saver.schedule({
                dirty.set(false)
                refreshSnapshot(System.currentTimeMillis())
                runCatching { save() }.onFailure { Log.w(TAG, "listening history not saved: ${it.message}") }
            }, SAVE_DELAY_SECONDS, TimeUnit.SECONDS)
        }.onFailure { dirty.set(false) }
    }

    private fun save() {
        val target = file ?: return
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        val savedTracks: Map<String, Track>
        val savedContexts: Map<String, Ctx>
        val recentContexts: List<String>
        val savedLastContext: String?
        val savedLastTrack: String?
        synchronized(lock) {
            savedTracks = tracks.mapValues { (_, track) -> track.copy(contexts = ArrayList(track.contexts)) }
            savedContexts = contexts.mapValues { (_, context) -> context.copy() }
            recentContexts = lastContextOpened.toList()
            savedLastContext = lastPlayContext
            savedLastTrack = lastPlayTrack
        }
        JsonWriter(BufferedWriter(OutputStreamWriter(FileOutputStream(tmp), Charsets.UTF_8), 16 * 1024)).use { writer ->
            writer.beginObject()
            writer.name("v").value(1)
            writer.name("tracks").beginArray()
            for ((id, t) in savedTracks) {
                writer.beginObject()
                writer.name("i").value(id)
                writer.name("ps").value(finiteDouble(t.playScore))
                writer.name("pa").value(t.playAt)
                writer.name("ss").value(finiteDouble(t.seenScore))
                writer.name("sa").value(t.seenAt)
                writer.name("n").value(t.plays.toLong())
                writer.name("c").value(t.completes.toLong())
                writer.name("k").value(t.skips.toLong())
                writer.name("lp").value(t.lastPlayed)
                writer.name("ls").value(t.lastSeen)
                writer.name("x").beginArray()
                for (ctxId in t.contexts) writer.value(ctxId)
                writer.endArray()
                t.song?.let { song ->
                    writer.name("m")
                    writeSongJson(writer, song)
                }
                writer.endObject()
            }
            writer.endArray()
            writer.name("contexts").beginArray()
            for ((id, c) in savedContexts) {
                writer.beginObject()
                writer.name("i").value(id)
                writer.name("vs").value(finiteDouble(c.visitScore))
                writer.name("va").value(c.visitAt)
                writer.name("ps").value(finiteDouble(c.playScore))
                writer.name("pa").value(c.playAt)
                writer.name("lv").value(c.lastVisit)
                writer.name("lp").value(c.lastPlay)
                writer.name("t").beginArray()
                for (trackId in c.tracks) writer.value(trackId)
                writer.endArray()
                writer.endObject()
            }
            writer.endArray()
            writer.name("recent").beginArray()
            for (recentCtx in recentContexts) writer.value(recentCtx)
            writer.endArray()
            savedLastContext?.let { writer.name("lastCtx").value(it) }
            savedLastTrack?.let { writer.name("lastTrack").value(it) }
            writer.endObject()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun finiteDouble(value: Double): Double = if (value.isFinite()) value else 0.0

    private fun writeSongJson(writer: JsonWriter, song: SongsModel) {
        writer.beginObject()
        writer.name("id").value(song.id.toLong())
        writer.name("t").value(song.title)
        writer.name("al").value(song.album)
        writer.name("a").value(song.singer)
        writer.name("c").value(song.coverUri)
        writer.name("u").value(song.url)
        writer.name("e").value(song.explicit)
        writer.name("d").value(song.durationMs)
        writer.endObject()
    }

    private fun songFromJson(spotifyId: String, o: JSONObject): SongsModel? {
        val url = o.optString("u").takeIf { it.isNotBlank() } ?: return null
        return SongsModel(
            id = o.optInt("id", -1),
            title = o.optString("t"),
            album = o.optString("al"),
            singer = o.optString("a"),
            coverUri = o.optString("c"),
            url = url,
            spotifyTrackId = spotifyId,
            explicit = o.optBoolean("e", false),
            durationMs = o.optInt("d", 0),
        )
    }

    private fun load(target: File) {
        if (!target.isFile) return
        val root = JSONObject(target.readText())
        synchronized(lock) {
            root.optJSONArray("tracks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("i").takeIf { it.isNotBlank() } ?: continue
                    val ctxs = ArrayList<String>()
                    o.optJSONArray("x")?.let { x -> for (j in 0 until x.length()) x.optString(j).takeIf { it.isNotBlank() }?.let(ctxs::add) }
                    tracks[id] = Track(
                        playScore = o.optDouble("ps", 0.0), playAt = o.optLong("pa"),
                        seenScore = o.optDouble("ss", 0.0), seenAt = o.optLong("sa"),
                        plays = o.optInt("n"), completes = o.optInt("c"), skips = o.optInt("k"),
                        lastPlayed = o.optLong("lp"), lastSeen = o.optLong("ls"),
                        contexts = ctxs,
                        song = o.optJSONObject("m")?.let { songFromJson(id, it) },
                    )
                }
            }
            root.optJSONArray("contexts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("i").takeIf { it.isNotBlank() } ?: continue
                    val ids = ArrayList<String>()
                    o.optJSONArray("t")?.let { t -> for (j in 0 until t.length()) t.optString(j).takeIf { it.isNotBlank() }?.let(ids::add) }
                    contexts[id] = Ctx(
                        visitScore = o.optDouble("vs", 0.0), visitAt = o.optLong("va"),
                        playScore = o.optDouble("ps", 0.0), playAt = o.optLong("pa"),
                        lastVisit = o.optLong("lv"), lastPlay = o.optLong("lp"),
                        tracks = ids,
                    )
                }
            }
            root.optJSONArray("recent")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(lastContextOpened::addLast)
            }
            lastPlayContext = root.optString("lastCtx").takeIf { it.isNotBlank() }
            lastPlayTrack = root.optString("lastTrack").takeIf { it.isNotBlank() }
        }
        Log.i(TAG, "listening history loaded: ${tracks.size} songs, ${contexts.size} contexts")
    }
}

/**
 * The scoring formula behind [ListeningSignals.affinity], kept separate so it can be tested
 * without Android.
 */
internal object AffinityModel {

    /**
     * Songs early in a list are opened and played more often; a song's weight within a context
     * falls from 1 at the top to about 0.3 at position 50.
     */
    fun positionFactor(index: Int): Double = if (index < 0) 0.35 else 1.0 / (1.0 + index / 25.0)

    /**
     * Combines the signals into one score:
     *  - the decayed play score (plays, finishes and skips),
     *  - 0.6 × the weight of the strongest context holding the song,
     *  - 0.15 × the decayed on-screen score,
     *  - a recency bonus of up to 1.5 that fades over a week after the last play,
     * then scales the sum down by up to 60 % for songs that are usually skipped.
     */
    fun score(
        playScore: Double,
        seenScore: Double,
        sinceLastPlayMs: Long,
        plays: Int,
        skips: Int,
        contextWeight: Double,
    ): Double {
        val recency = if (sinceLastPlayMs >= 0L) {
            1.5 * Math.exp(-sinceLastPlayMs.toDouble() / TimeUnit.DAYS.toMillis(7).toDouble())
        } else {
            0.0
        }
        val skipRatio = if (plays > 0) (skips.toDouble() / plays.toDouble()).coerceIn(0.0, 1.0) else 0.0
        val sum = playScore + 0.6 * contextWeight + 0.15 * seenScore + recency
        return (sum * (1.0 - 0.6 * skipRatio)).coerceAtLeast(0.0)
    }
}
