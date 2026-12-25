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

package com.music.spotui.ui.viewmodel

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.play.ListEnd
import com.music.spotui.play.PreviousSong
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlaybackQueueUi
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Now Playing state and playback-driving actions for the queue: play/pause
 * through [SongPlayer] and track the current song in [currentSongState]. What happens at the
 * end of the list (Autoplay, Repeat list or a stop) is decided by [ListEnd].
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val currentSongState: CurrentSongState,
    private val repository: AppRepository,
) : ViewModel() {

    val currentSongTitle: State<String> get() = currentSongState.title
    val currentSongSinger: State<String> get() = currentSongState.singer
    val currentSongCoverUri: State<String> get() = currentSongState.coverUri
    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongPreparingState: State<Boolean> get() = currentSongState.preparingState
    val currentSongIndex: State<Int> get() = currentSongState.songIndex
    /** The list or album the song was started from; see [CurrentSongState.album]. */
    val currentSongAlbum: State<String> get() = currentSongState.album
    /** The album the song belongs to. */
    val songAlbum: State<String> get() = currentSongState.songAlbum

    val currentSongId: State<Int> get() = currentSongState.songId

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    val shuffleState = currentSongState.shuffle
    val repeatState = currentSongState.repeat
    val trackRepeat = currentSongState.trackRepeat
    val likeState = currentSongState.likeState

    private val _songs: MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Success(emptyList()))
    val songs: StateFlow<Response<List<SongsModel>>> = _songs

    fun updateQueue(songs: List<SongsModel>) = currentSongState.replaceQueueByUser(songs)

    /** Starts [songs] in order with no playback context and returns the first song, or null when empty. */
    fun startOrdered(songs: List<SongsModel>): SongsModel? = currentSongState.startOrdered(songs)

    /** Starts [songs] shuffled with no playback context and returns the first song, or null when empty. */
    fun startShuffled(songs: List<SongsModel>): SongsModel? = currentSongState.startShuffled(songs)

    /** Names the list that was just started, one that is kept on the phone. */
    fun nameStartedList(list: PhoneList) = currentSongState.nameStartedList(list)

    fun restoreQueue(
        songs: List<SongsModel>,
        context: SpotifyPlaybackContext?,
        shuffle: Boolean,
        repeat: com.music.spotui.di.TrackRepeat,
        fromSavedSession: Boolean = false,
    ) {
        currentSongState.restoreQueue(songs, context, shuffle, repeat, fromSavedSession)
    }

    /**
     * Restores the stored playback session when nothing is selected, through the startup restore
     * that the playback service shares (see [SessionStartup]). Runs on the main thread; the
     * whole session is in place when it returns.
     */
    fun restoreStoredSession(context: Context) = SessionStartup.restore(context, currentSongState)

    /**
     * Insert a track right after the one currently playing ("Play next"). Other copies of [song]
     * are removed so it plays next instead of twice. The selected copy of the playing song is the
     * anchor (a queue can hold a song more than once), and the selection follows it when rows
     * before it are removed.
     */
    fun playNext(song: SongsModel) = PlaybackQueue.playNext(currentSongState, listOf(song), false)

    /** Puts [songs] right after the current song; copies of them that played already stay in the queue. */
    fun playNext(songs: List<SongsModel>) = PlaybackQueue.playNext(currentSongState, songs, true)

    /** Adds [songs] to the end of the hand-added queue without a notice; returns how many were added. */
    fun enqueueAll(songs: List<SongsModel>): Int = PlaybackQueue.enqueueAll(currentSongState, songs)

    /** Append a track to the end of the queue ("Add to queue"). */
    fun addToQueue(song: SongsModel) {
        PlaybackQueue.enqueue(currentSongState, song)
    }

    /**
     * Appends [songs] to the hand-added queue in their order and announces them once. The queue is
     * rebuilt a single time; adding a long list song by song would rebuild it for every song and
     * hold up the main thread for seconds.
     */
    fun addAllToQueue(songs: List<SongsModel>) {
        PlaybackQueueUi.added(PlaybackQueue.enqueueAll(currentSongState, songs))
    }

    // Resolve where we currently are in the queue: the stored index when it still holds the
    // current song (a queue can hold the same song more than once, and the selected copy counts),
    // then the first copy of the current song, then the stored index.
    internal fun currentPositionIn(queueSongs: List<SongsModel>): Int {
        val stored = currentSongIndex.value
        if (stored in queueSongs.indices && queueSongs[stored].id == currentSongId.value) return stored
        val byId = queueSongs.indexOfFirst { it.id == currentSongId.value }
        if (byId >= 0) return byId
        return stored.coerceIn(0, queueSongs.size - 1)
    }

    init {
        // Autoplay (recommendations after the end of a list) lives in ListEnd, which the playback
        // service also uses for automatic advance.
        ListEnd.repository = repository
    }

    // Function to play the next song in the album
    fun playNextSongs(queueSongs: List<SongsModel>, context: Context) {
        // Next is the listener's choice whichever path plays the song (a manually queued row, the
        // web transport, the radio that continues an ended list), so it is counted here, once
        // for the request; a path that also marks its start may count it again, which is harmless.
        currentSongState.noteUserSelection()
        if (CrossfadeStart.finishBlend()) return
        if (PlaybackQueue.next(currentSongState, context)) return
        if (queueSongs.isEmpty()) return
        // A handoff without a blend is already moving the queue on.
        if (SongPlayer.isCrossfadeActive()) return
        if (SpotifyWebPlayer.nextShuffled()) return
        val skip = PlaybackTransitionGuard.refresh(context)
        val cur = currentPositionIn(queueSongs)
        // On the last playable row, Autoplay continues into recommendations when it can;
        // otherwise Next plays the first row (Repeat list wraps in playGuarded as well).
        val following = PlaybackTransitionGuard.adjacent(
            queueSongs, currentSongId.value, cur, true, skip, emptySet(), wrap = currentSongState.repeatList,
        )
        if (following == null && ListEnd.reachedEnd(currentSongState, context, automatic = false)) return
        playGuarded(queueSongs, cur, forward = true, context = context)
    }

    /** The Previous button: the song before, or the current one from its beginning (see [PreviousSong]). */
    fun playPreviousSong(queueSongs: List<SongsModel>, context: Context) {
        if (queueSongs.isEmpty()) return
        if (SpotifyWebPlayer.previousShuffled()) return
        PlaybackTransitionGuard.refresh(context)
        val moved = !PreviousSong.restarts() && playGuarded(
            queueSongs, currentPositionIn(queueSongs), forward = false, context = context, wrap = currentSongState.repeatList,
        )
        if (!moved) PreviousSong.startAgain(context)
    }

    /**
     * Starts the playable row before or after [fromIndex] under the "Skip unavailable tracks" rule,
     * the same rule that automatic advance uses. With [wrap], the search goes on at the other end of
     * the list. Returns false, and changes nothing, when it finds no row that can play.
     */
    private fun playGuarded(
        queueSongs: List<SongsModel>,
        fromIndex: Int,
        forward: Boolean,
        context: Context,
        wrap: Boolean = true,
    ): Boolean {
        val selection = PlaybackTransitionGuard.adjacent(
            queueSongs, currentSongId.value, fromIndex, forward, PlaybackTransitionGuard.skipUnavailable(), emptySet(), wrap,
        ) ?: return false
        val song = selection.song
        updateSongState(song.coverUri, song.title, song.singer, true, song.id, selection.index, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, context)
        return true
    }

    /**
     * Play the track at an absolute [index] in [queueSongs]. Used by the now-playing
     * swipe pager, where the artwork follows the finger and settles on a chosen page.
     * No-op if [index] is already the current track (prevents a feedback replay when
     * the pager is merely snapping to reflect an external track change).
     */
    fun playSongAt(queueSongs: List<SongsModel>, index: Int, context: Context) {
        if (index !in queueSongs.indices) return
        if (queueSongs[index].id == currentSongId.value) return
        // A page that is unavailable under the switch plays the next playable row, as a tap does.
        val skip = PlaybackTransitionGuard.refresh(context)
        val target = PlaybackTransitionGuard.tapIndex(queueSongs, index, skip) ?: return
        val song = queueSongs[target]
        if (song.id == currentSongId.value) return
        updateSongState(song.coverUri, song.title, song.singer, true, song.id, target, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, context)
    }

    suspend fun canvasUrl(trackId: String): String? =
        withContext(Dispatchers.IO) { repository.provideCanvasUrl(trackId) }

    fun goToArtist(trackId: String, fallbackName: String, navigate: (route: String) -> Unit) {
        if (PlaybackArtists.show(trackId, fallbackName, navigate)) return
        mainArtist(trackId, fallbackName) { name, id -> navigate(artistRoute(name, id)) }
    }

    /**
     * Looks up the first artist of the song [trackId]; [found] receives the name and the catalog id.
     * Without an answer the name is the first one of [fallbackName] and the id is empty.
     */
    fun mainArtist(trackId: String, fallbackName: String, found: (name: String, id: String) -> Unit) {
        viewModelScope.launch {
            val artist = withContext(Dispatchers.IO) {
                if (trackId.isNotBlank()) com.metrolist.spotify.Spotify.track(trackId).getOrNull()?.artists?.firstOrNull() else null
            }
            found(artist?.name?.ifBlank { null } ?: fallbackName.substringBefore(",").trim(), artist?.id.orEmpty())
        }
    }

    /** Opens the show of the podcast episode [episodeId]; [navigate] receives its route once the show is known. */
    fun goToShow(episodeId: String, navigate: (route: String) -> Unit) =
        showOf(episodeId) { id, name -> navigate(com.music.spotui.ui.navigation.showRoute(id, name)) }

    /** Looks up the show of the podcast episode [episodeId]; [found] receives its id and name. */
    fun showOf(episodeId: String, found: (id: String, name: String) -> Unit) {
        viewModelScope.launch {
            val episode = com.music.spotui.podcast.EpisodePages.known(episodeId)?.episode?.takeIf { it.showId.isNotBlank() }
                ?: com.music.spotui.podcast.Podcasts.episode(com.music.spotui.MyApplication.instance, episodeId).getOrNull()
                ?: return@launch
            if (episode.showId.isNotBlank()) found(episode.showId, episode.showName)
        }
    }

    /**
     * Opens the song radio station of [trackId] (Spotify's station playlist seeded by the track)
     * as a playlist page, as Revera's song menu does. [onFailed] runs when no station is given.
     */
    fun goToSongRadio(trackId: String, title: String, navigate: (route: String) -> Unit, onFailed: () -> Unit) {
        if (trackId.isBlank()) {
            onFailed()
            return
        }
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                com.metrolist.spotify.Spotify.trackRadioPlaylistId(trackId).getOrNull()
            }
            if (id.isNullOrBlank()) onFailed()
            else navigate(playlistRoute(id, if (title.isBlank()) "Song radio" else Lang.format("{} Radio", title)))
        }
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId: Int, songIndex: Int = 0, album: String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    fun updateShuffleState(shuffleState: Boolean) {
        currentSongState.updateShuffleState(shuffleState)
    }

    fun updateRepeatState(repeatState: Boolean) {
        currentSongState.setTrackRepeat(if (repeatState) com.music.spotui.di.TrackRepeat.ON else com.music.spotui.di.TrackRepeat.OFF)
    }

    fun cycleTrackRepeat() = currentSongState.cycleTrackRepeat()

    fun updateLikeState(likeState: Boolean) {
        currentSongState.updateLikeState(likeState)
    }
}
