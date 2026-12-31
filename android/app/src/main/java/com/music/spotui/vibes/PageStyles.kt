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

package com.music.spotui.vibes

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.data.preferences.isLibraryGridView
import com.music.spotui.data.preferences.setLibraryGridView
import org.json.JSONObject

/** How a playlist, album or artist is shown in the list view of Your Library. */
enum class LibraryRows(val label: String) {
    PLAIN("Classic"), COMPACT("Compact"), LARGE("Large"), CARDS("Cards"), COLOUR("Cover colours"), OUTLINE("Outline"),
}

/** The shape covers are cut to. [SOFT] follows the corner setting of the whole app. */
enum class CoverShape(val label: String) {
    SOFT("Soft"), SQUARE("Square"), CIRCLE("Circle"), SQUIRCLE("Squircle"), LEAF("Leaf"), HEXAGON("Hexagon"), FLOWER("Flower"),
}

/** How the "Your Library" heading is drawn. */
enum class LibraryTitle(val label: String) {
    CLASSIC("Classic"), LARGE("Large"), GRADIENT("Gradient"), GLOW("Glow"), OUTLINE("Outline"), SMALL("Small"),
}

/** The look of the filter chips of Your Library. */
enum class LibraryChips(val label: String) { CLASSIC("Classic"), GLASS("Glass"), OUTLINE("Outline"), TEXT("Text") }

/** What is behind Your Library. [COVERS] shows the first cover, blurred. */
enum class LibraryBackdrop(val label: String) { GLOW("Glow"), COVERS("Cover blur"), COLOUR("Cover colour"), PLAIN("Plain") }

/** How the entries of Your Library come in when the page opens. */
enum class LibraryEnter(val label: String) { OFF("Off"), RISE("Rise"), POP("Pop"), SLIDE("Slide"), FLIP("Flip") }

/** What is behind Now Playing. */
enum class PlayerBackdrop(val label: String) {
    LIVING("Living"), BLUR("Cover blur"), GRADIENT("Gradient"), SPOTLIGHT("Spotlight"), DUOTONE("Two colours"), PLAIN("Plain"),
}

/** The size of the cover on Now Playing. */
enum class CoverSize(val label: String, val scale: Float) { SMALL("Small", 0.76f), NORMAL("Normal", 1f), LARGE("Large", 1.09f) }

/** The size of the song title on Now Playing. */
enum class TitleSize(val label: String, val scale: Float) { NORMAL("Normal", 1f), LARGE("Large", 1.25f), HUGE("Huge", 1.55f) }

/** How the pinned playlists at the top of Home are drawn. */
enum class ShortcutStyle(val label: String) { TILES("Tiles"), PILLS("Pills"), OUTLINE("Outline"), PLAIN("Plain") }

/** How wide the cards in the rows of Home are, their margins included. */
enum class CardSize(val label: String, val width: Dp) {
    SMALL("Small", 118.dp), NORMAL("Normal", 150.dp), LARGE("Large", 192.dp);

    /** The side of the square cover between the margins of 6 dp. */
    val cover: Dp get() = width - 12.dp
}

