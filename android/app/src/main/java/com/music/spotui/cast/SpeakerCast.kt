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
package com.music.spotui.cast

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.ConnectState
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Plays the phone's queue on a Cast speaker or display through the Default Media Receiver,
 * without Google Play services.
 *
 * The phone stays the owner of the queue and its own player stays paused; the speaker owns the
 * clock. Play, pause, seek and track changes made anywhere in the app (Now Playing, the
 * mini-player, the notification, lists) are sent to the speaker through the `forward` hooks in
 * [SongPlayer], and the app shows the speaker's play state and position. When the speaker reaches
 * the end of a song, the phone's normal end-of-track handling picks the next one (repeat, queue,
 * skip rules), which loads it on the speaker. Songs are served to the speaker by
 * [CastMediaServer]; a song that only Direct can play and that has no saved copy is skipped with
 * a notice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object SpeakerCast {

    private const val TAG = "SpeakerCast"

    /** Prefix of the Connect output id used for a Cast device. */
    const val OUTPUT_PREFIX = "cast:"

    /** Device type reported to the Connect picker for a speaker. */
    const val OUTPUT_TYPE = "Google Cast"

    /** Device type reported to the Connect picker for a device with a screen; it selects the TV glyph. */
    const val OUTPUT_TYPE_SCREEN = "Google Cast · TV"

    private const val POLL_MS = 5_000L
    private const val MAX_SKIPS = 5
    private const val WAKE_LOCK_MS = 6L * 60L * 60_000L

    // Marks a song whose address is still being resolved; statuses of the previous song are ignored.
    private const val PENDING = "pending"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = Dispatchers.IO.limitedParallelism(1)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val completionTokens = AtomicLong(-1_000_000L)

    @Volatile private var device: CastDevice? = null
    @Volatile private var channel: CastChannel? = null
    @Volatile private var runningApp: CastRunningApp? = null
    @Volatile private var status: CastMediaStatus? = null
    @Volatile private var statusAtMs = 0L
    @Volatile private var settleUntilMs = 0L

    /**
     * Whether the listener last asked the speaker to play. A speaker reports BUFFERING while it
     * loads or seeks, whether it will play afterwards or stay paused, so buffering counts as playing
     * only when this is true. Without it a seek while paused showed the pause button until the
     * speaker reported PAUSED again.
     */
    @Volatile private var wantsPlay = false
    @Volatile private var loadedUrl: String = ""
    @Volatile private var loadedSong: SongsModel? = null
    @Volatile private var loadingSince = 0L
    @Volatile private var skips = 0
    @Volatile private var loadTurn = 0
    @Volatile private var appContext: Context? = null

    /** Counts the outputs the listener chose, so a speaker that answers after the next choice is left again. */
    private val choices = AtomicInteger()

    /** Opens the connections; replaced by tests, which have no speaker. */
    internal var connector: (String, Int) -> Socket = CastChannel.Companion::tlsSocket

    private var poller: Job? = null

    private val _activeName = MutableStateFlow<String?>(null)

    /** Name of the speaker that is the output, or null. */
    val activeName: StateFlow<String?> = _activeName

    private val _volume = MutableStateFlow(1f)

    /** The speaker's volume, 0..1, while a speaker is the output. */
    val volume: StateFlow<Float> = _volume

    @Volatile private var volumeStep = 0.05f

    /**
     * Called when the speaker's play state, position or volume changes, so the media session can
     * show it. Set by the playback service.
     */
    @Volatile
    var onSessionChange: (() -> Unit)? = null

    /** True while a Cast device is the playback output. */
    val active: Boolean get() = device != null

    /** The Cast device that is the output, or null. */
    val target: CastDevice? get() = device

    /**
     * Moves the current song and position to [target] and makes it the output. [done] is called
     * on the main thread with whether it worked and a message for the listener, which is empty when
     * another output was chosen meanwhile.
     */
    fun start(context: Context, target: CastDevice, done: (Boolean, String) -> Unit) {
        val app = context.applicationContext
        appContext = app
        val state = SongPlayer.currentState()
        val queue = state?.queue?.value.orEmpty()
        val songId = state?.songId?.value ?: 0
        val song = queue.firstOrNull { it.id == songId }
        if (song == null) {
            done(false, Lang.t("Pick a song to start"))
            return
        }
        // With another speaker as the output, its position and play state carry over.
        val position = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
        val wasPlaying = SongPlayer.playsOrWaits()
        if (active) returnToPhone(resumeHere = false)
        val choice = choices.incrementAndGet()
        scope.launch(commands) {
            val outcome = runCatching { connect(app, target, song, position, autoplay = wasPlaying) { choice == choices.get() } }
                .getOrElse { error ->
                    Log.w(TAG, "could not start on ${target.name}: ${error.javaClass.simpleName} ${error.message}")
                    StartOutcome(false, Lang.format("Couldn't reach {}", target.name))
                }
            if (!outcome.ok) if (choice == choices.get()) disconnectQuietly() else stopReceiver()
            val link = channel
            main.post {
                if (choice != choices.get()) {
                    // The next speaker may have taken the connection over already, which stops this one.
                    scope.launch(commands) { if (channel === link) stopReceiver() }
                    done(false, "")
                } else if (outcome.ok) {
                    // The phone stops before the speaker becomes the output; afterwards pause is forwarded.
                    com.music.spotui.connect.RemoteFollow.release()
                    if (wasPlaying || SongPlayer.playsOrWaits()) SongPlayer.pause()
                    device = target
                    _activeName.value = target.name
                    skips = 0
                    SongPlayer.currentState()?.updatePreparingState(false)
                    SongPlayer.currentState()?.updatePlayingState(wasPlaying)
                    ConnectState.setExternalRemote(target.outputId, target.name, if (target.video) OUTPUT_TYPE_SCREEN else OUTPUT_TYPE)
                    startPolling()
                    prepareNext()
                    sessionChanged()
                    Log.i(TAG, "playing on ${target.name}")
                    done(true, Lang.format("Playing on {}", target.name))
                } else {
                    done(false, outcome.message)
                }
            }
        }
    }

    /** Called when another output is chosen: a speaker that still connects does not become the output any more. */
    fun forgetStart() {
        choices.incrementAndGet()
    }

    private data class StartOutcome(val ok: Boolean, val message: String)

    /**
     * Connects, starts the Default Media Receiver and loads [song], as long as the speaker is still
     * [wanted]. Runs on the command thread.
     */
    private fun connect(
        app: Context, target: CastDevice, song: SongsModel, positionMs: Long, autoplay: Boolean, wanted: () -> Boolean,
    ): StartOutcome {
        val unwanted = StartOutcome(false, "")
        // A speaker that was left while it connected still plays. Closing its connection must not stop
        // the media server, which this cast starts next and whose address the speaker will be given.
        stopApp()
        closeChannel()
        if (!wanted()) return unwanted
        CastMediaServer.start(app, target.name)
        val description = CastMediaServer.describe(app, song)
        val media = description.media ?: return StartOutcome(false, refusalMessage(description.refusal, song, target))
        val opened = CastChannel(target.host, target.port, ChannelListener(target), connector)
        opened.open()
        channel = opened
        var receiver = opened.request(CastMessages.NS_RECEIVER, CastMessages.RECEIVER_ID, CastMessages.getReceiverStatus())
            ?.let(CastMessages::receiverStatus)
        if (!wanted()) return unwanted
        if (receiver?.app?.appId != CastMessages.DEFAULT_MEDIA_RECEIVER) {
            val answer = opened.request(CastMessages.NS_RECEIVER, CastMessages.RECEIVER_ID, CastMessages.launch(), 20_000L)
            receiver = answer?.let(CastMessages::receiverStatus)
            if (receiver?.app?.appId != CastMessages.DEFAULT_MEDIA_RECEIVER) {
                Log.w(TAG, "launch answer: ${answer?.optString("type")} ${answer?.optString("reason")}")
                return StartOutcome(false, Lang.format("{} didn't start the player", target.name))
            }
        }
        val launched = receiver.app ?: return StartOutcome(false, Lang.format("{} didn't start the player", target.name))
        runningApp = launched
        applyVolume(receiver)
        opened.connectTo(launched.transportId)
        if (!wanted()) return unwanted
        wantsPlay = autoplay
        val loaded = load(media, song, positionMs, autoplay)
        return if (loaded) {
            StartOutcome(true, "")
        } else {
            StartOutcome(false, Lang.format("{} couldn't play this song", target.name))
        }
    }

    /** Sends a LOAD for [media] and records it as the loaded song. Runs on the command thread. */
    private fun load(media: CastMediaInfo, song: SongsModel, positionMs: Long, autoplay: Boolean): Boolean {
        val link = channel ?: return false
        val launched = runningApp ?: return false
        loadedUrl = media.url
        loadedSong = song
        loadingSince = SystemClock.elapsedRealtime()
        // A pause pressed while the description or LOAD is in flight must survive.
        val play = autoplay && wantsPlay
        wantsPlay = play
        remember(CastMediaStatus(-1, CastMediaStatus.BUFFERING, "", positionMs, media.durationMs, media.url))
        settleUntilMs = SystemClock.elapsedRealtime() + 1_500L
        val answer = link.request(
            CastMessages.NS_MEDIA,
            launched.transportId,
            CastMessages.load(launched.sessionId, media, positionMs, play),
            30_000L,
        )
        val parsed = answer?.let(CastMessages::mediaStatus)
        if (parsed == null) {
            Log.w(TAG, "load answer: ${answer?.optString("type")} ${answer?.optString("reason")}")
            return false
        }
        remember(parsed)
        if (!wantsPlay && parsed.mediaSessionId >= 0 &&
            (parsed.playing || parsed.playerState == CastMediaStatus.PLAYING)) {
            sendMedia(CastMessages.mediaCommand("PAUSE", parsed.mediaSessionId))
        }
        return true
    }

    /** Moves playback back to the phone and, when [resumeHere], continues there from the speaker's position. */
    fun returnToPhone(resumeHere: Boolean) {
        val position = positionMs() ?: 0L
        val song = loadedSong
        val wasPlaying = isPlaying() == true
        val target = release() ?: return
        ConnectState.clearExternalRemote()
        scope.launch(commands) { stopReceiver() }
        Log.i(TAG, "returned from ${target.name}")
        if (!resumeHere) return
        val app = appContext ?: return
        val state = SongPlayer.currentState() ?: return
        val queue = state.queue.value
        val index = song?.let { state.rowOf(it.url) }?.takeIf { it >= 0 } ?: state.currentRow()
        val current = queue.getOrNull(index) ?: return
        state.updateSongState(current.coverUri, current.title, current.singer, wasPlaying, current.id, index, current.album)
        SongPlayer.handOverStart(current.url, if (position > 1_500L) position else 0L)
        // The hand-back is one operation: the speaker's song is loaded on the phone at the
        // speaker's position, playing or paused as it was there, so a later Play continues it and
        // not a song the phone still held from before the speaker.
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(current.url, app)
        if (!wasPlaying) SongPlayer.pause()
    }

    /** Called when the Connect picker chose another output while a speaker was the output. */
    fun onOutputCleared(stopSpeaker: Boolean) {
        release() ?: return
        scope.launch(commands) { if (stopSpeaker) stopReceiver() else disconnectQuietly() }
    }

    /** Forwards play to the speaker. Returns false when no speaker is the output. */
    fun forwardPlay(): Boolean {
        if (!active) return false
        val current = status
        if (current == null || current.idle || current.mediaSessionId < 0) {
            // Nothing is loaded (the song ended or failed): the current song starts again.
            val song = currentSong()
            if (song != null) loadSong(song, SongPlayer.getCurrentPosition())
            return true
        }
        remember(current.copy(playerState = CastMediaStatus.PLAYING, currentTimeMs = position(current)))
        settleUntilMs = SystemClock.elapsedRealtime() + 1_500L
        wantsPlay = true
        SongPlayer.currentState()?.updatePlayingState(true)
        sendMedia(CastMessages.mediaCommand("PLAY", current.mediaSessionId))
        return true
    }

    /** Forwards pause to the speaker. Returns false when no speaker is the output. */
    fun forwardPause(): Boolean {
        if (!active) return false
        val current = status ?: return true
        remember(current.copy(playerState = CastMediaStatus.PAUSED, currentTimeMs = position(current)))
        settleUntilMs = SystemClock.elapsedRealtime() + 1_500L
        wantsPlay = false
        SongPlayer.currentState()?.updatePlayingState(false)
        if (current.mediaSessionId >= 0) sendMedia(CastMessages.mediaCommand("PAUSE", current.mediaSessionId))
        return true
    }

    /** Forwards a seek to the speaker. Returns false when no speaker is the output. */
    fun forwardSeek(positionMs: Long): Boolean {
        if (!active) return false
        val current = status ?: return true
        val target = positionMs.coerceAtLeast(0L)
        remember(current.copy(currentTimeMs = target))
        settleUntilMs = SystemClock.elapsedRealtime() + 1_500L
        if (current.mediaSessionId >= 0) sendMedia(CastMessages.seek(current.mediaSessionId, target, null))
        return true
    }

    /**
     * Plays [query] on the speaker instead of the phone, from [startMs] (0: the beginning). The
     * caller has already made it the current song. Returns false when no speaker is the output.
     */
    fun forwardPlaySong(query: String, startMs: Long = 0L): Boolean {
        if (!active) return false
        val state = SongPlayer.currentState()
        val queue = state?.queue?.value.orEmpty()
        val song = queue.firstOrNull { it.url == query && it.id == state?.songId?.value }
            ?: queue.firstOrNull { it.url == query }
            ?: currentSong()
            ?: return true
        state?.updatePlayingState(true)
        loadSong(song, startMs.coerceAtLeast(0L))
        return true
    }

    /** The speaker's position while it is the output, or null. */
    fun positionMs(): Long? {
        if (!active) return null
        return status?.let(::position) ?: 0L
    }

    /** The speaker's song length while it is the output, or null. */
    fun durationMs(): Long? {
        if (!active) return null
        val reported = status?.durationMs ?: 0L
        return if (reported > 0L) reported else (loadedSong?.durationMs?.toLong() ?: 0L)
    }

    /** Whether the speaker plays (or is about to play) while it is the output, or null. */
    fun isPlaying(): Boolean? {
        if (!active) return null
        val current = status ?: return false
        return playsOrWill(current)
    }

    /** True when [value] plays, or buffers on the way to playing. */
    private fun playsOrWill(value: CastMediaStatus): Boolean = value.playing || (value.buffering && wantsPlay)

    /** Whether the speaker is loading or buffering. False when no speaker is the output. */
    fun isBuffering(): Boolean = active && status?.buffering == true

    /** Sets the speaker's volume (0..1). */
    fun setVolume(level: Float) {
        if (!active) return
        val value = level.coerceIn(0f, 1f)
        _volume.value = value
        sessionChanged()
        val link = channel ?: return
        scope.launch(commands) {
            runCatching { link.send(CastMessages.NS_RECEIVER, CastMessages.RECEIVER_ID, CastMessages.setVolume(value)) }
        }
    }

    /** Moves the speaker's volume one step up or down. Returns false when no speaker is the output. */
    fun adjustVolume(up: Boolean): Boolean {
        if (!active) return false
        val step = volumeStep.coerceIn(0.01f, 0.2f)
        setVolume(_volume.value + if (up) step else -step)
        return true
    }

    /** The speaker's volume as a step count of [steps], for the media session. */
    fun volumeSteps(steps: Int): Int = Math.round(_volume.value * steps)

    private fun currentSong(): SongsModel? {
        val state = SongPlayer.currentState() ?: return null
        return state.queue.value.firstOrNull { it.id == state.songId.value } ?: loadedSong
    }

    private fun loadSong(song: SongsModel, positionMs: Long) {
        val app = appContext ?: return
        loadedUrl = PENDING
        loadedSong = song
        // Every song loaded here starts playing on the speaker (LOAD with autoplay).
        wantsPlay = true
        remember(CastMediaStatus(-1, CastMediaStatus.BUFFERING, "", positionMs, song.durationMs.toLong(), ""))
        settleUntilMs = SystemClock.elapsedRealtime() + 2_000L
        sessionChanged()
        val mine = ++loadTurn
        scope.launch(commands) {
            if (!active) return@launch
            val description = CastMediaServer.describe(app, song)
            if (mine != loadTurn) return@launch
            val media = description.media
            if (media == null) {
                val name = device?.name.orEmpty()
                main.post { skipUnplayable(song, refusalMessage(description.refusal, song, device)) }
                Log.i(TAG, "cannot cast ${song.title} to $name: ${description.refusal}")
                return@launch
            }
            if (!load(media, song, positionMs, autoplay = true)) {
                if (mine != loadTurn) return@launch
                main.post { skipUnplayable(song, Lang.format("{} couldn't play “{}”", device?.name.orEmpty(), song.title)) }
                return@launch
            }
            if (mine != loadTurn) return@launch
            skips = 0
            main.post { sessionChanged() }
            prepareNext()
        }
    }

    /** Reads the start of the next song so the speaker's next load is served from the phone's cache. */
    private fun prepareNext() {
        val app = appContext ?: return
        val state = SongPlayer.currentState() ?: return
        val queue = state.queue.value
        val next = queue.getOrNull(state.currentRow() + 1) ?: return
        scope.launch {
            delay(4_000L)
            if (active) runCatching { CastMediaServer.describe(app, next) }
        }
    }

    private fun skipUnplayable(song: SongsModel, message: String) {
        if (!active) return
        skips++
        AppNotice.warning(message)
        if (skips >= MAX_SKIPS) {
            skips = 0
            status = status?.copy(playerState = CastMediaStatus.IDLE)
            SongPlayer.currentState()?.updatePlayingState(false)
            sessionChanged()
            return
        }
        trackEnded(song)
    }

    /** Hands the end of [song] to the phone's end-of-track handling, which picks the next song. */
    private fun trackEnded(song: SongsModel) {
        val handler = SongPlayer.nativePlaybackEnded
        if (handler != null) {
            handler(SongPlayer.NativePlaybackIdentity(completionTokens.decrementAndGet(), song.url, song.id))
            return
        }
        // Without the playback service, the next playable song in the queue is chosen here. After
        // the last song the list ends (see ListEnd) unless Repeat list is on.
        val state = SongPlayer.currentState() ?: return
        val app = appContext ?: return
        val selection = PlaybackTransitionGuard.adjacent(
            state.queue.value,
            state.songId.value,
            state.songIndex.value,
            true,
            PlaybackTransitionGuard.skipUnavailable(),
            setOf(state.songId.value),
            wrap = state.repeatList,
        ) ?: run {
            com.music.spotui.play.ListEnd.reachedEnd(state, app, automatic = true)
            return
        }
        val next = selection.song
        state.updateSongState(next.coverUri, next.title, next.singer, true, next.id, selection.index, next.album)
        SongPlayer.playSong(next.url, app)
    }

    private fun refusalMessage(refusal: CastMediaServer.Refusal?, song: SongsModel, target: CastDevice?): String {
        val name = target?.name.orEmpty()
        return when (refusal) {
            CastMediaServer.Refusal.NO_NETWORK -> Lang.format("Connect to Wi-Fi to play on {}", name)
            CastMediaServer.Refusal.DIRECT_ONLY ->
                Lang.t("Save this song to cast it")
            else -> Lang.format("“{}” isn't available for {}", song.title, name)
        }
    }

    private fun sendMedia(json: JSONObject) {
        val link = channel ?: return
        val launched = runningApp ?: return
        scope.launch(commands) {
            runCatching { link.send(CastMessages.NS_MEDIA, launched.transportId, json.put("requestId", link.nextRequestId())) }
        }
        sessionChanged()
    }

    private fun position(current: CastMediaStatus): Long {
        val elapsed = if (current.playing) SystemClock.elapsedRealtime() - statusAtMs else 0L
        val value = current.currentTimeMs + elapsed.coerceAtLeast(0L)
        val length = if (current.durationMs > 0L) current.durationMs else (loadedSong?.durationMs?.toLong() ?: 0L)
        return if (length > 0L) value.coerceAtMost(length) else value
    }

    private fun remember(value: CastMediaStatus) {
        status = value
        statusAtMs = SystemClock.elapsedRealtime()
    }

    private fun applyVolume(receiver: CastReceiverStatus?) {
        receiver ?: return
        volumeStep = receiver.stepInterval
        _volume.value = if (receiver.muted) 0f else receiver.volume
    }

    private fun startPolling() {
        poller?.cancel()
        poller = scope.launch {
            while (isActive && active) {
                delay(POLL_MS)
                val link = channel ?: break
                val launched = runningApp ?: break
                // Paused, the position stands still, and the speaker reports a start by itself.
                if (status?.let(::playsOrWill) == false) continue
                runCatching { link.send(CastMessages.NS_MEDIA, launched.transportId, CastMessages.getMediaStatus().put("requestId", link.nextRequestId())) }
            }
        }
    }

    private fun sessionChanged() {
        val update = Runnable {
            updateLocks()
            onSessionChange?.let { hook -> runCatching { hook() } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) update.run() else main.post(update)
    }

    @Volatile private var wakeLock: android.os.PowerManager.WakeLock? = null
    @Volatile private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    /**
     * Keeps the processor and Wi-Fi awake while a speaker plays, so the phone can serve the song
     * and move to the next one with the screen off. Released while paused and when casting ends.
     * The wake lock ends by itself after [WAKE_LOCK_MS], should a release ever be missed; each
     * change of the session, such as the next song, starts that time again.
     */
    @Suppress("DEPRECATION")
    private fun updateLocks() {
        val app = appContext ?: return
        val want = active && isPlaying() == true
        if (want) {
            runCatching {
                val lock = wakeLock ?: (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Spotishit:cast")
                    .apply { setReferenceCounted(false) }
                    .also { wakeLock = it }
                lock.acquire(WAKE_LOCK_MS)
            }
            if (wifiLock == null) {
                wifiLock = runCatching {
                    (app.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                        .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Spotishit:cast")
                        .apply { setReferenceCounted(false); acquire() }
                }.getOrNull()
            }
        } else {
            wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
            wakeLock = null
            wifiLock?.let { runCatching { if (it.isHeld) it.release() } }
            wifiLock = null
        }
    }

    /** Clears the output state. Returns the device that was the output, or null. */
    private fun release(): CastDevice? {
        val target = device ?: return null
        device = null
        _activeName.value = null
        poller?.cancel()
        poller = null
        status = null
        loadedUrl = ""
        sessionChanged()
        return target
    }

    private fun stopReceiver() {
        stopApp()
        disconnectQuietly()
    }

    /** Ends the player that was started on the connected speaker, if any. */
    private fun stopApp() {
        val link = channel ?: return
        val launched = runningApp ?: return
        runCatching {
            link.request(CastMessages.NS_RECEIVER, CastMessages.RECEIVER_ID, CastMessages.stopApp(launched.sessionId), 4_000L)
        }
    }

    private fun disconnectQuietly() {
        closeChannel()
        if (device == null) CastMediaServer.stop()
    }

    /** Closes the connection to the speaker, if any, and leaves the media server running. */
    private fun closeChannel() {
        val link = channel
        channel = null
        runningApp = null
        runCatching { link?.close() }
    }

    /** Handles the speaker's messages for the connection to [target]. */
    private class ChannelListener(private val target: CastDevice) : CastChannel.Listener {
        override fun onMessage(frame: CastFrame, json: JSONObject) {
            when (frame.namespace) {
                CastMessages.NS_RECEIVER -> CastMessages.receiverStatus(json)?.let { onReceiverStatus(it) }
                CastMessages.NS_MEDIA -> onMediaMessage(json)
            }
        }

        override fun onClosed(error: Throwable?) {
            if (error == null) return
            main.post {
                if (device?.id != target.id) return@post
                Log.w(TAG, "connection to ${target.name} ended: ${error.message}")
                release()
                ConnectState.clearExternalRemote()
                SongPlayer.currentState()?.updatePlayingState(false)
                AppNotice.warning(Lang.format("Lost the connection to {}", target.name))
                CastMediaServer.stop()
            }
        }

        private fun onReceiverStatus(receiver: CastReceiverStatus) {
            applyVolume(receiver)
            sessionChanged()
            val ours = runningApp ?: return
            val app = receiver.app
            if (app == null || app.sessionId != ours.sessionId) {
                // Another app or sender took the speaker over, or it was stopped on the device.
                main.post {
                    if (device?.id != target.id) return@post
                    release()
                    ConnectState.clearExternalRemote()
                    SongPlayer.currentState()?.updatePlayingState(false)
                    AppNotice.show(Lang.format("Stopped playing on {}", target.name))
                    scope.launch(commands) { disconnectQuietly() }
                }
            }
        }

        private fun onMediaMessage(json: JSONObject) {
            when (json.optString("type")) {
                "LOAD_FAILED", "LOAD_CANCELLED" -> return
                "MEDIA_STATUS" -> Unit
                else -> return
            }
            val parsed = CastMessages.mediaStatus(json) ?: return
            // While the next song is resolved, the speaker still reports the previous one.
            if (loadedUrl == PENDING) return
            if (loadedUrl.isNotEmpty() && parsed.contentId.isNotEmpty() && parsed.contentId != loadedUrl) return
            val now = SystemClock.elapsedRealtime()
            val finished = parsed.idle && parsed.idleReason == CastMediaStatus.FINISHED
            val failed = parsed.idle && parsed.idleReason == CastMediaStatus.ERROR
            if (!finished && !failed && now < settleUntilMs) {
                // Keep the session id from a status that arrives while a command settles.
                status = status?.copy(mediaSessionId = parsed.mediaSessionId)
                return
            }
            remember(parsed)
            // A settled PLAYING or PAUSED also covers play and pause pressed on the speaker itself.
            if (parsed.playing || parsed.playerState == CastMediaStatus.PAUSED) wantsPlay = parsed.playing
            main.post {
                if (device?.id != target.id) return@post
                val state = SongPlayer.currentState()
                if (finished || failed) {
                    // Each loaded song ends once; later idle statuses of the same song are ignored.
                    val song = loadedSong ?: return@post
                    loadedSong = null
                    loadedUrl = ""
                    if (failed) {
                        skipUnplayable(song, Lang.format("{} couldn't play “{}”", target.name, song.title))
                    } else {
                        trackEnded(song)
                    }
                } else if (state != null && state.playingState.value != playsOrWill(parsed)) {
                    state.updatePlayingState(playsOrWill(parsed))
                }
                sessionChanged()
            }
        }
    }
}
