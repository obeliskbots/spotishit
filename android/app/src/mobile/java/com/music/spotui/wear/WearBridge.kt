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
package com.music.spotui.wear

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.palette.graphics.Palette
import com.bumptech.glide.Glide
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.common.util.concurrent.ListenableFuture
import com.music.spotui.cast.CastMediaServer
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.drive.DriveSongs
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.PhoneStreamRelay
import com.music.spotui.tvsync.TvLanHttp
import com.music.spotui.tvsync.TvSyncSnapshotBuilder
import com.music.spotui.ui.notification.PlaybackService
import com.music.spotui.wear.shared.WearProtocol
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone side of Spotishit for Wear OS.
 *
 * While a watch with the Spotishit watch app is reachable, the phone publishes the playing song,
 * the player state, the next songs of the queue and a small cover as one Data Layer item
 * ([WearProtocol.NOW_PATH]); it checks for changes once a second and publishes only when something
 * changed. While the song is paused and the display is off it does not look, but waits to be told
 * of a change (see [rest]). What it published last stays in the Data Layer, so a process that the
 * system starts again goes on from there (see [takeUp]). Commands and requests from the watch are
 * carried out through the app's own playback session, the same way the car screens use it. When the watch is the speaker the phone pauses,
 * keeps track of the row the watch plays and sends each song's audio over a Data Layer channel
 * from its own sources and playback cache (see [PhoneStreamRelay]).
 *
 * The Data Layer only connects apps with the same package name and signing key on devices paired
 * with this phone, so the watch app is the only other party.
 */
@OptIn(UnstableApi::class)
object WearBridge {
    private const val TAG = "SpotishitWear"
    private const val QUEUE_ROWS = 30
    private const val COVER_PX = 320
    /** A position that is further off than this is corrected at once. */
    private const val JUMP_MS = 2_500L
    /** A position that is a little off, after a short stall for example, is corrected after this time. */
    private const val RESYNC_MS = 30_000L
    private const val RESYNC_DRIFT_MS = 500L
    private const val AFTER_COMMAND_MS = 250L
    private const val BROWSER_IDLE_MS = 120_000L
    private const val PICK_REDIRECT_MS = 20_000L
    private const val COVER_RETRY_MAX_MS = 60_000L
    private const val REST_AFTER_MS = 30_000L

    // The playback session's custom commands for like, shuffle and repeat (the values of
    // SessionButtons.ACTION_LIKE, ACTION_SHUFFLE and ACTION_REPEAT), as the media notification sends them.
    private const val ACTION_LIKE = "com.music.spotishit.LIKE"
    private const val ACTION_SHUFFLE = "com.music.spotishit.SHUFFLE"
    private const val ACTION_REPEAT = "com.music.spotishit.REPEAT"

