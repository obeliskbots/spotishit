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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.music.spotui.data.entity.SongsModel

/**
 * Select mode of a list page: while it is [on], rows show check boxes and the checked songs can be
 * added to a playlist, queued or removed. A row is told apart from the others by its [key]. The boxes
 * slide in as [reveal] runs from 0 to 1; rows read it while laying out, so the slide recomposes nothing.
 */
@Stable
internal open class RowSelection<T>(private val key: (T) -> String) {
    private val checked = mutableStateMapOf<String, Boolean>()
    internal val slide = Animatable(0f)

    var on by mutableStateOf(false)
        private set

    /** Whether rows show their check boxes, which includes the time in which the boxes slide out. */
    val shown: Boolean by derivedStateOf { on || slide.value > 0f }

    /** Whether at least one song is checked while the mode is on. */
    val hasSongs: Boolean get() = on && checked.isNotEmpty()

    fun reveal(): Float = slide.value

    /** The state of the check box of [row], or null while the boxes are hidden. */
    fun mark(row: T): Boolean? = if (shown) checked[key(row)] == true else null

    /** Checks [row], or clears its check. */
    fun toggle(row: T) {
        val key = key(row)
        if (checked[key] == true) checked.remove(key) else checked[key] = true
    }

    /** Turns the mode on, or ends it. */
    fun switch() = if (on) end() else on = true

    /** Leaves the mode and clears every check. */
    fun end() {
        on = false
        checked.clear()
    }

    /** The checked ones of [rows], in the order of the list. */
    fun chosen(rows: List<T>): List<T> = rows.filter { checked[key(it)] == true }

    /** The soft card behind a checked row; neighbouring checked rows of [rows] join into one card. */
    fun card(rows: List<T>, index: Int): Modifier {
        if (mark(rows[index]) != true) return Modifier
        val above = index > 0 && checked[key(rows[index - 1])] == true
        val below = index < rows.lastIndex && checked[key(rows[index + 1])] == true
        return Modifier.checkedCard(above, below)
    }
}

/** Select mode of a list of songs. */
internal class SongSelection : RowSelection<SongsModel>({ it.spotifyTrackId.ifBlank { it.id.toString() } })

/** The Select mode of the list of songs [id]; the back gesture ends it. */
@Composable
internal fun rememberSongSelection(id: String): SongSelection = rememberSelection(id) { SongSelection() }

/** The Select mode of the list [id], whose rows are told apart by their [key]; the back gesture ends it. */
@Composable
internal fun <T> rememberRowSelection(id: String, key: (T) -> String): RowSelection<T> = rememberSelection(id) { RowSelection(key) }

@Composable
private fun <S : RowSelection<*>> rememberSelection(id: String, start: () -> S): S {
    val selection = remember(id) { start() }
    LaunchedEffect(selection, selection.on) {
        selection.slide.animateTo(
            if (selection.on) 1f else 0f,
            tween(if (selection.on) 180 else 140, easing = PageEase),
        )
    }
    BackHandler(enabled = selection.on) { selection.end() }
    return selection
}
