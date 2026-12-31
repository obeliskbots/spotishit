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
 * The engine (one muted picture player shared by every surface that shows the video, the most
 * important surface drawing it, a short grace before it is released, an adaptive seek lead
 * measured from each seek, an exact frame while paused, a speed nudge for small drift and a seek
 * for large drift, a step down to the H.264 ladder when a taller picture fails, and Auto quality
 * of 1080p on unmetered networks and 480p on metered ones) is adapted from BitChord
 * (app/src/main/java/com/music/bitchord/ui/player/MusicVideoPlayer.kt, commit
 * 84e796cd9145d7e4f3ded092b40fcdda0d31b5b2), GPL-3.0, by Kushagra Singh and contributors.
 */

package com.music.spotui.video

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.metrolist.music.utils.YTPlayerUtils
import com.music.spotui.di.PlaybackRecoveryPolicy
import com.music.spotui.di.SongPlayer
import com.music.spotui.plugin.host.media.RangedReadDataSource
import com.music.spotui.plugin.host.media.StreamHeads
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How the picture is held to the sound, kept apart from the player so tests can pin it. */
internal object VideoClockRules {
    /** A picture this far from the sound while playing is moved there with a seek. */
    const val SEEK_DRIFT_MS = 450L

    /** Shortest time between two seeks while playing, so a slow decoder is not sent back again and again. */
    const val SEEK_COOLDOWN_MS = 1_500L

    /** A paused picture this far from the sound is moved to the exact frame. */
    const val PAUSED_SLACK_MS = 40L

    /** Below this drift the picture plays at the sound's speed. */
    const val NUDGE_FROM_MS = 25L

    /** The largest speed change used to close a small drift. */
    const val MAX_NUDGE = 0.10f

    /** The seek lead used before any seek was measured, and its limits. */
    const val DEFAULT_LEAD_MS = 250L
    const val MAX_LEAD_MS = 1_500L

    /** The lead of a seek to a moment that is already loaded, before one was measured. */
    const val DEFAULT_NEAR_LEAD_MS = 120L

    /** A picture ahead of the sound by up to this stands still until the sound arrives. */
    const val HOLD_MS = 2_000L

    /** A picture that is still loading is left alone while the sound is ahead by less than this. */
    const val LOADING_BEHIND_MS = 10_000L

    /** The drift allowed while the video's place in the song is still being measured. */
    const val UNMEASURED_DRIFT_MS = 4_000L

    /** What to do about a picture that is not where the sound is. */
    enum class Move { FOLLOW, SEEK, WAIT, HOLD }

    /**
     * The move for a [driftMs] (positive when the picture is ahead). A seek discards what was
     * requested and not yet received, so a picture that is loading ([ready] is false) is waited
     * for and moved once it is there; without that a slow connection never shows a frame. [jumped]
     * tells that the sound itself moved, and [sinceSeekMs] how long ago the picture was moved. Until
     * the place of the video in the song is [measured], the sound's position is an estimate, and
     * the picture keeps playing near it.
     */
    fun move(driftMs: Long, ready: Boolean, jumped: Boolean, sinceSeekMs: Long, measured: Boolean = true): Move = when {
        abs(driftMs) <= (if (measured) SEEK_DRIFT_MS else UNMEASURED_DRIFT_MS) -> Move.FOLLOW
        driftMs in 0..HOLD_MS -> Move.HOLD
        !ready && driftMs in -LOADING_BEHIND_MS..0 && sinceSeekMs < LOADING_BEHIND_MS -> Move.WAIT
        jumped || sinceSeekMs > SEEK_COOLDOWN_MS -> Move.SEEK
        else -> Move.FOLLOW
    }

    /**
     * The picture's speed for a [driftMs] (positive when the picture is ahead) at the sound's
     * [speed]: closing the drift over about a second, at most [MAX_NUDGE] either way.
     */
    fun nudgedSpeed(driftMs: Long, speed: Float): Float {
        if (abs(driftMs) < NUDGE_FROM_MS) return speed
        val correction = (-driftMs / 1000f).coerceIn(-MAX_NUDGE, MAX_NUDGE)
        return speed * (1f + correction)
    }

    /** The next seek lead after a seek that took [tookMs] to show its frame. */
    fun nextLead(currentMs: Long, tookMs: Long): Long =
        (currentMs * 0.6 + tookMs.coerceIn(0L, MAX_LEAD_MS) * 0.4).toLong().coerceIn(0L, MAX_LEAD_MS)
}

