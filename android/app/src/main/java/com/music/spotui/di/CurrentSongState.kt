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

package com.music.spotui.di

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.MyApplication
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.addListeningHistory
import com.music.spotui.data.preferences.alternativeStreamKey
import com.music.spotui.data.preferences.saveLastPlayback
import com.music.spotui.dj.DjHook
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlaybackTransport
import javax.inject.Inject
import javax.inject.Singleton

/** Controls how many times the current track replays after it ends. */
enum class TrackRepeat(val label: String) {
    OFF("Repeat off"),
    ONCE("Repeat once"),
    ON("Repeat track");

    fun next(): TrackRepeat = entries[(ordinal + 1) % entries.size]
}

/**
 * The app-wide now-playing state: current track metadata, the queue it was started from,
 * shuffle, repeat and like flags, and the Spotify context the queue came from.
 *
 * Every field is observable through Compose [State]. Queue changes are forwarded to
 * [SongPlayer] so its resolvers know each track's query, Spotify id, explicit flag, duration
 * and metadata. Track changes are persisted by [saveLastPlayback] and recorded in the
 * listening history, and the lyrics cache is warmed in the background.
 */
@Singleton
class CurrentSongState @Inject constructor() {
    private val _title: MutableState<String> = mutableStateOf("")
    val title: State<String> get() = _title

    private val _album: MutableState<String> = mutableStateOf("")
    val album: State<String> get() = _album

    private val _singer: MutableState<String> = mutableStateOf("")
    val singer: State<String> get() = _singer

    private val _coverUri: MutableState<String> = mutableStateOf("")
    val coverUri: State<String> get() = _coverUri

    private val _playingState: MutableState<Boolean> = mutableStateOf(false)
    val playingState: State<Boolean> get() = _playingState

    private val _preparingState: MutableState<Boolean> = mutableStateOf(false)
    val preparingState: State<Boolean> get() = _preparingState

    private val _songIndex: MutableState<Int> = mutableStateOf(0)
    val songIndex: State<Int> get() = _songIndex

    private val _songId: MutableState<Int> = mutableStateOf(0)
    val songId: State<Int> get() = _songId

    // The list the user is playing (album tracks, search results, liked songs, ...).
    // Next and previous operate on this list.
    private val _queue: MutableState<List<SongsModel>> = mutableStateOf(emptyList())
    val queue: State<List<SongsModel>> get() = _queue

    private val _spotifyPlaybackContext: MutableState<SpotifyPlaybackContext?> = mutableStateOf(null)
    val spotifyPlaybackContext: State<SpotifyPlaybackContext?> get() = _spotifyPlaybackContext

    val shuffle: MutableState<Boolean> = mutableStateOf(false)
    private val _trackRepeat = mutableStateOf(TrackRepeat.OFF)
    val trackRepeat: State<TrackRepeat> get() = _trackRepeat
    val repeat: State<Boolean> = derivedStateOf { _trackRepeat.value != TrackRepeat.OFF }
    val likeState: MutableState<Boolean> = mutableStateOf(false)

    // The queue in its original order, kept while shuffle is on, so that
    // [startOrdered] and [restoreQueue] can reset it.
    private var unshuffledQueue: List<SongsModel>? = null

    /** Sets whether the player is preparing a track. */
    fun updatePreparingState(preparing: Boolean) {
        // While a paired TV is the output the phone prepares nothing, so no spinner is shown.
        _preparingState.value = preparing && !com.music.spotui.tvsync.TvCast.active
    }

    /**
     * Starts playback of [songs] in their given order and returns the first song, or null when
     * [songs] is empty. The local shuffle tracker is notified with shuffle off.
     */
    fun startOrdered(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null): SongsModel? {
        val first = startOrderedInternal(songs, context)
        LocalShuffle.noted(this, false, songs)
        return first
    }

