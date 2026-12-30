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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.npv.EpisodeNow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The episode page state: the episode and its description, chapters and transcript
 * ([EpisodeNow]). What the list knew of the episode is shown until the catalog has answered.
 */
@HiltViewModel
class EpisodeViewModel @Inject constructor(
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _episode = MutableStateFlow<EpisodeInfo?>(null)

    /** The episode, or null until something is known of it. */
    val episode: StateFlow<EpisodeInfo?> = _episode

    private val _extras = MutableStateFlow<EpisodeNow.Extras?>(null)

    /** The description, chapters and transcript as far as they were read. */
    val extras: StateFlow<EpisodeNow.Extras?> = _extras

    private val _failed = MutableStateFlow(false)

    /** True when the catalog gave no answer and nothing is known of the episode. */
    val failed: StateFlow<Boolean> = _failed

    private var id: String? = null
    private var pageJob: Job? = null
    private var nowJob: Job? = null

    /** The moment a link to this page asks to start from, until the first play used it. */
    private var linkedMs: Long? = null

    /** Loads [episodeId] unless it is already shown. Its first play starts from [startMs] when that is not 0. */
    fun load(context: Context, episodeId: String, startMs: Long = 0L) {
        if (id == episodeId) return
        id = episodeId
        linkedMs = startMs.takeIf { it > 0L }
        val app = context.applicationContext
        pageJob?.cancel()
        nowJob?.cancel()
        _episode.value = EpisodePages.known(episodeId)?.episode
        _extras.value = null
        _failed.value = false
        pageJob = viewModelScope.launch {
            // A saved episode has its page without a connection, too.
            if (_episode.value == null) _episode.value = withContext(Dispatchers.IO) { EpisodePages.saved(app, episodeId) }
            Podcasts.episode(app, episodeId)
                .onSuccess { found -> _episode.value = _episode.value?.let { found.over(it) } ?: found }
                .onFailure { if (_episode.value == null) _failed.value = true }
        }
        nowJob = viewModelScope.launch { EpisodeNow.page(app, episodeId).collect { _extras.value = it } }
    }

    override fun onCleared() {
        pageJob?.cancel()
        nowJob?.cancel()
        super.onCleared()
    }

    /** Asks the catalog again after a failure. */
    fun retry(context: Context) {
        val episodeId = id ?: return
        id = null
        load(context, episodeId)
    }

    /** The queue entry keeps the cover and show the list had where the catalog names none. */
    private fun EpisodeInfo.over(before: EpisodeInfo) = copy(
        title = title.ifBlank { before.title },
        cover = cover.ifBlank { before.cover },
        showName = showName.ifBlank { before.showName },
        showId = showId.ifBlank { before.showId },
        song = if (song.coverUri.isBlank() || song.title.isBlank()) before.song else song,
    )

    /**
     * Plays the episode, or pauses and resumes it while it is the current one. With [fromMs] it
     * plays from that moment of the episode instead.
     */
    fun play(context: Context, fromMs: Long? = null) {
        val episode = _episode.value ?: return
        val song = episode.song
        val current = song.id == currentSongId.value
        if (current && fromMs == null && currentSongPlayingState.value) {
            SongPlayer.togglePlayback()
            return
        }
        val start = fromMs ?: linkedMs
        linkedMs = null
        if (current) {
            if (start == null) {
                SongPlayer.togglePlayback()
            } else {
                SongPlayer.seekTo(InsertedAds.toFileMs(start))
                if (!SongPlayer.isPlaying()) SongPlayer.play()
            }
            return
        }
        // Without a list the episode was opened from, its queue is the episode alone.
        val queue: List<SongsModel> = EpisodePages.known(episode.id)?.queue?.takeIf { it.firstOrNull()?.id == song.id } ?: listOf(song)
        currentSongState.replaceQueueByUser(queue)
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        // A start at 0 is told apart from "where the listener stopped" by one millisecond.
        if (start != null) SongPlayer.handOverStart(song.url, start.coerceAtLeast(1L))
        SongPlayer.playSong(song.url, context)
    }
}
