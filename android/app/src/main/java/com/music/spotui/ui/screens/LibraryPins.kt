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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Pinned-group state of the Library: whether the group is folded, which of the
 * built-in shortcuts the user has unpinned, and which other rows (playlists,
 * albums, artists) the user has pinned. The state is kept in the app's own
 * preferences file. Reads from composition are observable; [ensure] loads the
 * saved values once.
 */
object LibraryPins {
    private const val PREFS = "spotishit_library_pins"
    private const val KEY_FOLDED = "folded"
    private const val KEY_UNPINNED = "unpinned"
    private const val KEY_PINNED = "pinned_rows"

    private var loaded = false

    /** True when the pinned group is collapsed. */
    var folded by mutableStateOf(false)
        private set

    /** Spotify ids of the pinnable shortcuts the user has unpinned. */
    var unpinned by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Saved pins and their order in automatic Library sorts. */
    var pinned by mutableStateOf<List<String>>(emptyList())
        private set

    /** Loads the saved state the first time it is called. */
    fun ensure(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = prefs(context)
        folded = prefs.getBoolean(KEY_FOLDED, false)
        unpinned = prefs.getStringSet(KEY_UNPINNED, emptySet())?.toSet().orEmpty()
        pinned = prefs.getString(KEY_PINNED, "").orEmpty().split('\n').filter { it.isNotBlank() }
    }

    /** Collapses or expands the pinned group and saves the choice. */
    fun toggleFolded(context: Context) {
        ensure(context)
        folded = !folded
        prefs(context).edit().putBoolean(KEY_FOLDED, folded).apply()
    }

    /** True when [item] has a usable pin key. */
    fun canPin(item: LibraryUiItem): Boolean = when (item) {
        is LibraryUiItem.Artist -> true
        is LibraryUiItem.Entry -> item.value.spotifyId.isNotBlank()
    }

    /**
     * Pins or unpins [item] and returns a short message for the snackbar. Rows
     * that cannot be pinned are left unchanged and return null.
     */
    fun togglePin(context: Context, item: LibraryUiItem): String? {
        ensure(context)
        if (canTogglePin(item)) {
            val id = (item as LibraryUiItem.Entry).value.spotifyId
            unpinned = if (id in unpinned) unpinned - id else unpinned + id
            prefs(context).edit().putStringSet(KEY_UNPINNED, unpinned).apply()
            return if (id in unpinned) "Unpinned ${item.title}" else "Pinned ${item.title}"
        }
        if (!canPin(item)) return null
        val key = item.stableKey
        val nowPinned = key !in pinned
        pinned = if (nowPinned) listOf(key) + pinned else pinned - key
        saveOrder(context)
        return if (nowPinned) "Pinned ${item.title}" else "Unpinned ${item.title}"
    }

    /** Removes a row's pin, for example after the row was removed from the Library. */
    fun forget(context: Context, key: String) {
        ensure(context)
        if (key !in pinned) return
        pinned = pinned - key
        saveOrder(context)
    }

    private fun saveOrder(context: Context) {
        prefs(context).edit().putString(KEY_PINNED, pinned.joinToString("\n")).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
