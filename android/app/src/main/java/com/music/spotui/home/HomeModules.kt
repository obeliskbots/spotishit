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

package com.music.spotui.home

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.data.entity.HomeItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * The blocks Home is built from, their order, which are hidden, and the Home layout itself.
 *
 * The listener arranges them in Customize › Home layout: blocks are dragged into any order,
 * hidden or shown, and ready-made arrangements (presets) set everything at once. Two layouts
 * exist: [Layout.FEED], the scrolling Home made of the blocks, and [Layout.MINIMAL], which shows
 * only the pinned playlists as pills and a full player under them, with no other rows.
 *
 * The choices are kept in the existing `spotishit_home_layout` preferences, so the older Home
 * layout settings page and this editor stay in step: the greeting is the `greeting` switch, the
 * shortcut pills are `grid`, `grid_size` and `grid_liked`, and the per-section order of Spotify's own rows is
 * still kept by [com.music.spotui.stream.HomeLayout]. New keys: `modules` (order), `modules_hidden`
 * and `layout`.
 */
object HomeModules {
    /** A block on Home. [id] is stored and [title] is shown in the editor. */
    enum class Module(val id: String, val title: String) {
        GREETING("greeting", "Greeting"),
        SHORTCUTS("shortcuts", "Pinned playlists"),
        NOW_PLAYING("now_playing", "Now playing"),
        SPOTIFY_TOP("spotify_top", "Spotify's first row"),
        NEW_RELEASES("new_releases", "New releases"),
        SPOTIFY("spotify", "More Spotify rows"),
        EXTENSIONS("extensions", "Extension rows"),
        ORPHEON("orpheon", "Lossless picks"),
        ;

        companion object {
            fun of(id: String): Module? = entries.firstOrNull { it.id == id }
        }
    }

    /** How Home is laid out. */
    enum class Layout(val id: String, val title: String) {
        FEED("feed", "Feed"),
        MINIMAL("minimal", "Minimal"),
    }

    /** Everything that decides how Home looks. [tiles] is how many pinned playlists show, [liked] whether Liked Songs is one of them. */
    data class Arrangement(
        val layout: Layout,
        val order: List<Module>,
        val hidden: Set<Module>,
        val tiles: Int,
        val liked: Boolean = true,
    ) {
        /** The blocks Home shows, in order. */
        val shown: List<Module> get() = order.filter { it !in hidden }

        fun shows(module: Module): Boolean = module !in hidden

        /** True when Home shows its own player, so the mini player is not needed there. */
        val ownPlayer: Boolean get() = layout == Layout.MINIMAL

        /**
         * The tiles to show from [items], Spotify's own row of them. Liked Songs keeps the place it
         * has there, or takes the last tile when that place is not shown, and comes first when the
         * row does not hold it.
         */
        fun pinned(items: List<HomeItem>): List<HomeItem> {
            val others = items.filter { it != HomeItem.LikedSongs }
            if (!liked) return others.take(tiles)
            val shown = others.take(tiles - 1).toMutableList()
            shown.add(items.indexOf(HomeItem.LikedSongs).coerceIn(0, shown.size), HomeItem.LikedSongs)
            return shown
        }

        /** The arrangement as text, for the Customize editor's Undo and Cancel. */
        fun encode(): String = listOf(
            layout.id,
            order.joinToString(",") { it.id },
            hidden.joinToString(",") { it.id },
            tiles.toString(),
            if (liked) "liked" else "",
        ).joinToString("|")
    }

    /** A ready-made arrangement. */
    data class Preset(val name: String, val arrangement: Arrangement)

    /** The order of a new install: New releases comes right after Spotify's first row. */
    val DEFAULT_ORDER = listOf(
        Module.GREETING, Module.SHORTCUTS, Module.SPOTIFY_TOP, Module.NEW_RELEASES, Module.SPOTIFY,
        Module.EXTENSIONS, Module.ORPHEON, Module.NOW_PLAYING,
    )

    val DEFAULT = Arrangement(Layout.FEED, DEFAULT_ORDER, setOf(Module.NOW_PLAYING), 8)

    /** Tile counts offered for the pinned playlists (rows of two). */
    val TILE_COUNTS = intArrayOf(2, 4, 6, 8)

    val PRESETS = listOf(
        Preset("Spotishit", DEFAULT),
        Preset(
            "Minimal",
            Arrangement(Layout.MINIMAL, DEFAULT_ORDER, setOf(Module.NOW_PLAYING), 8),
        ),
        Preset(
            "Listener",
            Arrangement(
                Layout.FEED,
                listOf(
                    Module.GREETING, Module.NOW_PLAYING, Module.SHORTCUTS, Module.SPOTIFY_TOP, Module.SPOTIFY,
                    Module.NEW_RELEASES, Module.EXTENSIONS, Module.ORPHEON,
                ),
                emptySet(),
                8,
            ),
        ),
        Preset(
            "Discover",
            Arrangement(
                Layout.FEED,
                listOf(
                    Module.NEW_RELEASES, Module.SPOTIFY_TOP, Module.SPOTIFY, Module.SHORTCUTS, Module.EXTENSIONS,
                    Module.ORPHEON, Module.GREETING, Module.NOW_PLAYING,
                ),
                setOf(Module.GREETING, Module.NOW_PLAYING),
                4,
            ),
        ),
        Preset(
            "Clean",
            Arrangement(
                Layout.FEED,
                DEFAULT_ORDER,
                setOf(Module.GREETING, Module.NOW_PLAYING, Module.NEW_RELEASES, Module.EXTENSIONS, Module.ORPHEON),
                8,
            ),
        ),
    )

