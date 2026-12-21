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
package com.music.spotui.queue

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.AiPlaylistBuilder
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.AppNotice
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Queue actions that work on many songs at once: Play next and Add to queue for a whole
 * playlist, album or Liked Songs, searching inside the queue, and saving the queue as a
 * playlist in the listener's library.
 */
object QueueTools {

    /** The most songs one whole-list action adds, so a very long list cannot stall the player. */
    const val MAX_SONGS = 2_000

    /**
     * The song selected in the player, or null when nothing is loaded. It is the choice
     * [PlaybackQueue.snapshot] makes, read from the player state directly, for callers that run
     * on a timer while music plays: the queue snapshot reaches the state by reflection and copies
     * the manual entries on every call.
     */
    fun selectedSong(): SongsModel? {
        val state = SongPlayer.currentState() ?: return null
        return selectedSong(state.queue.value, state.songIndex.value, state.songId.value)
    }

    /**
     * The selected song of [queue]: the entry at [index] when it has [songId], else the entry
     * with [songId], else the entry at [index].
     */
    fun selectedSong(queue: List<SongsModel>, index: Int, songId: Int?): SongsModel? {
        val atIndex = queue.getOrNull(index)
        if (atIndex != null && atIndex.id == songId) return atIndex
        return songId?.let { id -> queue.firstOrNull { it.id == id } } ?: atIndex
    }

    /**
     * Puts [songs] right after the song that is playing, in their order. When nothing is
     * playing, the list starts playing instead. Returns how many songs were placed.
     */
    fun playNext(context: Context, vm: PlayerViewModel, songs: List<SongsModel>): Int {
        val playable = playableOf(songs)
        if (playable.isEmpty()) return 0
        val queue = vm.queue.value
        val currentId = vm.currentSongId.value
        val selected = vm.currentSongIndex.value
        val current = if (selected in queue.indices && queue[selected].id == currentId) {
            selected
        } else {
            queue.indexOfFirst { it.id == currentId }
        }
        if (queue.isEmpty() || current < 0) {
            startPlaying(context, vm, playable)
            return playable.size
        }
        val updated = insertAfter(queue, current, playable)
        // Nothing to place (for example only the playing song): the queue is left as it is.
        if (updated == queue) return 0
        // An insertion edits the current queue; it does not start a new list.
        vm.editQueue(updated)
        return playedNextCount(queue, current, playable)
    }

    /** How many of [songs] [insertAfter] places after index [current] of [queue]. */
    internal fun playedNextCount(queue: List<SongsModel>, current: Int, songs: List<SongsModel>): Int {
        val playingId = queue.getOrNull(current)?.id
        return songs.filter { it.id != playingId }.distinctBy { it.id }.size
    }

    /**
     * Adds [songs] to the end of the hand-added queue. When nothing is playing, the list starts
     * playing instead. Returns how many songs were added.
     */
    fun addToQueue(context: Context, vm: PlayerViewModel, songs: List<SongsModel>): Int {
        val playable = playableOf(songs)
        if (playable.isEmpty()) return 0
        val queue = vm.queue.value
        if (queue.isEmpty() || queue.none { it.id == vm.currentSongId.value }) {
            startPlaying(context, vm, playable)
            return playable.size
        }
        return PlaybackQueue.enqueueAll(vm, playable)
    }

    /** Shows the result of a whole-list action in the notice pill. */
    fun announce(count: Int, next: Boolean) {
        when {
            count <= 0 -> AppNotice.warning(Lang.t("There were no songs to add"))
            next -> AppNotice.success(if (count == 1) Lang.t("1 song plays next") else Lang.t("$count songs play next"))
            else -> AppNotice.success(if (count == 1) Lang.t("Added 1 song to the queue") else Lang.t("Added $count songs to the queue"))
        }
    }

    private fun startPlaying(context: Context, vm: PlayerViewModel, songs: List<SongsModel>) {
        val first = songs.first()
        vm.updateQueue(songs)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(first.url, context)
        vm.updateSongState(first.coverUri, first.title, first.singer, true, first.id, 0, first.album)
    }

    /**
     * [queue] with [songs] placed after index [current]. Songs that already appear later in the
     * queue move up instead of playing twice; the song that is playing stays where it is.
     */
    internal fun insertAfter(queue: List<SongsModel>, current: Int, songs: List<SongsModel>): List<SongsModel> {
        val playingId = queue.getOrNull(current)?.id
        val adding = songs.filter { it.id != playingId }.distinctBy { it.id }
        val ids = adding.mapTo(HashSet()) { it.id }
        val before = queue.subList(0, current + 1)
        val after = queue.subList(current + 1, queue.size).filter { it.id !in ids }
        return before + adding + after
    }

    /** Songs that can be queued: a title and an address, without blank placeholder rows. */
    internal fun playableOf(songs: List<SongsModel>): List<SongsModel> =
        songs.asSequence()
            .filter { it.title.isNotBlank() && it.url.isNotBlank() && it.spotifyPlayable != false }
            .take(MAX_SONGS)
            .toList()

    /** Whether [song] matches the queue search [query]: every word in its title, artist or album. */
    fun matches(song: SongsModel, query: String): Boolean {
        val words = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val text = (song.title + " " + song.singer + " " + song.album).lowercase(Locale.ROOT)
        return words.all { it in text }
    }

    /** The catalog track id of [song], or null for a file or a song without one. */
    fun trackIdOf(song: SongsModel): String? =
        song.spotifyTrackId.takeIf { SPOTIFY_ID.matches(it) }
            ?: SPOTIFY_URL.find(song.url)?.groupValues?.get(1)

    /** A name for a saved queue: the context it came from, or the date. */
    fun suggestedName(contextTitle: String): String {
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date())
        return if (contextTitle.isBlank()) Lang.t("Queue") + " · " + date
        else contextTitle.trim().take(60) + " · " + Lang.t("queue")
    }

    /** The outcome of saving the queue. */
    data class SaveResult(val playlistId: String?, val saved: Int, val leftOut: Int, val error: String? = null)

    /**
     * Creates a playlist named [name] with the catalog songs of [songs], in order and without
     * repeats. Files on the phone cannot be added to a catalog playlist; they are counted in
     * [SaveResult.leftOut].
     */
    suspend fun saveAsPlaylist(context: Context, name: String, songs: List<SongsModel>): SaveResult {
        val ids = songs.mapNotNull { trackIdOf(it) }.distinct()
        val leftOut = songs.size - songs.count { trackIdOf(it) != null }
        if (ids.isEmpty()) return SaveResult(null, 0, leftOut, Lang.t("None of these songs can be added to a playlist."))
        return AiPlaylistBuilder.save(context, name.trim().ifBlank { suggestedName("") }, "", ids).fold(
            onSuccess = { SaveResult(it, ids.size, leftOut) },
            onFailure = { SaveResult(null, 0, leftOut, it.message ?: Lang.t("The playlist could not be saved.")) },
        )
    }

    private val SPOTIFY_ID = Regex("[0-9A-Za-z]{22}")
    private val SPOTIFY_URL = Regex("spotify:track:([0-9A-Za-z]{22})")
}
