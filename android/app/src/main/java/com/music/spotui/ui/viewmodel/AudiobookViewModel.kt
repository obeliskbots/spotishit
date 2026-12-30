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
import com.music.spotui.audiobook.BookRef
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.audiobook.LibriVoxBook
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The audiobook page state: the catalog's details of the book, the free recording found for it
 * (see [FreeAudiobooks]) and, for a book without one, free books by the same author.
 */
@HiltViewModel
class AudiobookViewModel @Inject constructor(
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    /** Where the search for a free recording stands. */
    sealed interface Recording {
        object Loading : Recording
        data class Free(val book: LibriVoxBook, val others: List<LibriVoxBook>) : Recording
        object NotFree : Recording
        object Unavailable : Recording
    }

    val currentSongPlayingState: State<Boolean> get() = currentSongState.playingState
    val currentSongId: State<Int> get() = currentSongState.songId

    private val _details = MutableStateFlow<ShowInfo?>(null)

    /** The catalog's details of the book, or null for a recording without a catalog entry. */
    val details: StateFlow<ShowInfo?> = _details

    private val _recording = MutableStateFlow<Recording>(Recording.Loading)
    val recording: StateFlow<Recording> = _recording

    private val _suggestions = MutableStateFlow<List<BookRef>>(emptyList())

    /** Free books shown under a book without a free recording. */
    val suggestions: StateFlow<List<BookRef>> = _suggestions

    private val _suggestionsByAuthor = MutableStateFlow(false)

    /** Whether [suggestions] are by the book's own author (else they are free classics). */
    val suggestionsByAuthor: StateFlow<Boolean> = _suggestionsByAuthor

    private var ref: BookRef? = null
    private var job: Job? = null

    /** Loads [book] unless it is already shown. */
    fun load(context: Context, book: BookRef) {
        if (ref?.id == book.id) return
        ref = book
        start(context.applicationContext, book)
    }

    /** Looks for the recording again after the catalog could not be reached. */
    fun retry(context: Context) {
        ref?.let { start(context.applicationContext, it) }
    }

    private fun start(app: Context, book: BookRef) {
        job?.cancel()
        _details.value = null
        _recording.value = Recording.Loading
        _suggestions.value = emptyList()
        _suggestionsByAuthor.value = false
        job = viewModelScope.launch {
            val details = if (book.recordingId == null) async { Podcasts.show(app, book.id).getOrNull() } else null
            // The match needs an author; without one from the link, the catalog's details are awaited.
            if (book.author.isBlank()) details?.await()?.let { _details.value = it }
            val authors = (_details.value?.authors ?: emptyList()).ifEmpty { listOf(book.author).filter { it.isNotBlank() } }
            val matched = FreeAudiobooks.match(app, book, authors)
            details?.await()?.let { _details.value = it }
            _recording.value = when (matched) {
                is FreeAudiobooks.Match.Free -> {
                    FreeAudiobooks.link(app, current(book), matched.book)
                    Recording.Free(matched.book, matched.others)
                }
                FreeAudiobooks.Match.NotFree -> Recording.NotFree
                FreeAudiobooks.Match.Unavailable -> Recording.Unavailable
            }
            if (matched == FreeAudiobooks.Match.NotFree) {
                val author = _details.value?.authors?.firstOrNull() ?: book.author
                val sameAuthor = FreeAudiobooks.byAuthor(app, author)
                _suggestionsByAuthor.value = sameAuthor.isNotEmpty()
                _suggestions.value = sameAuthor.ifEmpty {
                    FreeAudiobooks.cachedClassics(app).orEmpty().flatMap { it.second }.take(12)
                }
            }
        }
    }

    /** [book] with the catalog's title, author and cover once its details are known. */
    fun current(book: BookRef): BookRef {
        val d = _details.value ?: return book
        return book.copy(
            title = d.name.ifBlank { book.title },
            author = d.authors.firstOrNull() ?: d.publisher.ifBlank { book.author },
            cover = d.cover.ifBlank { book.cover },
        )
    }

    /** Plays [recording] for [book] from the recording chooser and keeps the choice. */
    fun choose(context: Context, book: BookRef, recording: LibriVoxBook) {
        val app = context.applicationContext
        FreeAudiobooks.choose(app, book, recording.id)
        viewModelScope.launch {
            _recording.value = Recording.Loading
            val full = FreeAudiobooks.book(app, recording.id)
            _recording.value = if (full == null) Recording.Unavailable else {
                FreeAudiobooks.link(app, current(book), full)
                Recording.Free(full, emptyList())
            }
        }
    }

    /**
     * Plays chapter [index] of [recording] and queues the chapters after it. Tapping the chapter
     * that is playing pauses or resumes it.
     */
    fun play(context: Context, book: BookRef, recording: LibriVoxBook, index: Int) {
        val shown = current(book)
        val songs = FreeAudiobooks.songs(recording, shown)
        val song = songs.getOrNull(index) ?: return
        if (song.id == currentSongId.value) {
            SongPlayer.togglePlayback()
            return
        }
        FreeAudiobooks.link(context, shown, recording)
        currentSongState.replaceQueueByUser(songs.drop(index))
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.playSong(song.url, context)
    }
}
