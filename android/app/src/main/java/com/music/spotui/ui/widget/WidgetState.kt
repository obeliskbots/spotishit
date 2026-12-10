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

package com.music.spotui.ui.widget

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * The widget state store. It keeps the last playback state and the Library shortcuts in a private
 * SharedPreferences file, so the widgets can draw after a reboot or a force-stop, when the
 * service is not running.
 */
internal object WidgetState {
    private const val PREFS = "spotishit_widget"

    /** The Library list's preferences file, where it records when each item was last opened. */
    private const val LIBRARY_PREFS = "spotishit_desk"

    /** Current track title. */
    const val KEY_TITLE = "title"

    /** Current track artist line. */
    const val KEY_ARTIST = "artist"

    /** True while playback is running. */
    const val KEY_PLAYING = "playing"

    /** True when the queue has a track before the current one. */
    const val KEY_PREVIOUS = "previous"

    /** Cover URL of the current track; the widgets compare it to detect a new track. */
    const val KEY_ART_URL = "artUrl"

    /** Path of the downscaled cover file for the current track, empty when there is none. */
    const val KEY_ART_FILE = "artFile"

    /** Top end of the widget tint. */
    const val KEY_TOP = "top"

    /** Bottom end of the widget tint. */
    const val KEY_BOTTOM = "bottom"

    private const val KEY_SHORTCUTS = "shortcuts"

    /** The widget's own preferences file. */
    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The stored shortcuts in display order. Returns an empty list when nothing was saved or the
     * stored record cannot be read.
     */
    fun shortcuts(context: Context): List<WidgetShortcut> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_SHORTCUTS, "[]"))
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            WidgetShortcut(
                id = item.optString("id"),
                kind = item.optString("kind"),
                name = item.optString("name"),
                cover = item.optString("cover"),
                artist = item.optString("artist"),
                recent = item.optLong("recent"),
                pinned = item.optBoolean("pinned"),
            )
        }
    }.getOrDefault(emptyList())

    /**
     * Stores the Library's playlists, albums and followed artists as widget shortcuts, and starts
     * the download of any cover that is not cached yet.
     */
    fun saveLibrary(context: Context, entries: List<LibraryEntry>, artists: List<ArtistsModel>) {
        val opened = context.getSharedPreferences(LIBRARY_PREFS, Context.MODE_PRIVATE)
        fun openedAt(id: String): Long = opened.getLong("library_open_$id", 0L)
        val items = entries.map { entry ->
            WidgetShortcut(
                id = entry.spotifyId,
                kind = if (entry.isPlaylist) WidgetLinks.KIND_PLAYLIST else WidgetLinks.KIND_ALBUM,
                name = entry.name,
                cover = entry.coverUri,
                artist = entry.artists,
                recent = openedAt(entry.spotifyId),
                pinned = WidgetRules.isPinnedRow(entry.spotifyId, entry.name),
            )
        } + artists.map { artist ->
            WidgetShortcut(
                id = artist.id,
                kind = WidgetLinks.KIND_ARTIST,
                name = artist.name,
                cover = artist.coverUri,
                recent = openedAt(artist.id),
                pinned = WidgetRules.isPinnedRow(artist.id, artist.name),
            )
        }
        save(context, WidgetRules.sortedShortcuts(items))
    }

    private fun save(context: Context, items: List<WidgetShortcut>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("kind", item.kind)
                    .put("name", item.name)
                    .put("cover", item.cover)
                    .put("artist", item.artist)
                    .put("recent", item.recent)
                    .put("pinned", item.pinned),
            )
        }
        prefs(context).edit().putString(KEY_SHORTCUTS, array.toString()).apply()
        SpotishitWidgets.loadShortcutArt(context)
    }
}
