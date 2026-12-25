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
package com.music.spotui.radio

import android.content.Context
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.plugin.api.v1.RadioSection
import com.music.spotui.plugin.api.v1.RadioStation
import com.music.spotui.ui.navigation.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** State and actions of the Radio page. */
@HiltViewModel
class RadioViewModel @Inject constructor(
    private val currentSongState: CurrentSongState,
) : ViewModel() {

    /** What the page shows below the search field. */
    sealed class Page {
        object Loading : Page()
        object NoSource : Page()
        data class Failed(val message: String) : Page()
        data class Home(val sections: List<RadioSection>) : Page()
    }

    /** A list of stations shown instead of the start page: search results or one genre. */
    data class Results(val title: String, val loading: Boolean, val stations: List<RadioStation>, val failed: Boolean)

    val currentSongId: State<Int> get() = currentSongState.songId
    val playing: State<Boolean> get() = currentSongState.playingState

    private val _sources = MutableStateFlow<List<RadioDirectory.Source>>(emptyList())
    val sources: StateFlow<List<RadioDirectory.Source>> = _sources

    private val _source = MutableStateFlow<RadioDirectory.Source?>(null)
    val source: StateFlow<RadioDirectory.Source?> = _source

    private val _page = MutableStateFlow<Page>(Page.Loading)
    val page: StateFlow<Page> = _page

    /** What stands in the search field. */
    var query by mutableStateOf("")
        private set

    private val _results = MutableStateFlow<Results?>(null)
    val results: StateFlow<Results?> = _results

    private val _recent = MutableStateFlow<List<RadioDirectory.Remembered>>(emptyList())
    val recent: StateFlow<List<RadioDirectory.Remembered>> = _recent

    private var pageJob: Job? = null
    private var searchJob: Job? = null

    /** Asks for the shown results again. */
    private var askAgain: () -> Unit = {}

    // Where the page gets its extensions and stations from; replaced in tests.
    internal var findSources: () -> List<RadioDirectory.Source> = RadioDirectory::sources
    internal var findStations: suspend (pluginId: String, query: String, tag: String) -> Result<List<RadioStation>> = RadioDirectory::search

    /**
     * Reads the recently played stations and the radio extensions, each time the page is shown: one can have been
     * installed or removed on the Extensions page. The start page is loaded when another extension is chosen by that.
     */
    fun start(context: Context) {
        _recent.value = RadioDirectory.recent(context)
        val found = findSources()
        _sources.value = found
        val chosen = _source.value?.takeIf { it in found } ?: found.firstOrNull()
        when {
            chosen == null -> {
                pageJob?.cancel()
                closeResults()
                _source.value = null
                _page.value = Page.NoSource
            }
            chosen != _source.value -> choose(chosen)
        }
    }

    /** Switches to [source] and loads its start page. A search goes on there. */
    fun choose(source: RadioDirectory.Source) {
        _source.value = source
        _results.value = null
        search(query)
        reload()
    }

    /** Loads the start page of the chosen extension again. */
    fun reload() {
        val source = _source.value ?: return
        _page.value = Page.Loading
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            val answer = RadioDirectory.home(source.pluginId)
            // Another extension was chosen, or the page was asked for again, in the meantime.
            ensureActive()
            answer
                .onSuccess { sections ->
                    _page.value = Page.Home(sections.filter { it.stations.isNotEmpty() || it.tags.isNotEmpty() })
                }
                .onFailure { _page.value = Page.Failed("Couldn't load stations") }
        }
    }

    /** Searches station names after a short pause in typing; a blank query shows the start page. */
    fun search(typed: String) {
        searchJob?.cancel()
        query = typed
        val text = typed.trim()
        if (text.isEmpty()) {
            _results.value = null
            return
        }
        val source = _source.value ?: return
        askAgain = { search(typed) }
        _results.value = Results(text, loading = true, stations = _results.value?.stations.orEmpty(), failed = false)
        searchJob = viewModelScope.launch {
            delay(SEARCH_PAUSE_MS)
            val found = findStations(source.pluginId, text, "")
            ensureActive()
            _results.value = Results(text, loading = false, stations = found.getOrDefault(emptyList()), failed = found.isFailure)
        }
    }

    /** Lists the stations of the genre [tag]. */
    fun openTag(tag: String) {
        searchJob?.cancel()
        val source = _source.value ?: return
        askAgain = { openTag(tag) }
        val title = tag.replaceFirstChar { it.uppercaseChar() }
        _results.value = Results(title, loading = true, stations = emptyList(), failed = false)
        searchJob = viewModelScope.launch {
            val found = findStations(source.pluginId, "", tag)
            ensureActive()
            _results.value = Results(title, loading = false, stations = found.getOrDefault(emptyList()), failed = found.isFailure)
        }
    }

    /** Repeats the search or the genre that failed. */
    fun retryResults() = askAgain()

    /** Leaves search results or a genre and shows the start page again. */
    fun closeResults() = search("")

    /**
     * Plays [station] from [pluginId]. The other stations of the same row follow it in the queue,
     * so skipping moves to the next station. A tap on the playing station pauses or resumes it.
     */
    fun play(context: Context, pluginId: String, station: RadioStation, row: List<RadioStation>) {
        val song = RadioDirectory.songOf(pluginId, station)
        if (song.id == currentSongState.songId.value) {
            SongPlayer.togglePlayback()
            return
        }
        val start = row.indexOfFirst { it.id == station.id }.coerceAtLeast(0)
        val queue = (row.drop(start).ifEmpty { listOf(station) }).map { RadioDirectory.songOf(pluginId, it) }
        currentSongState.replaceQueueByUser(queue)
        currentSongState.nameStartedList(PhoneList(song.album, Routes.Radio.route))
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.playSong(song.url, context)
        // The recently played row is read when the page opens, so the rows below it do not move
        // while the listener is choosing a station.
    }

    /** Clears the stations played on this device. */
    fun clearRecent(context: Context) {
        RadioDirectory.clearRecent(context)
        _recent.value = emptyList()
    }

    private companion object {
        const val SEARCH_PAUSE_MS = 400L
    }
}
