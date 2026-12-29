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
 * Switching the playing song to its music video follows BitChord
 * (app/src/main/java/com/music/bitchord/playback/PlaybackService.kt version swap and
 * app/src/main/java/com/music/bitchord/ui/player/MusicVideoPlayer.kt, commit
 * 84e796cd9145d7e4f3ded092b40fcdda0d31b5b2), GPL-3.0, by Kushagra Singh and contributors: the
 * video's sound replaces the song's without a gap, at the measured matching moment, and its
 * picture is held to that sound.
 */

package com.music.spotui.video

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.music.utils.YTPlayerUtils
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.di.SongPlayer
import com.music.spotui.net.DataMode
import com.music.spotui.plugin.host.media.RangedReadDataSource
import com.music.spotui.plugin.host.media.StreamHeads
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.youtube.YouTubeTrackMatch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The "Switch to video" option of Now Playing: plays the music video of the current song from
 * YouTube, picture and sound, in place of the song's audio.
 *
 * The video is looked up as soon as the Now Playing menu opens ([prefetch]): the upload, its
 * streams and, on unmetered networks, how its timeline lines up with the song's. The alignment
 * is measured by comparing the opening of the video's sound with the opening of the song's own
 * YouTube Music upload, which carries the recording's timeline ([VersionAligner]); a video with
 * a spoken intro then starts at the moment the song had reached, not at the same clock time.
 *
 * The switch keeps the song playing while the video's sound starts in a new player, then blends
 * the two ([SongPlayer.blendRestart]), so there is no gap. The video's sound then plays in the
 * main player, so the seek bar, the notification, the equalizer and the other outputs follow it
 * as they follow any song; the picture plays without sound in [MusicVideoEngine], held to that
 * player. Switching back blends to the song the same way. Video mode belongs to one start of one
 * song: the next song plays as audio again.
 */
object MusicVideoMode {
    private const val TAG = "SpotishitVideo"

    /** How long the video's streams may take to be found. */
    private const val RESOLVE_TIMEOUT_MS = 25_000L

    /** A video longer than its song by more than this may start with a story, up to [LONGEST_INTRO_MS] of it. */
    private const val LONG_INTRO_MS = 15_000L
    private const val LONGEST_INTRO_MS = 120_000L

    /** How long a switch waits for the check of the video's addresses. */
    private const val CHECK_WAIT_MS = 6_000L

    /** How long a switch waits for an alignment still being measured before it goes without one. */
    private const val MEASURE_WAIT_MS = 9_000L

    /** Starts of the same request that may play the video, so a retry loop cannot keep failing on it. */
    private const val MAX_TAKEOVERS = 3

    /** Tallest picture asked for on Wi-Fi and other unmetered networks. */
    const val UNMETERED_HEIGHT = 1080

    /** Tallest picture asked for on mobile data. */
    const val METERED_HEIGHT = 480

    /** Tallest picture asked for on mobile data while Data saver is on. */
    const val SAVER_HEIGHT = 360

    /** Tallest picture to ask for on the network in use. */
    fun networkHeight(context: Context): Int = when {
        BackgroundBudget.unmetered(context) -> UNMETERED_HEIGHT
        DataMode.saverNow(context) -> SAVER_HEIGHT
        else -> METERED_HEIGHT
    }

    /** How long resolved streams are used before they are asked for again. */
    private const val STREAMS_TTL_MS = 60L * 60 * 1000

    /** Shortest time between two requests for new addresses of the video that plays. */
    private const val RENEW_AGAIN_MS = 60_000L

    /** Lookups kept in memory. */
    private const val MAX_LOOKUPS = 8

    private const val OFFSETS_FILE = "video-offsets.json"
    private const val MAX_OFFSETS = 400
    private const val OFFSET_TTL_MS = 60L * 24 * 3600 * 1000
    private const val UNMEASURED_TTL_MS = 3L * 24 * 3600 * 1000

    /**
     * What video mode is doing: finding the video, showing its picture while the song still sounds,
     * blending to its sound, playing it, or blending back.
     */
    enum class Phase { FINDING, FOUND, STARTING, ON, LEAVING }

    /** What the Now Playing menu can say about a song's music video. */
    enum class Availability { FINDING, READY, NONE }

