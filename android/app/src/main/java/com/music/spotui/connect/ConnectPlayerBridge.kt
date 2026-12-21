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
import android.view.KeyEvent
import com.metrolist.spotify.Spotify
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.PlaybackQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Connects [ConnectSessionCoordinator] directly to [SongPlayer], [PlaybackQueue], and [Spotify].
 */
class ConnectPlayerBridge(
    context: Context,
) : ConnectHostControl {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SpotishitConnectPlayer").apply { isDaemon = true }
    }
    private val resolveGeneration = AtomicLong(0L)
    private val songCache = HashMap<String, SongsModel>()

    @Volatile
    private var lastPauseReason: Int = ConnectPauseReason.NONE

    /**
     * The queue list the cached track URIs were built from, and those URIs. The queue state
     * replaces its list whenever the queue changes, so the same list instance means the same URIs;
     * snapshots taken every second while playing then reuse them instead of rebuilding one string
     * per queued song each time.
     */
    @Volatile
    private var queueUriCache: Pair<List<SongsModel>, List<String>>? = null

    private fun queueUris(queue: List<SongsModel>): List<String> {
        queueUriCache?.let { (source, uris) -> if (source === queue) return uris }
        val uris = queue.mapNotNull {
            it.spotifyTrackId.takeIf(TrackUri::isValidTrackId)?.let(TrackUri::toTrackUri) ?: it.url.takeIf(String::isNotBlank)
        }
        queueUriCache = queue to uris
        return uris
    }

    fun recordPauseReason(reason: Int) {
        lastPauseReason = reason
    }

    override fun currentSnapshot(): ConnectSnapshot {
        // While a paired Spotishit TV plays the phone's queue, the TV is the device that plays and
        // reports to Spotify Connect. The phone reports nothing playing, so the two devices do not
        // both claim playback on the account (each claim made the service pause the other one).
        if (com.music.spotui.tvsync.TvCast.active) {
            return ConnectSnapshot(state = ConnectPlaybackState.IDLE, timestampElapsedMs = SystemClock.elapsedRealtime())
        }
        val state = SongPlayer.currentState()
        val queue = state?.queue?.value.orEmpty()
        // Read from the player state, not the queue snapshot, because this runs for every sample.
        val song = com.music.spotui.queue.QueueTools.selectedSong(queue, state?.songIndex?.value ?: -1, state?.songId?.value)
        val provider = SongPlayer.currentSource
        val playing = SongPlayer.isPlaying() || SpotifyWebPlayer.isPlaying
        val trackId = song?.spotifyTrackId?.takeIf { TrackUri.isValidTrackId(it) }
        val trackUri = trackId?.let { TrackUri.toTrackUri(it) } ?: song?.url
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
        return ConnectSnapshot(
            state = when {
                song == null -> ConnectPlaybackState.IDLE
                playing -> ConnectPlaybackState.PLAYING
                else -> ConnectPlaybackState.PAUSED
            },
            spotifyTrackId = trackId,
            trackUri = trackUri,
            positionMs = SongPlayer.getCurrentPosition().coerceAtLeast(0L),
            durationMs = song?.durationMs?.toLong()?.coerceAtLeast(0L)
                ?: SongPlayer.getDuration().coerceAtLeast(0L),
            shuffleEnabled = state?.shuffle?.value == true,
            repeatMode = repeatMode,
            providerLabel = provider,
            reportableToExternalSync = trackId != null && !provider.equals("Spotify web", ignoreCase = true),
            queueUris = queueUris(queue),
            queueIndex = state?.songIndex?.value ?: 0,
            contextUri = contextUri,
            pauseReason = if (playing) ConnectPauseReason.NONE else lastPauseReason,
            timestampElapsedMs = SystemClock.elapsedRealtime(),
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
            ConnectCommandType.PAUSE -> {
                mainHandler.post { SongPlayer.pause() }
                ConnectResult.ok()
            }
            ConnectCommandType.RESUME -> {
                mainHandler.post { SongPlayer.play() }
                ConnectResult.ok()
            }
            ConnectCommandType.SEEK -> {
                mainHandler.post { SongPlayer.seekTo(command.positionMs) }
                ConnectResult.ok()
            }
            ConnectCommandType.SKIP_NEXT -> {
                val targetId = command.spotifyTrackId
                val state = SongPlayer.currentState()
                val queue = state?.queue?.value.orEmpty()
                if (targetId != null && state != null) {
                    if (queue.any { it.spotifyTrackId == targetId }) {
                        val binding = SongPlayer.stateBinding()
                        mainHandler.post {
                            // The skip belongs to the session it was accepted for.
                            if (SongPlayer.currentState() !== state || SongPlayer.stateBinding() != binding) return@post
                            // The row is looked up again on the main thread, together with the
                            // selection, so it is a row of the queue as it is now. When the track
                            // left the queue meanwhile, the skip moves to the next song instead.
                            val live = state.queue.value
                            val idx = live.indexOfFirst { it.spotifyTrackId == targetId }
                            if (idx < 0) {
                                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                                return@post
                            }
                            val song = live[idx]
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
                if (dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)) ConnectResult.ok()
                else ConnectResult.failure("Unable to skip next")
            }
            ConnectCommandType.SKIP_PREV -> {
                if (dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)) ConnectResult.ok()
                else ConnectResult.failure("Unable to skip previous")
            }
            else -> ConnectResult.failure("Unsupported command type ${command.commandType}")
        }
    }

    override fun playWithContext(
        contextUri: String?,
        trackUri: String?,
        trackIndex: Int,
        positionMs: Long,
        startPaused: Boolean,
    ): ConnectResult {
        val id = TrackUri.extractTrackId(trackUri)
            ?: TrackUri.extractTrackId(contextUri)
            ?: return ConnectResult.failure("No valid track URI")
        // A pick needs the player session, restored and bound by the playback service or the
        // app. A pick that arrives before it (a start in the background) is refused, so the other
        // device is told and keeps playing, instead of the command being accepted and dropped.
        if (SongPlayer.currentState() == null) return ConnectResult.failure("Playback is not ready")
        // The pick belongs to the session it was accepted for. When that playback service ends
        // (or another one binds) before the pick completes, the pick is dropped.
        val binding = SongPlayer.stateBinding()
        val generation = resolveGeneration.incrementAndGet()
        // Every pick is admitted on the main thread in the order the picks arrived, and only while
        // it is the newest one: an older pick still waiting there (main was busy) is dropped, so
        // it cannot start its track over a newer one. The current song and the queue are read at
        // admission, so transport changes and selections apply to the state as it is then.
        mainHandler.post { admitPick(id, generation, binding, positionMs, startPaused) }
        return ConnectResult.ok()
    }

    /** Carries out the pick of track [id] received as [generation]; see [playWithContext]. Main thread. */
    private fun admitPick(id: String, generation: Long, binding: Long, positionMs: Long, startPaused: Boolean) {
        if (resolveGeneration.get() != generation) {
            android.util.Log.i("ConnectPlayerBridge", "remote play: track $id replaced by a newer request")
            return
        }
        val state = SongPlayer.currentState()
        if (state == null || SongPlayer.stateBinding() != binding) {
            android.util.Log.i("ConnectPlayerBridge", "remote play: track $id dropped, the playback session ended")
            return
        }
        val queue = state.queue.value
        val currentSong = queue.getOrNull(state.songIndex.value)
        // Every pick is a choice of the listener from its admission. A pick of a song the queue
        // already holds, the current song included, is counted as a selection, so a pick that
        // is still loading elsewhere (a browser pick, a widget pick) is dropped in its favour.
        val queuedIndex = queue.indexOfFirst { it.spotifyTrackId == id }
        if (currentSong?.spotifyTrackId == id || queuedIndex >= 0) state.noteUserSelection()
        if (currentSong?.spotifyTrackId == id) {
            val pos = SongPlayer.getCurrentPosition()
            val playing = SongPlayer.isPlaying()
            // The pick names where the song plays from, the beginning included.
            if (kotlin.math.abs(pos - positionMs.coerceAtLeast(0L)) > 2_000L) {
                SongPlayer.seekTo(positionMs.coerceAtLeast(0L))
            }
            if (!startPaused && !playing) SongPlayer.play()
            // A paused pick pauses also while the song is still loading or buffering, when the
            // player intends to play but does not report playing yet.
            if (startPaused) SongPlayer.pause()
            return
        }

        if (queuedIndex >= 0) {
            startPicked(state, queue[queuedIndex], queuedIndex, positionMs, startPaused)
            return
        }

        // The pick is a choice of the listener from its admission, so a choice made on this phone
        // while the track is resolved wins over it (see CurrentSongState.isLatestPendingChoice).
        val choice = state.noteUserChoice()
        worker.execute {
            val resolved = resolveTrack(id)
            if (resolved == null) {
                android.util.Log.i("ConnectPlayerBridge", "remote play: track $id could not be resolved")
                return@execute
            }
            mainHandler.post {
                if (resolveGeneration.get() != generation) {
                    android.util.Log.i("ConnectPlayerBridge", "remote play: track $id replaced by a newer request")
                    return@post
                }
                val liveState = SongPlayer.currentState()
                if (liveState !== state || SongPlayer.stateBinding() != binding) {
                    android.util.Log.i("ConnectPlayerBridge", "remote play: track $id dropped, the playback session ended")
                    return@post
                }
                if (!liveState.isLatestPendingChoice(choice)) {
                    android.util.Log.i("ConnectPlayerBridge", "remote play: track $id replaced by a newer choice")
                    return@post
                }
                // The queue may hold the track by now; it is then selected in place.
                val live = liveState.queue.value
                val liveIndex = live.indexOfFirst { it.spotifyTrackId == id }
                if (liveIndex >= 0) {
                    startPicked(liveState, live[liveIndex], liveIndex, positionMs, startPaused)
                    return@post
                }
                // A pick on another device is a list the listener started (see replaceQueueByUser).
                liveState.replaceQueueByUser(listOf(resolved), null)
                startPicked(liveState, resolved, 0, positionMs, startPaused)
            }
        }
    }

    /**
     * Selects [song] at [index] of the queue of [state] and starts it at [positionMs], the
     * beginning included. With [startPaused] the song is loaded at that position without
     * playing. Main thread.
     */
    private fun startPicked(state: CurrentSongState, song: SongsModel, index: Int, positionMs: Long, startPaused: Boolean) {
        state.updateSongState(song.coverUri, song.title, song.singer, !startPaused, song.id, index, song.album)
        SongPlayer.handOverStart(song.url, if (positionMs > 1_500L) positionMs else 0L)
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
        if (trackUri != null) {
            return playWithContext(null, trackUri, 0, positionMs, startPaused)
        }
        mainHandler.post {
            if (startPaused) SongPlayer.pause() else SongPlayer.play()
        }
        return ConnectResult.ok()
    }

    override fun setShuffle(enabled: Boolean): ConnectResult {
        val state = SongPlayer.currentState() ?: return ConnectResult.failure("No active player state")
        mainHandler.post {
            if (state.shuffle.value != enabled) {
                state.updateShuffleState(enabled)
            }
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

    private fun dispatchMediaKey(keyCode: Int): Boolean {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return true
    }

    /** The same track built from the catalog's GraphQL lookup, when the REST lookup fails. */
    private fun resolveWithCatalog(id: String): SongsModel? {
        val track = com.music.spotui.stream.TrackLookup.find(id) ?: return null
        val model = SongsModel(
            id = ("track:$id".hashCode() and Int.MAX_VALUE),
            title = track.name,
            album = track.album,
            singer = track.artists,
            coverUri = track.cover,
            url = SongPlayer.buildSpotifyPlayQuery(id, track.name, track.artists),
            spotifyTrackId = id,
            explicit = track.explicit,
            durationMs = track.durationMs,
        )
        synchronized(songCache) {
            if (songCache.size > 64) songCache.clear()
            songCache[id] = model
        }
        return model
    }

    private fun resolveTrack(id: String): SongsModel? {
        synchronized(songCache) {
            songCache[id]?.let { return it }
        }
        val track = runCatching {
            runBlocking(Dispatchers.IO) { Spotify.track(id).getOrNull() }
        }.getOrNull() ?: return resolveWithCatalog(id)
        val name = track.name.takeIf { it.isNotBlank() } ?: return resolveWithCatalog(id)
        val artists = track.artists.mapNotNull { it.name.takeIf(String::isNotBlank) }.joinToString(", ")
        val albumName = track.album?.name.orEmpty()
        val cover = track.album?.images?.firstOrNull()?.url.orEmpty()
        val query = SongPlayer.buildSpotifyPlayQuery(id, name, artists)
        val model = SongsModel(
            id = ("track:$id".hashCode() and Int.MAX_VALUE),
            title = name,
            album = albumName,
            singer = artists,
            coverUri = cover,
            url = query,
            spotifyTrackId = id,
            explicit = track.explicit,
            durationMs = track.durationMs,
        )
        synchronized(songCache) {
            if (songCache.size > 64) songCache.clear()
            songCache[id] = model
        }
        return model
    }
}
