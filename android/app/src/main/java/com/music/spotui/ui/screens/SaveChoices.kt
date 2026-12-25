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

package com.music.spotui.ui.screens

import android.content.Context
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.additions.Additions
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.library.LibraryFolders
import com.music.spotui.playlistedit.PlaylistPicker
import com.music.spotui.playlistedit.SongPlaylists
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.SaveHaptics
import com.music.spotui.ui.components.SheetPeek
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How long an answer about the playlists that hold the song may still rearrange an untouched sheet. */
private const val ARRANGE_MS = 1_200L

/**
 * What the save sheet lists and what was chosen in it for [songs]. [apply] sends the choices once, when
 * the sheet is left; after [drop] nothing is sent. The sheet's comment says what [fromId], [excludeId]
 * and [start] stand for.
 */
@Stable
internal class SaveChoices(
    private val context: Context,
    private val songs: List<SongsModel>,
    private val fromId: String?,
    private val excludeId: String?,
    val start: SaveSheetStart,
) {
    /** The sheet serves one song, whose choices are applied however the sheet is left. */
    val single = start != SaveSheetStart.CHOOSE
    val peek = SheetPeek()

    private val trackIds = songs.map { it.spotifyTrackId }.filter { it.isNotBlank() }.toSet()
    private val openedAt = SystemClock.elapsedRealtime()

    /** The rows that the page of [fromId] shows now, used to take a failed removal back. */
    var fromRows: List<SongsModel> = emptyList()

    var order by mutableStateOf(PlaylistPicker.Order.RECENTS)

    /** The playlists the songs can be added to, or null until they are read. */
    var playlists by mutableStateOf(PlaylistPicker.held(context, order)?.filter { it.id != excludeId })
        private set

    /** The playlists could not be read and none are known from before. */
    var failed by mutableStateOf(false)
        private set
    var query by mutableStateOf("")

    /** The id of the folder that is open, [OF_OTHERS] for the playlists of others, or null. */
    var openFolder by mutableStateOf<String?>(null)

    val likedAtStart = PlaylistPicker.allLiked(context, songs)
    var liked by mutableStateOf(likedAtStart)
        private set

    /**
     * The playlists that hold the songs, as far as known, and ([listed]) those that stand under Saved
     * in. A playlist found late is checked where it is, so no row moves under the listener's finger;
     * one unchecked in Saved in stays there, as in the official app.
     */
    private var holding by mutableStateOf<Set<String>?>(null)
    var listed by mutableStateOf<Set<String>>(emptySet())
        private set

    /** What the listener changed: true for a playlist that was checked, false for one unchecked. */
    private val checked = mutableStateMapOf<String, Boolean>()
    private var touched = false

    /** The account's answer about the song, while the playlists it is worked out with are not read. */
    private var answer: Set<String>? = null
    private var settled = false

    /** The playlists under Saved in, and the number of rows there with Liked Songs. */
    val saved: List<PlaylistPicker.Choice> get() = playlists.orEmpty().filter { it.id in listed }
    val savedRows: Int get() = saved.size + if (likedAtStart) 1 else 0

    private val held: Set<String> get() = holding.orEmpty()

    /** Something was chosen that leaving the sheet would change. */
    val changed: Boolean by derivedStateOf { liked != likedAtStart || checked.any { (id, value) -> value != (id in held) } }

    init {
        arrange()
    }

    fun isChecked(id: String): Boolean = checked[id] ?: (id in held)

    fun toggle(id: String, view: View) {
        touched = true
        val on = !isChecked(id)
        checked[id] = on
        SaveHaptics.toggled(view, on)
    }

    fun toggleLiked(view: View) {
        touched = true
        liked = !liked
        SaveHaptics.toggled(view, liked)
    }

    // ----------------------------------------------------------------------------------------
    // The playlists

    /** Reads the playlists in the chosen order. Those shown stay until the answer is there. */
    suspend fun read() {
        failed = false
        val answer = PlaylistPicker.read(context, order)
        answer.onSuccess { read ->
            playlists = read.filter { it.id != excludeId }
            arrange()
        }
        if (answer.isFailure) {
            if (playlists == null) failed = true
            if (order == PlaylistPicker.Order.RECENTLY_ADDED) {
                AppNotice.error(Lang.t("Couldn't sort by Recently added"))
                order = PlaylistPicker.Order.RECENTS
            }
        }
    }

    /** Puts the playlists that are known to hold the songs under Saved in, once the playlists are there. */
    private fun arrange() {
        val list = playlists ?: return
        answer?.let { said ->
            // No row was there before, so none moves.
            answer = null
            val found = heldAfter(said, list)
            holding = found
            listed = found
            return
        }
        if (holding != null) {
            // Worked out with the playlists known before: one of somebody else read since is unchecked again.
            val found = heldAfter(held, list)
            holding = found
            listed = listed - list.filter { it.kept && it.id !in found }.mapTo(HashSet()) { it.id }
            return
        }
        val known = PlaylistPicker.holding(trackIds, list) + listOfNotNull(fromId?.takeIf { id -> list.any { it.id == id && !it.kept } })
        holding = known
        listed = known
    }

    /** Checks the playlists of others that hold the songs, once the songs added to those are read. */
    suspend fun findKept() {
        withContext(Dispatchers.IO) { Additions.load(context) }
        // Read after the sheet had opened: the playlists of others that hold the song are checked too.
        val here = PlaylistPicker.keptIn(trackIds, playlists.orEmpty())
        if (holding != null && !held.containsAll(here)) holding = held + here
    }

    /** Asks the account which playlists hold the song, when there is only one. */
    suspend fun findHolding() {
        val track = trackIds.singleOrNull()?.takeIf { single } ?: return
        found(SongPlaylists.read(context, track) ?: return)
    }

    /**
     * The playlists of [list] that hold the song as the account [said]. Whether a playlist of somebody
     * else holds it by itself is not part of that: the listener can only take out what they added there.
     */
    private fun heldAfter(said: Set<String>, list: List<PlaylistPicker.Choice>): Set<String> {
        val ofOthers = list.filter { it.kept }
        return said - ofOthers.mapTo(HashSet()) { it.id } + PlaylistPicker.keptIn(trackIds, ofOthers)
    }

    /** Checks the playlists that hold the song as the account [said]. */
    internal fun found(said: Set<String>) {
        val list = playlists
        if (list == null) {
            answer = said
            return
        }
        val found = heldAfter(said, list)
        holding = found
        val inTime = SystemClock.elapsedRealtime() - openedAt < ARRANGE_MS
        if (!touched && inTime && peek.raised < 0.01f || start == SaveSheetStart.FULL && !touched && inTime) listed = found
    }

    // ----------------------------------------------------------------------------------------
    // Leaving the sheet

    /** Sends the choices, unless that was done before or they were dropped. */
    fun apply() {
        if (settled) return
        settled = true
        val all = playlists.orEmpty()
        PlaylistPicker.apply(
            context,
            songs,
            addTo = all.filter { isChecked(it.id) && it.id !in held },
            removeFrom = all.filter { !isChecked(it.id) && it.id in held },
            like = if (liked != likedAtStart) liked else null,
            shown = fromId?.let { mapOf(it to fromRows) }.orEmpty(),
            quiet = single,
        )
    }

    fun drop() {
        settled = true
    }

    /** Adds the songs to the playlist [id], just created as [name]. */
    fun fill(id: String, name: String) {
        // The choices made before New playlist are kept as well.
        if (single) apply()
        PlaylistPicker.fillNew(context, songs, id, name)
        settled = true
    }
}

/** Reads what [save] lists while the sheet is open. */
@Composable
internal fun ReadChoices(save: SaveChoices) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { LibraryFolders.open(context) }
    val additions by Additions.all.collectAsState()
    LaunchedEffect(additions) { save.findKept() }
    LaunchedEffect(save.order) { save.read() }
    LaunchedEffect(Unit) { save.findHolding() }
}
