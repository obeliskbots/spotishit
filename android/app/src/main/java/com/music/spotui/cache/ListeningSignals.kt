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
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import com.music.spotui.data.ChangeList
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.threads.Workers
import java.io.BufferedReader
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
 * Data is stored in the app's files directory (`cache-signals.bin`, see [StoredSignals]), saved a few
 * seconds after it changes. The file holds every remembered song, so a play, which changes one of
 * them, is added to a [ChangeList] beside it. All public methods are thread-safe.
 */
object ListeningSignals {

    private const val TAG = "PlaybackCache"
    private const val FILE_NAME = "cache-signals.bin"
    /** The file of versions that stored the history as JSON. It is read once and then replaced. */
    private const val JSON_FILE_NAME = "cache-signals.json"

    private val DAY = TimeUnit.DAYS.toMillis(1)

    /** Half-life of play scores: a song played every week keeps a high score. */
    internal val PLAY_HALF_LIFE = 14 * DAY
    /** Half-life of on-screen sightings, which matter only for the next few days. */
    internal val SEEN_HALF_LIFE = 3 * DAY
    /** Half-life of context visits and plays. */
    internal val CONTEXT_HALF_LIFE = 10 * DAY

    private const val MAX_TRACKS = 8000
    /** Songs are trimmed back to [MAX_TRACKS] only once this many are known, so trimming is rare. */
    private const val TRIM_TRACKS_AT = MAX_TRACKS + MAX_TRACKS / 10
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
        var contexts: List<String> = emptyList(),
        /** The song's metadata as last seen, so a predicted song can be matched after a restart. */
        var song: KeptSong? = null,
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
    private val started = AtomicBoolean(false)
    private val dirty = AtomicBoolean(false)

    /** Changes of single songs since the history was written, as lines of its [ChangeList]. Under [lock]. */
    private val changes = ArrayList<String>()
    private val changesDue = AtomicBoolean(false)

    /** True while the history is written: whether the file will hold a change that comes now is not known. Under [lock]. */
    private var writing = false

    /** The changes stored beside the history file. Used under [ioLock]. */
    private var changeList: ChangeList? = null

    /**
     * True while the stored history still has to be read into memory: from process start until
     * it was read (or found absent or damaged), and again after a read error. Every write reads
     * it first (see [save]), so neither an early write nor a passing storage error replaces the
     * stored history. [clear] sets it to false, because the stored history is then meant to go.
     * Changed under [lock] or [ioLock].
     */
    @Volatile
    private var loadPending = true

    /** Serialises every read and write of the history file, so a write never runs while it is read. */
    private val ioLock = Any()

    /** Changes each time the history is cleared; see [historyEpoch]. */
    private val epoch = AtomicLong()

    /** Opens the stored history for reading; tests replace it to cause read errors. */
    @Volatile
    internal var openForRead: (File) -> java.io.InputStream = { target -> java.nio.file.Files.newInputStream(target.toPath()) }

    /** Runs after the songs were written to the temporary file; tests use it to stop a write part-way. */
    @Volatile
    internal var afterTracksWritten: (() -> Unit)? = null
    private val saver = Workers.timer("spotishit-cache-signals")

    /**
     * Precomputed affinity per song id for callers that must not take [lock], such as the cache
     * evictor, which runs while the media cache holds its own lock.
     */
    @Volatile
    private var affinitySnapshot: Map<String, Double> = emptyMap()
    @Volatile
    private var snapshotAt = 0L
    /** Set while a snapshot refresh is queued, so many stale reads queue only one. */
    private val refreshQueued = AtomicBoolean(false)
    /** Number of snapshot refreshes run in this process, for diagnostics and tests. */
    internal val snapshotRefreshes = AtomicInteger()

    /** Loads the stored history. Safe to call more than once; later calls do nothing. */
    fun initialize(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext ?: context
        val target = File(app.filesDir, FILE_NAME)
        // The file is named and read under the I/O lock, so a write cannot start in between.
        synchronized(ioLock) {
            file = target
            readStored(target)
        }
    }

    /**
     * A count that changes each time the history is cleared. Work that was scheduled before a
     * clear compares it to tell whether its events still belong to the current history.
     */
    fun historyEpoch(): Long = epoch.get()

