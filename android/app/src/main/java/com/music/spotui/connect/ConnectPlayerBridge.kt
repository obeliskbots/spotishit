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

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.KeyEvent
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.play.LocalShuffle
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.podcast.Podcasts
import com.music.spotui.stream.CatalogReads
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.Tune
import com.music.spotui.threads.Workers
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Connects [ConnectSessionCoordinator] directly to [SongPlayer], [PlaybackQueue], and [Spotify].
 */
class ConnectPlayerBridge internal constructor(
    context: Context,
    private val lists: RemoteListSource,
) : ConnectHostControl {
    constructor(context: Context) : this(context, CatalogListSource(context))

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Workers.single("SpotishitConnectPlayer")
    private val resolveGeneration = AtomicLong(0L)

    /** The pick that was paused while its song was still looked up; it is then loaded without playing. */
    @Volatile
    private var pausedPick = NO_PICK

    /** Loads the lists of picks; apart from [worker], so a long list never holds up a newer pick. */
    private val listScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var listLoad: Job? = null
    private val songCache = LruCache<String, SongsModel>(64)

    @Volatile
    private var lastPauseReason: Int = ConnectPauseReason.NONE

    /**
     * The track URIs of the queued [songs]. Each is made when it is asked for: a report names the
     * few songs around the current one, and a queue can hold 10,000.
     */
    private class QueueUris(val songs: List<SongsModel>) : AbstractList<String>() {
        override val size: Int get() = songs.size

        override fun get(index: Int): String = songs[index].let { TrackUri.itemUri(it.connectId) ?: it.url }
    }

    /**
     * The URIs of the queue as it was last reported. The queue state replaces its list whenever the
     * queue changes, so the same list instance means the same URIs.
     */
    @Volatile
    private var reportedQueue = QueueUris(emptyList())

    private fun queueUris(queue: List<SongsModel>): List<String> =
        reportedQueue.takeIf { it.songs === queue } ?: QueueUris(queue).also { reportedQueue = it }

    fun recordPauseReason(reason: Int) {
        lastPauseReason = reason
    }

    override fun currentSnapshot(): ConnectSnapshot {
        // While a paired Spotishit TV plays the phone's queue, the TV is the device that plays and
        // reports to Spotify Connect. The phone reports nothing playing, so the two devices do not
        // both claim playback on the account (each claim made the service pause the other one).
        // A followed Spotify device likewise plays for itself and reports its own playback.
        if (com.music.spotui.tvsync.TvCast.active || RemoteFollow.live) {
            return ConnectSnapshot(state = ConnectPlaybackState.IDLE, timestampElapsedMs = SystemClock.elapsedRealtime())
        }
        val state = SongPlayer.currentState()
        val queue = state?.queue?.value.orEmpty()
        // Read from the player state, not the queue snapshot, because this runs for every sample.
        val song = com.music.spotui.queue.QueueTools.selectedSong(queue, state?.songIndex?.value ?: -1, state?.songId?.value)
        val provider = SongPlayer.currentSource
        val playing = SongPlayer.isPlaying() || SpotifyWebPlayer.isPlaying
        val trackId = song?.connectId?.takeIf { TrackUri.itemUri(it) != null }
        val trackUri = TrackUri.itemUri(trackId) ?: song?.url
        val ctx = state?.spotifyPlaybackContext?.value
        val contextUri = when {
            ctx != null && ctx.kind == "playlist" && TrackUri.isValidTrackId(ctx.id) -> "spotify:playlist:${ctx.id}"
            ctx != null && ctx.kind == "album" && TrackUri.isValidTrackId(ctx.id) -> "spotify:album:${ctx.id}"
            else -> trackUri
        }
        val repeatMode = when (state?.trackRepeat?.value) {
            com.music.spotui.di.TrackRepeat.LIST -> ConnectRepeatMode.CONTEXT
            com.music.spotui.di.TrackRepeat.ONCE, com.music.spotui.di.TrackRepeat.ON -> ConnectRepeatMode.TRACK
            else -> ConnectRepeatMode.OFF
        }
        val durationMs = song?.durationMs?.toLong()?.coerceAtLeast(0L) ?: SongPlayer.getDuration().coerceAtLeast(0L)
        return ConnectSnapshot(
            state = when {
                song == null -> ConnectPlaybackState.IDLE
                playing -> ConnectPlaybackState.PLAYING
                else -> ConnectPlaybackState.PAUSED
            },
            spotifyTrackId = trackId,
            trackUri = trackUri,
            // Other devices count an episode without the advertisements added to the file played here.
            positionMs = InsertedAds.toCatalogMs(SongPlayer.getCurrentPosition().coerceAtLeast(0L)),
            durationMs = durationMs,
            shuffleEnabled = state?.shuffle?.value == true,
            repeatMode = repeatMode,
            providerLabel = provider,
            reportableToExternalSync = trackId != null && !provider.equals("Spotify web", ignoreCase = true),
            queueUris = queueUris(queue),
            queueIndex = state?.songIndex?.value ?: 0,
            contextUri = contextUri,
            pauseReason = if (playing) ConnectPauseReason.NONE else lastPauseReason,
            timestampElapsedMs = SystemClock.elapsedRealtime(),
            // A stream can come without a length of its own.
            endMs = InsertedAds.toCatalogMs(SongPlayer.getDuration()).takeIf { it > 0L } ?: durationMs,
        )
    }

    override fun isOtherAudioActive(): Boolean {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            audio.isMusicActive
        } catch (_: Throwable) {
            false
        }
    }

    override fun executeRemoteCommand(command: ConnectCommand): ConnectResult {
        // While a paired Spotishit TV is the output, the account's Connect service may tell this
        // phone's own Connect device to pause (for example when the TV reports that it plays).
        // Those transport commands are meant for the phone, so they are not passed on to the TV.
        if (com.music.spotui.tvsync.TvCast.active &&
            (command.commandType == ConnectCommandType.PAUSE ||
                command.commandType == ConnectCommandType.RESUME ||
                command.commandType == ConnectCommandType.SEEK)
        ) {
            android.util.Log.i("ConnectPlayerBridge", "ignored Connect ${command.commandType} while a TV is the output")
            return ConnectResult.ok()
        }
        return when (command.commandType) {
            // These are meant for this phone's own player, never for a device that is shown here.
            ConnectCommandType.PAUSE -> {
                pausedPick = resolveGeneration.get()
                mainHandler.post { if (!RemoteFollow.live) SongPlayer.pause() }
                ConnectResult.ok()
            }
            ConnectCommandType.RESUME -> {
                pausedPick = NO_PICK
                mainHandler.post { RemoteFollow.continueHere() }
                ConnectResult.ok()
            }
            ConnectCommandType.SEEK -> {
                mainHandler.post { if (!RemoteFollow.live) SongPlayer.seekTo(InsertedAds.toFileMs(command.positionMs)) }
                ConnectResult.ok()
            }
            ConnectCommandType.SKIP_NEXT -> {
                val targetId = command.spotifyTrackId
                val state = SongPlayer.currentState()
                val queue = state?.queue?.value.orEmpty()
                if (targetId != null && state != null) {
                    if (queue.any { it.connectId == targetId }) {
                        val binding = SongPlayer.stateBinding()
                        mainHandler.post {
                            // The skip belongs to the session it was accepted for.
                            if (SongPlayer.currentState() !== state || SongPlayer.stateBinding() != binding) return@post
                            // The row is looked up again on the main thread, together with the
                            // selection, so it is a row of the queue as it is now. When the track
                            // left the queue meanwhile, the skip moves to the next song instead.
                            val live = state.queue.value
                            // A list can hold a song twice; the next one is meant.
                            val after = (state.songIndex.value + 1 until live.size).firstOrNull { live[it].connectId == targetId }
                            val row = after ?: live.indexOfFirst { it.connectId == targetId }
                            if (row < 0) {
                                step(true)
                                return@post
                            }
                            val song = live[row]
                            // With shuffle on, the other device can have an order of its own. The
                            // song it went to moves up, so the ones before it are still to come.
                            val idx = LocalShuffle.moveUp(state, state.songIndex.value, row)
                            state.updateSongState(
                                song.coverUri,
                                song.title,
                                song.singer,
                                true,
                                song.id,
                                idx,
                                song.album,
                            )
                            // A skip asked for on another device is a choice of the listener.
                            SongPlayer.markNextPlayOrigin("remote")
                            SongPlayer.playSong(song.url, appContext)
                        }
                        return ConnectResult.ok()
                    }
                }
                mainHandler.post { step(true) }
                ConnectResult.ok()
            }
            ConnectCommandType.SKIP_PREV -> {
                mainHandler.post { if (!command.boolValue || !Tune.previousSong()) step(false) }
                ConnectResult.ok()
            }
            ConnectCommandType.ADD_TO_QUEUE -> {
                val id = command.spotifyTrackId ?: return ConnectResult.failure("No valid track URI")
                if (SongPlayer.currentState() == null) return ConnectResult.failure("Playback is not ready")
                worker.execute {
                    val song = resolveTrack(id)
                    if (song == null) log("remote queue add: track $id could not be resolved")
                    else mainHandler.post { PlaybackQueue.enqueue(null, song) }
                }
                ConnectResult.ok()
            }
            else -> ConnectResult.failure("Unsupported command type ${command.commandType}")
        }
    }

    private fun log(line: String) {
        android.util.Log.i("ConnectPlayerBridge", line)
    }

    override fun playWithContext(
        contextUri: String?,
        trackUri: String?,
        trackIndex: Int,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult = playPick(
        ConnectCommand(
            commandType = ConnectCommandType.PLAY,
            trackUri = trackUri,
            queueIndex = trackIndex,
            positionMs = positionMs,
            boolValue = startPaused,
            contextUri = contextUri,
        ),
    )

    /**
     * A song picked on another device, with the list it was picked from. [trackId] is null when the
     * list itself was started.
     */
    private class Pick(
        val trackId: String?,
        val index: Int,
        val listUri: String?,
        val listTracks: List<String>,
        val positionMs: Long,
        val startPaused: Boolean,
        val shuffle: Boolean?,
        val repeatMode: Int?,
        val generation: Long,
        val binding: Long,
    ) {
        val hasList: Boolean get() = listUri != null || listTracks.isNotEmpty()
        val listKind: String get() = RemoteListAddress.kind(listUri)
        val name: String get() = trackId?.let { "track $it" } ?: "list ($listKind)"
    }

    override fun playPick(command: ConnectCommand): ConnectResult {
        val id = TrackUri.itemId(command.trackUri) ?: TrackUri.itemId(command.contextUri)
        // The address of a single song is not a list.
        val listUri = command.contextUri?.takeIf { it.isNotBlank() && TrackUri.itemId(it) == null }
        if (id == null && RemoteListAddress.parse(listUri) == null && command.queueTrackUris.isEmpty()) {
            if (command.commandType != ConnectCommandType.TRANSFER || listUri != null) {
                return ConnectResult.failure("No valid track URI")
            }
            // A transfer that names no playback at all asks this phone to play what it holds.
            mainHandler.post { if (command.boolValue) SongPlayer.pause() else RemoteFollow.continueHere() }
            return ConnectResult.ok()
        }
        // A pick needs the player session, restored and bound by the playback service or the
        // app. A pick that arrives before it (a start in the background) is refused, so the other
        // device is told and keeps playing, instead of the command being accepted and dropped.
        if (SongPlayer.currentState() == null) return ConnectResult.failure("Playback is not ready")
        // The pick belongs to the session it was accepted for. When that playback service ends
        // (or another one binds) before the pick completes, the pick is dropped.
        val pick = Pick(
            trackId = id,
            index = command.queueIndex,
            listUri = listUri,
            listTracks = command.queueTrackUris,
            positionMs = command.positionMs,
            startPaused = command.boolValue,
            shuffle = command.shuffle,
            repeatMode = command.repeatMode,
            generation = resolveGeneration.incrementAndGet(),
            binding = SongPlayer.stateBinding(),
        )
        // Every pick is admitted on the main thread in the order the picks arrived, and only while
        // it is the newest one: an older pick still waiting there (main was busy) is dropped, so
        // it cannot start its track over a newer one. The current song and the queue are read at
        // admission, so transport changes and selections apply to the state as it is then.
        mainHandler.post { admitPick(pick) }
        return ConnectResult.ok()
    }

    private fun paused(pick: Pick): Boolean = pick.startPaused || pausedPick == pick.generation

    /** The player state [pick] was accepted for, or null (with a log line) when the pick no longer applies. */
    private fun stateFor(pick: Pick): CurrentSongState? {
        if (resolveGeneration.get() != pick.generation) {
            log("remote play: ${pick.name} replaced by a newer request")
            return null
        }
        val state = SongPlayer.currentState()
        if (state == null || SongPlayer.stateBinding() != pick.binding) {
            log("remote play: ${pick.name} dropped, the playback session ended")
            return null
        }
        return state
    }

    /** Carries out [pick]; see [playPick]. Main thread. */
    private fun admitPick(pick: Pick) {
        val state = stateFor(pick) ?: return
        listLoad?.let { load ->
            // A list that was still loading for an earlier pick starts nothing any more, so it must
            // not leave the player marked as preparing (see [startList]).
            if (load.isActive && !SongPlayer.startPending()) state.updatePreparingState(false)
            load.cancel()
        }
        // The song another device was playing can be the current one here; it then starts on this
        // phone, whose own player does not hold it.
        val followed = RemoteFollow.release()
        pick.repeatMode?.let { setRepeatMode(it) }
        val id = pick.trackId
        if (id == null) {
            startList(state, pick)
            return
        }
        val queue = state.queue.value
        val currentSong = queue.getOrNull(state.songIndex.value)
        // Every pick is a choice of the listener from its admission. A pick of a song the queue
        // already holds, the current song included, is counted as a selection, so a pick that
        // is still loading elsewhere (a browser pick, a widget pick) is dropped in its favour.
        val queuedIndex = queue.indexOfFirst { it.connectId == id }
        if (currentSong?.connectId == id || queuedIndex >= 0) state.noteUserSelection()
        if (currentSong?.connectId == id && !followed) {
            val pos = InsertedAds.toCatalogMs(SongPlayer.getCurrentPosition())
            val playing = SongPlayer.isPlaying()
            // The pick names where the song plays from, the beginning included. An episode picked
            // without a place goes on where it is.
            val stays = TrackUri.isEpisode(id) && pick.positionMs <= 0L
            if (!stays && kotlin.math.abs(pos - pick.positionMs.coerceAtLeast(0L)) > 2_000L) {
                SongPlayer.seekTo(InsertedAds.toFileMs(pick.positionMs.coerceAtLeast(0L)))
            }
            if (!pick.startPaused && !playing) SongPlayer.play()
            // A paused pick pauses also while the song is still loading or buffering, when the
            // player intends to play but does not report playing yet.
            if (pick.startPaused) SongPlayer.pause()
            queueListOf(pick, state)
            return
        }

        if (queuedIndex >= 0) {
            val row = state.songIndex.value.takeIf { currentSong?.connectId == id } ?: queuedIndex
            startPicked(state, queue[row], row, pick.positionMs, paused(pick))
            queueListOf(pick, state)
            return
        }

        // The pick is a choice of the listener from its admission, so a choice made on this phone
        // while the track is resolved wins over it (see CurrentSongState.isLatestPendingChoice).
        val choice = state.noteUserChoice()
        worker.execute {
            val resolved = resolveTrack(id)
            if (resolved == null && !pick.hasList) {
                log("remote play: track $id could not be resolved")
                return@execute
            }
            mainHandler.post {
                val liveState = stateFor(pick) ?: return@post
                if (!liveState.isLatestPendingChoice(choice)) {
                    log("remote play: track $id replaced by a newer choice")
                    return@post
                }
                if (resolved == null) {
                    // The song's own lookup failed; its list may still hold it.
                    startList(liveState, pick)
                    return@post
                }
                // The queue may hold the track by now; it is then selected in place.
                val live = liveState.queue.value
                val liveIndex = live.indexOfFirst { it.connectId == id }
                if (liveIndex >= 0) {
                    startPicked(liveState, live[liveIndex], liveIndex, pick.positionMs, paused(pick))
                } else {
                    // A pick on another device is a list the listener started (see
                    // replaceQueueByUser). The song starts at once; the songs around it follow.
                    liveState.replaceQueueByUser(listOf(resolved), null)
                    startPicked(liveState, resolved, 0, pick.positionMs, paused(pick))
                }
                queueListOf(pick, liveState)
            }
        }
    }

    /**
     * Loads the list [pick] was made in and puts it around the song that plays, without starting the
     * song again, so the phone goes on with that list and not with the queue it held before. When
     * the list cannot be loaded or does not hold the song, the queue stays as it is. Main thread.
     */
    private fun queueListOf(pick: Pick, state: CurrentSongState) {
        if (!pick.hasList) {
            pick.shuffle?.let { setShuffle(it) }
            return
        }
        // Another list the listener starts on this phone meanwhile is kept.
        var choice = state.latestUserChoice()
        var placed: List<SongsModel>? = null
        loadList(pick, onEnd = {
            if (placed == null) log("remote play: the list (${pick.listKind}) of ${pick.name} did not load; the song plays without it")
        }) { list ->
            val live = stateFor(pick) ?: return@loadList
            if (!live.isLatestUserChoice(choice)) return@loadList
            // A longer copy of the same list is taken only while the queue is still the one set here.
            placed?.let { if (live.queue.value.map { song -> song.id } != it.map { song -> song.id }) return@loadList }
            val currentId = live.queue.value.getOrNull(live.songIndex.value)?.connectId ?: return@loadList
            if (list.songs.none { it.connectId == currentId }) return@loadList
            choice = placeList(live, list, currentId, pick.index, pick.shuffle ?: LocalShuffle.enabled(), placed)
            placed = live.queue.value
        }
    }

    /**
     * Starts the list [pick] names: at its song when it has one, otherwise at the row it names or,
     * with shuffle on, at any song. Nothing is changed until the list has loaded. Main thread.
     */
    private fun startList(state: CurrentSongState, pick: Pick) {
        var choice = state.noteUserChoice()
        var placed: List<SongsModel>? = null
        val shuffled = pick.shuffle ?: LocalShuffle.enabled()
        state.updatePreparingState(true)
        loadList(pick, onEnd = {
            if (placed == null) {
                log("remote play: ${pick.name} could not be loaded; nothing was started")
                if (!SongPlayer.startPending()) state.updatePreparingState(false)
            }
        }) { list ->
            val live = stateFor(pick) ?: return@loadList
            val before = placed
            if (before != null) {
                val currentId = live.queue.value.getOrNull(live.songIndex.value)?.connectId ?: return@loadList
                if (!live.isLatestUserChoice(choice) || live.queue.value.map { it.id } != before.map { it.id }) return@loadList
                if (list.songs.none { it.connectId == currentId }) return@loadList
                choice = placeList(live, list, currentId, pick.index, shuffled, before)
                placed = live.queue.value
                return@loadList
            }
            if (!live.isLatestPendingChoice(choice)) return@loadList
            val first = when {
                pick.trackId != null -> list.songs.firstOrNull { it.connectId == pick.trackId } ?: return@loadList
                shuffled && pick.index <= 0 -> list.songs.random()
                else -> {
                    val playable = PlaybackTransitionGuard.firstPlayableIndex(list.songs, PlaybackTransitionGuard.skipUnavailable())
                    list.songs.getOrNull(pick.index)?.takeIf { pick.index > 0 } ?: list.songs[playable.coerceAtLeast(0)]
                }
            }
            choice = placeList(live, list, first.connectId, pick.index, shuffled, null)
            placed = live.queue.value
            val at = live.songIndex.value.takeIf { live.queue.value.getOrNull(it)?.connectId == first.connectId }
                ?: live.queue.value.indexOfFirst { it.connectId == first.connectId }.coerceAtLeast(0)
            startPicked(live, live.queue.value[at], at, pick.positionMs, paused(pick))
        }
    }

    /** Loads the list of [pick]; [onList] and [onEnd] run on the main thread. */
    private fun loadList(pick: Pick, onEnd: () -> Unit, onList: (RemoteList) -> Unit) {
        listLoad?.cancel()
        listLoad = listScope.launch {
            withTimeoutOrNull(LIST_LOAD_TIMEOUT_MS) {
                lists.loadAround(TrackUri.itemUri(pick.trackId), pick.listUri, pick.listTracks) { list -> mainHandler.post { onList(list) } }
            }
            mainHandler.post(onEnd)
        }
    }

    /**
     * Makes [list] the queue of [state] with the song [currentId] selected and playing on. With
     * [shuffled] that song comes first and the others follow in a random order. [row] is the row
     * the other device named, which tells two copies of the same song apart. Songs of
     * [before], the shorter copy of the list the queue holds, keep their places. Returns the
     * number of the choice this counts as (see [CurrentSongState.latestUserChoice]).
     */
    private fun placeList(
        state: CurrentSongState,
        list: RemoteList,
        currentId: String,
        row: Int,
        shuffled: Boolean,
        before: List<SongsModel>?,
    ): Long {
        val sameSongs = state.queue.value.map { it.connectId } == list.songs.map { it.connectId }
        if (sameSongs && !shuffled && !LocalShuffle.enabled()) return state.latestUserChoice()
        state.noteUserChoice()
        LocalShuffle.adoptRemote(if (!shuffled) "off" else if (LocalShuffle.enabled()) LocalShuffle.wire() else "shuffle")
        if (shuffled) {
            val known = before?.mapTo(HashSet()) { it.id }
            val order = if (before != null && known != null) {
                before + list.songs.filter { it.id !in known }.shuffled()
            } else {
                val current = list.songs.first { it.connectId == currentId }
                listOf(current) + list.songs.filter { it !== current }.shuffled()
            }
            state.applyQueueState(order, list.context, order.indexOfFirst { it.connectId == currentId }, true)
        } else {
            // A list can hold the song twice: the row it already plays from, or the picked one, is kept.
            val known = if (before != null) state.songIndex.value else row
            val index = known.takeIf { list.songs.getOrNull(it)?.connectId == currentId }
                ?: list.songs.indexOfFirst { it.connectId == currentId }
            state.applyQueueState(list.songs, list.context, index, false)
        }
        state.noteStartedList(list.context)
        LocalShuffle.noted(state, shuffled, list.songs)
        log("remote play: queue is the picked list, ${list.songs.size} songs")
        notifyQueueChanged()
        return state.latestUserChoice()
    }

    /** Has the new queue reported to the account now instead of with the next sample. */
    private fun notifyQueueChanged() = ConnectManager.notifyPlaybackChanged()

    /**
     * Selects [song] at [index] of the queue of [state] and starts it at [positionMs], the
     * beginning included. With [startPaused] the song is loaded at that position without
     * playing. Main thread.
     */
    private fun startPicked(state: CurrentSongState, song: SongsModel, index: Int, positionMs: Long, startPaused: Boolean) {
        RemoteFollow.release()
        state.updateSongState(song.coverUri, song.title, song.singer, !startPaused, song.id, index, song.album)
        SongPlayer.handOverStart(song.url, startPosition(positionMs, song.durationMs.toLong()))
        SongPlayer.markNextPlayOrigin("remote")
        SongPlayer.playSong(song.url, appContext)
        if (startPaused) SongPlayer.pause()
    }

    override fun transferPlayback(
        targetDeviceId: String?,
        trackUri: String?,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult {
        return playPick(
            ConnectCommand(
                commandType = ConnectCommandType.TRANSFER,
                trackUri = trackUri,
                positionMs = positionMs,
                targetDeviceId = targetDeviceId,
                boolValue = startPaused,
            ),
        )
    }

    override fun setShuffle(enabled: Boolean): ConnectResult {
        if (SongPlayer.currentState() == null) return ConnectResult.failure("No active player state")
        mainHandler.post {
            // Smart Shuffle is shuffle for the other device, so it stays on when shuffle is asked for.
            if (LocalShuffle.enabled() != enabled) LocalShuffle.set(if (enabled) "shuffle" else "off")
        }
        return ConnectResult.ok()
    }

    override fun setRepeatMode(repeatMode: Int): ConnectResult {
        val state = SongPlayer.currentState() ?: return ConnectResult.failure("No active player state")
        mainHandler.post {
            state.setTrackRepeat(
                when (repeatMode) {
                    ConnectRepeatMode.CONTEXT -> com.music.spotui.di.TrackRepeat.LIST
                    ConnectRepeatMode.TRACK -> com.music.spotui.di.TrackRepeat.ON
                    else -> com.music.spotui.di.TrackRepeat.OFF
                },
            )
        }
        return ConnectResult.ok()
    }

    override fun alignQueue(queueTrackUris: List<String>, currentIndex: Int): ConnectResult =
        ConnectResult.ok()

    /**
     * Next or Previous through the playback service. Only when none runs a media key is sent, which
     * Android gives to the app that played last. Main thread.
     */
    private fun step(forward: Boolean) {
        if (Tune.step(forward)) return
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val keyCode = if (forward) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun resolveTrack(id: String): SongsModel? =
        songCache[id] ?: when {
            TrackUri.isEpisode(id) -> runBlocking { Podcasts.episode(appContext, id.substringAfter(':')).getOrNull()?.song }
            else -> CatalogReads.song(id)
        }?.also { songCache.put(id, it) }

    private companion object {
        /** A list that has not loaded by then is left out, for example on a stalled connection. */
        const val LIST_LOAD_TIMEOUT_MS = 30_000L
        const val NO_PICK = -1L
    }
}

/**
 * Where a song handed over at [positionMs] starts. The other device's position is counted on with
 * this phone's clock and can lie past the end of the song, which would skip it.
 */
internal fun startPosition(positionMs: Long, durationMs: Long): Long =
    if (positionMs > 1_500L && (durationMs <= 0L || positionMs < durationMs)) positionMs else 0L