/**
 * Plays the picture of the music video in [MusicVideoMode]: one muted player shared by every
 * surface that shows it (Now Playing, the full-screen player, the mini player). The surface with
 * the highest priority draws it; when the last surface goes away the player is kept for a few
 * seconds, so moving between screens does not load the video again.
 *
 * The picture follows the player that plays the video's sound ([SongPlayer.musicVideoClock]), or
 * the matching moment of the song until that sound has taken over: paused, it shows the exact
 * frame; playing, a small drift is closed by a slight speed change and a large one by a seek that
 * aims ahead by the time seeks have been taking. Main thread.
 */
@OptIn(UnstableApi::class)
object MusicVideoEngine {
    private const val TAG = "SpotishitVideo"

    /** Priorities of the surfaces that can show the picture. */
    const val PRIORITY_MINI = 1
    const val PRIORITY_NOW_PLAYING = 2
    const val PRIORITY_FULLSCREEN = 3

    private const val SYNC_MS = 250L
    private const val JUMP_SYNC_MS = 60L
    private const val RELEASE_GRACE_MS = 4_000L
    private const val PREFS = "spotishit_music_video"
    private const val KEY_QUALITY = "quality"

    private class Claim(val owner: Any, val view: View, val priority: Int)

    private val claims = ArrayList<Claim>()
    private var attached: View? = null
    private var player: ExoPlayer? = null
    private var loadedVideoId: String? = null
    private var loadedUrl: String? = null

    /** The addresses the loaded picture came from; other addresses for the same video are loaded again. */
    private var loadedStreams: YTPlayerUtils.VideoPlaybackData? = null

    private var loadedHeight = 0

    /** Whether the player chooses the picture's size, and whether that failed for this video. */
    private var adaptive = false
    private var adaptiveFailed = false
    private var syncJob: Job? = null
    private var releaseJob: Job? = null
    private var appContext: Context? = null
    private var failedHeights = HashSet<Int>()
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    private var leadMs = VideoClockRules.DEFAULT_LEAD_MS
    private var nearLeadMs = VideoClockRules.DEFAULT_NEAR_LEAD_MS

    private val selection = PictureSelection()

    /** Whether the last seek went to a moment that was already loaded. */
    private var seekIsNear = false

    /** Whether the picture stands still until the sound has caught up with it. */
    private var holding = false
    private var seekIssuedAt = 0L
    private var lastSeekAt = 0L
    private var lastTarget = -1L
    private var lastTargetAt = 0L

    /** The surface whose first frame has been drawn, or null while the picture loads. */
    var shownView by mutableStateOf<View?>(null)
        private set

    /** Changes when the picture moves to another surface or another picture is loaded. */
    var turn by mutableIntStateOf(0)
        private set

    /** The width of the picture divided by its height, as the decoder reports it. */
    var aspect by mutableStateOf(16f / 9f)
        private set

    /** The height of the picture being played, or 0 before one is loaded. */
    var activeHeight by mutableIntStateOf(0)
        private set

    /** The height the listener chose in the quality menu, or 0 for Auto. */
    var heldHeight by mutableIntStateOf(-1)
        private set

    /** Whether the picture plays (for keeping the screen on). */
    var playing by mutableStateOf(false)
        private set

