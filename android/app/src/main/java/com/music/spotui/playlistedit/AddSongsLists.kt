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

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.additions.Addition
import com.music.spotui.additions.rememberAdditions
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice

/** What a list on the Add to this playlist page currently shows. */
internal sealed class Listing {
    data object Loading : Listing()
    data class Ready(val songs: List<AddCandidate>) : Listing()
    data object Failed : Listing()
}

/**
 * One of the lists the page offers: its songs, at first those [ahead] of time, and how often it was
 * asked for again after a failure.
 */
@Stable
internal class AddList(ahead: List<AddCandidate>? = null) {
    var shown by mutableStateOf<Listing>(ahead?.let { Listing.Ready(it) } ?: Listing.Loading)
    var attempt by mutableIntStateOf(0)

    /** The songs, or none while the list is read or when that failed. */
    val songs: List<AddCandidate> get() = (shown as? Listing.Ready)?.songs.orEmpty()

    fun answer(result: Result<List<AddCandidate>>) {
        shown = result.fold({ Listing.Ready(it) }, { Listing.Failed })
    }
}

/** The lists of the Add to this playlist page for [target]. Lists read ahead while the playlist page was open show at once. */
@Stable
internal class AddLists(
    private val context: Context,
    private val target: PlaylistEdit.Target,
    /** Finds songs like some of the given ones, without those of the set (see [PlaylistEdit.suggestions]). */
    private val find: suspend (Context, List<String>, Set<String>, Int) -> Result<List<AddCandidate>> = PlaylistEdit::suggestions,
) {
    private val suggestionsAhead = PlaylistEdit.suggestionsAhead(target)

    /** Songs like those of the playlist. Its attempts count the refreshes, each of which brings others. */
    val suggestions = AddList(suggestionsAhead)
    val liked = AddList()
    val mostPlayed = AddList()
    val recent = AddList(PlaylistEdit.recentAhead())

    /** The refresh and the added songs that the suggestions shown were read for. */
    private var suggestedFor: Pair<Int, List<String>>? = suggestionsAhead?.let { 0 to emptyList() }

    /** The suggestions that the latest refresh replaces. A search can interrupt it, and it is made again after that. */
    private var replaced: Set<String> = emptySet()
    private var recentChecked = false

    /**
     * Reads the suggestions when the page opens, on refresh, and when the listener comes back from a
     * search after adding songs, so the songs just [added] steer the next suggestions.
     */
    suspend fun suggest(added: AddedSongs) {
        val round = suggestions.attempt
        // Songs of other engines say nothing to the catalog, which makes the suggestions.
        val addedNow = added.confirmed.filter(TrackUri::isValidTrackId)
        val key = round to addedNow
        // A refresh that a search cut short still has to end.
        if (suggestedFor == key && suggestions.shown !is Listing.Loading) return
        val inPlaylist = added.inPlaylist
        val refreshing = suggestedFor != null && suggestedFor?.first != round
        val (pool, _) = PlaylistEdit.seedPool(target, addedNow)
        if (refreshing && suggestions.shown is Listing.Ready) replaced = suggestions.songs.mapTo(HashSet()) { it.id }
        val shownBefore = if (refreshing) replaced else emptySet()
        val exclude = inPlaylist + addedNow
        suggestions.shown = Listing.Loading
        var answer = find(context, pool, exclude + shownBefore, round)
        // A refresh prefers songs not shown before, but never leaves the list empty for it.
        if (shownBefore.isNotEmpty() && answer.getOrNull()?.isEmpty() == true) {
            answer = find(context, pool, exclude, round)
        }
        suggestions.answer(answer)
        if (round == 0 && addedNow.isEmpty()) answer.getOrNull()?.let { PlaylistEdit.keepSuggestions(target, it) }
        suggestedFor = key
    }

    /** After [song] was added from the suggestions, two songs like it appear under it, as in the official app. */
    suspend fun suggestAround(song: AddCandidate, added: AddedSongs) {
        val inPlaylist = added.inPlaylist
        val more = PlaylistEdit.related(context, song.id)
        val current = (suggestions.shown as? Listing.Ready)?.songs ?: return
        val known = current.mapTo(HashSet()) { it.id }
        val picks = more.filter { it.id !in known && it.id !in inPlaylist && !added.isMarked(it) }.take(2)
        val at = current.indexOfFirst { it.id == song.id }
        if (picks.isEmpty() || at < 0) return
        suggestions.shown = Listing.Ready(current.subList(0, at + 1) + picks + current.subList(at + 1, current.size))
    }

    /** Reads a list the first time its chip is chosen, and again on retry. */
    suspend fun readOnce(list: AddList, read: suspend (Context) -> Result<List<AddCandidate>>) {
        if (list.shown is Listing.Ready) return
        list.shown = Listing.Loading
        list.answer(read(context))
    }

    /** Recently played songs held from an earlier reading show at once and are read again when something else was played since. */
    suspend fun readRecent() {
        if (recentChecked) return
        if (recent.shown !is Listing.Ready) recent.shown = Listing.Loading
        val answer = PlaylistEdit.recentCandidates(context)
        if (answer.isSuccess || recent.shown !is Listing.Ready) recent.answer(answer)
        recentChecked = answer.isSuccess
    }

    /** The songs that all lists show now. */
    fun shownSongs(): List<AddCandidate> = listOf(suggestions, liked, mostPlayed, recent).flatMap { it.songs }
}