    /**
     * Starts shuffled playback of [songs] and returns the first song of the shuffled queue, or null
     * when [songs] is empty. The local shuffle tracker is notified with shuffle on.
     */
    fun startShuffled(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null): SongsModel? {
        val first = startShuffledInternal(songs, context)
        LocalShuffle.noted(this, true, songs)
        return first
    }

    /**
     * Records a shuffle change. The shuffle transition itself is handled by the local shuffle
     * tracker, so this method only forwards the request. [newShuffleState] is kept for callers.
     */
    @Suppress("UNUSED_PARAMETER")
    fun updateShuffleState(newShuffleState: Boolean) {
        LocalShuffle.legacy(this)
    }

    /**
     * Updates the now-playing metadata for the track [songId] at [songIndex] of the queue.
     * [playingState] is the requested state, which [PlaybackTransport] may correct.
     * Listeners in [LocalShuffle], [PlaybackQueue] and [DjHook] are notified after the update.
     */
    fun updateSongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        applySongState(coverUri, title, singer, playingState, songId, songIndex, album)
        LocalShuffle.onSong(this, songId)
        PlaybackQueue.started(this, songId)
        DjHook.song(this, songId)
    }

    /**
     * Replaces the queue with [songs] and forwards each track's metadata to [SongPlayer] and
     * [LyricsApi]. [context] is kept only when it is a supported Spotify context.
     */
    fun updateQueue(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null) {
        val nextContext = context?.takeIf { it.isSupported() }
        if (_queue.value === songs && _spotifyPlaybackContext.value == nextContext) return
        // Remember known covers and fill any blank covers already known in memory.
        var enrichedChanged = false
        val enriched = songs.map { song ->
            val sid = ArtworkBackfill.extractSpotifyTrackId(song)
            if (song.coverUri.isNotBlank()) {
                if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, song.coverUri)
                song
            } else if (sid.isNotEmpty()) {
                val known = ArtworkBackfill.peekMemory(sid)
                if (known.isNotEmpty()) {
                    enrichedChanged = true
                    song.copy(coverUri = known)
                } else {
                    song
                }
            } else {
                song
            }
        }
        val finalSongs = if (enrichedChanged) enriched else songs
        _queue.value = finalSongs
        _spotifyPlaybackContext.value = nextContext
        SongPlayer.registerSongs(finalSongs)
        SongPlayer.registerLossless(finalSongs.map { it.url to it.spotifyTrackId })
        SongPlayer.registerAlternativeKeys(finalSongs.map { it.url to alternativeStreamKey(it) })
        SongPlayer.registerExplicit(finalSongs.map { it.url to it.explicit })
        SongPlayer.registerDuration(
            finalSongs.mapNotNull { song -> if (song.durationMs > 0) song.url to song.durationMs else null },
        )
        SongPlayer.registerMetadata(
            finalSongs.map { song ->
                song.url to SongPlayer.TrackMatchMetadata(song.title, song.singer, song.album)
            },
        )
        LyricsApi.registerTracks(finalSongs)
        persistCurrentPlaybackSession()
    }

    /**
     * Patches a previously blank cover URL on the active song and matching queue entries once
     * [ArtworkBackfill] resolves it from local stores or Spotify track metadata.
     */
    internal fun updateMissingCover(songId: Int, spotifyTrackId: String, coverUrl: String) {
        val clean = coverUrl.trim()
        if (clean.isEmpty()) return
        val sid = spotifyTrackId.trim()
        if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, clean)
        fun patch(songs: List<SongsModel>): List<SongsModel> = songs.map { item ->
            val matches = (songId != 0 && item.id == songId) ||
                (sid.isNotEmpty() && ArtworkBackfill.extractSpotifyTrackId(item) == sid)
            if (matches && item.coverUri.isBlank()) item.copy(coverUri = clean) else item
        }
        val updatedQueue = patch(_queue.value)
        if (updatedQueue != _queue.value) {
            _queue.value = updatedQueue
            SongPlayer.registerSongs(updatedQueue.filter { it.coverUri == clean })
            unshuffledQueue = unshuffledQueue?.let(::patch)
        }
        val currentMatches = (_songId.value == songId && songId != 0) ||
            (sid.isNotEmpty() && _queue.value.firstOrNull { it.id == _songId.value }?.let {
                ArtworkBackfill.extractSpotifyTrackId(it) == sid
            } == true)
        if (currentMatches && _coverUri.value.isBlank()) {
            _coverUri.value = clean
            SongPlayer.setNowPlayingMeta(_title.value, _singer.value, clean, _album.value)
            persistCurrentPlaybackSession()
        }
    }

    /**
     * Fills the duration of every queued copy of [query] whose length is still unknown. Used when
     * the native player reports the length of the request it is playing. A known duration is kept.
     */
    internal fun updateMissingDuration(query: String, duration: Int) {
        if (duration <= 0) return
        fun fill(songs: List<SongsModel>) = songs.map {
            if (it.url == query && it.durationMs <= 0) it.copy(durationMs = duration) else it
        }
        val updated = fill(_queue.value)
        if (updated == _queue.value) return
        _queue.value = updated
        SongPlayer.registerSongs(updated.filter { it.url == query })
        unshuffledQueue = unshuffledQueue?.let(::fill)
        persistCurrentPlaybackSession()
    }

    /**
     * Restores a saved queue together with its shuffle and repeat flags. The original order is
     * cleared because the saved list is already in its stored order.
     */
    fun restoreQueue(
        songs: List<SongsModel>,
        context: SpotifyPlaybackContext?,
        shuffle: Boolean,
        repeat: TrackRepeat,
    ) {
        updateQueue(songs, context)
        this.shuffle.value = shuffle
        _trackRepeat.value = repeat
        unshuffledQueue = null
    }

    /** Sets track repeat and persists the session. A paired TV that is the output gets it too. */
    fun setTrackRepeat(mode: TrackRepeat) {
        _trackRepeat.value = mode
        persistCurrentPlaybackSession()
        com.music.spotui.tvsync.TvCast.forwardRepeatMode(mode)
    }

    /** Takes the repeat mode reported by a paired TV that is the output, without sending it back. */
    fun adoptRemoteTrackRepeat(mode: TrackRepeat) {
        if (_trackRepeat.value == mode) return
        _trackRepeat.value = mode
        persistCurrentPlaybackSession()
    }

    fun cycleTrackRepeat() = setTrackRepeat(trackRepeat.value.next())

    /** Consumes the one-time replay only after natural completion. */
    fun consumeTrackReplay(): Boolean = when (trackRepeat.value) {
        TrackRepeat.OFF -> false
        TrackRepeat.ONCE -> {
            setTrackRepeat(TrackRepeat.OFF)
            true
        }
        TrackRepeat.ON -> true
    }

    /**
     * Sets the play/pause state. [PlaybackTransport] decides the value that is shown, which can
     * differ from [playing] when the player reports something else.
     */
    fun updatePlayingState(playing: Boolean) {
        // While a paired TV is the output, the shown state is the TV's; the phone's own player
        // stays paused and its updates would otherwise show "paused" while the TV plays.
        // The local check below also requires the phone's own player to be playing this track,
        // which it never is while a TV plays, so the TV's state is used as it is.
        val tv = com.music.spotui.tvsync.TvCast.isPlaying()
        _playingState.value = tv ?: PlaybackTransport.observed(this, playing)
    }

    /** Sets the like flag for the current track. */
    fun updateLikeState(newLikeState: Boolean) {
        likeState.value = newLikeState
    }

    private fun startOrderedInternal(songs: List<SongsModel>, context: SpotifyPlaybackContext?): SongsModel? {
        if (songs.isEmpty()) return null
        if (shuffle.value) updateShuffleState(false)
        unshuffledQueue = null
        shuffle.value = false
        updateQueue(songs, context)
        return _queue.value.firstOrNull()
    }

    private fun startShuffledInternal(songs: List<SongsModel>, context: SpotifyPlaybackContext?): SongsModel? {
        if (songs.isEmpty()) return null
        updateQueue(songs.shuffled(), context)
        unshuffledQueue = songs
        shuffle.value = true
        return _queue.value.firstOrNull()
    }

    private fun applySongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        val queueTrack = _queue.value.getOrNull(songIndex)?.takeIf { it.id == songId }
            ?: _queue.value.firstOrNull { it.id == songId }
        val sid = ArtworkBackfill.extractSpotifyTrackId(queueTrack)
        val effectiveCover = when {
            coverUri.isNotBlank() -> {
                if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, coverUri)
                coverUri
            }
            queueTrack != null && queueTrack.coverUri.isNotBlank() -> queueTrack.coverUri
            sid.isNotEmpty() -> ArtworkBackfill.peekMemory(sid)
            else -> ""
        }
        _coverUri.value = effectiveCover
        _title.value = title
        _album.value = album
        _singer.value = singer
        _playingState.value = PlaybackTransport.playing(this, playingState, songId)
        _songIndex.value = songIndex
        _songId.value = songId
        SongPlayer.setNowPlayingMeta(title, singer, effectiveCover, album)
        if (effectiveCover.isBlank() && (sid.isNotEmpty() || title.isNotBlank())) {
            ArtworkBackfill.resolveIfMissing(MyApplication.instance, this, songId, sid, title, singer)
        }
        persistCurrentPlaybackSession()
        if (!playingState || title.isBlank()) return
        // Warm the lyrics cache so the lyrics are ready when the player is opened.
        LyricsApi.prefetch(title, singer, album)
        addListeningHistory(
            MyApplication.instance,
            HistoryEntry(
                ts = System.currentTimeMillis(),
                songId = songId,
                title = title,
                singer = singer,
                album = album,
                image = effectiveCover,
            ),
        )
    }

    /**
     * Saves the current track, its queue position, Spotify context and shuffle and repeat flags.
     * The index is the stored song index when it still points at the current track, and otherwise
     * the first queue position holding the current track id. Nothing is saved when the title is
     * blank or the track is not in the queue.
     */
    private fun persistCurrentPlaybackSession() {
        if (_title.value.isBlank()) return
        val queue = _queue.value
        val storedIndex = _songIndex.value
        val currentId = _songId.value
        val index = if (storedIndex in queue.indices && queue[storedIndex].id == currentId) {
            storedIndex
        } else {
            queue.indexOfFirst { it.id == currentId }
        }
        val song = queue.getOrNull(index) ?: return
        val context = _spotifyPlaybackContext.value
        val shuffleNow = shuffle.value
        val repeatNow = trackRepeat.value
        val signature = listOf(System.identityHashCode(queue), queue.size, song.id, index, context?.kind, context?.id, shuffleNow, repeatNow)
        if (signature == lastSavedSignature) return
        lastSavedSignature = signature
        // The session (including the whole queue) is serialized off the main thread; a newer
        // request replaces one that has not been written yet.
        pendingSave = Runnable {
            saveLastPlayback(
                MyApplication.instance,
                song,
                queue,
                index,
                context?.kind,
                context?.id,
                shuffleNow,
                repeatNow != TrackRepeat.OFF,
                repeatNow,
            )
        }
        sessionWriter.execute {
            val next = pendingSave ?: return@execute
            pendingSave = null
            runCatching { next.run() }
        }
    }

    /** Last session written (or being written), to skip identical saves such as the restore. */
    @Volatile
    private var lastSavedSignature: List<Any?>? = null

    @Volatile
    private var pendingSave: Runnable? = null

    private val sessionWriter = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "spotishit-session-save").apply { isDaemon = true }
    }
}
