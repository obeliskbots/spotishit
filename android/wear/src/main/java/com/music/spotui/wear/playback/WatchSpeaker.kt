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
package com.music.spotui.wear.playback

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.music.spotui.wear.NowState
import com.music.spotui.wear.PhoneLink
import com.music.spotui.wear.QueueEntry
import com.music.spotui.wear.shared.WearProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** What the watch's own player is doing while the watch is the speaker. */
data class SpeakerState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val row: Int = -1,
    /** The position when something changed last; see [WatchSpeaker.positionMs] for the present one. */
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

/** What the watch does with a state the phone published. */
internal enum class Follow { NOTHING, STAY, RESTART, MOVE, LOAD }

/**
 * Decides how the player answers [now]. [rows] are the queue rows it holds, [current] is the row it
 * is on and [ended] whether that song is over. [reported] is the row the watch reported as finished:
 * the phone may still name it for a moment, and that is told from a new choice of the same song by
 * the position, which is at the start only when the phone wants the song played again.
 */
internal fun follow(now: NowState, reported: Int, rows: List<Int>, current: Int?, started: Boolean, ended: Boolean): Follow {
    val fromStart = now.playing && now.positionMs < 2_000L
    return when {
        now.row == reported && !fromStart -> Follow.NOTHING
        !started -> Follow.LOAD
        now.row == current -> if (ended && fromStart) Follow.RESTART else Follow.STAY
        now.row in rows -> Follow.MOVE
        else -> Follow.LOAD
    }
}

/** Whether this is still the same song at the same place of the queue. */
internal fun QueueEntry.isStill(other: QueueEntry): Boolean = row == other.row && trackId == other.trackId &&
    (trackId.isNotEmpty() || title == other.title && artist == other.artist && album == other.album)

/** The rows of the player's songs [held]; one whose place in [queue] another song has taken is -1. */
internal fun rowsStillHeld(held: List<QueueEntry>, queue: List<QueueEntry>): List<Int> = held.map { entry ->
    val there = queue.firstOrNull { it.row == entry.row }
    if (there == null || there.isStill(entry)) entry.row else -1
}

/** How many of the songs the player holds [after] the present one are the [next] ones of the queue, in the same order. */
internal fun nextStillHeld(after: List<QueueEntry>, next: List<QueueEntry>): Int =
    after.zip(next).takeWhile { (held, there) -> held.isStill(there) }.size

/**
 * Plays the phone's queue on the watch's own speaker or Bluetooth headphones.
 *
 * The phone stays in charge of the queue: it pauses when the watch takes over and publishes which
 * row the watch should play. The watch plays that row and the next ones from its copy of the
 * queue (so songs follow each other without a gap), tells the phone when a song ended or could
 * not be played, and follows the phone when the row changes for another reason (a skip, or a pick
 * from the queue). Play, pause and seeking happen on the watch. Choosing the phone again, or
 * starting playback on the phone, ends it.
 */
@OptIn(UnstableApi::class)
object WatchSpeaker {
    private const val TAG = "SpotishitWear"
    private const val MAX_FAILURES_IN_A_ROW = 3
    /** "Repeat once" in [NowState.repeat]. */
    private const val REPEAT_ONCE = 2

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(SpeakerState())
    val state: StateFlow<SpeakerState> = _state

    private var app: Context? = null
    private var player: ExoPlayer? = null
    private var controller: MediaController? = null
    private var watching: Job? = null
    /** The songs of the player's items, in order. */
    private val held = ArrayList<QueueEntry>()
    /** A row the watch reported as finished; the phone's state may still name it for a moment. */
    private var reportedRow = -1
    private var failures = 0
    /** True after a song that could not play; the one after it starts at its beginning. */
    private var afterFailure = false
    private var started = false

    /** The player, created by [WatchPlaybackService]; null while the service is not running. */
    fun player(): ExoPlayer? = player

    /** Where the watch's own player is in its song now. */
    fun positionMs(): Long = player?.currentPosition?.coerceAtLeast(0L) ?: 0L