    /**
     * Lets [owner] show the picture on [view], a [SurfaceView] or a [TextureView]; the claim with
     * the highest [priority] draws it.
     */
    fun claim(context: Context, owner: Any, view: View, priority: Int) {
        appContext = context.applicationContext
        if (heldHeight < 0) heldHeight = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_QUALITY, 0)
        claims.removeAll { it.owner === owner }
        claims += Claim(owner, view, priority)
        releaseJob?.cancel()
        releaseJob = null
        route()
    }

    /** Ends [owner]'s claim; the player is released a few seconds after the last claim ends. */
    fun release(owner: Any) {
        claims.removeAll { it.owner === owner }
        route()
        if (claims.isEmpty() && releaseJob == null) {
            releaseJob = scope.launch {
                delay(RELEASE_GRACE_MS)
                releaseJob = null
                if (claims.isEmpty()) stop()
            }
        }
    }

    /** The heights the quality menu offers for [active], tallest first. */
    fun heights(active: MusicVideoMode.Active?): List<Int> =
        active?.streams?.pictureOptions?.map { it.height }?.filter { it > 0 }?.distinct().orEmpty()

    /** The height Auto picks on the current network. */
    fun autoHeight(context: Context): Int = MusicVideoMode.networkHeight(context)

    /** Chooses the picture height, 0 for Auto, and keeps it for later videos. */
    fun setQuality(context: Context, height: Int) {
        heldHeight = height
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_QUALITY, height).apply()
        failedHeights.clear()
        adaptiveFailed = false
        val active = MusicVideoMode.active ?: return
        if (player != null) load(active, keepPosition = true)
    }

    private fun route() {
        val active = MusicVideoMode.active?.takeIf { it.showsPicture }
        val top = claims.maxByOrNull { it.priority }
        if (top == null || active == null) {
            detach()
            return
        }
        if (player == null || loadedVideoId != active.videoId) load(active, keepPosition = false)
        val p = player ?: return
        if (attached !== top.view) {
            attached?.let { hide(p, it) }
            attached?.keepScreenOn = false
            shownView = null
            attached = top.view
            turn++
            show(p, top.view)
        }
        if (syncJob?.isActive != true) syncJob = scope.launch { syncLoop() }
    }

    private fun detach() {
        val p = player
        attached?.let { view ->
            view.keepScreenOn = false
            if (p != null) hide(p, view)
        }
        attached = null
        shownView = null
    }

    private fun show(p: ExoPlayer, view: View) {
        when (view) {
            is SurfaceView -> {
                view.holder.addCallback(surfaceLoss)
                p.setVideoSurfaceView(view)
            }
            is TextureView -> p.setVideoTextureView(view)
        }
    }

    private fun hide(p: ExoPlayer, view: View) {
        when (view) {
            is SurfaceView -> {
                view.holder.removeCallback(surfaceLoss)
                runCatching { p.clearVideoSurfaceView(view) }
            }
            is TextureView -> runCatching { p.clearVideoTextureView(view) }
        }
    }

    /**
     * The system takes a [SurfaceView]'s surface away while the app is hidden. The view counts as
     * empty until the player has drawn on the next one.
     */
    private val surfaceLoss = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = Unit
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            shownView = null
        }
    }

    /** The picture stream to play for [active]: the chosen height, else the tallest under Auto's limit. */
    private fun pick(active: MusicVideoMode.Active): Triple<String, Map<String, String>, Int>? {
        val streams = active.streams ?: return null
        val options = streams.pictureOptions.filter { it.height !in failedHeights }
        if (options.isEmpty()) return Triple(streams.videoUrl, streams.videoHeaders, streams.videoFormat.height ?: 0)
        val limit = heldHeight.takeIf { it > 0 } ?: appContext?.let { autoHeight(it) } ?: MusicVideoMode.UNMETERED_HEIGHT
        val chosen = options.filter { it.height <= limit }.maxByOrNull { it.height } ?: options.minByOrNull { it.height }!!
        return Triple(chosen.url, chosen.headers, chosen.height)
    }

    /** The sizes of [streams] that Auto chooses from. */
    private fun autoSizes(streams: YTPlayerUtils.VideoPlaybackData?): List<YTPlayerUtils.PictureOption> {
        val limit = appContext?.let { autoHeight(it) } ?: return emptyList()
        return PictureManifest.usable(streams?.pictureOptions.orEmpty()).filter { it.height <= limit }
    }

    /** Has the player begin with a size that is there soon, until the next frame is shown. */
    private fun beginSoon() {
        val start = PictureManifest.start(autoSizes(loadedStreams)) { StreamHeads.of(it) != null }
        selection.startBitrate = start?.let { PictureManifest.bitrate(it.format) } ?: 0
    }

    /** The sizes under Auto's limit as one source the player chooses from, or null when only one can be played. */
    private fun adaptiveSource(active: MusicVideoMode.Active, calls: DataSource.Factory): MediaSource? {
        if (heldHeight > 0 || adaptiveFailed) return null
        val sizes = autoSizes(active.streams)
        if (sizes.size < 2) return null
        val manifest = PictureManifest.of(sizes) ?: return null
        return DashMediaSource.Factory(DefaultDashChunkSource.Factory(calls), null).createMediaSource(manifest)
    }

    private fun load(active: MusicVideoMode.Active, keepPosition: Boolean) {
        val context = appContext ?: return
        val (url, headers, height) = pick(active) ?: return
        if (loadedVideoId != active.videoId) {
            failedHeights.clear()
            adaptiveFailed = false
        }
        val auto = heldHeight <= 0 && !adaptiveFailed
        if (url == loadedUrl && player != null && auto == adaptive) return
        val clock = clockOf(active)
        val start = (if (keepPosition) player?.currentPosition else null)
            ?: clock?.let { it.positionMs + if (it.playing) leadMs else 0L } ?: 0L
        val p = player ?: build(context).also { player = it }
        shownView = null
        turn++
        loadedVideoId = active.videoId
        loadedStreams = active.streams
        loadedUrl = url
        activeHeight = height
        loadedHeight = height
        val source = RangedReadDataSource.youTubeFactory(headers, YTPlayerUtils.streamRangeBytesFor(url), YTPlayerUtils.mediaCalls)
        val sizes = adaptiveSource(active, source)
        adaptive = auto
        beginSoon()
        p.setMediaSource(sizes ?: ProgressiveMediaSource.Factory(source).createMediaSource(MediaItem.fromUri(url)), start)
        p.playWhenReady = clock?.playing == true
        p.prepare()
        holding = false
        seekIsNear = false
        lastSeekAt = SystemClock.uptimeMillis()
        seekIssuedAt = lastSeekAt
        Log.i(TAG, "picture: ${if (sizes != null) "up to " else ""}${height}p for ${active.videoId}")
    }

    private fun build(context: Context): ExoPlayer {
        // Until the song and the video are aligned the picture may still move, so little is loaded.
        val buffering = PictureBuffering { MusicVideoMode.active?.phase == MusicVideoMode.Phase.FOUND }
        val built = ExoPlayer.Builder(context)
            .setLoadControl(buffering)
            .setTrackSelector(DefaultTrackSelector(context, selection))
            .setBandwidthMeter(VideoBandwidth.meter(context))
            .wokenByPictures(context)
            .build()
        built.volume = 0f
        built.trackSelectionParameters = built.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        built.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                shownView = attached
                selection.startBitrate = 0
                Log.i(TAG, "picture shown")
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                    activeHeight = videoSize.height
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && seekIssuedAt > 0L) {
                    val took = SystemClock.uptimeMillis() - seekIssuedAt
                    if (seekIsNear) nearLeadMs = VideoClockRules.nextLead(nearLeadMs, took) else leadMs = VideoClockRules.nextLead(leadMs, took)
                    seekIssuedAt = 0L
                    // The sound went on while the picture loaded.
                    MusicVideoMode.active?.takeIf { it.showsPicture }?.let { sync(built, it) }
                }
            }

            override fun onPlayerError(error: PlaybackException) = onError(error)
        })
        return built
    }

    /**
     * A refused address or a picture the phone cannot decode: the tallest picture is tried on its
     * own, then the next lower height, and above 1080p the H.264 ladder at 1080p and below.
     */
    private fun onError(error: PlaybackException) {
        val active = MusicVideoMode.active ?: return
        val code = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        Log.w(TAG, "picture failed at ${activeHeight}p: ${error.errorCodeName}${code?.let { " (HTTP $it)" }.orEmpty()}")
        val context = appContext
        if (PlaybackRecoveryPolicy.isRefusedAddress(error) && context != null) {
            // An address that ended: a new one shows the same picture again. The sync loop loads it.
            scope.launch { if (!MusicVideoMode.renew(context, active.query) && MusicVideoMode.active === active) loadLower(active) }
            return
        }
        loadLower(active)
    }

    /** Loads the tallest picture of [active] on its own, or the next one below a picture that failed. */
    private fun loadLower(active: MusicVideoMode.Active) {
        if (adaptive) {
            adaptiveFailed = true
            loadedUrl = null
            load(active, keepPosition = true)
            return
        }
        failedHeights += loadedHeight
        if (loadedHeight > 1080) failedHeights += active.streams?.pictureOptions?.filter { it.height > 1080 }?.map { it.height }.orEmpty()
        val remaining = active.streams?.pictureOptions?.count { it.height !in failedHeights } ?: 0
        if (remaining == 0) return
        loadedUrl = null
        load(active, keepPosition = true)
    }

    private suspend fun syncLoop() {
        while (true) {
            val p = player ?: return
            val active = MusicVideoMode.active?.takeIf { it.showsPicture }
            if (active == null || claims.isEmpty()) {
                if (p.playWhenReady) p.playWhenReady = false
                playing = false
                attached?.keepScreenOn = false
                delay(SYNC_MS)
                continue
            }
            if (loadedVideoId != active.videoId) {
                load(active, keepPosition = false)
            } else if (loadedStreams !== active.streams) {
                loadedStreams = active.streams
                load(active, keepPosition = true)
            }
            // A surface that claimed while no picture was shown is attached once there is one.
            if (attached == null) route()
            delay(sync(p, active))
        }
    }

    /** The moment of the video to show, whether it moves on, and how fast. */
    private class Clock(val positionMs: Long, val playing: Boolean, val speed: Float)

    /** What the picture of [active] is held to: the video's sound, or the song while that still plays. */
    private fun clockOf(active: MusicVideoMode.Active): Clock? {
        val sound = (if (active.songSounds) SongPlayer.versionSwitchSong() else SongPlayer.musicVideoClock()) ?: return null
        val at = sound.currentPosition
        val speed = runCatching { sound.playbackParameters.speed }.getOrDefault(1f).coerceIn(0.25f, 4f)
        return Clock(if (active.songSounds) active.timing.toVideo(at) else at, sound.isPlaying, speed)
    }

    /** Holds the picture to the sound once; returns the time until the next look. */
    private fun sync(p: ExoPlayer, active: MusicVideoMode.Active): Long {
        val clock = clockOf(active) ?: return SYNC_MS
        val target = clock.positionMs
        val soundPlaying = clock.playing
        val speed = clock.speed
        val now = SystemClock.uptimeMillis()
        // A seek of the sound (or a new start) shows as a position that the elapsed time does not explain.
        val expected = if (lastTarget >= 0L && soundPlaying) lastTarget + ((now - lastTargetAt) * speed).toLong() else lastTarget
        val jumped = lastTarget >= 0L && abs(target - expected) > 300L
        lastTarget = target
        lastTargetAt = now
        playing = soundPlaying
        attached?.keepScreenOn = soundPlaying
        if (!soundPlaying) {
            if (p.playWhenReady) p.playWhenReady = false
            if (p.playbackParameters.speed != speed) p.setPlaybackSpeed(speed)
            if (abs(p.currentPosition - target) > VideoClockRules.PAUSED_SLACK_MS && p.playbackState != Player.STATE_BUFFERING) {
                p.seekTo(target)
            }
            holding = false
            return if (jumped) JUMP_SYNC_MS else SYNC_MS
        }
        val drift = p.currentPosition - target
        val ready = p.playbackState == Player.STATE_READY
        val move = VideoClockRules.move(drift, ready, jumped, now - lastSeekAt, measured = active.phase != MusicVideoMode.Phase.FOUND)
        holding = move == VideoClockRules.Move.HOLD ||
            holding && drift in VideoClockRules.NUDGE_FROM_MS..VideoClockRules.HOLD_MS
        if (p.playWhenReady == holding) p.playWhenReady = !holding
        if (holding) return drift.coerceIn(10L, SYNC_MS)
        if (move == VideoClockRules.Move.SEEK) {
            seekIsNear = target in p.currentPosition..p.bufferedPosition
            if (!seekIsNear) beginSoon()
            p.seekTo(target + if (seekIsNear) nearLeadMs else leadMs)
            p.setPlaybackSpeed(speed)
            lastSeekAt = now
            seekIssuedAt = now
        } else if (move == VideoClockRules.Move.FOLLOW && ready) {
            val wanted = VideoClockRules.nudgedSpeed(drift, speed)
            if (abs(p.playbackParameters.speed - wanted) > 0.002f) p.setPlaybackSpeed(wanted)
        }
        return if (jumped) JUMP_SYNC_MS else SYNC_MS
    }

    private fun stop() {
        syncJob?.cancel()
        syncJob = null
        detach()
        player?.release()
        player = null
        loadedVideoId = null
        loadedStreams = null
        loadedUrl = null
        adaptive = false
        activeHeight = 0
        playing = false
        holding = false
        lastTarget = -1L
    }
}