/** Reads the list that [source] names, and the suggestions while the listener is not [searching]. */
@Composable
internal fun ReadAddLists(lists: AddLists, source: AddSource, searching: Boolean, added: AddedSongs) {
    LaunchedEffect(lists.suggestions.attempt, searching) {
        if (!searching) lists.suggest(added)
    }
    LaunchedEffect(source, lists.liked.attempt) {
        if (source == AddSource.LIKED) lists.readOnce(lists.liked, PlaylistEdit::likedCandidates)
    }
    LaunchedEffect(source, lists.mostPlayed.attempt) {
        if (source == AddSource.MOST_PLAYED) lists.readOnce(lists.mostPlayed, PlaylistEdit::mostPlayedCandidates)
    }
    LaunchedEffect(source, lists.recent.attempt) {
        if (source == AddSource.RECENT) lists.readRecent()
    }
}

/** The songs added to [target] from the page, and what the mark of each song shows. */
@Stable
internal class AddedSongs(private val context: Context, private val target: PlaylistEdit.Target, here: State<List<Addition>>) {
    /** All songs of a playlist whose page opened with the first ones, once they have been read. */
    private var whole by mutableStateOf(emptyList<String>())

    /** The songs the playlist holds, with those added to it on this phone. */
    val inPlaylist: Set<String> by derivedStateOf {
        (target.trackIds + whole).filterTo(HashSet()) { it.isNotBlank() }.apply { here.value.mapTo(this) { it.key } }
    }

    /** Reads the songs of the playlist that the page did not open with, so that they are marked too. */
    suspend fun readRest() {
        target.rest?.let { read -> whole = read() }
    }

    /** The songs the playlist service confirmed as added from this page, in the order they were added. */
    val confirmed = mutableStateListOf<String>()

    /** What the mark of a song shows: true for a check. It changes at the tap; a failed request turns it back. */
    private val marked = mutableStateMapOf<String, Boolean>()

    /** The latest add or remove request for each song, so an older answer is ignored. */
    private val requestSerial = HashMap<String, Int>()

    /** A song was added here, also one whose request is still under way. */
    val any: Boolean get() = marked.containsValue(true)

    fun isMarked(song: AddCandidate): Boolean = marked[song.id] == true

    fun stateOf(song: AddCandidate): AddState = when {
        isMarked(song) -> AddState.ADDED
        song.id in inPlaylist -> AddState.IN_PLAYLIST
        else -> AddState.NEW
    }

    /** Adds [song]. The request goes on when the page closes; when it fails, the page says so. */
    fun add(song: AddCandidate) {
        val id = song.id
        marked[id] = true
        val serial = (requestSerial[id] ?: 0) + 1
        requestSerial[id] = serial
        PlaylistEdit.setAdded(context, target, song, wanted = true) { ok ->
            if (requestSerial[id] != serial) return@setAdded
            if (ok) {
                if (id !in confirmed) confirmed += id
            } else {
                if (marked[id] == true) marked[id] = false
                AppNotice.error(Lang.t("Couldn't add it"))
            }
        }
    }

    fun remove(song: AddCandidate) {
        val id = song.id
        marked[id] = false
        val serial = (requestSerial[id] ?: 0) + 1
        requestSerial[id] = serial
        PlaylistEdit.setAdded(context, target, song, wanted = false) { ok ->
            if (requestSerial[id] != serial) return@setAdded
            if (ok) {
                confirmed.remove(id)
            } else {
                if (marked[id] == false) marked[id] = true
                AppNotice.error(Lang.t("Couldn't remove it"))
            }
        }
    }
}

/** The [AddedSongs] of a page that adds to [target]. */
@Composable
internal fun rememberAddedSongs(target: PlaylistEdit.Target): AddedSongs {
    val context = LocalContext.current
    val here = rememberUpdatedState(rememberAdditions(target.id))
    val added = remember(target) { AddedSongs(context, target, here) }
    LaunchedEffect(added) { added.readRest() }
    return added
}