    /** Video mode for the request [query]: the matched video, its [streams] and its [timing]. */
    data class Active(
        val phase: Phase,
        val query: String,
        val trackId: String,
        val videoId: String,
        val trackDurationMs: Long,
        val videoDurationMs: Long,
        val streams: YTPlayerUtils.VideoPlaybackData? = null,
        val timing: VersionTiming = VersionTiming(0L, trackDurationMs, videoDurationMs, measured = false),
        val title: String = "",
        val artist: String = "",
    ) {
        /** Whether what sounds is on the song's timeline: it is the song itself, or a video that runs as it does. */
        val sameTimeline: Boolean
            get() = phase == Phase.FOUND || timing.sameTimeline

        /** Whether the song still sounds, so the picture follows the song's matching moment. */
        val songSounds: Boolean
            get() = phase == Phase.FOUND || phase == Phase.STARTING

        /** Whether the picture is shown: from the moment the video is found until its sound has blended away. */
        val showsPicture: Boolean
            get() = streams != null && phase != Phase.FINDING

        /** The picture's width divided by its height, 16:9 when unknown. */
        val aspect: Float
            get() {
                val format = streams?.videoFormat
                val w = format?.width ?: 0
                val h = format?.height ?: 0
                return if (w > 0 && h > 0) w.toFloat() / h else 16f / 9f
            }
    }

    /** The current video mode, or null when songs play as audio. Read by Now Playing; written on the main thread. */
    var active by mutableStateOf<Active?>(null)
        private set

    /** What is known about the music video of each recently looked-up track, for the menu. */
    private val availability = mutableStateMapOf<String, Availability>()

    private var takeovers = 0

    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /** One track's lookup: the matched video, its streams and its alignment. */
    private class Lookup(
        val candidate: YouTubeTrackMatch.Candidate,
        val streams: YTPlayerUtils.VideoPlaybackData,
        val streamsAt: Long,
        val height: Int,
        @Volatile var timing: VersionTiming?,
        @Volatile var measuring: Deferred<VersionTiming?>? = null,
    )

