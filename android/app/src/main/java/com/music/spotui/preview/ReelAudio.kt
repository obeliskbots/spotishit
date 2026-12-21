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
package com.music.spotui.preview

import android.content.Context
import android.media.AudioAttributes as PlatformAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Plays the preview clips of the feed so that a swipe starts the next clip at once.
 *
 * Up to three players are kept prepared: the clip on screen and the clips just before and after
 * it, paused at their start. A swipe only changes which prepared player is heard, with a short
 * fade. The clips after those are downloaded ahead into a small disk cache, so preparing them
 * later reads from storage. The players render audio only and start after a tenth of a second of
 * buffered sound instead of the usual second. One audio focus request covers the whole feed.
 */
@OptIn(UnstableApi::class)
class ReelAudio(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext

    /** A clip to keep prepared: the feed item's id and the clip's address. */
    data class Target(val id: String, val url: String)

    /** Events for the feed: a clip started (with the time since it was chosen), looped, or failed. */
    interface Listener {
        fun onStarted(id: String, latencyMs: Long) {}
        fun onLooped(id: String) {}
        fun onFailed(id: String) {}
        fun onWaiting(id: String, waiting: Boolean) {}
    }

    var listener: Listener? = null

    private inner class Slot {
        val player: ExoPlayer = newPlayer(this)
        var id = ""
        var url = ""
        var chosenAt = 0L
        var startedReported = false
        var heardFrom = -1L
        var heard = 0L
        var fade: Job? = null
        var fadeTarget = 0f
    }

    private val slots = ArrayList<Slot>(3)
    private var activeId = ""
    private var wantPlaying = false
    private var hasFocus = false
    private var ducked = false
    private var resumeOnGain = false
    private val prefetches = HashMap<String, Pair<Job, CacheWriter?>>()
    private val prefetchPermits = Semaphore(2)

    private val upstream = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(5_000)
        .setReadTimeoutMs(8_000)
        .setAllowCrossProtocolRedirects(true)
    private val sources = CacheDataSource.Factory()
        .setCache(cache(app))
        .setUpstreamDataSourceFactory(upstream)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    private val mediaSources = ProgressiveMediaSource.Factory(sources)

    private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            PlatformAttributes.Builder().setUsage(PlatformAttributes.USAGE_MEDIA).setContentType(PlatformAttributes.CONTENT_TYPE_MUSIC).build(),
        )
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener { change -> scope.launch { onFocusChange(change) } }
        .build()

    private fun newPlayer(slot: Slot): ExoPlayer {
        // Audio only: no video, text or metadata renderers are created for the clips.
        val renderers = RenderersFactory { handler, _, audioListener, _, _ ->
            arrayOf(MediaCodecAudioRenderer(app, MediaCodecSelector.DEFAULT, handler, audioListener))
        }
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 32_000, 100, 400)
            .setTargetBufferBytes(3 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        return ExoPlayer.Builder(app, renderers)
            .setMediaSourceFactory(mediaSources)
            .setLoadControl(load)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                setAudioAttributes(
                    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                    false,
                )
                repeatMode = Player.REPEAT_MODE_ONE
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        val now = SystemClock.elapsedRealtime()
                        if (isPlaying) {
                            slot.heardFrom = now
                        } else if (slot.heardFrom >= 0) {
                            slot.heard += now - slot.heardFrom
                            slot.heardFrom = -1
                        }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && slot.id == activeId) listener?.onLooped(slot.id)
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (slot.id == activeId) listener?.onWaiting(slot.id, state == Player.STATE_BUFFERING || state == Player.STATE_IDLE)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "clip failed: ${error.errorCodeName}")
                        val id = slot.id
                        slot.id = ""
                        slot.url = ""
                        listener?.onFailed(id)
                    }
                })
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                        if (slot.id != activeId || slot.startedReported || slot.chosenAt == 0L) return
                        slot.startedReported = true
                        val latency = playoutStartSystemTimeMs - slot.chosenAt
                        Log.i(TAG, "clip audible ${latency} ms after it was chosen")
                        listener?.onStarted(slot.id, latency)
                    }
                })
            }
    }

    /**
     * Keeps [active] and [neighbours] prepared (at most three clips), makes [active] the clip
     * that is heard when [play] is true, and downloads [ahead] into the cache.
     */
    fun arrange(active: Target?, neighbours: List<Target>, ahead: List<Target>, play: Boolean) {
        val wanted = (listOfNotNull(active) + neighbours).distinctBy { it.id }.take(3)
        val wantedIds = wanted.mapTo(HashSet()) { it.id }
        for (target in wanted) {
            if (slots.any { it.id == target.id && it.url == target.url }) continue
            val slot = slots.firstOrNull { it.id.isEmpty() } ?: slots.firstOrNull { it.id !in wantedIds }
                ?: if (slots.size < 3) Slot().also { slots += it } else continue
            load(slot, target)
        }
        val newActive = active?.id.orEmpty()
        if (newActive != activeId) {
            slots.firstOrNull { it.id == activeId }?.let { fadeOutAndRewind(it) }
            activeId = newActive
            slots.firstOrNull { it.id == newActive }?.let { slot ->
                slot.chosenAt = System.currentTimeMillis()
                slot.startedReported = false
                slot.heard = 0
                slot.heardFrom = if (slot.player.isPlaying) SystemClock.elapsedRealtime() else -1
            }
            listener?.onWaiting(newActive, newActive.isNotEmpty() && !ready(newActive))
        }
        wantPlaying = play
        apply()
        prefetch(ahead.filter { it.id !in wantedIds })
    }

    private fun load(slot: Slot, target: Target) {
        slot.fade?.cancel()
        slot.id = target.id
        slot.url = target.url
        slot.heard = 0
        slot.heardFrom = -1
        slot.startedReported = false
        slot.player.playWhenReady = false
        slot.player.volume = 0f
        slot.fadeTarget = 0f
        slot.player.setMediaItem(MediaItem.Builder().setUri(target.url).setMediaId(target.id).build())
        slot.player.prepare()
    }

    /** Plays the active clip and keeps the others paused, as [wantPlaying] and the audio focus allow. */
    private fun apply() {
        val active = slots.firstOrNull { it.id == activeId && it.id.isNotEmpty() } ?: return
        if (active.player.playbackState == Player.STATE_IDLE && active.url.isNotEmpty()) active.player.prepare()
        if (wantPlaying && requestFocus()) {
            val target = if (ducked) DUCK else 1f
            if (active.player.playbackState == Player.STATE_ENDED) active.player.seekTo(0)
            active.player.playWhenReady = true
            if (active.fadeTarget != target || (active.fade?.isActive != true && active.player.volume != target)) {
                fade(active, target, FADE_IN_MS)
            }
        } else if (active.player.playWhenReady && active.fadeTarget != 0f) {
            fade(active, 0f, FADE_OUT_MS) { active.player.playWhenReady = false }
        }
    }

    private fun fadeOutAndRewind(slot: Slot) {
        if (!slot.player.playWhenReady) {
            slot.fade?.cancel()
            if (slot.player.currentPosition > 0) slot.player.seekTo(0)
            return
        }
        fade(slot, 0f, FADE_OUT_MS) {
            slot.player.playWhenReady = false
            slot.player.seekTo(0)
        }
    }

    private fun fade(slot: Slot, to: Float, durationMs: Long, then: (() -> Unit)? = null) {
        slot.fade?.cancel()
        slot.fadeTarget = to
        val player = slot.player
        val from = player.volume
        slot.fade = scope.launch {
            val start = SystemClock.uptimeMillis()
            while (isActive) {
                val t = ((SystemClock.uptimeMillis() - start).toFloat() / durationMs).coerceIn(0f, 1f)
                player.volume = from + (to - from) * t
                if (t >= 1f) break
                delay(12)
            }
            then?.invoke()
        }
    }

    /** Pauses or resumes the clip on screen. */
    fun setPlaying(play: Boolean) {
        wantPlaying = play
        apply()
    }

    /** True while the clip on screen should be heard. */
    val playing: Boolean get() = wantPlaying

    /** Milliseconds of the clip [id] heard since it became the active clip. */
    fun heardMs(id: String): Long {
        val slot = slots.firstOrNull { it.id == id } ?: return 0
        val running = if (slot.heardFrom >= 0) SystemClock.elapsedRealtime() - slot.heardFrom else 0
        return slot.heard + running
    }

    /** True when the clip [id] is prepared and able to play at once. */
    fun ready(id: String): Boolean = slots.any { it.id == id && it.player.playbackState == Player.STATE_READY }

    /** How far the active clip has played, from 0 to 1. Call it on the main thread. */
    fun progress(): Float {
        val slot = slots.firstOrNull { it.id == activeId && it.id.isNotEmpty() } ?: return 0f
        val duration = slot.player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: return 0f
        return (slot.player.currentPosition.toFloat() / duration).coerceIn(0f, 1f)
    }

    /** The length of the clip [id] in milliseconds, or 30 seconds while it is not known. */
    fun clipMs(id: String): Long {
        val slot = slots.firstOrNull { it.id == id } ?: return 30_000L
        return slot.player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 30_000L
    }

    private fun prefetch(targets: List<Target>) {
        val keep = targets.mapTo(HashSet()) { it.url }
        prefetches.keys.filter { it !in keep }.forEach { url ->
            prefetches.remove(url)?.let { (job, writer) ->
                writer?.cancel()
                job.cancel()
            }
        }
        for (target in targets) {
            if (target.url in prefetches) continue
            val writer = CacheWriter(sources.createDataSource(), DataSpec(Uri.parse(target.url)), null, null)
            val job = scope.launch(Dispatchers.IO) {
                prefetchPermits.withPermit {
                    runCatching { writer.cache() }.onFailure { Log.d(TAG, "clip prefetch stopped: ${it.javaClass.simpleName}") }
                }
            }
            prefetches[target.url] = job to writer
        }
    }

    private fun requestFocus(): Boolean {
        if (hasFocus) return true
        hasFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    /** Gives up the audio focus, for example while a whole song plays through the main player. */
    fun releaseFocus() {
        if (hasFocus) audioManager.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
        resumeOnGain = false
    }

    private fun onFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                ducked = false
                if (resumeOnGain) {
                    resumeOnGain = false
                    wantPlaying = true
                }
                apply()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                apply()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnGain = wantPlaying
                wantPlaying = false
                apply()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                wantPlaying = false
                apply()
                listener?.onWaiting(activeId, false)
                focusLost?.invoke()
            }
        }
    }

    /** Called when another player took the audio focus for good. */
    var focusLost: (() -> Unit)? = null

    /** Releases the players, stops downloads and gives up the audio focus. */
    fun release() {
        prefetches.values.forEach { (job, writer) ->
            writer?.cancel()
            job.cancel()
        }
        prefetches.clear()
        slots.forEach {
            it.fade?.cancel()
            it.player.release()
        }
        slots.clear()
        releaseFocus()
    }

    companion object {
        private const val TAG = "SpotishitReel"
        private const val FADE_IN_MS = 140L
        private const val FADE_OUT_MS = 110L
        private const val DUCK = 0.25f
        private const val CACHE_BYTES = 48L * 1024 * 1024

        @Volatile
        private var shared: SimpleCache? = null

        /** The disk cache of clips, shared by every feed in the process (a folder may have only one). */
        @Synchronized
        fun cache(context: Context): SimpleCache {
            shared?.let { return it }
            val dir = File(context.applicationContext.cacheDir, "reel-clips")
            return SimpleCache(dir, LeastRecentlyUsedCacheEvictor(CACHE_BYTES), StandaloneDatabaseProvider(context.applicationContext))
                .also { shared = it }
        }
    }
}
