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

package com.music.spotui.playlistedit

import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.additions.EngineSearch
import com.music.spotui.play.TrackSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the text typed on the Add to this playlist page finds, in the catalog or with the [engines].
 *
 * Typing searches as the Search page does: each change of the text asks for the quick
 * suggestion answer (at most two requests at once, a newer text replacing one still waiting),
 * and the full catalog answer is read once typing pauses. The list shows only songs that match
 * the text in the field: the answers for that text when any is held; else the songs of the
 * answer for a shorter text that contain every typed word, with matching songs from this
 * page's [lists] and Liked Songs; else placeholder rows. "No songs found" appears only once both
 * answers for the text are in and neither has a song.
 */
@Stable
internal class AddSearch(scope: CoroutineScope, private val engines: EngineSearch, private val lists: AddLists) {
    /** Counts the answers, so that what is listed is worked out again after each. */
    private var revision by mutableIntStateOf(0)
    private val suggestions = SuggestionRequests(scope) { revision++ }
    private val fullAnswers = HashMap<String, List<AddCandidate>>()
    private val fullFailed = HashSet<String>()

    /** The matching songs of the page's lists, and the text they were looked up for. */
    private var local by mutableStateOf("" to emptyList<AddCandidate>())

    /** How often the listener asked for a failed answer again. */
    var attempt by mutableIntStateOf(0)
        private set

    fun retry(query: String) {
        val key = TrackSearch.key(query.trim())
        suggestions.failed.remove(key)
        fullFailed.remove(key)
        attempt++
    }

    /** Asks the catalog for [query]. */
    suspend fun askCatalog(query: String) {
        val text = query.trim()
        if (text.isEmpty() || !engines.inCatalog) return
        val key = TrackSearch.key(text)
        if (!TrackSearch.fresh(key)) suggestions.request(text)
        if (local.first != key) {
            val pool = lists.shownSongs()
            val matches = withContext(Dispatchers.Default) {
                PlaylistEditLogic.localMatches(text, pool + PlaylistEdit.heldLikedCandidates())
            }
            local = key to matches
        }
        if (fullAnswers.containsKey(key) || TrackSearch.cachedFull(key) != null) return
        delay(300)
        try {
            fullAnswers[key] = TrackSearch.full(text)
            fullFailed.remove(key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            fullFailed.add(key)
        }
        revision++
    }

    /** Asks the other engines for [query], once typing pauses. */
    suspend fun askEngines(query: String) {
        val text = query.trim()
        if (text.isEmpty() || engines.inCatalog) return
        if (engines.found(text) == null) delay(350)
        engines.read(text)
    }

    /** The full answer for [query] is still to come. */
    fun isBusy(query: String): Boolean {
        if (!engines.inCatalog) return engines.found(query.trim()) == null
        revision
        val key = TrackSearch.key(query.trim())
        return query.isNotBlank() && !fullAnswers.containsKey(key) && TrackSearch.cachedFull(key) == null && key !in fullFailed
    }

    /**
     * What is found for [query] so far. It is no part of a composable function: there the cases of an
     * engine's answer would each be a group of their own, and the first answer to arrive would take
     * the place of the page's window in the composition, which opens the window again and closes the keyboard.
     */
    fun listing(query: String): Listing {
        revision
        val text = query.trim()
        if (text.isEmpty()) return Listing.Ready(emptyList())
        if (!engines.inCatalog) return engines.found(text)?.fold({ Listing.Ready(it) }, { Listing.Failed }) ?: Listing.Loading
        val key = TrackSearch.key(text)
        val suggested = TrackSearch.cachedSuggestions(key)
        val full = fullAnswers[key] ?: TrackSearch.cachedFull(key)
        val catalog = (suggested.orEmpty() + full.orEmpty()).distinctBy { it.id }
        if (catalog.isNotEmpty()) return Listing.Ready(catalog)
        val suggestDone = suggested != null || key in suggestions.failed
        val fullDone = full != null || key in fullFailed
        if (suggestDone && fullDone) {
            return if (suggested != null && full != null) Listing.Ready(emptyList()) else Listing.Failed
        }
        val partial = (TrackSearch.prefixMatches(key) + local.second.takeIf { local.first == key }.orEmpty())
            .distinctBy { it.id }
        return if (partial.isNotEmpty()) Listing.Ready(partial) else Listing.Loading
    }
}

/** Searches for [query] as it is typed, with the catalog or the engine that is chosen. */
@Composable
internal fun SearchWhileTyping(search: AddSearch, engines: EngineSearch, query: String, phoneReadable: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(query, search.attempt, engines.inCatalog) { search.askCatalog(query) }
    LaunchedEffect(Unit) { engines.open(context) }
    LaunchedEffect(query, search.attempt, engines.chosen, engines.extension, engines.ready, phoneReadable) { search.askEngines(query) }
}

/**
 * Suggestion requests of the Add page's search, run as the Search page runs them: at most two
 * at once, and a text typed while both are busy waits, replaced by any newer text. [onAnswer]
 * runs on the main thread after each answer or failure; [failed] holds the texts whose last
 * request failed.
 */
private class SuggestionRequests(private val scope: CoroutineScope, private val onAnswer: () -> Unit) {
    private var pending: String? = null
    private var inFlight = 0
    val failed = HashSet<String>()

    /** Asks for the suggestion answer for [text], now or once a request finishes. */
    fun request(text: String) {
        pending = text
        pump()
    }

    private fun pump() {
        while (inFlight < 2) {
            val text = pending ?: return
            pending = null
            val key = TrackSearch.key(text)
            if (TrackSearch.fresh(key)) continue
            inFlight++
            scope.launch {
                val ok = try {
                    TrackSearch.suggestions(text)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    false
                } finally {
                    inFlight--
                }
                if (ok) failed.remove(key) else failed.add(key)
                onAnswer()
                pump()
            }
        }
    }
}