    private lateinit var app: Application
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "Spotishit-wear").apply { isDaemon = true } }

    @Volatile private var started = false
    private var watchNearby = false
    private var polling = false

    /** Waits for a change of the song while the checks rest, and null while they run. Main thread only. */
    private var resting: Job? = null
    internal val isResting: Boolean get() = resting != null

    internal lateinit var nowItem: NowItem

    // What was published last, to publish only changes.
    private var published: PutDataMapRequest? = null
    private var lastSignature = ""
    private var lastPublishAt = 0L
    private var lastPosition = 0L
    private var lastDuration = 0L
    private var lastPlaying = false
    private var lastLoading = false
    private var lastSpeed = 1f
    private var lastStamp = 0L

    /** Whether the watch app counts the position with the published speed, and not while a song loads. */
    private var watchCounts = false

    /** Ends when it is known what this phone published before its process started. */
    private val takenUp by lazy { scope.launch { nowItem.last()?.let(::takeUp) } }

    /** A small picture of a song's cover and its main colour. */
    private class Cover(val uri: String, val jpeg: ByteArray, val accent: Int)

    private var cover: Cover? = null
    /** The cover of the song after the shown one, made ahead so that it reaches the watch together with that song. */
    private var nextCover: Cover? = null
    private var nextCoverAsked = ""
    private var coverLoading = ""
    /** A cover that could not be loaded, how often in a row, and when it is asked for again. */
    private var coverMissing = ""
    private var coverMisses = 0
    private var coverRetryAt = 0L

    // The watch as the speaker.
    private var speaker = "phone"
    private var watchRow = -1
    private var watchPlaying = false
    private var watchPositionMs = 0L
    private var watchPositionAt = 0L
    private var speakerSince = 0L
    private var phoneWasPlaying = false
    internal val watchPlays: Boolean get() = speaker == "watch" && watchPlaying
    /** Until this time, a song started on the phone came from a pick on the watch and plays there. */
    private var pickRedirectUntil = 0L

    private var browser: MediaBrowser? = null
    private var pendingBrowser: ListenableFuture<MediaBrowser>? = null

    /** Starts the playback session, which restores the queue. */
    internal var startSession: suspend () -> Unit = { connected() }

    /** Starts looking for a watch. Called once from the application. */
    fun start(application: Application) {
        if (started) return
        started = true
        app = application
        if (!::nowItem.isInitialized) nowItem = DataLayerNowItem(app)
        runCatching {
            val capabilities = Wearable.getCapabilityClient(app)
            capabilities.addListener({ info -> main.post { setWatch(info.nodes.isNotEmpty()) } }, WearProtocol.WATCH_CAPABILITY)
            capabilities.getCapability(WearProtocol.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener { info -> main.post { setWatch(info.nodes.isNotEmpty()) } }
        }.onFailure { Log.i(TAG, "Wear OS Data Layer not available: ${it.javaClass.simpleName}") }
    }

    /** Makes sure the bridge runs when the system starts the app for a watch message. */
    internal fun ensure(application: Application) {
        start(application)
        main.post { setWatch(true) }
    }

    internal fun setWatch(nearby: Boolean) {
        if (nearby == watchNearby) return
        watchNearby = nearby
        Log.i(TAG, if (nearby) "Watch connected" else "Watch disconnected")
        if (nearby && !polling) {
            polling = true
            lastSignature = ""
            app.registerReceiver(displayOn, IntentFilter(Intent.ACTION_SCREEN_ON))
            scope.launch {
                takenUp.join()
                main.removeCallbacks(tick)
                tick.run()
            }
        } else if (!nearby) {
            polling = false
            resting?.cancel()
            resting = null
            runCatching { app.unregisterReceiver(displayOn) }
            main.removeCallbacks(tick)
        }
    }

    private val displayOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = wake()
    }

    /** Whether nothing can change unseen: the phone's song is paused, its display is off and the watch has it all. */
    private fun mayRest(): Boolean =
        !lastPlaying && speaker == "phone" && coverLoading.isEmpty() &&
            SongPlayer.currentState()?.playingState?.value != true &&
            SystemClock.elapsedRealtime() - lastPublishAt > REST_AFTER_MS &&
            app.getSystemService(PowerManager::class.java)?.isInteractive == false

    /**
     * Ends the checks until something changes: playback or its position ([WearHook.playbackChanged]),
     * the display, or the song, its heart and its queue, which are followed here.
     */
    private fun rest() {
        resting = scope.launch {
            val state = SongPlayer.currentState() ?: awaitCancellation()
            if (coverMissing.isNotEmpty()) {
                val wait = (coverRetryAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                withTimeoutOrNull(wait) {
                    snapshotFlow { signature(state, shownSong(state)) }.first { it != lastSignature }
                }
            } else {
                snapshotFlow { signature(state, shownSong(state)) }.first { it != lastSignature }
            }
            wake()
        }
    }

    /** Checks again now when the checks rest. Safe to call from any thread. */
    internal fun wake() {
        main.post {
            val waiting = resting ?: return@post
            waiting.cancel()
            resting = null
            tick.run()
        }
    }

    /** Checks again right after a command, whose result comes from the playback session a moment later. */
    private fun checkSoon() {
        if (!polling) return
        resting?.cancel()
        resting = null
        main.removeCallbacks(tick)
        main.postDelayed(tick, AFTER_COMMAND_MS)
    }

    /**
     * Goes on from [item], which this phone published before its process ended. A watch that is the
     * speaker stays it: the paused phone app is one that the system ends early.
     */
    internal fun takeUp(item: PutDataMapRequest) {
        val last = item.dataMap
        remember(item, (System.currentTimeMillis() - last.getLong(WearProtocol.Now.POSITION_AT)).coerceAtLeast(0L))
        lastStamp = last.getLong(WearProtocol.Now.STAMP)
        speaker = last.getString(WearProtocol.Now.SPEAKER, "phone")
        if (speaker != "watch") return
        speakerSince = lastPublishAt
        watchRow = last.getInt(WearProtocol.Now.ROW)
        watchPlaying = lastPlaying
        watchPositionMs = lastPosition
        watchPositionAt = lastPublishAt
        Log.i(TAG, "The watch is still the speaker at row $watchRow")
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!polling) return
            runCatching { check() }.onFailure { Log.w(TAG, "Watch update failed: ${it.javaClass.simpleName}") }
            if (mayRest()) return rest()
            main.postDelayed(this, if (lastPlaying || speaker == "watch") 1_000L else 2_000L)
        }
    }

    /** Publishes the state when it changed since the last publish. */
    private fun check() {
        val state = SongPlayer.currentState() ?: return publishEnd()
        val playing = state.playingState.value
        val now = SystemClock.elapsedRealtime()
        if (speaker == "watch" && playing && !phoneWasPlaying && now - speakerSince > 3_000L) {
            if (now < pickRedirectUntil) {
                // A song picked on the watch started on the phone: it continues on the watch.
                pickRedirectUntil = 0L
                SongPlayer.pause()
                watchRow = state.songIndex.value
                watchPositionMs = 0L
                watchPositionAt = now
                watchPlaying = true
                speakerSince = now
                Log.i(TAG, "A pick from the watch plays on the watch")
            } else {
                // Playback started on the phone itself: the phone is the speaker again.
                speaker = "phone"
                Log.i(TAG, "Playback started on the phone; the watch stops")
            }
        }
        phoneWasPlaying = playing && speaker == "phone"
        val shown = shownSong(state)
        nextCover?.takeIf { it.uri == shown?.coverUri }?.let { cover = it }
        val signature = signature(state, shown)
        val position = positionNow(state)
        val drift = abs(position - expectedPosition(now))
        val inexact = drift > RESYNC_DRIFT_MS || abs(durationMs(shown) - lastDuration) > RESYNC_DRIFT_MS
        if (signature != lastSignature || drift > JUMP_MS || (playing && inexact && now - lastPublishAt > RESYNC_MS)) {
            lastSignature = signature
            publish(state, shown, position, if (speaker == "watch") watchPlaying else playing)
        }
        shown?.coverUri?.let { loadCover(it) }
        if (cover?.uri == shown?.coverUri) loadNextCover(state)
    }

    /** Where the watch believes the song is, from what was published last. */
    private fun expectedPosition(now: Long): Long = when {
        !lastPlaying || lastLoading && watchCounts -> lastPosition
        else -> lastPosition + ((now - lastPublishAt) * if (watchCounts) lastSpeed else 1f).toLong()
    }

    private fun speed(): Float = if (speaker == "phone") SongPlayer.getPlaybackSpeed() else 1f

    /** Everything the watch shows apart from the position, as one text to compare. */
    private fun signature(state: CurrentSongState, shown: SongsModel?): String = listOf(
        speaker, watchPlaying, shownRow(state), state.songId.value, state.title.value, state.playingState.value,
        state.preparingState.value, isLiked(state, shown), state.shuffle.value, state.trackRepeat.value.ordinal,
        shownRows(state).hashCode(), cover?.uri, speed(), durationMs(shown),
        shown?.singer ?: state.singer.value, shown?.album ?: state.album.value,
    ).joinToString("|")

    private fun shownRow(state: CurrentSongState): Int = if (speaker == "watch") watchRow else state.songIndex.value

    private fun shownSong(state: CurrentSongState): SongsModel? = state.queue.value.getOrNull(shownRow(state))

    /** The part of the queue that the watch gets: the shown song and the ones after it. */
    private fun shownRows(state: CurrentSongState): List<SongsModel> =
        state.queue.value.let { it.subList(shownRow(state).coerceIn(0, it.size), it.size).take(QUEUE_ROWS) }

    private fun isLiked(state: CurrentSongState, shown: SongsModel?): Boolean =
        if (shown == null || shown.id == state.songId.value) state.likeState.value else isSongLiked(app, shown.id.toString())

    private fun durationMs(shown: SongsModel?): Long {
        val known = shown?.durationMs?.toLong() ?: 0L
        return if (speaker == "watch") known else SongPlayer.getDuration().takeIf { it > 0 } ?: known
    }

    private fun positionNow(state: CurrentSongState): Long {
        if (speaker != "watch") return SongPlayer.getCurrentPosition().coerceAtLeast(0L)
        val moved = if (watchPlaying) SystemClock.elapsedRealtime() - watchPositionAt else 0L
        return watchPositionMs + moved
    }

    private fun publish(state: CurrentSongState, shown: SongsModel?, position: Long, playing: Boolean) {
        val row = shownRow(state)
        val request = PutDataMapRequest.create(WearProtocol.NOW_PATH)
        val map = request.dataMap
        map.putString(WearProtocol.Now.TITLE, shown?.title ?: state.title.value)
        map.putString(WearProtocol.Now.ARTIST, shown?.singer ?: state.singer.value)
        map.putString(WearProtocol.Now.ALBUM, shown?.album ?: state.album.value)
        map.putString(WearProtocol.Now.TRACK_ID, shown?.spotifyTrackId.orEmpty())
        map.putLong(WearProtocol.Now.DURATION_MS, durationMs(shown))
        map.putLong(WearProtocol.Now.POSITION_MS, position)
        map.putLong(WearProtocol.Now.POSITION_AT, System.currentTimeMillis())
        map.putBoolean(WearProtocol.Now.PLAYING, playing)
        map.putFloat(WearProtocol.Now.SPEED, speed())
        map.putBoolean(WearProtocol.Now.LOADING, speaker != "watch" && state.preparingState.value)
        map.putBoolean(WearProtocol.Now.LIKED, isLiked(state, shown))
        map.putBoolean(WearProtocol.Now.SAVABLE, com.music.spotui.ui.components.SaveSheet.canSave(shown?.url))
        map.putBoolean(WearProtocol.Now.SHUFFLE, state.shuffle.value)
        map.putInt(WearProtocol.Now.REPEAT, state.trackRepeat.value.ordinal)
        map.putString(WearProtocol.Now.SPEAKER, speaker)
        map.putInt(WearProtocol.Now.ROW, row)
        val rows = JSONArray()
        for ((index, song) in shownRows(state).withIndex()) {
            rows.put(
                JSONObject()
                    .put(WearProtocol.QueueRow.ROW, row.coerceAtLeast(0) + index)
                    .put(WearProtocol.QueueRow.TRACK_ID, song.spotifyTrackId)
                    .put(WearProtocol.QueueRow.TITLE, song.title)
                    .put(WearProtocol.QueueRow.ARTIST, song.singer)
                    .put(WearProtocol.QueueRow.ALBUM, song.album)
                    .put(WearProtocol.QueueRow.DURATION_MS, song.durationMs),
            )
        }
        map.putString(WearProtocol.Now.QUEUE, rows.toString())
        cover?.takeIf { it.uri == shown?.coverUri }?.let {
            map.putAsset(WearProtocol.Now.COVER, Asset.createFromBytes(it.jpeg))
            map.putString(WearProtocol.Now.COVER_KEY, it.uri)
            map.putInt(WearProtocol.Now.ACCENT, it.accent)
        }
        map.putBoolean(WearProtocol.Now.CONNECTED, true)
        send(request)
    }

    private fun send(request: PutDataMapRequest) {
        lastStamp = maxOf(System.currentTimeMillis(), lastStamp + 1)
        request.dataMap.putLong(WearProtocol.Now.STAMP, lastStamp)
        remember(request, 0L)
        nowItem.publish(request)
    }

    /** Remembers [item] as what the watch has, published [agoMs] ago. */
    private fun remember(item: PutDataMapRequest, agoMs: Long) {
        val map = item.dataMap
        published = item
        lastPublishAt = SystemClock.elapsedRealtime() - agoMs
        lastPosition = map.getLong(WearProtocol.Now.POSITION_MS)
        lastDuration = map.getLong(WearProtocol.Now.DURATION_MS)
        lastPlaying = map.getBoolean(WearProtocol.Now.PLAYING)
        lastLoading = map.getBoolean(WearProtocol.Now.LOADING)
        lastSpeed = map.getFloat(WearProtocol.Now.SPEED, 1f)
    }

    /** Tells the watch that the song no longer plays when the playback session has ended with the app. */
    private fun publishEnd() {
        val request = published?.takeIf {
            speaker == "phone" && (lastPlaying || lastLoading || it.dataMap.getString(WearProtocol.Now.SPEAKER, "phone") != speaker)
        } ?: return
        val map = request.dataMap
        map.putString(WearProtocol.Now.SPEAKER, speaker)
        val position = expectedPosition(SystemClock.elapsedRealtime())
        // An end that is noticed long afterwards says nothing about the position.
        map.putLong(WearProtocol.Now.POSITION_MS, position.takeIf { it < lastDuration } ?: 0L)
        map.putLong(WearProtocol.Now.POSITION_AT, System.currentTimeMillis())
        map.putBoolean(WearProtocol.Now.PLAYING, false)
        map.putBoolean(WearProtocol.Now.LOADING, false)
        lastSignature = ""
        send(request)
    }

    /** Makes the cover of the next song of the queue, once. */
    private fun loadNextCover(state: CurrentSongState) {
        val next = state.queue.value.getOrNull(shownRow(state) + 1)?.coverUri ?: return
        if (next == nextCoverAsked) return
        nextCoverAsked = next
        loadCover(next)
    }

    /** Loads a small cover and its main colour for [uri]; the shown song's is published at once. */
    private fun loadCover(uri: String) {
        if (uri.isBlank() || uri == cover?.uri || uri == nextCover?.uri || uri == coverLoading) return
        if (uri == coverMissing && SystemClock.elapsedRealtime() < coverRetryAt) return
        coverLoading = uri
        io.execute {
            val loaded = runCatching {
                val bitmap = Glide.with(app).asBitmap().load(uri).submit(COVER_PX, COVER_PX).get(15, TimeUnit.SECONDS)
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                val palette = Palette.from(bitmap).maximumColorCount(12).generate()
                val accent = palette.vibrantSwatch?.rgb ?: palette.dominantSwatch?.rgb ?: 0
                Cover(uri, out.toByteArray(), accent)
            }.getOrNull()
            main.post {
                if (coverLoading == uri) coverLoading = ""
                val isShown = uri == SongPlayer.currentState()?.let(::shownSong)?.coverUri
                if (loaded != null && isShown) {
                    cover = loaded
                    coverMissing = ""
                    check()
                } else if (loaded != null) {
                    nextCover = loaded
                } else if (isShown) {
                    // Asked for again after 2, 4, 8 seconds and so on, up to a minute, instead of at every check.
                    coverMisses = if (uri == coverMissing) coverMisses + 1 else 1
                    coverMissing = uri
                    coverRetryAt = SystemClock.elapsedRealtime() + minOf(COVER_RETRY_MAX_MS, 1_000L shl minOf(coverMisses, 6))
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Commands

    /** A command from the watch; runs on the main thread. */
    internal fun onCommand(text: String) {
        scope.launch {
            takenUp.join()
            // The session ends with the app; what the listener asks for on the watch starts it again.
            val asks = !text.startsWith(WearProtocol.Command.HELLO) && !text.startsWith(WearProtocol.Command.WATCH_STATE)
            if (asks && SongPlayer.currentState() == null) startSession()
            runCatching { command(text) }.onFailure { Log.w(TAG, "Watch command failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun command(text: String) {
        val state = SongPlayer.currentState()
        val now = SystemClock.elapsedRealtime()
        when {
            text == WearProtocol.Command.HELLO -> {
                watchCounts = false
                lastSignature = ""
            }
            text.startsWith(WearProtocol.Command.HELLO_HOLDING) -> {
                watchCounts = true
                if (text.removePrefix(WearProtocol.Command.HELLO_HOLDING).toLongOrNull() != lastStamp) lastSignature = ""
            }
            text == WearProtocol.Command.TOGGLE -> if (speaker == "phone") {
                if (state?.playingState?.value == true) SongPlayer.pause() else SongPlayer.play()
            }
            text == WearProtocol.Command.PLAY -> if (speaker == "phone") SongPlayer.play()
            text == WearProtocol.Command.PAUSE -> if (speaker == "phone") SongPlayer.pause()
            text == WearProtocol.Command.NEXT -> if (speaker == "watch") moveWatch(+1) else withBrowser { it.seekToNext() }
            text == WearProtocol.Command.PREVIOUS -> if (speaker == "watch") moveWatch(-1) else withBrowser { it.seekToPrevious() }
            text == WearProtocol.Command.LIKE -> like(state)
            text == WearProtocol.Command.SHUFFLE -> custom(ACTION_SHUFFLE)
            text == WearProtocol.Command.REPEAT -> custom(ACTION_REPEAT)
            text.startsWith(WearProtocol.Command.SEEK) -> {
                val ms = text.removePrefix(WearProtocol.Command.SEEK).toLongOrNull() ?: return
                if (speaker == "phone") SongPlayer.seekTo(ms)
            }
            text.startsWith(WearProtocol.Command.ROW) -> {
                val row = text.removePrefix(WearProtocol.Command.ROW).toIntOrNull() ?: return
                if (speaker == "watch") {
                    if (state != null && row in state.queue.value.indices) setWatchRow(row)
                } else {
                    playRow(row)
                }
            }
            text == WearProtocol.Command.SPEAKER_WATCH -> {
                if (state == null) return
                val position = positionNow(state)
                if (state.playingState.value) SongPlayer.pause()
                // A watch that was the speaker already, and whose player had ended, goes on where it was.
                if (speaker != "watch" || watchRow !in state.queue.value.indices) watchRow = state.songIndex.value
                speaker = "watch"
                speakerSince = now
                watchPositionMs = position
                watchPositionAt = now
                watchPlaying = true
                Log.i(TAG, "The watch is the speaker from row $watchRow")
            }
            text.startsWith(WearProtocol.Command.SPEAKER_PHONE) -> {
                val parts = text.removePrefix(WearProtocol.Command.SPEAKER_PHONE).split(':')
                val row = parts.getOrNull(0)?.toIntOrNull() ?: watchRow
                val ms = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                speaker = "phone"
                speakerSince = now
                watchPlaying = false
                Log.i(TAG, "The phone is the speaker again at row $row")
                if (state != null && row == state.songIndex.value) {
                    SongPlayer.seekTo(ms)
                    SongPlayer.play()
                } else {
                    playRow(row, ms)
                }
                phoneWasPlaying = true
            }
            text.startsWith(WearProtocol.Command.WATCH_ENDED) -> {
                val row = text.removePrefix(WearProtocol.Command.WATCH_ENDED).toIntOrNull() ?: return
                if (speaker == "watch" && row == watchRow) moveWatch(+1)
            }
            text.startsWith(WearProtocol.Command.WATCH_SKIP) -> {
                val row = text.removePrefix(WearProtocol.Command.WATCH_SKIP).toIntOrNull() ?: return
                if (speaker == "watch" && row == watchRow) {
                    Log.i(TAG, "The watch could not play row $row; moving on")
                    moveWatch(+1)
                }
            }
            text == WearProtocol.Command.WATCH_REPEATED -> if (speaker == "watch") state?.consumeTrackReplay()
            text.startsWith(WearProtocol.Command.WATCH_STATE) -> {
                val parts = text.removePrefix(WearProtocol.Command.WATCH_STATE).split(':')
                if (speaker != "watch") return
                watchPlaying = parts.getOrNull(0) == "1"
                watchPositionMs = parts.getOrNull(1)?.toLongOrNull() ?: watchPositionMs
                watchPositionAt = now
            }
        }
        check()
        checkSoon()
    }

    /** Moves the watch's row by [step]; at the end of the list the watch stops unless the list repeats. */
    private fun moveWatch(step: Int) {
        val state = SongPlayer.currentState() ?: return
        val size = state.queue.value.size
        if (size == 0) return
        var row = watchRow + step
        if (row >= size) {
            if (state.repeatList) {
                row = 0
            } else {
                watchPlaying = false
                watchPositionMs = 0L
                watchPositionAt = SystemClock.elapsedRealtime()
                return
            }
        }
        if (row < 0) row = 0
        setWatchRow(row)
    }

    private fun setWatchRow(row: Int) {
        watchRow = row
        watchPositionMs = 0L
        watchPositionAt = SystemClock.elapsedRealtime()
        watchPlaying = true
    }

    /** Plays row [row] of the queue on the phone, as a tap on that row does, from [startMs]. */
    private fun playRow(row: Int, startMs: Long = 0L) {
        val state = SongPlayer.currentState() ?: return
        val song = state.queue.value.getOrNull(row) ?: return
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, row, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, app)
        if (startMs > 1_000L) seekWhenStarted(song.id, startMs, SystemClock.elapsedRealtime() + 15_000L)
    }

    /** Seeks to [ms] once the song [songId] has started, for the hand-back from the watch. */
    private fun seekWhenStarted(songId: Int, ms: Long, until: Long) {
        main.postDelayed({
            val state = SongPlayer.currentState() ?: return@postDelayed
            if (state.songId.value != songId || SystemClock.elapsedRealtime() > until) return@postDelayed
            if (!state.preparingState.value && SongPlayer.getDuration() > 0L) {
                SongPlayer.seekTo(ms)
            } else {
                seekWhenStarted(songId, ms, until)
            }
        }, 300L)
    }

    /** Likes or unlikes the song the watch shows, which is another one than the phone's when the watch is the speaker. */
    private fun like(state: CurrentSongState?) {
        val shown = state?.let(::shownSong)
        if (shown == null || shown.id == state.songId.value) {
            custom(ACTION_LIKE)
        } else {
            SpotifySync.setLiked(app, shown.id, shown.spotifyTrackId, LikeToggle.target(isSongLiked(app, shown.id.toString())), shown)
        }
    }

    private fun custom(action: String) = withBrowser { it.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle.EMPTY) }

    // ---------------------------------------------------------------------------------------
    // Requests

    /** A request from the watch; the reply goes back to [node]. */
    internal fun onRequest(node: String, text: String) {
        val request = runCatching { JSONObject(text) }.getOrNull() ?: return
        val id = request.optString("id")
        scope.launch {
            // A pick plays on the watch when that was the speaker before this process started.
            takenUp.join()
            val reply = runCatching { answer(request) }.getOrElse {
                Log.w(TAG, "Watch request failed: ${it.javaClass.simpleName}")
                JSONObject().put("error", Lang.t("The phone could not do that"))
            }
            reply.put("id", id)
            withContext(Dispatchers.IO) {
                runCatching {
                    Tasks.await(
                        Wearable.getMessageClient(app).sendMessage(node, WearProtocol.REPLY_PATH, reply.toString().toByteArray(Charsets.UTF_8)),
                        20,
                        TimeUnit.SECONDS,
                    )
                }
            }
        }
    }

    private suspend fun answer(request: JSONObject): JSONObject = when (request.optString("kind")) {
        WearProtocol.Request.CHILDREN -> items(children(request.optString("parent", WearProtocol.ROOT)))
        WearProtocol.Request.SEARCH -> items(search(request.optString("query")))
        WearProtocol.Request.PLAY -> {
            val id = request.optString("item")
            if (speaker == "watch") pickRedirectUntil = SystemClock.elapsedRealtime() + PICK_REDIRECT_MS
            connected()?.setMediaItems(listOf(MediaItem.Builder().setMediaId(id).build()))
            JSONObject().put("ok", true)
        }
        WearProtocol.Request.RECOGNIZE -> withContext(Dispatchers.IO) {
            SongRecognition.recognize(app, request.optString("uri"), request.optLong("samplems"))
        }
        WearProtocol.Request.PLAY_RECOGNIZED -> {
            if (speaker == "watch") pickRedirectUntil = SystemClock.elapsedRealtime() + PICK_REDIRECT_MS
            playByName(request.optString("title"), request.optString("artist"))
            JSONObject().put("ok", true)
        }
        else -> JSONObject().put("error", Lang.t("Unknown request"))
    }

    private fun items(list: List<MediaItem>): JSONObject {
        val out = JSONArray()
        for (item in list.take(100)) {
            val meta = item.mediaMetadata
            out.put(
                JSONObject()
                    .put("id", item.mediaId)
                    .put("title", meta.title?.toString().orEmpty())
                    .put("subtitle", (meta.subtitle ?: meta.artist)?.toString().orEmpty())
                    .put("browsable", meta.isBrowsable == true)
                    .put("playable", meta.isPlayable == true),
            )
        }
        return JSONObject().put("items", out)
    }

    private suspend fun children(parent: String): List<MediaItem> {
        val browser = connected() ?: return emptyList()
        val result = withTimeoutOrNull(25_000L) { browser.getChildren(parent, 0, 100, null).await() } ?: return emptyList()
        return result.value.orEmpty()
    }

    private suspend fun search(query: String): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val browser = connected() ?: return emptyList()
        val result = withTimeoutOrNull(25_000L) { browser.getSearchResult(query, 0, 60, null).await() } ?: return emptyList()
        return result.value.orEmpty()
    }

    /** Starts a recognized song the way a spoken "play <song> by <artist>" does. */
    private suspend fun playByName(title: String, artist: String) {
        if (title.isBlank()) return
        val extras = Bundle().apply {
            putString(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
            putString(MediaStore.EXTRA_MEDIA_TITLE, title)
            if (artist.isNotBlank()) putString(MediaStore.EXTRA_MEDIA_ARTIST, artist)
        }
        val item = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder().setSearchQuery("$title $artist".trim()).setExtras(extras).build(),
            )
            .build()
        connected()?.setMediaItems(listOf(item))
    }

    // ---------------------------------------------------------------------------------------
    // The session

    private fun withBrowser(action: (MediaBrowser) -> Unit) {
        scope.launch { connected()?.let(action) }
    }

    /** The bridge's media browser of the playback session, connected on demand and released when idle. */
    private suspend fun connected(): MediaBrowser? {
        main.removeCallbacks(releaseBrowser)
        main.postDelayed(releaseBrowser, BROWSER_IDLE_MS)
        browser?.takeIf { it.isConnected }?.let { return it }
        val future = pendingBrowser ?: MediaBrowser.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .buildAsync()
            .also { pendingBrowser = it }
        val built = withTimeoutOrNull(8_000L) { future.await() }
        pendingBrowser = null
        if (built == null) {
            future.cancel(true)
            Log.w(TAG, "The watch bridge could not reach the playback session")
            return null
        }
        browser = built
        return built
    }

    private val releaseBrowser = Runnable {
        browser?.release()
        browser = null
    }

    private suspend fun <T> ListenableFuture<T>.await(): T? = suspendCancellableCoroutine { continuation ->
        addListener({
            val value = runCatching { get() }.getOrNull()
            if (continuation.isActive) continuation.resume(value)
        }, ContextCompat.getMainExecutor(app))
        continuation.invokeOnCancellation { cancel(false) }
    }

    // ---------------------------------------------------------------------------------------
    // Audio for the watch

    /** A channel the watch opened to read a song's audio. */
    internal fun onChannel(channel: ChannelClient.Channel) {
        if (channel.path != WearProtocol.STREAM_PATH) return
        scope.launch {
            // The listener's own files are found through the queue, which the session restores.
            if (SongPlayer.currentState() == null) startSession()
            io.execute { serve(channel) }
        }
    }

    private fun serve(channel: ChannelClient.Channel) {
        val client = Wearable.getChannelClient(app)
        try {
            val input = Tasks.await(client.getInputStream(channel), 20, TimeUnit.SECONDS)
            val output = BufferedOutputStream(Tasks.await(client.getOutputStream(channel), 20, TimeUnit.SECONDS), 64 * 1024)
            val request = JSONObject(readLine(input))
            val query = HashMap<String, String>()
            query["spotifyId"] = request.optString("spotifyId")
            for (key in listOf("title", "artist", "album", "durationMs")) request.optString(key).takeIf { it.isNotEmpty() }?.let { query[key] = it }
            val range = request.optString("range").takeIf { it.isNotEmpty() }
            val song = SongPlayer.currentState()?.queue?.value?.let { requested(it, query) }
            if (song == null || !serveFile(song, range, output)) {
                PhoneStreamRelay.serve(app, query, range, headOnly = false, output = output, tvName = "watch")
            }
            output.flush()
        } catch (e: Exception) {
            Log.i(TAG, "Watch stream ended: ${e.javaClass.simpleName}")
        } finally {
            runCatching { client.close(channel) }
        }
    }

    /** The song of [queue] that the watch asks for; one without a catalog id is found by its names. */
    internal fun requested(queue: List<SongsModel>, query: Map<String, String>): SongsModel? {
        val id = query["spotifyId"].orEmpty()
        return queue.firstOrNull {
            it.spotifyTrackId == id && (id.isNotEmpty() || it.title == query["title"].orEmpty() && it.singer == query["artist"].orEmpty() && it.album == query["album"].orEmpty())
        }
    }

    /**
     * Answers with the file that [song] has on this phone: the listener's own music, or a download
     * from a source whose files may leave the app. Returns false when there is none.
     */
    private fun serveFile(song: SongsModel, range: String?, output: OutputStream): Boolean {
        val address = PlaylistFiles.address(app, song.url) ?: song.url.trim()
        if (CastMediaServer.isFile(address)) {
            // A file that is gone must fall through to the other sources of the phone.
            if (!localFileReadable(address)) return false
            CastMediaServer.serveLocal(app, address, range, headOnly = false, output = output)
            return true
        }
        if (DownloadSources.get(app, song.url)?.let { DriveSongs.takes(it.providerId) } != true) return false
        return TvSyncSnapshotBuilder.serveDownload(app, song.spotifyTrackId, song.url, "", "", output, range, headOnly = false) { emptyMap() } != null
    }

    /** True when [url] names a file on this phone that can be read. */
    private fun localFileReadable(url: String): Boolean {
        if (url.startsWith("content://")) {
            val uri = android.net.Uri.parse(url)
            val length = runCatching {
                app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
            return length > 0L
        }
        if (url.startsWith("file://") || url.startsWith("/")) {
            val path = android.net.Uri.parse(url).path ?: url
            return java.io.File(path).isFile
        }
        return false
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            line.write(b)
            if (line.size() > 8 * 1024) break
        }
        return line.toString(Charsets.UTF_8.name())
    }
}
