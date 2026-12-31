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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The Now Playing lyrics state. Loading the same song again is skipped while
 * its lyrics (or a not-found answer) are still shown.
 */
@HiltViewModel
class LyricsViewModel @Inject constructor() : ViewModel() {

    sealed class State {
        object Loading : State()
        data class Loaded(val lyrics: Lyrics) : State()
        object NotFound : State()
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    private var loadedKey: String? = null
    private var loadJob: Job? = null

    fun load(title: String, artist: String, album: String, durationSec: Int) {
        val key = "$title|$artist|$album|$durationSec"
        if (loadedKey == key && _state.value !is State.NotFound) return
        loadedKey = key
        loadJob?.cancel()
        _state.value = State.Loading
        val job = viewModelScope.launch(Dispatchers.IO) {
            val lyrics = runCatching { LyricsApi.fetch(title, artist, album, durationSec) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (loadJob !== coroutineContext[Job]) return@withContext
                _state.value = if (lyrics == null || lyrics.isEmpty) State.NotFound
                else State.Loaded(lyrics)
            }
        }
        loadJob = job
    }
}