/** The choices for Home, Your Library and Now Playing that are neither colours, bars nor effects. */
data class PageStyle(
    val shortcuts: ShortcutStyle = ShortcutStyle.TILES,
    val homeCovers: CoverShape = CoverShape.SOFT,
    val homeCards: CardSize = CardSize.NORMAL,
    val rows: LibraryRows = LibraryRows.PLAIN,
    /** Covers in one line of the grid view. */
    val columns: Int = 3,
    /** Whether names are shown under the covers of the grid view. */
    val names: Boolean = true,
    /** Whether the line under a name (Playlist · 12 songs) is shown. */
    val details: Boolean = true,
    /** Whether pinned entries are shown as a shelf of large covers. */
    val shelf: Boolean = false,
    val libraryCovers: CoverShape = CoverShape.SOFT,
    val libraryTitle: LibraryTitle = LibraryTitle.CLASSIC,
    val libraryChips: LibraryChips = LibraryChips.CLASSIC,
    val libraryBackdrop: LibraryBackdrop = LibraryBackdrop.GLOW,
    val enter: LibraryEnter = LibraryEnter.OFF,
    val playerBackdrop: PlayerBackdrop = PlayerBackdrop.LIVING,
    val playerCover: CoverShape = CoverShape.SOFT,
    val coverSize: CoverSize = CoverSize.NORMAL,
    val coverShadow: Boolean = false,
    val titleCentred: Boolean = false,
    val titleSize: TitleSize = TitleSize.NORMAL,
) : java.io.Serializable {
    /** The choices as text, for storing and for the editor's Undo. Choices left at their standard value are not written. */
    fun encode(): String {
        val standard = PageStyle()
        val o = JSONObject()
        fun put(key: String, value: Any, usual: Any) {
            if (value != usual) o.put(key, if (value is Enum<*>) value.name else value)
        }
        put("shortcuts", shortcuts, standard.shortcuts)
        put("home_covers", homeCovers, standard.homeCovers)
        put("home_cards", homeCards, standard.homeCards)
        put("rows", rows, standard.rows)
        put("columns", columns, standard.columns)
        put("names", names, standard.names)
        put("details", details, standard.details)
        put("shelf", shelf, standard.shelf)
        put("library_covers", libraryCovers, standard.libraryCovers)
        put("library_title", libraryTitle, standard.libraryTitle)
        put("library_chips", libraryChips, standard.libraryChips)
        put("library_backdrop", libraryBackdrop, standard.libraryBackdrop)
        put("enter", enter, standard.enter)
        put("player_backdrop", playerBackdrop, standard.playerBackdrop)
        put("player_cover", playerCover, standard.playerCover)
        put("cover_size", coverSize, standard.coverSize)
        put("cover_shadow", coverShadow, standard.coverShadow)
        put("title_centred", titleCentred, standard.titleCentred)
        put("title_size", titleSize, standard.titleSize)
        return if (o.length() == 0) "" else o.toString()
    }

    companion object {
        /** Numbers of covers in a line that the grid view offers. */
        val COLUMNS = 2..5

        /** Reads what [encode] wrote. Anything missing or unknown keeps its standard value. */
        fun decode(text: String?): PageStyle {
            val standard = PageStyle()
            if (text.isNullOrBlank()) return standard
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return standard
            fun <T : Enum<T>> choice(key: String, all: List<T>, usual: T): T = all.firstOrNull { it.name == o.optString(key) } ?: usual
            return PageStyle(
                shortcuts = choice("shortcuts", ShortcutStyle.entries, standard.shortcuts),
                homeCovers = choice("home_covers", CoverShape.entries, standard.homeCovers),
                homeCards = choice("home_cards", CardSize.entries, standard.homeCards),
                rows = choice("rows", LibraryRows.entries, standard.rows),
                columns = o.optInt("columns", standard.columns).coerceIn(COLUMNS),
                names = o.optBoolean("names", standard.names),
                details = o.optBoolean("details", standard.details),
                shelf = o.optBoolean("shelf", standard.shelf),
                libraryCovers = choice("library_covers", CoverShape.entries, standard.libraryCovers),
                libraryTitle = choice("library_title", LibraryTitle.entries, standard.libraryTitle),
                libraryChips = choice("library_chips", LibraryChips.entries, standard.libraryChips),
                libraryBackdrop = choice("library_backdrop", LibraryBackdrop.entries, standard.libraryBackdrop),
                enter = choice("enter", LibraryEnter.entries, standard.enter),
                playerBackdrop = choice("player_backdrop", PlayerBackdrop.entries, standard.playerBackdrop),
                playerCover = choice("player_cover", CoverShape.entries, standard.playerCover),
                coverSize = choice("cover_size", CoverSize.entries, standard.coverSize),
                coverShadow = o.optBoolean("cover_shadow", standard.coverShadow),
                titleCentred = o.optBoolean("title_centred", standard.titleCentred),
                titleSize = choice("title_size", TitleSize.entries, standard.titleSize),
            )
        }
    }
}

/** Stores the [PageStyle] (preferences `spotishit_pages`) and shows it to the screens as Compose state. */
object PageStyles {
    private const val PREFS = "spotishit_pages"
    private const val KEY = "style"

    private var state by mutableStateOf(PageStyle())
    private var gridState by mutableStateOf(false)
    private var loaded = false

    /** The choices in use. */
    val current: PageStyle get() = state

    /** True while Your Library shows covers in a grid instead of a list, as its own button sets it. */
    val grid: Boolean get() = gridState

    /** Reads the stored choices once per process. */
    @JvmStatic
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        state = PageStyle.decode(prefs(context).getString(KEY, null))
        gridState = isLibraryGridView(context)
    }

    /** Reads the stored choices again after a backup replaced them. */
    @JvmStatic
    fun restored(context: Context) {
        loaded = false
        load(context)
    }

    /** Shows Your Library as a grid or as a list. */
    fun setGrid(context: Context, on: Boolean) {
        setLibraryGridView(context, on)
        gridState = on
    }

    /** Stores [next] and shows it at once. */
    fun save(context: Context, next: PageStyle) {
        load(context)
        val value = next.copy(columns = next.columns.coerceIn(PageStyle.COLUMNS))
        prefs(context).edit().putString(KEY, value.encode()).apply()
        state = value
    }

    /** Changes one or more choices. */
    fun edit(context: Context, change: (PageStyle) -> PageStyle) {
        load(context)
        save(context, change(state))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
