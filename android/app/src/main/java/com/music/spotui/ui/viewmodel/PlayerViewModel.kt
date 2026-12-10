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
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Now Playing state and playback-driving actions for the queue: play/pause
 * through [SongPlayer], track the current song in [currentSongState], and
 * keep the queue going with Spotify recommendations when it runs out.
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
    val currentSongAlbum: State<String> get() = currentSongState.album

    val currentSongId: State<Int> get() = currentSongState.songId

    val queue: State<List<SongsModel>> get() = currentSongState.queue

    val shuffleState = currentSongState.shuffle
    val repeatState = currentSongState.repeat
    val trackRepeat = currentSongState.trackRepeat
    val likeState = currentSongState.likeState

    private val _songs: MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Success(emptyList()))
    val songs: StateFlow<Response<List<SongsModel>>> = _songs

    val playingArtist by mutableStateOf(currentSongSinger.value)

    fun updateQueue(songs: List<SongsModel>) = currentSongState.updateQueue(songs)

    fun restoreQueue(songs: List<SongsModel>, context: SpotifyPlaybackContext?, shuffle: Boolean, repeat: com.music.spotui.di.TrackRepeat) {
        currentSongState.restoreQueue(songs, context, shuffle, repeat)
    }

    /** Insert a track right after the one currently playing ("Play next"). */
    fun playNext(song: SongsModel) {
        val q = currentSongState.queue.value.toMutableList()
        q.removeAll { it.id == song.id }
        val cur = q.indexOfFirst { it.id == currentSongId.value }
        val insertAt = (if (cur >= 0) cur + 1 else 0).coerceAtMost(q.size)
        q.add(insertAt, song)
        currentSongState.updateQueue(q)
    }

    /** Append a track to the end of the queue ("Add to queue"). */
    fun addToQueue(song: SongsModel) {
        PlaybackQueue.enqueue(this, song)
    }

    /** Reorder the queue, moving the track at [from] to [to] (both absolute indices). */
    fun moveQueueItem(from: Int, to: Int) {
        if (PlaybackQueue.move(this, from, to)) return
        val q = currentSongState.queue.value.toMutableList()
        if (from !in q.indices || to !in q.indices || from == to) return
        q.add(to, q.removeAt(from))
        currentSongState.updateQueue(q)
    }

    /** Remove a track from the queue entirely. */
    fun removeFromQueue(song: SongsModel) {
        if (PlaybackQueue.remove(this, song)) return
        val q = currentSongState.queue.value.toMutableList()
        q.removeAll { it.id == song.id }
        currentSongState.updateQueue(q)
    }

    // Resolve where we currently are in the queue. The stored index can be stale
    // (e.g. queue swapped out), so match by song id first and fall back to the index.
    private fun currentPositionIn(queueSongs: List<SongsModel>): Int {
        val byId = queueSongs.indexOfFirst { it.id == currentSongId.value }
        if (byId >= 0) return byId
        return currentSongIndex.value.coerceIn(0, queueSongs.size - 1)
    }

    // ── Autoplay radio (Spotify recommendations) ──
    // When the queue nears its end, fetch Spotify-recommended tracks seeded by what's
    // playing and append them, so music keeps going like Spotify's autoplay instead of
    // looping the same list. On by default; can be turned off via [autoplayRadioEnabled].
    var autoplayRadioEnabled = true
    @Volatile private var radioLoading = false

    private fun maybeExtendRadio(queueSongs: List<SongsModel>, cur: Int) {
        if (!autoplayRadioEnabled || radioLoading) return
        // Only start fetching when we're within one track of the end.
        if (cur < queueSongs.size - 2) return
        val seeds = queueSongs.takeLast(5)
            .mapNotNull { it.spotifyTrackId.ifBlank { null } }
            .distinct()
        if (seeds.isEmpty()) return
        radioLoading = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val recs = repository.provideRecommendations(seeds)
                val existing = currentSongState.queue.value
                val existingIds = existing.map { it.id }.toSet()
                val fresh = recs.filter { it.id !in existingIds }
                if (fresh.isNotEmpty()) currentSongState.updateQueue(existing + fresh)
            } finally {
                radioLoading = false
            }
        }
    }

    // Function to play the next song in the album
    fun playNextSongs(queueSongs: List<SongsModel>, context: Context) {
        if (PlaybackQueue.next(this, context)) return
        if (queueSongs.isEmpty()) return
        // A crossfade is already advancing the queue itself — don't double-skip.
        if (SongPlayer.isCrossfadeActive()) return
        if (SpotifyWebPlayer.nextShuffled()) return
        PlaybackTransitionGuard.refresh(context)
        val cur = currentPositionIn(queueSongs)
        val hasSpotifySeeds = com.music.spotui.modes.AppModes.spotifyEnabled(context) &&
            queueSongs.any { it.spotifyTrackId.isNotBlank() }
        if (hasSpotifySeeds) {
            // Top up the queue with Spotify recommendations as we approach the end.
            maybeExtendRadio(queueSongs, cur)
            if (cur >= queueSongs.size - 1 && autoplayRadioEnabled) {
                // End of the queue (e.g. a single). Don't loop back to the start —
                // wait for the radio fetch kicked off above to append tracks and
                // continue into them, like Spotify's autoplay.
                continueIntoRadio(queueSongs, context)
                return
            }
        }
        playGuarded(queueSongs, cur, forward = true, context = context)
    }

    // Function to play the previous song in the album
    fun playPreviousSong(queueSongs: List<SongsModel>, context: Context) {
        if (queueSongs.isEmpty()) return
        if (SpotifyWebPlayer.previousShuffled()) return
        PlaybackTransitionGuard.refresh(context)
        playGuarded(queueSongs, currentPositionIn(queueSongs), forward = false, context = context)
    }

    /**
     * Starts the playable row before or after [fromIndex] under the "Skip unavailable tracks" rule,
     * the same rule that automatic advance uses. Returns false, and changes nothing, when no row in
     * [queueSongs] can play, so the caller stops.
     */
    private fun playGuarded(queueSongs: List<SongsModel>, fromIndex: Int, forward: Boolean, context: Context): Boolean {
        val selection = PlaybackTransitionGuard.adjacent(queueSongs, currentSongId.value, fromIndex, forward) ?: return false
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
        maybeExtendRadio(queueSongs, target)
        updateSongState(song.coverUri, song.title, song.singer, true, song.id, target, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, context)
    }

    suspend fun canvasUrl(trackId: String): String? =
        withContext(Dispatchers.IO) { repository.provideCanvasUrl(trackId) }

    fun goToArtist(trackId: String, fallbackName: String, navigate: (route: String) -> Unit) {
        if (PlaybackArtists.show(trackId, fallbackName, navigate)) return
        viewModelScope.launch {
            val route = withContext(Dispatchers.IO) {
                val artist = if (trackId.isNotBlank())
                    com.metrolist.spotify.Spotify.track(trackId).getOrNull()?.artists?.firstOrNull()
                else null
                artistRoute(
                    artist?.name?.ifBlank { null } ?: fallbackName.substringBefore(",").trim(),
                    artist?.id.orEmpty(),
                )
            }
            navigate(route)
        }
    }

    @Volatile private var awaitingRadioContinue = false

    /** Waits (max ~10s) for the autoplay radio to extend the queue past
     *  [queueSongs] and plays the first appended track; falls back to looping
     *  the queue if no radio tracks arrive. */
    private fun continueIntoRadio(queueSongs: List<SongsModel>, context: Context) {
        if (awaitingRadioContinue) return
        awaitingRadioContinue = true
        val expectedIds = queueSongs.map { it.id }
        val expectedCurrentId = currentSongState.songId.value
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val skip = PlaybackTransitionGuard.refresh(context)
                repeat(40) {
                    val q = currentSongState.queue.value
                    if (q.size < expectedIds.size ||
                        q.take(expectedIds.size).map { it.id } != expectedIds ||
                        currentSongState.songId.value != expectedCurrentId
                    ) {
                        return@launch
                    }
                    // The first appended recommendation that can play; unavailable ones are passed over.
                    val appended = (queueSongs.size until q.size).firstOrNull { PlaybackTransitionGuard.playable(q[it], skip) }
                    if (appended != null) {
                        val next = q[appended]
                        withContext(Dispatchers.Main) {
                            updateSongState(next.coverUri, next.title, next.singer, true, next.id, appended, next.album)
                            SongPlayer.playSong(next.url, context)
                        }
                        return@launch
                    }
                    delay(250L)
                }
                val q = currentSongState.queue.value
                if (q.size < expectedIds.size ||
                    q.take(expectedIds.size).map { it.id } != expectedIds ||
                    currentSongState.songId.value != expectedCurrentId
                ) {
                    return@launch
                }
                // Radio never arrived (offline / no seed id): loop from the first row that can play.
                val index = PlaybackTransitionGuard.firstPlayableIndex(queueSongs, skip)
                if (index < 0) return@launch
                val first = queueSongs[index]
                withContext(Dispatchers.Main) {
                    updateSongState(first.coverUri, first.title, first.singer, true, first.id, index, first.album)
                    SongPlayer.playSong(first.url, context)
                }
            } finally {
                awaitingRadioContinue = false
            }
        }
    }

    fun formatDuration(durationMillis: Long): String {
        val minutes = TimeUnit.MILLISECONDS.toMinutes(durationMillis)
        val seconds = TimeUnit.MILLISECONDS.toSeconds(durationMillis) - TimeUnit.MINUTES.toSeconds(minutes)
        return String.format("%01d:%02d", minutes, seconds)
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