    private val lookups = object : LinkedHashMap<String, Lookup>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lookup>?): Boolean = size > MAX_LOOKUPS
    }
    private val running = ConcurrentHashMap<String, Deferred<Lookup?>>()

    /** What the menu can say about [trackId]'s video, or null before it was looked up. */
    fun availability(trackId: String): Availability? = availability[trackId]

    /** Whether the video of [query] is what plays now. */
    fun playing(query: String): Boolean = active?.let { it.phase == Phase.ON && it.query == query } == true

    /**
     * Looks up [target]'s music video ahead of a switch, when the Now Playing menu opens, so the
     * switch can start at once. The alignment is measured too on unmetered networks.
     */
    fun prefetch(context: Context, target: YouTubeTrackMatch.Target) {
        if (target.trackId.isBlank() || target.title.isBlank() || casting()) return
        val app = context.applicationContext
        scope.launch {
            Log.i(TAG, "looking for the video of ${target.trackId}")
            val unmetered = BackgroundBudget.unmetered(app)
            val lookup = lookup(app, target, measured = unmetered) ?: return@launch
            if (lookup.timing == null && unmetered) measure(app, target, lookup)
        }
    }

    /**
     * The streams to play for a start of [query], or null when it plays as a song. Called by
     * [SongPlayer.playSong] for each start; a start of another request ends video mode.
     */
    @JvmStatic
    fun takeOver(query: String): YTPlayerUtils.VideoPlaybackData? {
        val current = active ?: return null
        if (current.query != query) {
            Log.i(TAG, "video mode ended: another request started")
            end()
            return null
        }
        if (current.phase != Phase.STARTING && current.phase != Phase.ON) return null
        val streams = current.streams ?: return null
        if (takeovers >= MAX_TAKEOVERS) {
            Log.w(TAG, "video for ${current.trackId} did not start after $takeovers tries; playing the song")
            end()
            AppNotice.error(Lang.t("The video couldn't be played"))
            return null
        }
        takeovers++
        return streams
    }

    /**
     * Called by [SongPlayer] when the video's sound could not be played at [reachedMs]. Ends video
     * mode and returns where the song continues from.
     */
    @JvmStatic
    fun failed(query: String, reachedMs: Long): Long {
        val current = active
        end()
        AppNotice.error(Lang.t("The video couldn't be played"))
        if (current == null || current.query != query) return reachedMs.coerceAtLeast(0L)
        return current.timing.toSong(reachedMs)
    }

    /** The request whose addresses were asked for again, and when, so that is not repeated in a loop. */
    private var renewed: Pair<String, Long>? = null

    /**
     * Asks for new addresses of the video of [query] after its media server refused the ones in
     * use, as it does once they are some hours old or the phone is on another network. The picture
     * and the sound share one lookup. False when there are none.
     */
    suspend fun renew(context: Context, query: String): Boolean = withContext(Dispatchers.Main.immediate) {
        val current = active?.takeIf { it.query == query } ?: return@withContext false
        val old = current.streams ?: return@withContext false
        val target = YouTubeTrackMatch.Target(current.trackId, current.title, current.artist, current.trackDurationMs)
        val known = synchronized(lookups) { lookups[current.trackId] }?.streams
        if (known == null || known === old) {
            val now = System.currentTimeMillis()
            if (renewed?.let { it.first == query && now - it.second < RENEW_AGAIN_MS } == true && running[current.trackId] == null) return@withContext false
            renewed = query to now
        }
        val lookup = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { lookup(context.applicationContext, target, measured = true) }
        val now = active
        if (lookup == null || lookup.streams === old || now?.query != query || now.videoId != lookup.candidate.videoId) return@withContext false
        if (now.streams === old) active = now.copy(streams = lookup.streams)
        true
    }

    /** Whether the media server refused one of the addresses of [streams]. */
    private fun refused(streams: YTPlayerUtils.VideoPlaybackData): Boolean =
        RangedReadDataSource.wasRefused(streams.audioUrl) || RangedReadDataSource.wasRefused(streams.videoUrl) ||
            streams.pictureOptions.any { RangedReadDataSource.wasRefused(it.url) }

    /**
     * Switches the song playing as [query] to its music video, found by [target]. Returns once
     * the video plays or could not be found; the song keeps playing meanwhile.
     */
    suspend fun switchOn(context: Context, query: String, target: YouTubeTrackMatch.Target) {
        if (query.isBlank() || active?.query == query) return
        val app = context.applicationContext
        // While a TV or a speaker plays the music, the video has no picture to show here.
        if (casting()) {
            AppNotice.show(Lang.t("Videos play on this phone only"))
            return
        }
        val finding = Active(Phase.FINDING, query, target.trackId, "", target.durationMs, 0L, title = target.title, artist = target.artist)
        active = finding
        Log.i(TAG, "switch to the video of ${target.trackId}")
        val lookup = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { lookup(app, target, measured = true) }
        if (active !== finding || SongPlayer.currentRequest != query) {
            if (active === finding) active = null
            return
        }
        if (lookup == null) {
            active = null
            AppNotice.show(
                if (availability[target.trackId] == Availability.NONE) Lang.t("No music video found")
                else Lang.t("The video couldn't be loaded"),
            )
            return
        }
        // The picture is shown over the song while the addresses are checked and the two versions
        // are aligned; it moves to the matching moment once that is known.
        val leftAt = runCatching { SongPlayer.versionSwitchSong()?.currentPosition }.getOrNull() ?: 0L
        val found = finding.of(lookup, target, leftAt)
        active = found
        val checked = playable(app, target, lookup)
        if (!stillFor(query, Phase.FOUND)) return
        if (checked == null) {
            end()
            AppNotice.show(Lang.t("The video couldn't be loaded"))
            return
        }
        if (checked.timing == null) withTimeoutOrNull(MEASURE_WAIT_MS) { measure(app, target, checked) }
        if (!stillFor(query, Phase.FOUND)) return
        val starting = finding.of(checked, target, leftAt).copy(phase = Phase.STARTING)
        val timing = starting.timing
        Log.i(TAG, "playing video ${starting.videoId} for ${target.trackId} (${checked.streams.videoFormat.qualityLabel}, " +
            "${checked.streams.clientName}, offset ${timing.offsetMs} ms, measured=${timing.measured})")
        active = starting
        takeovers = 0
        val ok = SongPlayer.blendRestart(app, query, toVideo = true) { timing.toVideo(it) }
        val now = active
        if (now != null && now.query == query && now.phase == Phase.STARTING) {
            active = if (ok || SongPlayer.currentRequest == query) now.copy(phase = Phase.ON) else null
        }
    }

    /** This mode with the video of [lookup] found, for a switch made at [leftAt] of the song. */
    private fun Active.of(lookup: Lookup, target: YouTubeTrackMatch.Target, leftAt: Long): Active {
        val videoMs = lookup.videoMs(target)
        return copy(
            phase = Phase.FOUND,
            videoId = lookup.candidate.videoId,
            videoDurationMs = videoMs,
            streams = lookup.streams,
            timing = (lookup.timing ?: VersionTiming(0L, target.durationMs, videoMs, measured = false)).startingAt(leftAt),
        )
    }

    /** Whether video mode is still at [phase] for [query]; ends it when another song has started. */
    private fun stillFor(query: String, phase: Phase): Boolean {
        val now = active ?: return false
        if (now.query != query || now.phase != phase) return false
        if (SongPlayer.currentRequest == query) return true
        end()
        return false
    }

    /**
     * [lookup] once its addresses are known to serve the whole video. Refused ones are looked up
     * again, which checks every further answer before using it; null when none is left.
     */
    private suspend fun playable(app: Context, target: YouTubeTrackMatch.Target, lookup: Lookup): Lookup? {
        if (withTimeoutOrNull(CHECK_WAIT_MS) { lookup.streams.served.await() } != false) return lookup
        synchronized(lookups) { if (lookups[target.trackId] === lookup) lookups.remove(target.trackId) }
        return withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { lookup(app, target, measured = true) }
    }

    /** Starts [switchOn] in the app's own scope, so it continues when the screen that asked closes. */
    fun launchSwitchOn(context: Context, query: String, target: YouTubeTrackMatch.Target) {
        val app = context.applicationContext
        scope.launch { switchOn(app, query, target) }
    }

    /** Ends video mode for [query] and blends back to the song at the same moment of the song. */
    fun switchOff(context: Context, query: String) {
        val current = active?.takeIf { it.query == query } ?: return
        if (current.phase == Phase.LEAVING) return
        if (current.phase == Phase.FINDING || current.phase == Phase.FOUND || SongPlayer.currentRequest != query) {
            end()
            return
        }
        val app = context.applicationContext
        val leaving = current.copy(phase = Phase.LEAVING)
        active = leaving
        Log.i(TAG, "back to the song ${current.trackId}")
        scope.launch {
            SongPlayer.blendRestart(app, query, toVideo = false) { current.timing.toSong(it) }
            if (active === leaving) end()
        }
    }

    /** Whether a paired TV or a Cast speaker is the output. */
    fun casting(): Boolean = com.music.spotui.tvsync.TvCast.active || com.music.spotui.cast.SpeakerCast.active

    private fun end() {
        active = null
        takeovers = 0
    }

    private fun Lookup.videoMs(target: YouTubeTrackMatch.Target): Long =
        streams.durationMs.takeIf { it > 0L } ?: candidate.durationMs.takeIf { it > 0L } ?: target.durationMs

    // ── Lookup ──────────────────────────────────────────────────────────────

    /**
     * The video of [target] with fresh streams, from memory or looked up once for all callers. With
     * [measured] the song's opening is read alongside, for an alignment that is not known yet.
     */
    private suspend fun lookup(app: Context, target: YouTubeTrackMatch.Target, measured: Boolean): Lookup? {
        val height = networkHeight(app)
        synchronized(lookups) { lookups[target.trackId] }?.let { kept ->
            if (kept.height == height && System.currentTimeMillis() - kept.streamsAt < streamsTtl(kept.streams) && !refused(kept.streams)) return kept
        }
        val job = running.getOrPut(target.trackId) {
            scope.async(Dispatchers.IO) {
                try {
                    find(app, target, height, measured)
                } finally {
                    running.remove(target.trackId)
                }
            }
        }
        return try {
            job.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun find(app: Context, target: YouTubeTrackMatch.Target, height: Int, measured: Boolean): Lookup? {
        withContext(Dispatchers.Main) { if (availability[target.trackId] != Availability.READY) availability[target.trackId] = Availability.FINDING }
        val candidate = YouTubeTrackMatch.video(app, target)
        if (candidate == null) {
            val known = YouTubeTrackMatch.knownVideo(target)
            withContext(Dispatchers.Main) {
                // A search that failed says nothing about the song; only an answered one is "none".
                if (known != null) availability[target.trackId] = Availability.NONE else availability.remove(target.trackId)
            }
            return null
        }
        val stored = storedTiming(app, target.trackId, candidate.videoId)
        if (measured && stored == null) songOpening(app, target, candidate.videoId)
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        var starts = emptyList<YTPlayerUtils.PictureOption>()
        val result = YTPlayerUtils.videoPlayback(candidate.videoId, height, connectivity) { sizes ->
            if (MusicVideoEngine.heldHeight <= 0) starts = PictureManifest.starts(sizes.filter { it.height <= height })
            starts
        }
        val streams = result.getOrNull()
        if (streams == null) {
            Log.w(TAG, "no video streams for ${candidate.videoId}: ${result.exceptionOrNull()?.message}")
            withContext(Dispatchers.Main) { availability.remove(target.trackId) }
            return null
        }
        // The player begins with the size whose opening arrives first.
        if (starts.size > 1) withContext(Dispatchers.IO) { StreamHeads.awaitAny(starts.map { it.url }) }
        val videoMs = streams.durationMs.takeIf { it > 0L } ?: candidate.durationMs
        val timing = stored?.let { VersionTiming(it.offsetMs, target.durationMs, videoMs, it.measured) }
        val lookup = Lookup(candidate, streams, System.currentTimeMillis(), height, timing)
        synchronized(lookups) { lookups[target.trackId] = lookup }
        withContext(Dispatchers.Main) { availability[target.trackId] = Availability.READY }
        Log.i(TAG, "video for ${target.trackId}: ${candidate.videoId} (${streams.videoFormat.qualityLabel}, ${streams.pictureOptions.size} heights, " +
            "timing ${timing?.offsetMs ?: "not measured"})")
        return lookup
    }

    private fun streamsTtl(streams: YTPlayerUtils.VideoPlaybackData): Long {
        val expires = streams.expiresInSeconds.toLong() * 1000L - 10L * 60 * 1000
        return if (expires > 0L) minOf(STREAMS_TTL_MS, expires) else STREAMS_TTL_MS
    }

    // ── Alignment ───────────────────────────────────────────────────────────

    /**
     * How [lookup]'s video lines up with the song, measured once for all callers and kept on the
     * phone; null when it cannot be measured.
     */
    private suspend fun measure(app: Context, target: YouTubeTrackMatch.Target, lookup: Lookup): VersionTiming? {
        lookup.timing?.let { return it }
        val job = synchronized(lookup) {
            lookup.measuring ?: scope.async(Dispatchers.IO) { measureNow(app, target, lookup) }.also { lookup.measuring = it }
        }
        return try {
            job.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Openings of songs being read, by track. */
    private val songOpenings = ConcurrentHashMap<String, Deferred<FloatArray?>>()

    /** The envelope of [target]'s song upload, read once for all callers; null when it is [videoId] itself or cannot be read. */
    private fun songOpening(app: Context, target: YouTubeTrackMatch.Target, videoId: String): Deferred<FloatArray?> {
        val opening = songOpenings.getOrPut(target.trackId) {
            scope.async(Dispatchers.IO) {
                val song = YouTubeTrackMatch.song(app, target)?.takeIf { it.videoId != videoId } ?: return@async null
                YTPlayerUtils.openingSound(song.videoId).getOrNull()?.let { sound -> AudioOpening(sound).use { it.envelope() } }
            }
        }
        // A failed read is dropped, so a later switch tries it again and the map does not grow.
        scope.launch {
            if (runCatching { opening.await() }.getOrNull() == null) songOpenings.remove(target.trackId, opening)
        }
        return opening
    }

    /** The offset of a video's opening to its song's, or null when they do not agree. */
    private fun align(song: FloatArray, video: FloatArray, videoId: String, started: Long): Long? {
        val loudness = VersionAligner.correlate(song, video)
        val rises = VersionAligner.correlate(VersionAligner.rises(song), VersionAligner.rises(video))
        val offset = VersionAligner.offsetMs(loudness, rises)
        Log.i(TAG, "alignment of $videoId in ${video.size * VersionAligner.HOP_MS / 1000} s: " +
            "lag ${loudness.lagHops * VersionAligner.HOP_MS} and ${rises.lagHops * VersionAligner.HOP_MS} ms, " +
            "confidence ${"%.2f and %.2f".format(loudness.confidence, rises.confidence)}, " +
            "${if (offset != null) "accepted" else "not trusted"} (${System.currentTimeMillis() - started} ms)")
        return offset
    }

    private suspend fun measureNow(app: Context, target: YouTubeTrackMatch.Target, lookup: Lookup): VersionTiming? {
        val videoMs = lookup.videoMs(target)
        val started = System.currentTimeMillis()
        val song = YouTubeTrackMatch.song(app, target)
        var offset: Long? = null
        var answered = false
        if (song != null && song.videoId != lookup.candidate.videoId) {
            val songOpening = songOpening(app, target, lookup.candidate.videoId)
            val streams = lookup.streams
            val videoSound = streams.opening
                ?: YTPlayerUtils.OpeningSound(streams.audioUrl, streams.audioHeaders, streams.audioFormat, streams.durationMs)
            withContext(Dispatchers.IO) {
                AudioOpening(videoSound).use { video ->
                    val videoEnvelope = video.envelope()
                    val songEnvelope = songOpening.await()
                    songOpenings.remove(target.trackId, songOpening)
                    if (songEnvelope == null || videoEnvelope == null) return@use
                    answered = true
                    offset = align(songEnvelope, videoEnvelope, lookup.candidate.videoId, started)
                    // A video much longer than the song may tell a story first, so the music is looked for further on.
                    val longer = videoMs - target.durationMs
                    if (offset == null && longer > LONG_INTRO_MS) {
                        val later = video.envelope(AudioOpening.OPENING_MS + minOf(longer, LONGEST_INTRO_MS))
                        if (later != null) offset = align(songEnvelope, later, lookup.candidate.videoId, started)
                    }
                }
            }
        } else {
            answered = YouTubeTrackMatch.knownSong(target) != null
            Log.i(TAG, "alignment of ${lookup.candidate.videoId}: " +
                if (song == null) "no song upload to measure against" else "the song upload is the video itself")
        }
        val timing = VersionTiming(offset ?: 0L, target.durationMs, videoMs, measured = offset != null)
        // A measurement that could not read either opening is tried again on the next switch.
        if (offset != null || answered) {
            lookup.timing = timing
            storeTiming(app, target.trackId, lookup.candidate.videoId, timing)
        } else {
            synchronized(lookup) { lookup.measuring = null }
        }
        return timing
    }

    // ── Disk ────────────────────────────────────────────────────────────────

    private class StoredTiming(val offsetMs: Long, val measured: Boolean, val at: Long)

    private val offsetsLock = Mutex()
    private var offsetsFile: File? = null
    private val offsets = ConcurrentHashMap<String, StoredTiming>()

    private suspend fun storedTiming(app: Context, trackId: String, videoId: String): StoredTiming? {
        loadOffsets(app)
        val kept = offsets["$trackId|$videoId"] ?: return null
        val ttl = if (kept.measured) OFFSET_TTL_MS else UNMEASURED_TTL_MS
        return kept.takeIf { System.currentTimeMillis() - it.at <= ttl }
    }

    private suspend fun storeTiming(app: Context, trackId: String, videoId: String, timing: VersionTiming) {
        loadOffsets(app)
        offsets["$trackId|$videoId"] = StoredTiming(timing.offsetMs, timing.measured, System.currentTimeMillis())
        offsetsLock.withLock {
            val target = offsetsFile ?: return@withLock
            withContext(Dispatchers.IO) {
                runCatching {
                    val root = JSONObject()
                    offsets.entries.sortedByDescending { it.value.at }.take(MAX_OFFSETS).forEach { (key, kept) ->
                        root.put(key, JSONObject().put("offset", kept.offsetMs).put("measured", kept.measured).put("at", kept.at))
                    }
                    val temp = File(target.parentFile, "$OFFSETS_FILE.tmp")
                    temp.writeText(root.toString())
                    if (!temp.renameTo(target)) {
                        target.delete()
                        temp.renameTo(target)
                    }
                }.onFailure { Log.w(TAG, "Could not write video offsets", it) }
            }
        }
    }

    private suspend fun loadOffsets(app: Context) = offsetsLock.withLock {
        if (offsetsFile != null) return@withLock
        val target = File(app.filesDir, OFFSETS_FILE)
        offsetsFile = target
        withContext(Dispatchers.IO) {
            if (!target.isFile) return@withContext
            runCatching {
                val root = JSONObject(target.readText())
                for (key in root.keys()) {
                    val entry = root.optJSONObject(key) ?: continue
                    offsets[key] = StoredTiming(entry.optLong("offset"), entry.optBoolean("measured"), entry.optLong("at"))
                }
            }.onFailure {
                Log.w(TAG, "Discarding unreadable video offsets", it)
                target.delete()
            }
        }
    }
}