    private const val PREFS = "spotishit_home_layout"
    private const val KEY_ORDER = "modules"
    private const val KEY_HIDDEN = "modules_hidden"
    private const val KEY_LAYOUT = "layout"
    private const val KEY_GREETING = "greeting"
    private const val KEY_GRID = "grid"
    private const val KEY_GRID_SIZE = "grid_size"
    private const val KEY_GRID_LIKED = "grid_liked"

    private val flow = MutableStateFlow(DEFAULT)

    /** The current arrangement. Read [init] first; it follows every change to the preferences. */
    val state: StateFlow<Arrangement> = flow.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    // Kept as a field: SharedPreferences holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> flow.value = read(p) }

    /** Loads the stored arrangement once and follows later changes. Safe to call repeatedly. */
    @JvmStatic
    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            flow.value = read(p)
            p.registerOnSharedPreferenceChangeListener(listener)
            prefs = p
        }
    }

    /** Stores [arrangement]; Home follows at once. */
    @JvmStatic
    fun save(context: Context, arrangement: Arrangement) {
        init(context)
        val p = prefs ?: return
        val hidden = arrangement.hidden
        p.edit()
            .putString(KEY_LAYOUT, arrangement.layout.id)
            .putString(KEY_ORDER, JSONArray(arrangement.order.map { it.id }).toString())
            .putString(KEY_HIDDEN, JSONArray(hidden.filter { it != Module.GREETING && it != Module.SHORTCUTS }.map { it.id }).toString())
            .putBoolean(KEY_GREETING, Module.GREETING !in hidden)
            .putBoolean(KEY_GRID, Module.SHORTCUTS !in hidden)
            .putInt(KEY_GRID_SIZE, arrangement.tiles.coerceIn(2, 8))
            .putBoolean(KEY_GRID_LIKED, arrangement.liked)
            .apply()
        flow.value = arrangement
        com.music.spotui.stream.HomeLayout.changed()
    }

    /** Changes the current arrangement with [change] and stores the result. */
    @JvmStatic
    fun update(context: Context, change: (Arrangement) -> Arrangement) {
        init(context)
        save(context, change(flow.value))
    }

    /** Restores an arrangement made by [Arrangement.encode]; text that does not parse is ignored. */
    @JvmStatic
    fun restore(context: Context, encoded: String) {
        decode(encoded)?.let { save(context, it) }
    }

    internal fun read(p: SharedPreferences): Arrangement {
        val saved = readIds(p.getString(KEY_ORDER, null))
        val order = normalise(saved)
        val hidden = splitSpotify(saved, readIds(p.getString(KEY_HIDDEN, null))).toMutableSet()
        if (p.getString(KEY_HIDDEN, null) == null) hidden += Module.NOW_PLAYING
        hidden -= Module.GREETING
        hidden -= Module.SHORTCUTS
        if (!p.getBoolean(KEY_GREETING, true)) hidden += Module.GREETING
        if (!p.getBoolean(KEY_GRID, true)) hidden += Module.SHORTCUTS
        val layout = Layout.entries.firstOrNull { it.id == p.getString(KEY_LAYOUT, null) } ?: Layout.FEED
        return Arrangement(layout, order, hidden, p.getInt(KEY_GRID_SIZE, 8).coerceIn(2, 8), p.getBoolean(KEY_GRID_LIKED, true))
    }

    internal fun decode(encoded: String): Arrangement? = runCatching {
        val parts = encoded.split('|')
        // Text written before Liked Songs could be hidden has no fifth part.
        if (parts.size !in 4..5) return null
        val layout = Layout.entries.firstOrNull { it.id == parts[0] } ?: return null
        val saved = parts[1].split(',').mapNotNull(Module::of)
        val order = normalise(saved)
        val hidden = splitSpotify(saved, parts[2].split(',').mapNotNull(Module::of)).toSet()
        Arrangement(layout, order, hidden, parts[3].toInt().coerceIn(2, 8), liked = parts.getOrNull(4) != "")
    }.getOrNull()

    /**
     * The hidden blocks of an arrangement saved before Spotify's rows were split in two: hiding
     * the old single Spotify block hides its first row too.
     */
    private fun splitSpotify(saved: List<Module>, hidden: List<Module>): List<Module> =
        if (Module.SPOTIFY in hidden && saved.isNotEmpty() && Module.SPOTIFY_TOP !in saved) hidden + Module.SPOTIFY_TOP else hidden

    /** [saved] without repeats, with any block it lacks put back at its default place. */
    internal fun normalise(saved: List<Module>): List<Module> {
        val out = saved.distinct().toMutableList()
        // An order saved before Spotify's first row was its own block: the row stays where the
        // Spotify rows were, and a New releases block that came just before them moves under it.
        if (Module.SPOTIFY_TOP !in out && Module.SPOTIFY in out) {
            val spotify = out.indexOf(Module.SPOTIFY)
            val at = if (spotify > 0 && out[spotify - 1] == Module.NEW_RELEASES) spotify - 1 else spotify
            out.add(at, Module.SPOTIFY_TOP)
        }
        for ((index, module) in DEFAULT_ORDER.withIndex()) {
            if (module in out) continue
            // A block added in a later version goes after the block it follows by default.
            val before = DEFAULT_ORDER.take(index).lastOrNull { it in out }
            out.add(if (before == null) 0 else out.indexOf(before) + 1, module)
        }
        return out
    }

    private fun readIds(text: String?): List<Module> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(text)
            (0 until array.length()).mapNotNull { Module.of(array.optString(it)) }
        }.getOrDefault(emptyList())
    }
}
