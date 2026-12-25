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
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * The widget state store. It keeps the last playback state, the Library shortcuts and the
 * suggestions in a private SharedPreferences file, so the widgets can draw after a reboot or a
 * force-stop, when the service is not running.
 */
internal object WidgetState {
    private const val PREFS = "spotishit_widget"

    /**
     * Preferences holding the open times that the removed desktop library recorded. Nothing
     * writes them any more; items without one count as never opened.
     */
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

    /** A vivid colour from the cover for the play button, or 0 when the cover has none. */
    const val KEY_ACCENT = "accent"

    /** True when the current track is in Liked Songs. */
    const val KEY_LIKED = "liked"

    /** False when the current track cannot be in Liked Songs. */
    const val KEY_SAVABLE = "savable"

    /** True while shuffle is on. */
    const val KEY_SHUFFLE = "shuffle"

    /** Track repeat: OFF, ONCE or ON. */
    const val KEY_REPEAT = "repeat"

    /** True while the next track is being prepared. */
    const val KEY_PREPARING = "preparing"

    /** The next tracks in the queue, as shortcut JSON. */
    const val KEY_NEXT = "next"

    /** Spotify id of the current track, empty when it has none. */
    const val KEY_TRACK_ID = "trackId"

    /** Last known position and duration, shown while paused. */
    const val KEY_POSITION = "position"
    const val KEY_DURATION = "duration"

    private const val KEY_SHORTCUTS = "shortcuts"

    /** Home feed sections, trimmed, as saved when the Home feed loads. */
    private const val KEY_HOME = "homeSections"

    /**
     * The account key each group of account rows was saved for. A group is shown only while
     * its account is signed in, so rows of another account are never shown, also after a restart
     * that came before their removal ([forgetAccountRows]). Rows saved without an account by an
     * earlier build are not shown.
     */
    private const val KEY_SHORTCUTS_ACCOUNT = "shortcutsAccount"
    private const val KEY_HOME_ACCOUNT = "homeSectionsAccount"

    /** Songs picked for this time of day, their heading and when they were computed. */
    private const val KEY_PICKS = "picks"
    private const val KEY_PICKS_TITLE = "picksTitle"
    const val KEY_PICKS_AT = "picksAt"

    /** What the placed widgets show that changes with the time of day (see [WidgetClock]). */
    const val KEY_CLOCK = "clock"

    /** The widget's own preferences file. */
    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The stored shortcuts in display order. Returns an empty list when nothing was saved for
     * the signed-in account or the stored record cannot be read.
     */
    fun shortcuts(context: Context): List<WidgetShortcut> =
        if (ownedBySignedIn(context, KEY_SHORTCUTS_ACCOUNT)) decode(prefs(context).getString(KEY_SHORTCUTS, "[]")) else emptyList()

    /** True when the account rows under [accountKey] were saved for the account signed in now. */
    private fun ownedBySignedIn(context: Context, accountKey: String): Boolean {
        val owner = prefs(context).getString(accountKey, null)
        return !owner.isNullOrBlank() && owner == HomeCache.accountCacheKey(context)
    }

    /** The next tracks in the queue as last reported by playback. */
    fun next(context: Context): List<WidgetShortcut> = decode(prefs(context).getString(KEY_NEXT, "[]"))

    /** The stored Home feed sections of the signed-in account, each a title with its items. */
    fun homeSections(context: Context): List<Pair<String, List<WidgetShortcut>>> = runCatching {
        if (!ownedBySignedIn(context, KEY_HOME_ACCOUNT)) return emptyList()
        val array = JSONArray(prefs(context).getString(KEY_HOME, "[]"))
        List(array.length()) { index ->
            val section = array.getJSONObject(index)
            section.optString("title") to decode(section.optJSONArray("items")?.toString())
        }
    }.getOrDefault(emptyList())

    /** Saves the Home feed sections (up to eight sections of ten items) of the account [accountKey]. */
    fun saveHomeSections(context: Context, sections: List<Pair<String, List<WidgetShortcut>>>, accountKey: String) {
        val array = JSONArray()
        sections.take(8).forEach { (title, items) ->
            array.put(JSONObject().put("title", title).put("items", encode(items.take(10))))
        }
        prefs(context).edit().putString(KEY_HOME, array.toString()).putString(KEY_HOME_ACCOUNT, accountKey).apply()
    }

    /** The stored picks and their heading. */
    fun picks(context: Context): Pair<String, List<WidgetShortcut>> {
        val prefs = prefs(context)
        return prefs.getString(KEY_PICKS_TITLE, "").orEmpty() to decode(prefs.getString(KEY_PICKS, "[]"))
    }

    fun savePicks(context: Context, title: String, items: List<WidgetShortcut>) {
        prefs(context).edit()
            .putString(KEY_PICKS_TITLE, title)
            .putString(KEY_PICKS, encode(items).toString())
            .putLong(KEY_PICKS_AT, System.currentTimeMillis())
            .apply()
    }

    /**
     * Removes each group of account rows (the Home feed rows, the Library shortcuts) that was not
     * saved for [liveAccount], the account signed in now; the groups of that account are kept.
     * Returns true when there was something to remove. See `WidgetFeed.forgetAccount`.
     */
    fun forgetAccountRows(context: Context, liveAccount: String): Boolean {
        val prefs = prefs(context)
        val editor = prefs.edit()
        var removed = false
        for ((rows, account) in listOf(KEY_HOME to KEY_HOME_ACCOUNT, KEY_SHORTCUTS to KEY_SHORTCUTS_ACCOUNT)) {
            if (!prefs.contains(rows)) continue
            val owner = prefs.getString(account, null)
            if (!owner.isNullOrBlank() && owner == liveAccount) continue
            editor.remove(rows).remove(account)
            removed = true
        }
        if (removed) editor.apply()
        return removed
    }

    /**
     * Stores the Library's playlists, albums and followed artists as widget shortcuts, and starts
     * the download of any cover that is not cached yet, for the account [accountKey]. Screens call
     * it through `WidgetFeed.libraryLoaded`, which checks the account first.
     */
    fun saveLibrary(context: Context, entries: List<LibraryEntry>, artists: List<ArtistsModel>, accountKey: String) {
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
        val sorted = WidgetRules.sortedShortcuts(items)
        val json = encode(sorted).toString()
        val prefs = prefs(context)
        if (prefs.getString(KEY_SHORTCUTS, "") == json && prefs.getString(KEY_SHORTCUTS_ACCOUNT, "") == accountKey) return
        prefs.edit().putString(KEY_SHORTCUTS, json).putString(KEY_SHORTCUTS_ACCOUNT, accountKey).apply()
        SpotishitWidgets.feedChanged(context)
    }

    /** Writes [items] as a JSON array. */
    fun encode(items: List<WidgetShortcut>): JSONArray {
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
        return array
    }

    /** Reads a JSON array written by [encode]; an unreadable value gives an empty list. */
    fun decode(json: String?): List<WidgetShortcut> = runCatching {
        val array = JSONArray(json ?: "[]")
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
}
