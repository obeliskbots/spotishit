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

package com.music.spotui.ui.notification

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.media3.common.Player
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.stream.PlaybackCommands
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.widget.SpotishitWidgets
import com.music.spotui.ui.widget.WidgetCommands
import com.music.spotui.ui.widget.WidgetFeed
import com.music.spotui.ui.widget.WidgetLinks
import com.music.spotui.ui.widget.WidgetState
import com.music.spotui.ui.widget.WidgetUpNext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Carries out what the home screen widgets ask for: play and pause, a row of the queue, a list, the
 * DJ. Next, Previous, Like and Shuffle go to the [commands] of the service. [skipToRow] plays a row
 * of the queue, and [sessionPlayer] is the player of the session while the phone plays by itself.
 */
internal class WidgetControls(
    private val context: Context,
    private val scope: CoroutineScope,
    private val state: CurrentSongState,
    private val repository: AppRepository,
    private val commands: PlaybackCommands,
    private val skipToRow: (Int) -> Unit,
    private val sessionPlayer: () -> Player?,
) {
    private companion object {
        /** Longest time a widget tap waits for a playlist, album or artist to load. */
        const val WIDGET_LOAD_TIMEOUT_MS = 20_000L
        const val TAG = "SpotishitWidgets"
    }

    /** Running load of a playlist, album or artist that a widget tap asked to play. */
    private var load: Job? = null

    /**
     * Carries out a command from a home screen widget (see [WidgetCommands]). Runs on the main
     * thread, either called directly by the widget's broadcast receiver or as a custom session
     * command from this package.
     */
    fun handle(args: Bundle) {
        when (args.getString(WidgetCommands.EXTRA_ACTION)) {
            WidgetCommands.TOGGLE -> {
                if (DjWidgetBridge.talking()) {
                    // The widget shows the DJ's talk as playing, so its pause button ends the
                    // talk and pauses the song it introduced.
                    DjWidgetBridge.skipTalk()
                    SongPlayer.pause()
                } else if (state.queue.value.isEmpty() && !state.playingState.value) {
                    // The picks start only on a first launch; a stored session that could not be
                    // read is kept (see SessionStartup.playWithEmptyQueue).
                    when (SessionStartup.playWithEmptyQueue(context, state)) {
                        SessionStartup.EmptyQueuePlay.RESUME -> {
                            val player = sessionPlayer()
                            if (player != null) player.play() else SongPlayer.play()
                        }
                        SessionStartup.EmptyQueuePlay.KEEP ->
                            Log.w(TAG, "Widget Play: the stored session could not be read; it is kept and nothing is started")
                        SessionStartup.EmptyQueuePlay.NOTHING_STORED -> startPicks()
                    }
                } else {
                    val player = sessionPlayer()
                    val playing = state.playingState.value
                    when {
                        player != null && playing -> player.pause()
                        player != null -> player.play()
                        playing -> SongPlayer.pause()
                        else -> SongPlayer.play()
                    }
                }
            }
            WidgetCommands.NEXT -> commands.skip(forward = true)
            WidgetCommands.PREVIOUS -> commands.skip(forward = false)
            WidgetCommands.LIKE -> commands.handleSystemLike()
            WidgetCommands.SHUFFLE -> commands.handleSystemShuffle(false)
            WidgetCommands.REPEAT -> state.cycleTrackRepeat()
            WidgetCommands.SKIP_TO -> skipToQueued(args.getString(WidgetCommands.EXTRA_ID).orEmpty())
            WidgetCommands.PLAY_TRACKS -> playTracks(
                args.getStringArray(WidgetCommands.EXTRA_IDS)?.toList().orEmpty(),
                args.getInt(WidgetCommands.EXTRA_INDEX, 0),
            )
            WidgetCommands.PLAY_ITEM -> playItem(
                args.getString(WidgetCommands.EXTRA_KIND).orEmpty(),
                args.getString(WidgetCommands.EXTRA_ID).orEmpty(),
                args.getString(WidgetCommands.EXTRA_NAME).orEmpty(),
                args.getString(WidgetCommands.EXTRA_ARTIST).orEmpty(),
            )
            WidgetCommands.DJ_SKIP -> DjWidgetBridge.skipTalk()
            WidgetCommands.DJ -> {
                if (DjWidgetBridge.active()) {
                    DjWidgetBridge.stop()
                } else {
                    // The widget may have been drawn in another part of the day, so the vibe is chosen now.
                    DjWidgetBridge.start(context, DjWidgetBridge.presetForNow(System.currentTimeMillis()))
                }
            }
        }
        // Like, shuffle, repeat and the DJ change state the snapshot does not follow on its own.
        SpotishitWidgets.feedChanged(context)
    }

    /** Plays the stored picks for this time of day, or starts the DJ when there are none. */
    private fun startPicks() {
        val ids = WidgetState.picks(context).second.map { it.id }
        if (ids.isNotEmpty() && playTracks(ids, 0)) return
        DjWidgetBridge.start(context, DjWidgetBridge.presetForNow(System.currentTimeMillis()))
    }

    /**
     * Plays the queued row that [key] names: an up-next row of the widget ("row:songId", see
     * [WidgetUpNext.resolve]) or a plain song id.
     */
    private fun skipToQueued(key: String) {
        val queue = state.queue.value
        skipToRow(WidgetUpNext.resolve(queue, key, state.songIndex.value))
    }

    /**
     * Plays the songs with the Spotify ids [trackIds] from the listening history, starting with
     * the one at [index]. Returns false when none of them is known.
     */
    private fun playTracks(trackIds: List<String>, index: Int): Boolean {
        val songs = WidgetFeed.songs(context, trackIds)
        if (songs.isEmpty()) return false
        val target = trackIds.getOrNull(index)
        val start = songs.indexOfFirst { it.spotifyTrackId == target }.coerceAtLeast(0)
        val song = songs[start]
        // A widget pick starts a new list.
        state.replaceQueueByUser(songs)
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, start, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, context.applicationContext)
        return true
    }

    /**
     * Loads a playlist, album, artist or Liked Songs and plays it from the first playable song,
     * shuffled when shuffle is on. The first list the repository returns is used, which is the
     * cached copy when there is one, so a widget tap starts without waiting for the network.
     */
    private fun playItem(kind: String, id: String, name: String, artist: String) {
        load?.cancel()
        // The choice is recorded when the tap arrives, not when the list has loaded, so a choice
        // made after the tap (a browser pick, a list started on the phone) is kept, and a slower
        // widget load does not replace it.
        val choice = state.noteUserChoice()
        // The account the tap was made under; a list that finishes loading after another account
        // signed in, or after a sign-out, is not started.
        val account = HomeCache.scope(context)
        load = scope.launch {
            val (source, list) = when (kind) {
                WidgetLinks.KIND_LIKED -> repository.provideJoinedLikedSongs() to SpotifyPlaybackContext.likedSongs()
                WidgetLinks.KIND_PLAYLIST -> repository.provideJoinedPlaylistSongs(id) to SpotifyPlaybackContext.playlist(id)
                WidgetLinks.KIND_ALBUM -> repository.provideAlbumSongs(name, artist) to null
                WidgetLinks.KIND_ARTIST -> repository.provideArtistSongs(name) to null
                else -> return@launch
            }
            if (!state.isLatestPendingChoice(choice)) return@launch
            state.updatePreparingState(true)
            var songs: List<SongsModel> = emptyList()
            withTimeoutOrNull(WIDGET_LOAD_TIMEOUT_MS) {
                // The list is read from the offline catalog or the network away from the main thread.
                source.flowOn(Dispatchers.IO).firstOrNull { response ->
                    if (response is Response.Success && response.data.isNotEmpty()) {
                        songs = response.data
                        true
                    } else {
                        false
                    }
                }
            }
            // Another choice was made while the list loaded. When that choice started a song, the
            // start owns the preparing indicator and it is left as it is; when nothing is starting
            // (for example a browser pick that found nothing), the indicator this load set is
            // cleared.
            if (!state.isLatestPendingChoice(choice)) {
                if (!SongPlayer.startPending()) state.updatePreparingState(false)
                return@launch
            }
            if (!HomeCache.isUnchanged(context.applicationContext, account.key, account.generation)) songs = emptyList()
            if (songs.isEmpty()) {
                state.updatePreparingState(false)
                Log.w(TAG, "Nothing to play from the widget for $kind")
                return@launch
            }
            val shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode != SpotifyShuffleMode.OFF
            val first = if (shuffle) {
                state.startShuffled(songs, list)
            } else {
                state.startOrdered(songs, list)
            } ?: return@launch
            when (kind) {
                WidgetLinks.KIND_ALBUM -> state.nameStartedList(
                    PhoneList(name, albumRoute(name, artist, id = AlbumPageCache.ofSong(first.spotifyTrackId))),
                )
                WidgetLinks.KIND_ARTIST -> state.nameStartedList(PhoneList(name, artistRoute(name, id)))
            }
            val queue = state.queue.value
            var index = queue.indexOfFirst { it.id == first.id }.coerceAtLeast(0)
            var song = first
            if (!shuffle) {
                val playable = PlaybackTransitionGuard.firstPlayableIndex(queue, PlaybackTransitionGuard.skipUnavailable())
                if (playable >= 0) {
                    index = playable
                    song = queue[playable]
                }
            }
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, context.applicationContext)
        }
    }
}