    /** Builds the player. Called by [WatchPlaybackService.onCreate]. */
    fun create(context: Context): ExoPlayer {
        player?.let { return it }
        val appContext = context.applicationContext
        app = appContext
        PhoneLink.start(appContext)
        // Runs on the player's loading thread, where waiting for the phone lookup is fine.
        val factory = PhoneChannelDataSource.Factory(appContext) { runBlocking { PhoneLink.phone(appContext) } }
        val built = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(factory))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        built.addListener(listener)
        player = built
        follow()
        return built
    }

    /** Releases the player. Called by [WatchPlaybackService.onDestroy]. */
    fun destroyed() {
        watching?.cancel()
        watching = null
        player?.removeListener(listener)
        player?.release()
        player = null
        controller?.release()
        controller = null
        held.clear()
        started = false
        _state.value = SpeakerState()
    }

    /**
     * Makes the watch the speaker: asks the phone to hand over and starts the playback service,
     * which then follows the phone's state.
     */
    fun begin(context: Context) {
        val appContext = context.applicationContext
        app = appContext
        _state.value = _state.value.copy(active = true, buffering = true)
        PhoneLink.command(appContext, WearProtocol.Command.SPEAKER_WATCH)
        connectService(appContext)
    }

    /** Hands the sound back to the phone at the watch's row and position. */
    fun handBack(context: Context) {
        val p = player
        val row = currentRow() ?: PhoneLink.now.value.row
        val position = p?.currentPosition ?: 0L
        PhoneLink.command(context, WearProtocol.Command.SPEAKER_PHONE + "$row:$position")
        stop()
    }

    /** Play or pause on the watch. */
    fun toggle() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            // The last song is over: it plays again, as on the phone.
            reportedRow = -1
            p.seekTo(p.currentMediaItemIndex, 0L)
            p.play()
        } else if (p.playbackState == Player.STATE_IDLE) {
            // After an error the player still means to play, but stands.
            p.prepare()
            p.play()
        } else if (p.playWhenReady) p.pause() else p.play()
    }

    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs)
    }

    private fun stop() {
        started = false
        // The next hand-over may start on the row that ended here, and starts counting errors anew.
        reportedRow = -1
        failures = 0
        player?.stop()
        player?.clearMediaItems()
        held.clear()
        _state.value = SpeakerState()
        controller?.release()
        controller = null
    }

    private fun connectService(context: Context) {
        if (controller != null) return
        val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, WatchPlaybackService::class.java))).buildAsync()
        future.addListener({
            val built = runCatching { future.get() }.getOrNull()
            // The hand-over may have been stopped while the controller was built.
            if (built != null && _state.value.active) controller = built else built?.release()
        }, { main.post(it) })
    }

    /** Follows the phone's published state while the service runs. */
    private fun follow() {
        watching?.cancel()
        watching = scope.launch {
            PhoneLink.now.collect { now -> apply(now) }
        }
    }

    private fun apply(now: NowState) {
        if (!now.onWatch) {
            if (started) {
                Log.i(TAG, "The phone plays again; the watch stops")
                stop()
            } else if (_state.value.active || _state.value.buffering) {
                // The phone did not take the hand-over: stop showing the watch as the speaker.
                _state.value = SpeakerState()
            }
            return
        }
        val p = player ?: return
        val rows = rowsStillHeld(held, now.queue)
        val answer = follow(now, reportedRow, rows, rows.getOrNull(p.currentMediaItemIndex), started, p.playbackState == Player.STATE_ENDED)
        if (answer == Follow.NOTHING) return
        reportedRow = -1
        when (answer) {
            Follow.LOAD -> load(now, firstLoad = !started && !afterFailure)
            Follow.MOVE, Follow.RESTART -> {
                p.seekTo(rows.indexOf(now.row), 0L)
                p.prepare()
                p.play()
                extend(now)
            }
            else -> extend(now)
        }
    }

    /** Loads the queue from the phone's row, at the phone's position when the watch takes over. */
    private fun load(now: NowState, firstLoad: Boolean) {
        val p = player ?: return
        val entries = now.queue.filter { it.row >= now.row }
        if (entries.isEmpty()) {
            _state.value = _state.value.copy(active = true, buffering = false)
            return
        }
        held.clear()
        held += entries
        val start = if (firstLoad) now.positionNow() else 0L
        p.setMediaItems(entries.map(::item), 0, start)
        p.repeatMode = if (now.repeat == 3 || now.repeat == 2) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.prepare()
        p.play()
        started = true
        afterFailure = false
        _state.value = _state.value.copy(active = true, row = now.row)
    }

    /** Lets the songs after the present one be those of the phone's queue. The player loads only the next one of them. */
    private fun extend(now: NowState) {
        val p = player ?: return
        val first = p.currentMediaItemIndex + 1
        val current = held.getOrNull(first - 1) ?: return
        val next = now.queue.filter { it.row > current.row }
        val same = nextStillHeld(held.drop(first), next)
        if (first + same < held.size) {
            p.removeMediaItems(first + same, held.size)
            held.subList(first + same, held.size).clear()
        }
        val more = next.drop(same)
        if (more.isNotEmpty()) p.addMediaItems(more.map(::item))
        held += more
        p.repeatMode = if (now.repeat == 3 || now.repeat == 2) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    private fun currentRow(): Int? = held.getOrNull(player?.currentMediaItemIndex ?: -1)?.row

    private fun item(entry: QueueEntry): MediaItem = MediaItem.Builder()
        .setMediaId("row:${entry.row}")
        .setUri(PhoneChannelDataSource.address(entry.trackId, entry.title, entry.artist, entry.album, entry.durationMs))
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(entry.title).setArtist(entry.artist).setAlbumTitle(entry.album).build(),
        )
        .build()

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = player ?: return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                val finished = held.getOrNull(p.currentMediaItemIndex - 1)?.row
                if (finished != null) {
                    reportedRow = finished
                    failures = 0
                    app?.let { PhoneLink.command(it, WearProtocol.Command.WATCH_ENDED + finished) }
                }
            } else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && PhoneLink.now.value.repeat == REPEAT_ONCE) {
                // "Repeat once" is used up by this start; the phone switches it off as for its own player.
                p.repeatMode = Player.REPEAT_MODE_OFF
                app?.let { PhoneLink.command(it, WearProtocol.Command.WATCH_REPEATED) }
            }
            publish()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = publish()

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = publish()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val p = player ?: return
            app?.let { PhoneLink.command(it, WearProtocol.Command.WATCH_STATE + "${if (isPlaying) 1 else 0}:${p.currentPosition}") }
            publish()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && started) {
                currentRow()?.let { row ->
                    reportedRow = row
                    app?.let { PhoneLink.command(it, WearProtocol.Command.WATCH_ENDED + row) }
                }
            }
            publish()
        }

        override fun onPlayerError(error: PlaybackException) {
            val context = app ?: return
            val row = currentRow()
            Log.w(TAG, "Watch playback failed on row $row: ${error.errorCodeName}")
            _state.value = _state.value.copy(playing = false, buffering = false)
            scope.launch {
                // With the phone out of reach every song would fail: this one waits where it is.
                val reachable = PhoneLink.findAgain(context)
                if (reachable && row != null && row == currentRow() && player?.playbackState == Player.STATE_IDLE) skip(context, row)
            }
        }
    }

    /** Asks the phone to move past a song that could not be played. */
    private fun skip(context: Context, row: Int) {
        if (++failures >= MAX_FAILURES_IN_A_ROW) return
        reportedRow = -1
        held.clear()
        started = false
        afterFailure = true
        PhoneLink.command(context, WearProtocol.Command.WATCH_SKIP + row)
    }

    /** Updates [state] from the player. */
    private fun publish() {
        val p = player ?: return
        _state.value = _state.value.copy(
            active = started || _state.value.active,
            playing = p.isPlaying,
            buffering = p.playbackState == Player.STATE_BUFFERING,
            row = currentRow() ?: -1,
            positionMs = positionMs(),
            durationMs = p.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
        )
    }
}
