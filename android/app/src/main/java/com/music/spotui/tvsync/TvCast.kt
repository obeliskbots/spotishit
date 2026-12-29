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

package com.music.spotui.tvsync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.ConnectState
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.update.shownText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays the phone's queue on a paired Spotishit TV and lets the phone's own player controls
 * control it, the way a Spotify Connect device is controlled.
 *
 * While a TV is the output, the phone's player stays paused: play, pause, seek and track
 * selection made anywhere in the phone app (Now Playing, the mini-player, lists, next and
 * previous) are sent to the TV instead of playing locally, and the phone shows the TV's track,
 * play state and position, read from the TV about once a second. The TV appears as the output in
 * the Connect device picker; choosing "This phone" there moves playback back to the phone at the
 * TV's position. The hooks in [SongPlayer] call the `forward` methods and the position readers
 * first; each returns false or null while no TV is the output, so local playback is unchanged.
 *
 * Playback started on the TV itself reaches the phone as a `state` event ([onTvEvent]): the phone
 * then takes the TV's queue, shows the TV as its output and controls it, as it does for a TV it
 * sent music to. A `handoff` event from the TV moves playback to the phone. While a TV is the
 * output, changes to the phone's sound settings (equalizer, effects such as Nightcore or 8D,
 * speed) are sent to the TV and applied to its audio.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object TvCast {

    private const val TAG = "TvCast"
    private const val POLL_MS = 1_000L
    private const val MAX_FAILED_POLLS = 6

    /** Prefix of the Connect output id used for a Spotishit TV. */
    const val OUTPUT_PREFIX = "tv:"

    /** Device type reported to the Connect picker; it selects the TV glyph. */
    const val OUTPUT_TYPE = "Spotishit TV"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Commands run one at a time and in order, so a quick pause-play cannot arrive reversed.
    private val commands = Dispatchers.IO.limitedParallelism(1)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var target: PairedTv? = null

    /** Pair id of the TV that is asked to play, or null once another output was chosen. */
    private class Start(val pair: String)
    @Volatile
    private var starting: Start? = null

    private val _activePairId = MutableStateFlow<String?>(null)

    /** Pair id of the TV that is the output, or null; for screens that show the current output. */
    val activePairId: StateFlow<String?> = _activePairId

    private val _activeName = MutableStateFlow<String?>(null)

    /** Name of the TV that is the output, or null. */
    val tvName: StateFlow<String?> = _activeName

    /**
     * Name of the remote output, a paired TV, a Cast speaker ([com.music.spotui.cast.SpeakerCast])
     * or a followed Spotify device ([com.music.spotui.connect.RemoteFollow]), or null; the player
     * shows "Playing on" this name.
     */
    val activeName: StateFlow<String?> = combine(
        _activeName, com.music.spotui.cast.SpeakerCast.activeName, com.music.spotui.connect.RemoteFollow.activeName,
    ) { tv, speaker, device -> tv ?: speaker ?: device }
        .stateIn(scope, SharingStarted.Eagerly, null)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var last: TvRemoteState? = null

    @Volatile
    private var lastAtMs: Long = 0L

    // After a local command, polled state older than the command is ignored for a moment, so the
    // phone does not flicker back to the previous state while the TV applies it.
    @Volatile
    private var settleUntilMs: Long = 0L

    private var poller: Job? = null

    // Set when the TV plays a track the phone's queue does not hold; the next poll asks for the
    // TV's queue as well.
    @Volatile
    private var needQueue = false
    private var soundJob: Job? = null

    // Sound settings last sent to the output TV, so unchanged settings are not sent again.
    @Volatile
    private var lastSentSound: String? = null
    private var soundPrefs: android.content.SharedPreferences? = null
    private val soundListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> soundChanged() }

    /** True while a paired TV is the playback output. */
    val active: Boolean get() = target != null

    /**
     * Moves the phone's current queue and position to [tv] and makes it the output. [done] is
     * called on the main thread with whether it worked and a message for the user, which is empty when
     * another output was chosen meanwhile.
     */
    fun start(context: Context, tv: PairedTv, done: (Boolean, String) -> Unit) {
        val app = context.applicationContext
        appContext = app
        val state = SongPlayer.currentState()
        val queue = state?.queue?.value.orEmpty()
        val index = state?.currentRow() ?: -1
        if (index < 0) {
            done(false, "Pick a track to start")
            return
        }
        val position = SongPlayer.getCurrentPosition().coerceAtLeast(0L)
        val wasPlaying = SongPlayer.isPlaying()
        val request = Start(tv.pairId)
        starting = request
        scope.launch(commands) {
            val result = TvRemoteClient.playQueue(tv, queue, index, position)
            main.post {
                val stillWanted = starting === request
                if (stillWanted) starting = null
                if (!stillWanted) {
                    if (result.isSuccess) scope.launch(commands) {
                        if (starting?.pair != tv.pairId && target?.pairId != tv.pairId) {
                            TvRemoteClient.command(tv, "pause")
                        }
                    }
                    done(false, "")
                    return@post
                }
                result.fold(
                    onSuccess = { remote ->
                        // A TV whose interface is closed accepts the request but cannot play it.
                        if (!remote.interfaceRunning) {
                            done(false, "Open Spotishit on ${tv.label} first")
                            return@fold
                        }
                        // The phone stops before the TV becomes the output; afterwards pause is forwarded.
                        // A Spotify device shown here is left first: it can be the TV itself.
                        com.music.spotui.connect.RemoteFollow.release()
                        if (wasPlaying || SongPlayer.playsOrWaits()) SongPlayer.pause()
                        target = tv
                        _activePairId.value = tv.pairId
                        _activeName.value = tv.label
                        SongPlayer.currentState()?.updatePreparingState(false)
                        remember(remote.copy(playing = true, positionMs = position))
                        settleUntilMs = SystemClock.elapsedRealtime() + 2_500L
                        SongPlayer.currentState()?.updatePlayingState(true)
                        ConnectState.setExternalRemote(OUTPUT_PREFIX + tv.pairId, tv.label, OUTPUT_TYPE)
                        startPolling(tv)
                        watchSound(app, sendNow = true)
                        Log.i(TAG, "playing on ${tv.label}")
                        done(true, "Playing on ${tv.label}")
                    },
                    onFailure = { error ->
                        Log.w(TAG, "could not start on ${tv.label}: ${error.message}")
                        done(false, error.shownText(Lang.format("Couldn't reach {}", tv.label)))
                    },
                )
            }
        }
    }

    /** Called when another output is chosen: a TV that answers after that is paused and does not become the output. */
    fun forgetStart() {
        starting = null
    }

    /**
     * Moves playback back to the phone: pauses the TV and, when [resumeHere] is true, continues
     * the TV's track on the phone from the TV's position.
     */
    fun returnToPhone(resumeHere: Boolean) {
        val tv = release() ?: return
        ConnectState.clearExternalRemote()
        scope.launch(commands) {
            val final = TvRemoteClient.command(tv, "pause").getOrNull() ?: last
            if (!resumeHere) return@launch
            main.post { resumeLocally(final) }
        }
    }

    /**
     * Handles an event the TV pushed to this phone (see TvPhoneLink). Called on a worker thread.
     * `state`: when the TV plays, it becomes the output (with its queue) if it is not already, and
     * the shown state is refreshed. `handoff`: playback continues on the phone from the TV's state.
     */
    fun onTvEvent(context: Context, tv: PairedTv, event: String, json: org.json.JSONObject) {
        val app = context.applicationContext
        appContext = app
        val state = TvRemoteState.fromJson(json)
        val songs = TvRemote.parseSongs(json.optJSONArray("queue"))
        val index = json.optInt("queueIndex", -1)
        main.post {
            when (event) {
                "handoff" -> {
                    if (target?.pairId == tv.pairId) {
                        release()
                        ConnectState.clearExternalRemote()
                    }
                    remember(state)
                    adoptQueue(songs, index, state)
                    resumeLocally(state)
                }
                "state" -> {
                    if (target?.pairId == tv.pairId) {
                        remember(state)
                        mirror(state, songs, index)
                    } else if (state.playing) {
                        attach(app, tv, state, songs, index)
                    }
                }
            }
        }
    }

    /** Makes [tv], which is already playing, the output without sending it anything. */
    private fun attach(app: Context, tv: PairedTv, state: TvRemoteState, songs: List<SongsModel>, index: Int) {
        // The phone stops before the TV becomes the output; afterwards pause would be forwarded.
        com.music.spotui.connect.RemoteFollow.release()
        if (SongPlayer.playsOrWaits()) SongPlayer.pause()
        target?.let { release() }
        target = tv
        _activePairId.value = tv.pairId
        _activeName.value = tv.label
        SongPlayer.currentState()?.updatePreparingState(false)
        remember(state)
        adoptQueue(songs, index, state)
        SongPlayer.currentState()?.updatePlayingState(state.playing)
        ConnectState.setExternalRemote(OUTPUT_PREFIX + tv.pairId, tv.label, OUTPUT_TYPE)
        startPolling(tv)
        watchSound(app, sendNow = false)
        Log.i(TAG, "${tv.label} is playing; it is now the output")
    }

    /** Shows the TV's queue and track in the phone's player state. */
    private fun adoptQueue(songs: List<SongsModel>, index: Int, state: TvRemoteState) {
        val current = SongPlayer.currentState() ?: return
        if (songs.isEmpty()) return
        val at = index.takeIf { it in songs.indices }
            ?: rowOf(songs, state, -1).takeIf { it >= 0 }
            ?: return
        val song = songs[at]
        // A queue changed on the TV is a list the listener chose there (see replaceQueueByUser).
        if (current.queue.value.map { it.url } != songs.map { it.url }) current.replaceQueueByUser(songs)
        current.updateSongState(song.coverUri, song.title, song.singer, state.playing, song.id, at, song.album)
    }

    /** Sends the phone's sound settings to the TV now ([sendNow]) and whenever they change. */
    private fun watchSound(app: Context, sendNow: Boolean) {
        val prefs = app.getSharedPreferences(TvRemote.SOUND_PREFS, Context.MODE_PRIVATE)
        soundPrefs?.unregisterOnSharedPreferenceChangeListener(soundListener)
        soundPrefs = prefs
        prefs.registerOnSharedPreferenceChangeListener(soundListener)
        lastSentSound = null
        if (sendNow) soundChanged()
    }

    private fun soundChanged() {
        val tv = target ?: return
        val app = appContext ?: return
        soundJob?.cancel()
        soundJob = scope.launch(commands) {
            delay(300L)
            val settings = TvRemote.soundPrefsToJson(app)
            val signature = TvRemote.soundSignature(settings)
            if (signature == lastSentSound) return@launch
            TvRemoteClient.sound(tv, settings)
                .onSuccess { lastSentSound = signature }
                .onFailure { Log.w(TAG, "sound settings not sent to ${tv.label}: ${it.message}") }
        }
    }

    /** Called when the Connect picker dropped the TV output for another reason. */
    fun onOutputCleared(pauseTv: Boolean) {
        val tv = release() ?: return
        if (pauseTv) scope.launch(commands) { TvRemoteClient.command(tv, "pause") }
    }

    /** Forwards play to the TV. Returns false when no TV is the output. */
    fun forwardPlay(): Boolean = forward("play") { it.copy(playing = true) }.also { sent ->
        if (sent) SongPlayer.currentState()?.updatePlayingState(true)
    }

    /** Forwards pause to the TV. Returns false when no TV is the output. */
    fun forwardPause(): Boolean = forward("pause") { it.copy(playing = false, positionMs = currentPosition(it)) }.also { sent ->
        if (sent) SongPlayer.currentState()?.updatePlayingState(false)
    }

    /**
     * Sends the phone's shuffle mode ("off", "shuffle" or "smart_shuffle") to the TV that is the
     * output. Older TV builds read only `on`. Does nothing when no TV is the output.
     */
    @JvmStatic
    fun forwardShuffleMode(wire: String) {
        if (target == null || adopting) return
        // The TV reorders its queue; the next state request fetches it so the phone shows it.
        needQueue = true
        refreshQueue = true
        forward("shuffle", mapOf("on" to (wire != "off"), "mode" to wire)) {
            it.copy(shuffle = wire != "off", shuffleMode = wire)
        }
    }

    /** Sends the phone's repeat mode to the TV that is the output. Does nothing otherwise. */
    fun forwardRepeatMode(mode: com.music.spotui.di.TrackRepeat) {
        if (target == null || adopting) return
        // "on" is the track-repeat flag that builds without Repeat list read; they take Repeat
        // list, which they do not know by name, as repeat off.
        forward("repeat", mapOf("on" to mode.repeatsTrack, "mode" to mode.name)) {
            it.copy(repeat = mode.repeatsTrack, repeatMode = mode.name)
        }
    }

    /** Forwards a seek to the TV. Returns false when no TV is the output. */
    fun forwardSeek(positionMs: Long): Boolean {
        val target = positionMs.coerceAtLeast(0L)
        return forward("seek", mapOf("positionMs" to target)) { it.copy(positionMs = target) }
    }

    /**
     * Plays [query] on the TV instead of the phone, with the phone's current queue around it,
     * from [startMs] (0: the beginning). Returns false when no TV is the output.
     */
    fun forwardPlaySong(query: String, startMs: Long = 0L): Boolean {
        val tv = target ?: return false
        val state = SongPlayer.currentState()
        var queue: List<SongsModel> = state?.queue?.value.orEmpty()
        var index = state?.rowOf(query) ?: -1
        if (index < 0) {
            val title = state?.title?.value.orEmpty()
            queue = listOf(
                SongsModel(
                    id = state?.songId?.value ?: 0,
                    title = title,
                    album = state?.songAlbum?.value.orEmpty(),
                    singer = state?.singer?.value.orEmpty(),
                    coverUri = state?.coverUri?.value.orEmpty(),
                    url = query,
                ),
            )
            index = 0
        }
        val song = queue[index]
        last?.let {
            remember(
                it.copy(
                    title = song.title,
                    artist = song.singer,
                    coverUri = song.coverUri,
                    spotifyTrackId = song.spotifyTrackId,
                    playing = true,
                    positionMs = startMs.coerceAtLeast(0L),
                    durationMs = song.durationMs.toLong(),
                ),
            )
        }
        settleUntilMs = SystemClock.elapsedRealtime() + 3_000L
        state?.updatePlayingState(true)
        val sentQueue = queue
        val sentIndex = index
        scope.launch(commands) {
            TvRemoteClient.playQueue(tv, sentQueue, sentIndex, startMs.coerceAtLeast(0L))
                .onFailure { Log.w(TAG, "track change not sent to ${tv.label}: ${it.message}") }
        }
        return true
    }

    /** The TV's playback position while a TV is the output, or null. */
    fun positionMs(): Long? {
        if (target == null) return null
        val state = last ?: return 0L
        return currentPosition(state)
    }

    /** The TV's track duration while a TV is the output, or null. */
    fun durationMs(): Long? {
        if (target == null) return null
        return (last?.durationMs ?: 0L).coerceAtLeast(0L)
    }

    /** Whether the TV is playing while it is the output, or null. */
    fun isPlaying(): Boolean? {
        if (target == null) return null
        return last?.playing ?: false
    }

    private fun currentPosition(state: TvRemoteState): Long {
        val elapsed = if (state.playing) SystemClock.elapsedRealtime() - lastAtMs else 0L
        val position = state.positionMs + elapsed.coerceAtLeast(0L)
        return if (state.durationMs > 0L) position.coerceAtMost(state.durationMs) else position
    }

    private fun forward(cmd: String, extra: Map<String, Any> = emptyMap(), optimistic: (TvRemoteState) -> TvRemoteState): Boolean {
        val tv = target ?: return false
        last?.let { remember(optimistic(it)) }
        settleUntilMs = SystemClock.elapsedRealtime() + 1_500L
        scope.launch(commands) {
            TvRemoteClient.command(tv, cmd, extra)
                .onFailure { Log.w(TAG, "$cmd not sent to ${tv.label}: ${it.message}") }
        }
        return true
    }

    private fun remember(state: TvRemoteState) {
        last = state
        lastAtMs = SystemClock.elapsedRealtime()
    }

    private fun release(): PairedTv? {
        val tv = target ?: return null
        target = null
        _activePairId.value = null
        _activeName.value = null
        soundPrefs?.unregisterOnSharedPreferenceChangeListener(soundListener)
        soundPrefs = null
        poller?.cancel()
        poller = null
        return tv
    }

    private fun startPolling(tv: PairedTv) {
        poller?.cancel()
        poller = scope.launch {
            var failures = 0
            while (isActive && target?.pairId == tv.pairId) {
                delay(POLL_MS)
                val result = TvRemoteClient.state(tv, full = needQueue)
                val state = result.getOrNull()
                if (state == null) {
                    failures++
                    if (failures >= MAX_FAILED_POLLS) {
                        Log.w(TAG, "${tv.label} stopped answering; the phone is the output again")
                        main.post {
                            if (target?.pairId == tv.pairId) {
                                release()
                                ConnectState.clearExternalRemote()
                                SongPlayer.currentState()?.updatePlayingState(false)
                            }
                        }
                        return@launch
                    }
                    continue
                }
                failures = 0
                if (SystemClock.elapsedRealtime() < settleUntilMs) continue
                remember(state)
                main.post { mirror(state, state.queue, state.queueIndex) }
            }
        }
    }

    /**
     * Shows the TV's track and play state in the phone's player state. When the TV plays a track
     * that is not in the phone's queue and [songs] (the TV's queue) is known, that queue is taken.
     */
    private fun mirror(state: TvRemoteState, songs: List<SongsModel> = emptyList(), songsIndex: Int = -1) {
        if (target == null) return
        val current = SongPlayer.currentState() ?: return
        if (current.playingState.value != state.playing) current.updatePlayingState(state.playing)
        adoptModes(state)
        if (refreshQueue && songs.isNotEmpty()) {
            refreshQueue = false
            needQueue = false
            adoptQueue(songs, songsIndex, state)
            return
        }
        if (state.spotifyTrackId.isBlank() && state.title.isBlank()) return
        val queue = current.queue.value
        val shown = current.currentRow()
        val index = rowOf(queue, state, shown)
        if (index >= 0 && index == shown) return
        if (index < 0) {
            if (songs.isEmpty()) {
                needQueue = true
            } else {
                needQueue = false
                adoptQueue(songs, songsIndex, state)
            }
            return
        }
        val song = queue[index]
        // The TV moved on (end of track, or its own remote): the phone follows without playing.
        current.updateSongState(song.coverUri, song.title, song.singer, state.playing, song.id, index, song.album)
    }

    /**
     * The row of [songs] that holds what the TV reports as playing, or -1. It is found by its
     * catalog id, or by its title and artist when it has none (a podcast episode or a song of an
     * extension). The row [at] and the rows after it come first, because a list can hold a song
     * more than once.
     */
    internal fun rowOf(songs: List<SongsModel>, state: TvRemoteState, at: Int): Int {
        fun plays(song: SongsModel) =
            if (state.spotifyTrackId.isNotBlank()) song.spotifyTrackId == state.spotifyTrackId
            else song.title == state.title && song.singer == state.artist
        for (row in at.coerceAtLeast(0) until songs.size) if (plays(songs[row])) return row
        return songs.indexOfFirst(::plays)
    }

    /** Set while the TV's modes are taken over, so they are not sent back to the TV. */
    @Volatile
    private var adopting = false

    /** Set after a shuffle change, until the TV's reordered queue has been taken. */
    @Volatile
    private var refreshQueue = false

    /** Shows the TV's shuffle and repeat modes on the phone (changed with the TV's own remote). */
    private fun adoptModes(state: TvRemoteState) {
        val current = SongPlayer.currentState() ?: return
        // Right after the phone sent a change, the TV may still report the old modes.
        if (SystemClock.elapsedRealtime() < settleUntilMs) return
        adopting = true
        try {
            if (state.shuffleMode.isNotBlank() && state.shuffleMode != com.music.spotui.play.LocalShuffle.wire()) {
                com.music.spotui.play.LocalShuffle.adoptRemote(state.shuffleMode)
                needQueue = true
                refreshQueue = true
            }
            com.music.spotui.di.TrackRepeat.entries.firstOrNull { it.name == state.repeatMode }
                ?.let { current.adoptRemoteTrackRepeat(it) }
        } finally {
            adopting = false
        }
    }

    /** Continues the TV's last track on the phone from the TV's position. */
    private fun resumeLocally(state: TvRemoteState?) {
        val app = appContext ?: return
        val current = SongPlayer.currentState() ?: return
        com.music.spotui.connect.RemoteFollow.release()
        val queue = current.queue.value
        val index = state?.let { rowOf(queue, it, current.currentRow()) }?.takeIf { it >= 0 } ?: current.currentRow()
        val song = queue.getOrNull(index) ?: return
        val position = state?.let { currentPosition(it) } ?: 0L
        current.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        SongPlayer.handOverStart(song.url, if (position > 1_500L) position else 0L)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, app)
    }
}

/** The TV's name as the phone shows it (see [TvMode.friendlyName]). */
val PairedTv.label: String get() = TvMode.friendlyName(tvName)
