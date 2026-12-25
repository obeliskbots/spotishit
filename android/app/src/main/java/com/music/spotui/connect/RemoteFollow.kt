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
package com.music.spotui.connect

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.core.ClusterPlayer
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.play.LocalShuffle
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.queue.QueueTools
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Shows what another Spotify device plays on the account (a desktop, a speaker) and controls it,
 * while this phone plays nothing itself.
 *
 * The phone's player state then holds that device's song, list and position, and play, pause, seek,
 * Next and Previous are sent to it. The hooks in [SongPlayer] ask this object after [TvCast] and the
 * Cast speaker; each answers false or null while nothing is followed, so local playback is
 * unchanged. When the device stops being the active one, its last song stays on the phone, paused
 * at its position, and Play continues that song here.
 *
 * State changes on the main thread; the readers may be called from any thread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object RemoteFollow {
    private const val TAG = "RemoteFollow"

    /** Songs around the current one that are looked up at once; the whole list follows. */
    private const val SONGS_BEFORE = 5
    private const val SONGS_AFTER = 40

    /** For this long after a command, a state that does not show its effect yet is not displayed. */
    private const val SETTLE_MS = 3_000L

    private enum class Mode {
        NONE,

        /** The other device is the active one and is shown and controlled. */
        LIVE,

        /** The other device is gone; its song is selected here, paused at [Shown.positionMs]. */
        HELD,
    }

    private data class Shown(val trackId: String, val playing: Boolean, val positionMs: Long, val atMs: Long, val durationMs: Long) {
        fun position(): Long {
            val now = positionMs + if (playing) (SystemClock.elapsedRealtime() - atMs).coerceAtLeast(0L) else 0L
            return if (durationMs > 0L) now.coerceAtMost(durationMs) else now
        }
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Commands run one at a time and in order, so a quick pause and play cannot arrive reversed.
    private val commands = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    private var mode = Mode.NONE

    @Volatile
    private var shown: Shown? = null

    @Volatile
    private var remote: RemotePlayback? = null
    private var device: RemotePlayback? = null
    private var loading: Pair<String, Job>? = null

    /** What the state after the last command looks like, and until when it is waited for. */
    private var expected: ((ClusterPlayer) -> Boolean)? = null
    private var expectedUntilMs = 0L
    private val settle = Runnable { evaluate() }

    /** Set while a car shows the session: playback then belongs to the phone. */
    private var phoneOnly = false

    private val _activeName = MutableStateFlow<String?>(null)

    /** Name of the device that is followed, or null; the player shows "Playing on" this name. */
    val activeName: StateFlow<String?> = _activeName

    /** Loads the songs and lists the other device names. Replaced in tests. */
    internal var lists: () -> RemoteListSource? = { SongPlayer.appCtx?.let(::CatalogListSource) }

    /** Sends a command to a device. Replaced in tests. */
    internal var send: (deviceId: String, endpoint: String, arguments: Map<String, Any?>) -> ConnectResult =
        { deviceId, endpoint, arguments -> ConnectManager.controlRemote(deviceId, endpoint, arguments) }

    /** Whether this phone plays or is about to. Replaced in tests. */
    internal var phoneBusy: () -> Boolean = { SongPlayer.playsOrWaits() || SpotifyWebPlayer.isPlaying }

    /** True while another device is shown and controlled. */
    @JvmStatic
    val live: Boolean get() = mode == Mode.LIVE

    /** True while the shown song is another device's, playing there or left by it. */
    val active: Boolean get() = mode != Mode.NONE

    /** Called when what another device plays changed; null when none is the active device. Any thread. */
    fun onRemotePlayback(playback: RemotePlayback?) {
        main.post {
            remote = playback
            // A song that waits here for its server would start later on top of what the listener began
            // on the other device. One that was asked for while that device played goes on waiting.
            if (playback?.begins == true) SongPlayer.endWait()
            evaluate()
        }
    }

    /** Looks again whether the other device can be shown, after this phone's playback changed. Any thread. */
    @JvmStatic
    fun refresh() {
        if (remote == null || mode == Mode.LIVE) return
        main.post { evaluate() }
    }

    /** A car shows the session, or no longer: its Play and Next are meant for this phone. */
    fun setPhoneOnly(value: Boolean) {
        main.post {
            phoneOnly = value
            if (value && mode == Mode.LIVE) hold() else evaluate()
        }
    }

    private fun evaluate() {
        val playback = remote
        if (mode == Mode.LIVE) {
            if (playback == null) hold() else show(playback)
        } else if (playback != null && playback.player.playing && phoneIsFree()) {
            show(playback)
        }
    }

    /** Whether the phone's own playback leaves room to show another device's. */
    private fun phoneIsFree(): Boolean {
        val state = SongPlayer.currentState() ?: return false
        if (phoneOnly || TvCast.active || com.music.spotui.cast.SpeakerCast.active || phoneBusy()) return false
        // A TV reports its player state to the paired phone, which takes a TV that plays as its output.
        if (SongPlayer.appCtx?.let(TvMode::isTv) == true) return false
        // A radio station, an audiobook or a local file the listener left paused keeps its place;
        // the place in an episode is stored with it.
        val song = QueueTools.selectedSong(state.queue.value, state.songIndex.value, state.songId.value)
        return song == null || TrackUri.itemUri(song.connectId) != null
    }

    private fun show(playback: RemotePlayback) {
        val state = SongPlayer.currentState() ?: return
        val player = playback.player
        val trackId = TrackUri.itemId(player.trackUri)
        if (trackId == null) {
            // An advertisement passes; a local file of the desktop cannot be shown.
            if (mode == Mode.LIVE && player.trackUri?.startsWith("spotify:ad:") != true) hold()
            return
        }
        expected?.let { fits ->
            val wait = expectedUntilMs - SystemClock.elapsedRealtime()
            if (!fits(player) && wait > 0L) {
                main.removeCallbacks(settle)
                main.postDelayed(settle, wait)
                return
            }
            expected = null
        }
        val row = rowOf(state.queue.value, trackId, player, state.songIndex.value)
        if (row >= 0) display(state, row, playback, trackId)
        if (row < 0 || !continues(state.queue.value, row, player)) load(playback, trackId)
    }

    /** The row of [trackId] in [queue] that the other device's next song follows, or else the nearest one. */
    private fun rowOf(queue: List<SongsModel>, trackId: String, player: ClusterPlayer, from: Int): Int {
        val rows = queue.indices.filter { queue[it].connectId == trackId }
        return rows.filter { continues(queue, it, player) }.minByOrNull { kotlin.math.abs(it - from) }
            ?: rows.minByOrNull { kotlin.math.abs(it - from) } ?: -1
    }

    private fun continues(queue: List<SongsModel>, row: Int, player: ClusterPlayer): Boolean {
        val next = TrackUri.itemId(player.next.firstOrNull()) ?: return true
        return queue.getOrNull(row + 1)?.connectId == next
    }

    private fun display(state: CurrentSongState, row: Int, playback: RemotePlayback, trackId: String) {
        val song = state.queue.value[row]
        val player = playback.player
        if (mode != Mode.LIVE) {
            mode = Mode.LIVE
            Log.i(TAG, "following ${playback.deviceType.ifBlank { "another device" }}")
        }
        if (device?.deviceId != playback.deviceId || device?.deviceName != playback.deviceName) {
            val name = playback.deviceName.ifBlank { playback.deviceType.ifBlank { "Spotify" } }
            _activeName.value = name
            ConnectState.setRemote(playback.deviceId, name, playback.deviceType)
        }
        device = playback
        shown = Shown(
            trackId = trackId,
            playing = player.playing,
            positionMs = player.positionAt(System.currentTimeMillis()),
            atMs = SystemClock.elapsedRealtime(),
            durationMs = player.durationMs.takeIf { it > 0L } ?: song.durationMs.toLong(),
        )
        // Selected without its playing flag, which would enter it in this phone's listening history.
        if (state.songId.value != song.id || state.songIndex.value != row) {
            state.updateSongState(song.coverUri, song.title, song.singer, false, song.id, row, song.album)
        }
        state.updatePreparingState(false)
        state.updatePlayingState(player.playing)
    }

    /** Looks up the songs around the current one, then the whole list when it plays in its order. */
    private fun load(playback: RemotePlayback, trackId: String) {
        val player = playback.player
        val key = "$trackId ${player.contextUri} ${player.shuffle} ${player.next.firstOrNull()}"
        if (loading?.first == key) return
        val source = lists() ?: return
        loading?.second?.cancel()
        // The neighbours of an episode in its show come with the show's own list.
        val near = if (!player.shuffle && RemoteListAddress.parse(player.contextUri) is RemoteListAddress.Show) {
            listOfNotNull(player.trackUri)
        } else {
            player.previous.takeLast(SONGS_BEFORE) + listOfNotNull(player.trackUri) + player.next.take(SONGS_AFTER)
        }
        loading = key to scope.launch {
            var found = false
            source.load(null, near) { list ->
                found = true
                main.post { place(list, key, trackId, whole = false) }
            }
            if (!found) Log.i(TAG, "the other device's song could not be loaded")
            if (!player.shuffle && RemoteListAddress.parse(player.contextUri) != null) {
                source.loadAround(player.trackUri, player.contextUri, emptyList()) { list -> main.post { place(list, key, trackId, whole = true) } }
            }
        }
    }

    private fun place(list: RemoteList, key: String, trackId: String, whole: Boolean) {
        val playback = remote ?: return
        val state = SongPlayer.currentState() ?: return
        if (loading?.first != key || TrackUri.itemId(playback.player.trackUri) != trackId) return
        if (mode != Mode.LIVE && (!playback.player.playing || !phoneIsFree())) return
        val row = rowOf(list.songs, trackId, playback.player, state.songIndex.value)
        if (row < 0) return
        // A list in another order than the device plays it (sorted or filtered there) is left out.
        if (whole && !continues(list.songs, row, playback.player)) return
        if (state.queue.value.map { it.id } != list.songs.map { it.id }) {
            val shuffle = playback.player.shuffle
            LocalShuffle.adoptRemote(if (!shuffle) "off" else if (LocalShuffle.enabled()) LocalShuffle.wire() else "shuffle")
            state.noteStartedList(list.context)
            state.applyQueueState(list.songs, list.context, row, shuffle)
            LocalShuffle.noted(state, shuffle, list.songs)
        }
        display(state, row, playback, trackId)
    }

    /** The other device no longer plays for the account: its song stays here, paused where it was. */
    private fun hold() {
        val last = shown
        val position = last?.position() ?: 0L
        val state = SongPlayer.currentState()
        clearOutput()
        mode = Mode.HELD
        shown = last?.copy(playing = false, positionMs = position)
        Log.i(TAG, "the other device stopped; its song stays here, paused")
        state ?: return
        state.updatePlayingState(false)
        QueueTools.selectedSong()?.let { song ->
            state.persistPosition(song.url, position)
            val app = SongPlayer.appCtx
            if (app != null && position > 0L && TrackUri.isEpisode(song.connectId)) {
                PodcastProgress.save(app, song.connectId.substringAfter(':'), position, last?.durationMs ?: 0L)
            }
        }
    }

    /**
     * This phone starts playing: what was shown of another device no longer counts. Returns whether
     * another device's song was shown. Main thread.
     */
    fun release(): Boolean {
        if (mode == Mode.NONE) return false
        clearOutput()
        mode = Mode.NONE
        shown = null
        return true
    }

    private fun clearOutput() {
        val followed = device?.deviceId
        device = null
        expected = null
        main.removeCallbacks(settle)
        loading?.second?.cancel()
        loading = null
        _activeName.value = null
        if (followed != null && ConnectState.remote()?.id == followed) ConnectState.clearExternalRemote()
    }

    /** The device picker dropped the followed device as the output ("This phone"). Any thread. */
    @JvmStatic
    fun onOutputCleared() {
        main.post { if (mode == Mode.LIVE) hold() }
    }

    /** Plays the shown song on this phone from where it is, whatever the other device does. Main thread. */
    fun continueHere() {
        if (mode == Mode.LIVE) hold()
        if (!forwardPlay()) SongPlayer.play()
    }

    // ---- hooks of SongPlayer (main thread) -----------------------------------------------------

    /** Plays on the followed device, or continues the song it left here. False when nothing is followed. */
    fun forwardPlay(): Boolean {
        if (mode == Mode.LIVE) {
            command("resume") { it.playing }
            update { it.copy(playing = true) }
            return true
        }
        if (mode != Mode.HELD) return false
        val state = SongPlayer.currentState()
        val app = SongPlayer.appCtx
        val song = QueueTools.selectedSong()
        val position = shown?.positionMs ?: 0L
        release()
        if (state == null || app == null || song == null) return false
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, state.songIndex.value, song.album)
        SongPlayer.handOverStart(song.url, position)
        SongPlayer.markNextPlayOrigin("resume")
        SongPlayer.playSong(song.url, app)
        return true
    }

    /** Pauses the followed device. False when none is followed. */
    fun forwardPause(): Boolean {
        if (mode != Mode.LIVE) return false
        command("pause") { !it.playing }
        update { it.copy(playing = false, positionMs = it.position()) }
        return true
    }

    /** Moves the followed device, or the song it left here, to [positionMs]. False when nothing is followed. */
    fun forwardSeek(positionMs: Long): Boolean {
        if (mode == Mode.NONE) return false
        val target = positionMs.coerceAtLeast(0L)
        if (mode == Mode.LIVE) {
            command("seek_to", mapOf("value" to target)) { kotlin.math.abs(it.positionAt(System.currentTimeMillis()) - target) < 4_000L }
        }
        update { it.copy(positionMs = target) }
        return true
    }

    /** Next or Previous on the followed device. False when none is followed. */
    fun forwardSkip(forward: Boolean): Boolean {
        if (mode != Mode.LIVE) return false
        val before = shown?.trackId
        command(if (forward) "skip_next" else "skip_prev") { TrackUri.itemId(it.trackUri) != before || it.positionMs < 3_000L }
        return true
    }

    /**
     * A song of the followed list was chosen here: the other device goes to it. False when nothing is
     * followed, or when the song is from another list, which then plays on this phone.
     */
    fun forwardPlaySong(query: String): Boolean {
        val playback = device
        if (mode != Mode.LIVE || playback == null) {
            release()
            return false
        }
        val state = SongPlayer.currentState() ?: return false
        val queue = state.queue.value
        val from = queue.indexOfFirst { it.connectId == shown?.trackId }
        val row = state.rowOf(query)
        val song = queue.getOrNull(row)
        val uri = TrackUri.itemUri(song?.connectId)
        if (from < 0 || song == null || uri == null) {
            release()
            return false
        }
        val context = playback.player.contextUri
        val next = TrackUri.itemId(playback.player.next.firstOrNull())
        val arrived: (ClusterPlayer) -> Boolean = { TrackUri.itemId(it.trackUri) == song.connectId }
        when {
            song.connectId == next -> command("skip_next", fits = arrived)
            context != null && TrackUri.itemId(context) == null -> command(
                "play",
                mapOf(
                    "context" to com.music.spotui.connect.protocol.JsonCodec.obj("uri" to context, "url" to "context://$context"),
                    "options" to com.music.spotui.connect.protocol.JsonCodec.obj(
                        "skip_to" to com.music.spotui.connect.protocol.JsonCodec.obj("track_uri" to uri),
                    ),
                ),
                arrived,
            )
            else -> command("skip_next", mapOf("track" to com.music.spotui.connect.protocol.JsonCodec.obj("uri" to uri)), arrived)
        }
        shown = Shown(song.connectId, true, 0L, SystemClock.elapsedRealtime(), song.durationMs.toLong())
        state.updatePlayingState(true)
        return true
    }

    /** Turns shuffle on or off on the followed device, whose new order is then shown. Any thread. */
    @JvmStatic
    fun forwardShuffle(on: Boolean) {
        main.post { if (mode == Mode.LIVE) command("set_shuffling_context", mapOf("value" to on)) { it.shuffle == on } }
    }

    /** Whether the followed device plays, or null when none is followed. */
    fun isPlaying(): Boolean? = if (mode == Mode.LIVE) shown?.playing == true else null

    /** The position of the shown song, or null when nothing is followed. */
    fun positionMs(): Long? = if (mode == Mode.NONE) null else shown?.position()

    /** The length of the shown song, or null when nothing is followed. */
    fun durationMs(): Long? = if (mode == Mode.NONE) null else shown?.durationMs

    private fun update(change: (Shown) -> Shown) {
        shown = shown?.let { change(it).copy(atMs = SystemClock.elapsedRealtime()) }
        SongPlayer.currentState()?.updatePlayingState(shown?.playing == true)
    }

    private fun command(endpoint: String, arguments: Map<String, Any?> = emptyMap(), fits: (ClusterPlayer) -> Boolean) {
        val target = device?.deviceId ?: return
        expected = fits
        expectedUntilMs = SystemClock.elapsedRealtime() + SETTLE_MS
        main.removeCallbacks(settle)
        main.postDelayed(settle, SETTLE_MS)
        scope.launch(commands) {
            val result = send(target, endpoint, arguments)
            if (result.isSuccess) return@launch
            Log.w(TAG, "$endpoint was not taken by the other device: ${result.message}")
            main.post {
                // What was shown ahead of the answer did not happen.
                expected = null
                evaluate()
            }
        }
    }

    /** Back to following nothing. For tests. */
    internal fun resetForTest() {
        release()
        remote = null
        phoneOnly = false
    }
}
