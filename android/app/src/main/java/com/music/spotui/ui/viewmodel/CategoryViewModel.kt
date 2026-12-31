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
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Loads the playlists for the browse category the user opened. The same genre is
 * requested only once; a different genre starts a fresh collection.
 */
@HiltViewModel
class CategoryViewModel @Inject constructor(private val repository: AppRepository) : ViewModel() {

    private val _playlists: MutableStateFlow<Response<List<LibraryEntry>>> = MutableStateFlow(Response.Loading())
    val playlists: StateFlow<Response<List<LibraryEntry>>> = _playlists

    private var genreKey: String? = null
    private var loadJob: Job? = null

    fun load(genre: String) {
        if (genreKey == genre) return
        genreKey = genre
        loadJob?.cancel()
        _playlists.value = Response.Loading()
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideCategoryPlaylists(genre).collect {
                if (genreKey == genre) _playlists.value = it
            }
        }
    }
}