    /**
     * Reads the stored history into memory while it is still pending (see [loadPending]).
     * Returns true when nothing was pending, or the file was read, was absent or was damaged (a
     * damaged file is set aside as `.corrupt` and the history starts empty), and false after a
     * read or access error, in which case [loadPending] stays set. A [clear] while the file is
     * read wins: the read entries are not added (see [load]).
     */
    private fun readStored(target: File): Boolean = synchronized(ioLock) { readStoredLocked(target) }

    /** The part of [readStored] that runs under [ioLock]. */
    private fun readStoredLocked(target: File): Boolean {
        val startEpoch: Long
        synchronized(lock) {
            if (!loadPending) return true
            startEpoch = epoch.get()
        }
        return try {
            load(target, startEpoch)
            loadPending = false
            refreshSnapshot(System.currentTimeMillis())
            true
        } catch (damaged: DamagedHistory) {
            Log.w(TAG, "listening history damaged, set aside: ${damaged.message}")
            setAside(damaged.file)
            loadPending = false
            true
        } catch (error: IOException) {
            Log.w(TAG, "listening history not read: ${error.message}")
            false
        } catch (denied: SecurityException) {
            Log.w(TAG, "listening history not readable: ${denied.message}")
            false
        }
    }

    private fun setAside(target: File) {
        val aside = File(target.path + ".corrupt")
        runCatching {
            java.nio.file.Files.move(
                target.toPath(),
                aside.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }.onFailure { Log.w(TAG, "damaged listening history not moved: ${it.message}") }
    }

    /** A history file whose content cannot be parsed. */
    private class DamagedHistory(val file: File, message: String?, cause: Throwable? = null) : Exception(message, cause)

    // ------------------------------------------------------------------------------------
    // Events
    // ------------------------------------------------------------------------------------

    /** Remembers the metadata of [songs] that have a Spotify track id. */
    fun remember(songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        val single: Boolean
        synchronized(lock) {
            val changed = rememberLocked(songs)
            if (changed.isEmpty()) return
            trimTracksIfNeededLocked(System.currentTimeMillis())
            // The songs of a queue come one at a time, those of a list that is scrolled by the dozen.
            single = changed.size <= FEW_SONGS && noteChangesLocked(
                changed.map { (id, song) -> "$REMEMBERED $id ${Base64.getEncoder().encodeToString(song.bytes)}" },
            )
        }
        if (single) markChanged() else markDirty()
    }

    /** Stores the metadata of [songs] without trimming; returns the ones that changed. */
    private fun rememberLocked(songs: List<SongsModel>): List<Pair<String, KeptSong>> {
        val changed = ArrayList<Pair<String, KeptSong>>()
        for (song in songs) {
            val id = song.spotifyTrackId.takeIf { it.length == 22 } ?: continue
            val track = tracks.getOrPut(id) { Track() }
            // A song without an address cannot be played, so it is not kept.
            if (song.url.isBlank() || track.song?.covers(song) == true) continue
            val kept = KeptSong(song)
            track.song = kept
            changed += id to kept
        }
        return changed
    }

    /**
     * Remembers the metadata of [songs] and records that [contextId] was opened showing them,
     * as one change. The history is trimmed only after the visit has been recorded, so songs
     * that the visit makes relevant keep their metadata. Returns the context's visit score
     * from before this visit (see [contextVisits]).
     */
    fun rememberContextOpened(contextId: String, songs: List<SongsModel>, nowMs: Long = System.currentTimeMillis()): Double {
        val ids = songs.mapNotNull { it.spotifyTrackId.takeIf { id -> id.length == 22 } }
        val before: Double
        var changed: Boolean
        synchronized(lock) {
            before = contexts[contextId]?.let { Decay.at(it.visitScore, it.visitAt, nowMs, CONTEXT_HALF_LIFE) } ?: 0.0
            changed = rememberLocked(songs).isNotEmpty()
            if (contextId.isNotBlank()) {
                noteContextLocked(contextId, ids, nowMs)
                changed = true
            }
            if (changed) trimLocked(nowMs)
        }
        if (changed) markDirty()
        return before
    }

    /** The remembered metadata of the song with Spotify id [trackId], or null. */
    fun song(trackId: String): SongsModel? = synchronized(lock) { tracks[trackId]?.song }?.song(trackId)

    /** Records a visit of [contextId] showing [trackIds], without trimming. */
    private fun noteContextLocked(contextId: String, trackIds: List<String>, nowMs: Long) {
        val ids = trackIds.filter { it.isNotBlank() }.distinct().take(MAX_CONTEXT_TRACKS)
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
                track.contexts = (listOf(contextId) + (track.contexts - contextId)).take(MAX_TRACK_CONTEXTS)
            }
        }
    }

    /** Records that [trackIds] were on screen. Repeated sightings within 10 minutes count once. */
    fun noteSeen(trackIds: List<String>, nowMs: Long = System.currentTimeMillis()) {
        if (trackIds.isEmpty()) return
        var changed = false
        synchronized(lock) {
            for (id in trackIds) {
                if (id.isBlank()) continue
                val track = tracks.getOrPut(id) { Track() }
                if (nowMs - track.lastSeen < 10 * 60_000L) continue
                track.seenScore = Decay.at(track.seenScore, track.seenAt, nowMs, SEEN_HALF_LIFE) + 1.0
                track.seenAt = nowMs
                track.lastSeen = nowMs
                changed = true
            }
            if (changed) trimTracksIfNeededLocked(nowMs)
        }
        // Sightings within the last ten minutes change nothing and need no save.
        if (changed) markDirty()
    }

    /** Records that [trackId] started playing, attributed to the most recent context holding it. */
    fun notePlayStarted(trackId: String, nowMs: Long = System.currentTimeMillis()) {
        if (trackId.isBlank()) return
        val single = synchronized(lock) {
            playStartedLocked(trackId, nowMs)
            trimTracksIfNeededLocked(nowMs)
            noteChangesLocked(listOf("$STARTED $trackId $nowMs"))
        }
        if (single) markChanged() else markDirty()
    }

    private fun playStartedLocked(trackId: String, nowMs: Long) {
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

    /**
     * Records how a play of [trackId] ended. A song played past 70 % or to within 30 seconds of
     * its end counts as finished; one left before 30 % and in its first 40 seconds counts as
     * skipped and lowers the song's score.
     */
    fun notePlayEnded(trackId: String, positionMs: Long, durationMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (trackId.isBlank() || durationMs <= 0L) return
        val single = synchronized(lock) {
            if (!playEndedLocked(trackId, positionMs, durationMs, nowMs)) return
            noteChangesLocked(listOf("$ENDED $trackId $positionMs $durationMs $nowMs"))
        }
        if (single) markChanged() else markDirty()
    }

    /** Returns false when the song is not known. */
    private fun playEndedLocked(trackId: String, positionMs: Long, durationMs: Long, nowMs: Long): Boolean {
        val track = tracks[trackId] ?: return false
        val ratio = positionMs.toDouble() / durationMs.toDouble()
        val finished = ratio >= 0.7 || durationMs - positionMs <= 30_000L
        val skipped = !finished && ratio < 0.3 && positionMs < 40_000L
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
        return true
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

    /** When [trackId] was played last, or 0. */
    fun lastPlayed(trackId: String): Long = synchronized(lock) { tracks[trackId]?.lastPlayed ?: 0L }

    /** The history of the songs that were played, without those only seen, as the stored file holds it. */
    internal fun played(): ByteArray {
        val played = synchronized(lock) {
            StoredSignals(
                tracks = tracks.filterValues { it.plays > 0 }.mapValues { (_, track) -> track.copy(contexts = emptyList()) },
                contexts = emptyMap(),
                recent = emptyList(),
                lastContext = null,
                lastTrack = lastPlayTrack,
            )
        }
        return java.io.ByteArrayOutputStream().also { played.write(it) {} }.toByteArray()
    }

    /** [affinity] from a snapshot at most a minute old, without locking. For the cache evictor. */
    fun affinityFast(trackId: String): Double {
        val now = System.currentTimeMillis()
        // The evictor reads every cached song in one pass; a stale snapshot queues one refresh,
        // not one per song.
        if (now - snapshotAt > 60_000L && refreshQueued.compareAndSet(false, true)) {
            runCatching {
                saver.execute {
                    refreshQueued.set(false)
                    if (System.currentTimeMillis() - snapshotAt > 60_000L) refreshSnapshot(System.currentTimeMillis())
                }
            }.onFailure { refreshQueued.set(false) }
        }
        return affinitySnapshot[trackId] ?: 0.0
    }

    private fun affinityLocked(trackId: String, nowMs: Long): Double {
        val track = tracks[trackId] ?: return 0.0
        return scoreLocked(
            track,
            nowMs,
            track.contexts.maxOfOrNull { ctxId ->
                val ctx = contexts[ctxId] ?: return@maxOfOrNull 0.0
                val index = ctx.tracks.indexOf(trackId)
                contextWeightLocked(ctx, nowMs) * AffinityModel.positionFactor(index)
            } ?: 0.0,
        )
    }

    private fun scoreLocked(track: Track, nowMs: Long, contextWeight: Double): Double = AffinityModel.score(
        playScore = Decay.at(track.playScore, track.playAt, nowMs, PLAY_HALF_LIFE),
        seenScore = Decay.at(track.seenScore, track.seenAt, nowMs, SEEN_HALF_LIFE),
        sinceLastPlayMs = if (track.lastPlayed > 0L) nowMs - track.lastPlayed else -1L,
        plays = track.plays,
        skips = track.skips,
        contextWeight = contextWeight,
    )

    /** Where a song was found in the contexts it lists, while [scoresLocked] runs. */
    private class Placement {
        var best = 0.0
        var mask = 0
    }

    /**
     * The affinity of every known song at [nowMs], equal to [affinityLocked] for each song, with
     * songs scoring zero left out. It walks each context's song list once instead of searching
     * every list a song belongs to for every song.
     */
    internal fun scoresLocked(nowMs: Long): HashMap<String, Double> {
        val weights = HashMap<String, Double>(contexts.size * 2 + 16)
        for ((id, ctx) in contexts) weights[id] = contextWeightLocked(ctx, nowMs)
        val placements = HashMap<String, Placement>(tracks.size + tracks.size / 3 + 16)
        for ((ctxId, ctx) in contexts) {
            val weight = weights.getValue(ctxId)
            var index = 0
            for (trackId in ctx.tracks) {
                val position = index++
                val track = tracks[trackId] ?: continue
                val slot = track.contexts.indexOf(ctxId)
                if (slot < 0 || slot >= 31) continue
                val placement = placements.getOrPut(trackId) { Placement() }
                val bit = 1 shl slot
                // Only the first occurrence counts, as with indexOf.
                if (placement.mask and bit != 0) continue
                placement.mask = placement.mask or bit
                placement.best = maxOf(placement.best, weight * AffinityModel.positionFactor(position))
            }
        }
        val out = HashMap<String, Double>(tracks.size + tracks.size / 3 + 16)
        for ((id, track) in tracks) {
            val value = if (track.contexts.size >= 31) {
                affinityLocked(id, nowMs)
            } else {
                val placement = placements[id]
                var contextWeight = placement?.best ?: 0.0
                for (ctxId in track.contexts) {
                    val weight = weights[ctxId] ?: continue
                    val first = track.contexts.indexOf(ctxId)
                    val listed = placement != null && placement.mask and (1 shl first) != 0
                    if (!listed) contextWeight = maxOf(contextWeight, weight * AffinityModel.positionFactor(-1))
                }
                scoreLocked(track, nowMs, contextWeight)
            }
            if (value > 0.0) out[id] = value
        }
        return out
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

    /** Returns the [count] most-used playlists with at least two recent visits. */
    fun frequentPlaylists(nowMs: Long = System.currentTimeMillis(), count: Int = 3): List<String> = synchronized(lock) {
        contexts.entries.asSequence()
            .filter { (id, ctx) -> id.startsWith("playlist:") && Decay.at(ctx.visitScore, ctx.visitAt, nowMs, CONTEXT_HALF_LIFE) > 1.0 }
            .sortedByDescending { contextWeightLocked(it.value, nowMs) }
            .take(count)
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
        val scores = scoresLocked(nowMs)
        fun affinityOf(id: String): Double = scores[id] ?: 0.0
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
                    offer(id, 6.0 / (1 + offset) + affinityOf(id), "continue")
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
                    offer(id, weight * AffinityModel.positionFactor(index) + affinityOf(id) * 0.5, "context")
                }
            }
        // Songs with the highest play scores.
        scores.entries
            .map { it.key to it.value }
            .filter { it.second > 0.5 }
            .sortedByDescending { it.second }
            .take(limit)
            .forEach { (id, score) -> offer(id, score, "favorite") }
        out.values.sortedByDescending { it.score }.take(limit)
    }

    /** Clears the whole history. Used by "Clear playback cache" with the history option. */
    fun clear() {
        synchronized(lock) {
            // The stored history is meant to go, so an unread file no longer needs to be kept,
            // and a read in progress does not add its entries (see [readStored]).
            loadPending = false
            epoch.incrementAndGet()
            changes.clear()
            tracks.clear()
            contexts.clear()
            lastContextOpened.clear()
            lastPlayContext = null
            lastPlayTrack = null
            // Inside the lock, so a refresh that computed scores before the clear cannot
            // publish them afterwards (see [refreshSnapshot]).
            affinitySnapshot = emptyMap()
            snapshotAt = 0L
        }
        markDirty()
    }

    /** Number of songs and contexts known, for Settings. */
    fun size(): Pair<Int, Int> = synchronized(lock) { tracks.size to contexts.size }

    // ------------------------------------------------------------------------------------
    // Storage
    // ------------------------------------------------------------------------------------

    private fun refreshSnapshot(nowMs: Long) {
        // The scores and the time they were computed for are published under the same lock as
        // the calculation, so a [clear] in between cannot be undone by older scores.
        synchronized(lock) {
            affinitySnapshot = scoresLocked(nowMs)
            snapshotAt = nowMs
        }
        snapshotRefreshes.incrementAndGet()
    }

    /** Removes the least relevant songs and contexts once the history grows past its limits. */
    private fun trimLocked(nowMs: Long) {
        if (contexts.size > MAX_CONTEXTS) {
            val drop = contexts.entries.sortedBy { contextWeightLocked(it.value, nowMs) }
                .take(contexts.size - MAX_CONTEXTS).map { it.key }
            drop.forEach { contexts.remove(it) }
        }
        trimTracksIfNeededLocked(nowMs)
    }

    /**
     * Once more than [TRIM_TRACKS_AT] songs are known, removes the lowest-affinity songs until
     * [MAX_TRACKS] remain. Every event that can add a song calls this, so the history stays
     * bounded however it grows; the margin keeps the sort from running on every new song.
     */
    private fun trimTracksIfNeededLocked(nowMs: Long) {
        if (tracks.size <= TRIM_TRACKS_AT) return
        val scores = scoresLocked(nowMs)
        val drop = tracks.keys.sortedBy { scores[it] ?: 0.0 }.take(tracks.size - MAX_TRACKS)
        drop.forEach { tracks.remove(it) }
    }

    /**
     * Delay before changed signals are written. The history file holds every remembered song, so
     * changes made while scrolling are collected into one write instead of one every few seconds.
     */
    private const val SAVE_DELAY_SECONDS = 20L

    /** Writes that fail are tried again this many times in total, with a growing delay. */
    private const val SAVE_ATTEMPTS = 3

    /** The most new songs at once that are stored as single changes. */
    private const val FEW_SONGS = 8

    /** The first word of a line of the [ChangeList]: a song that started, one that ended, or its details. */
    private const val STARTED = "s"
    private const val ENDED = "e"
    private const val REMEMBERED = "m"

    private fun markDirty() {
        if (!dirty.compareAndSet(false, true)) return
        scheduleSave(SAVE_DELAY_SECONDS, attempt = 0)
    }

    /** Keeps [lines] for [storeChanges]. Returns false when the whole history has to be written instead. */
    private fun noteChangesLocked(lines: List<String>): Boolean {
        if (writing || loadPending) return false
        changes += lines
        return true
    }

    /** As [markDirty], for changes that [noteChangesLocked] keeps. */
    private fun markChanged() {
        // A write of the whole history that is due stores them too.
        if (dirty.get() || !changesDue.compareAndSet(false, true)) return
        runCatching { saver.schedule(::storeChanges, SAVE_DELAY_SECONDS, TimeUnit.SECONDS) }.onFailure { changesDue.set(false) }
    }

    /** Adds the kept changes to the list beside the history, or has the history written when that is not possible. */
    private fun storeChanges() {
        changesDue.set(false)
        if (dirty.get()) return
        refreshSnapshot(System.currentTimeMillis())
        val stored = synchronized(ioLock) { file?.let { storeChangesLocked(it) } ?: true }
        if (!stored && dirty.compareAndSet(false, true)) scheduleSave(0L, attempt = 0)
    }

    /** The part of [storeChanges] that runs under [ioLock]; false when the changes could not be added to the list of [target]. */
    private fun storeChangesLocked(target: File): Boolean {
        val lines = synchronized(lock) { changes.toList() }
        if (lines.isEmpty()) return true
        if (!changesOf(target).add(lines)) return false
        synchronized(lock) { changes.subList(0, minOf(lines.size, changes.size)).clear() }
        return true
    }

    private fun changesOf(target: File): ChangeList =
        changeList?.takeIf { it.file == target } ?: ChangeList(target).also { changeList = it }

    /** Applies a line of the [ChangeList] to the history it was read with. */
    private fun applyLocked(line: String) {
        val parts = line.split(' ')
        runCatching {
            when (parts[0]) {
                STARTED -> playStartedLocked(parts[1], parts[2].toLong())
                ENDED -> playEndedLocked(parts[1], parts[2].toLong(), parts[3].toLong(), parts[4].toLong())
                REMEMBERED -> tracks.getOrPut(parts[1]) { Track() }.song = KeptSong(Base64.getDecoder().decode(parts[2]))
            }
        }.onFailure { Log.w(TAG, "a stored change was left out: ${it.message}") }
    }

    private fun scheduleSave(delaySeconds: Long, attempt: Int) {
        runCatching {
            saver.schedule({
                dirty.set(false)
                refreshSnapshot(System.currentTimeMillis())
                runCatching { save() }.onFailure {
                    Log.w(TAG, "listening history not saved (attempt ${attempt + 1} of $SAVE_ATTEMPTS): ${it.message}")
                    // The history stays in memory; it is written again later, unless a newer
                    // change has already scheduled a write.
                    if (attempt + 1 < SAVE_ATTEMPTS && dirty.compareAndSet(false, true)) {
                        scheduleSave(SAVE_DELAY_SECONDS shl (attempt + 1), attempt + 1)
                    }
                }
            }, delaySeconds, TimeUnit.SECONDS)
        }.onFailure { dirty.set(false) }
    }

    private fun save(target: File? = file) {
        if (target == null) return
        synchronized(ioLock) { saveLocked(target) }
    }

    /** The part of [save] that runs under [ioLock]. */
    private fun saveLocked(target: File) {
        // A history that was not read yet, or could not be read, is read first and merged, so
        // this write does not replace it with only the songs recorded since start-up.
        if (!readStored(target)) {
            throw IOException("stored listening history could not be read; it is kept as it is")
        }
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        val held: Int
        val history = synchronized(lock) {
            writing = true
            held = changes.size
            StoredSignals(
                tracks = tracks,
                contexts = contexts.mapValues { (_, context) -> context.copy() },
                recent = lastContextOpened.toList(),
                lastContext = lastPlayContext,
                lastTrack = lastPlayTrack,
            )
        }
        // Any failure before the new file is in place removes the temporary copy, so a failed
        // write leaves neither a partly written history nor a stray temporary file.
        try {
            FileOutputStream(tmp).use { out ->
                history.write(out, guard = lock) { afterTracksWritten?.invoke() }
                // The new file is on the storage before it replaces the previous one.
                out.fd.sync()
            }
            // The previous file is replaced in one step; when that fails, it is kept as it was.
            java.nio.file.Files.move(
                tmp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            changesOf(target).clear()
            synchronized(lock) { changes.subList(0, minOf(held, changes.size)).clear() }
        } catch (error: Throwable) {
            tmp.delete()
            throw error
        } finally {
            synchronized(lock) { writing = false }
        }
        File(target.parentFile, JSON_FILE_NAME).delete()
    }

    /**
     * Reads the history file. The file is read completely before any state changes. A file that
     * cannot be read as a history raises [DamagedHistory]; a read or access error raises
     * [IOException] or [SecurityException]; only a file that is confirmed absent counts as an
     * empty history. Values recorded in memory before the file was read are kept over the stored
     * ones. The entries are added only while the history was not cleared since [startEpoch] was
     * read, and the history is then trimmed to its limits as after any other change.
     */
    private fun load(target: File, startEpoch: Long) {
        val stored = readBytes(target)?.let { StoredSignals.read(it) ?: throw DamagedHistory(target, "not a complete history") }
        val history = stored ?: readJson(File(target.parentFile, JSON_FILE_NAME)) ?: return
        synchronized(lock) {
            if (epoch.get() != startEpoch) {
                Log.i(TAG, "listening history was cleared while it was read; the read entries are dropped")
                return
            }
            history.tracks.forEach { (id, track) -> tracks.putIfAbsent(id, track) }
            history.contexts.forEach { (id, ctx) -> contexts.putIfAbsent(id, ctx) }
            if (lastContextOpened.isEmpty()) history.recent.forEach(lastContextOpened::addLast)
            val early = lastPlayTrack?.let { lastPlayContext to it }
            if (lastPlayContext == null) lastPlayContext = history.lastContext
            if (lastPlayTrack == null) lastPlayTrack = history.lastTrack
            if (stored != null) changesOf(target).read().forEach(::applyLocked)
            // A song that started before the history was read is newer than those of the list.
            early?.let { (context, track) ->
                lastPlayContext = context
                lastPlayTrack = track
            }
            trimLocked(System.currentTimeMillis())
        }
        // A history that was read as JSON is stored in the new form with the next save.
        if (stored == null) markDirty()
        Log.i(TAG, "listening history loaded: ${history.tracks.size} songs, ${history.contexts.size} contexts")
    }

    /** The content of [target], read in small pieces as in [com.music.spotui.data.AtomicFiles.readBytes], or null when there is no such file. */
    private fun readBytes(target: File): ByteArray? = try {
        openForRead(target).use { com.music.spotui.data.AtomicFiles.readAll(it) }
    } catch (absent: java.nio.file.NoSuchFileException) {
        null
    }

    /** Reads a history that an earlier version stored as JSON, or returns null when there is none. */
    private fun readJson(target: File): StoredSignals? {
        val loadedTracks = HashMap<String, Track>()
        val loadedContexts = HashMap<String, Ctx>()
        val recent = ArrayList<String>()
        var lastCtx = ""
        var lastTrack = ""
        // The file repeats the same text many times: every song lists the ids of its contexts,
        // every context the ids of its songs, and songs of one album share the album, artist and
        // cover. Each distinct value is kept once in memory; the pool is dropped after reading.
        val pool = HashMap<String, String>()
        val stream = try {
            openForRead(target)
        } catch (absent: java.nio.file.NoSuchFileException) {
            return null
        }
        try {
            JsonReader(BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 16 * 1024)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "tracks" -> reader.array { readTrack(reader, pool)?.let { (id, track) -> loadedTracks[id] = track } }
                        "contexts" -> reader.array { readContext(reader, pool)?.let { (id, ctx) -> loadedContexts[id] = ctx } }
                        "recent" -> reader.array { reader.text().takeIf { it.isNotBlank() }?.let { recent.add(pool.share(it)) } }
                        "lastCtx" -> lastCtx = pool.share(reader.text())
                        "lastTrack" -> lastTrack = reader.text()
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
        } catch (malformed: android.util.MalformedJsonException) {
            throw DamagedHistory(target, malformed.message, malformed)
        } catch (truncated: EOFException) {
            throw DamagedHistory(target, truncated.message, truncated)
        } catch (structure: IllegalStateException) {
            throw DamagedHistory(target, structure.message, structure)
        } catch (number: NumberFormatException) {
            throw DamagedHistory(target, number.message, number)
        }
        return StoredSignals(loadedTracks, loadedContexts, recent, lastCtx.ifBlank { null }, lastTrack.ifBlank { null })
    }

    /** The instance of [value] already in this pool, or [value] itself, which is then added. */
    private fun HashMap<String, String>.share(value: String): String = getOrPut(value) { value }

    private fun readTrack(reader: JsonReader, pool: HashMap<String, String>): Pair<String, Track>? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return null
        }
        var id = ""
        val track = Track()
        var song: JsonSong? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "i" -> id = pool.share(reader.text())
                "ps" -> track.playScore = reader.double(0.0)
                "pa" -> track.playAt = reader.long(0L)
                "ss" -> track.seenScore = reader.double(0.0)
                "sa" -> track.seenAt = reader.long(0L)
                "n" -> track.plays = reader.long(0L).toInt()
                "c" -> track.completes = reader.long(0L).toInt()
                "k" -> track.skips = reader.long(0L).toInt()
                "lp" -> track.lastPlayed = reader.long(0L)
                "ls" -> track.lastSeen = reader.long(0L)
                "x" -> reader.array { reader.text().takeIf { it.isNotBlank() }?.let { track.contexts += pool.share(it) } }
                "m" -> song = readSong(reader, pool)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (id.isBlank()) return null
        track.song = song?.toSong(id)?.let { KeptSong(it) }
        return id to track
    }

    private fun readContext(reader: JsonReader, pool: HashMap<String, String>): Pair<String, Ctx>? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return null
        }
        var id = ""
        val ctx = Ctx()
        val ids = ArrayList<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "i" -> id = pool.share(reader.text())
                "vs" -> ctx.visitScore = reader.double(0.0)
                "va" -> ctx.visitAt = reader.long(0L)
                "ps" -> ctx.playScore = reader.double(0.0)
                "pa" -> ctx.playAt = reader.long(0L)
                "lv" -> ctx.lastVisit = reader.long(0L)
                "lp" -> ctx.lastPlay = reader.long(0L)
                "t" -> reader.array { reader.text().takeIf { it.isNotBlank() }?.let { ids.add(pool.share(it)) } }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (id.isBlank()) return null
        ctx.tracks = ids
        return id to ctx
    }

    /** Song metadata as stored under "m"; a song without a url is not restored. */
    private class JsonSong(
        val id: Int,
        val title: String,
        val album: String,
        val singer: String,
        val cover: String,
        val url: String,
        val explicit: Boolean,
        val durationMs: Int,
    ) {
        fun toSong(spotifyId: String): SongsModel? = if (url.isBlank()) null else SongsModel(
            id = id,
            title = title,
            album = album,
            singer = singer,
            coverUri = cover,
            url = url,
            spotifyTrackId = spotifyId,
            explicit = explicit,
            durationMs = durationMs,
        )
    }

    private fun readSong(reader: JsonReader, pool: HashMap<String, String>): JsonSong? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return null
        }
        var id = -1
        var title = ""
        var album = ""
        var singer = ""
        var cover = ""
        var url = ""
        var explicit = false
        var duration = 0
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> id = reader.long(-1L).toInt()
                "t" -> title = reader.text()
                "al" -> album = pool.share(reader.text())
                "a" -> singer = pool.share(reader.text())
                "c" -> cover = pool.share(reader.text())
                "u" -> url = reader.text()
                "e" -> explicit = reader.flag()
                "d" -> duration = reader.long(0L).toInt()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return JsonSong(id, title, album, singer, cover, url, explicit, duration)
    }

    private inline fun JsonReader.array(item: () -> Unit) {
        if (peek() != JsonToken.BEGIN_ARRAY) {
            skipValue()
            return
        }
        beginArray()
        while (hasNext()) item()
        endArray()
    }

    /** A string value; numbers and booleans as text, anything else as an empty string. */
    private fun JsonReader.text(): String = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        else -> {
            skipValue()
            ""
        }
    }

    private fun JsonReader.long(default: Long): Long = when (peek()) {
        JsonToken.NUMBER, JsonToken.STRING -> nextString().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() ?: default }
        else -> {
            skipValue()
            default
        }
    }

    private fun JsonReader.double(default: Double): Double = when (peek()) {
        JsonToken.NUMBER, JsonToken.STRING -> nextString().toDoubleOrNull() ?: default
        else -> {
            skipValue()
            default
        }
    }

    private fun JsonReader.flag(): Boolean = when (peek()) {
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.STRING -> nextString().equals("true", ignoreCase = true)
        else -> {
            skipValue()
            false
        }
    }

    /** Writes the history to [target]; for tests. */
    internal fun writeForTest(target: File) = save(target)

    /** Adds the kept changes to the list beside [target], as [storeChanges] does; for tests. */
    internal fun storeChangesForTest(target: File): Boolean = synchronized(ioLock) { storeChangesLocked(target) }

    /** Reads [target] as start-up does (see [readStored]), with the stored history pending; for tests. */
    internal fun readStoredForTest(target: File): Boolean {
        loadPending = true
        return readStored(target)
    }

    /** True while the stored history waits to be read again; for tests. */
    internal fun loadPendingForTest(): Boolean = loadPending

    /** Replaces the history in memory with the contents of [target]; for tests. */
    internal fun readForTest(target: File) {
        synchronized(lock) {
            tracks.clear()
            contexts.clear()
            lastContextOpened.clear()
            lastPlayContext = null
            lastPlayTrack = null
        }
        load(target, epoch.get())
    }

    /** Adds raw records for tests that need a large history without going through events. */
    internal fun putForTest(trackRecords: Map<String, Track>, contextRecords: Map<String, Ctx>) {
        synchronized(lock) {
            tracks.putAll(trackRecords)
            contexts.putAll(contextRecords)
        }
    }

    /** [affinityLocked] for every song, the computation [scoresLocked] replaces; for tests. */
    internal fun slowScoresForTest(nowMs: Long): Map<String, Double> = synchronized(lock) {
        val map = HashMap<String, Double>()
        for (id in tracks.keys) {
            val value = affinityLocked(id, nowMs)
            if (value > 0.0) map[id] = value
        }
        map
    }

    internal fun scoresForTest(nowMs: Long): Map<String, Double> = synchronized(lock) { scoresLocked(nowMs) }

    /** Marks the snapshot stale; for tests. */
    internal fun expireSnapshotForTest() {
        snapshotAt = 0L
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
