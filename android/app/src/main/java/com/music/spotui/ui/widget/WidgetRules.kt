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

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Playback state that the widgets draw, as reported by PlaybackService.
 *
 * [art] is the cover URL of the current track, empty when there is none. [hasPrevious] is
 * false at the start of the queue, where the previous button is dimmed. [repeat] is the name of
 * the track repeat mode (OFF, ONCE or ON) and [next] lists the next songs in the queue.
 */
internal data class WidgetSnapshot(
    val title: String,
    val artist: String,
    val playing: Boolean,
    val hasPrevious: Boolean,
    val art: String,
    val trackId: String = "",
    val songId: Int = -1,
    val liked: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: String = "OFF",
    val preparing: Boolean = false,
    val next: List<WidgetShortcut> = emptyList(),
)

/**
 * One tile of the library shortcut grid: a playlist, album or artist, or the Liked Songs tile.
 *
 * [recent] is the time the Library last opened the item, or 0 when it never did. [pinned] marks
 * the rows that the Library keeps at the top of its list.
 */
internal data class WidgetShortcut(
    val id: String,
    val kind: String,
    val name: String,
    val cover: String,
    val artist: String = "",
    val recent: Long = 0L,
    val pinned: Boolean = false,
)

/**
 * Colour, contrast, shortcut-order and tile-count rules shared by both widgets. Every function
 * here is pure, so the rules are covered by plain JVM unit tests.
 */
internal object WidgetRules {
    /** Id the Library uses for the Liked Songs row. */
    const val LIKED_ID = "liked-songs"

    /** Id the Library uses for the offline downloads row, which the widget does not show. */
    const val DOWNLOADED_ID = "downloaded-offline"

    /** Id the Library uses for the Cached row, which the widget does not show either. */
    const val CACHED_ID = "cached-offline"

    /** Name of the Liked Songs tile, before translation. */
    const val LIKED_NAME = "Liked Songs"

    /** Number of tiles in one row of the shortcut grid. */
    const val TILES_PER_ROW = 4

    /** Height in dp from which the grid shows a second row of tiles. */
    const val TWO_ROW_MIN_HEIGHT_DP = 180

    /** Upper bound on the shortcuts kept in the widget store. */
    const val MAX_STORED = 24

    /** Tint ends for a track with no usable artwork. */
    val DEFAULT_TOP = 0xff303034.toInt()
    val DEFAULT_BOTTOM = 0xff18181b.toInt()

    /** Opaque black and white, the two text colours the widgets choose from. */
    val BLACK = 0xff000000.toInt()
    val WHITE = 0xffffffff.toInt()

    /**
     * Corner radius of the widget background in dp. It is a fixed value for both widgets, so a large
     * widget keeps the compact widget's corners instead of turning into a pill or an oval.
     */
    const val BACKGROUND_CORNER_DP = 26f

    /** Corner radius of a shortcut tile in dp, as a fraction of the 44 dp cover it is drawn for. */
    const val TILE_CORNER_DP = 8f
    const val TILE_COVER_DP = 44f

    private const val CORNER_FACTOR = 0.2f
    private const val MIN_CORNER_SCALE = 0.3f
    private const val MAX_CORNER_SCALE = 2.4f

    /**
     * Chooses the two ends of the widget tint. The dark vibrant swatch is preferred for the top
     * and the muted swatch for the bottom, the same pair the Now Playing ambience starts from.
     * A missing swatch takes the value of the other one, and with neither the default dark is used.
     */
    fun ambience(darkVibrant: Int?, muted: Int?): Pair<Int, Int> =
        (darkVibrant ?: muted ?: DEFAULT_TOP) to (muted ?: darkVibrant ?: DEFAULT_BOTTOM)

    /**
     * Returns black or white text, whichever keeps the higher contrast with the weaker end of the
     * tint, so the text stays readable across the whole gradient.
     */
    fun foreground(top: Int, bottom: Int): Int {
        val onBlack = min(contrast(top, BLACK), contrast(bottom, BLACK))
        val onWhite = min(contrast(top, WHITE), contrast(bottom, WHITE))
        return if (onBlack >= onWhite) BLACK else WHITE
    }

    /** WCAG contrast ratio between two colours, from 1 (identical) to 21 (black on white). */
    fun contrast(a: Int, b: Int): Double {
        val first = luminance(a)
        val second = luminance(b)
        return (max(first, second) + 0.05) / (min(first, second) + 0.05)
    }

    /** WCAG relative luminance of the red, green and blue channels. Alpha is ignored. */
    fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = ((color shr shift) and 0xff) / 255.0
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** Returns [color] with its alpha channel replaced by [alpha] (0 to 255). */
    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00ffffff) or (alpha shl 24)

        /**
     * Corner radius in pixels for a surface whose shorter side is [size] pixels. [scale] is the
     * corner roundness of the selected Look (1 for Classic); it is clamped to the Look's range.
     * This is used for the artwork; the background and the tile corners are fixed values below.
     */
    fun cornerRadius(size: Float, scale: Float): Float
        = (size * CORNER_FACTOR * scale.coerceIn(MIN_CORNER_SCALE, MAX_CORNER_SCALE)).coerceAtMost(size / 2f)

    /**
     * Corner radius in pixels of the background bitmap. The bitmap is stretched to the widget, so the
     * radius is derived from the widget height in dp: [BACKGROUND_CORNER_DP] dp on screen at any size
     * and density. It is capped at half of the shorter bitmap side.
     */
    fun backgroundCornerPx(widthPx: Int, heightPx: Int, heightDp: Int): Float {
        val radius = heightPx * (BACKGROUND_CORNER_DP / heightDp.coerceAtLeast(1))
        return radius.coerceAtMost(min(widthPx, heightPx) / 2f)
    }

    /**
     * Corner radius of a tile cover as a fraction of the cover bitmap. The bitmap and the view are
     * square and the same size on screen, so the fraction keeps [TILE_CORNER_DP] dp at every density.
     */
    fun tileCornerFraction(): Float = TILE_CORNER_DP / TILE_COVER_DP


    /** Number of tiles to draw: one row of [TILES_PER_ROW], or two rows when the widget is tall enough. */
    fun tileCount(heightDp: Int): Int =
        if (heightDp >= TWO_ROW_MIN_HEIGHT_DP) TILES_PER_ROW * 2 else TILES_PER_ROW

    /** True for the rows the Library keeps pinned to its top. */
    fun isPinnedRow(id: String, name: String): Boolean =
        id == LIKED_ID || id == DOWNLOADED_ID || id == CACHED_ID || name == "DJ" || name == "Listening history"

    /** The Liked Songs tile, which is always the first tile. */
    fun likedSongs(): WidgetShortcut = WidgetShortcut(LIKED_ID, WidgetLinks.KIND_LIKED, LIKED_NAME, "")

    /**
     * Orders Library shortcuts for storage: pinned rows first, then the most recently opened. The
     * Liked Songs and downloads rows are left out (Liked Songs is always added by [tiles]), repeated
     * items are dropped and the list is limited to [MAX_STORED].
     */
    fun sortedShortcuts(items: List<WidgetShortcut>): List<WidgetShortcut> =
        items
            .filter { it.id != LIKED_ID && it.id != DOWNLOADED_ID && it.id != CACHED_ID }
            .distinctBy { Triple(it.kind, it.id, it.name) }
            .sortedWith(compareByDescending<WidgetShortcut> { it.pinned }.thenByDescending { it.recent })
            .take(MAX_STORED)

    /** The tiles to draw: Liked Songs first, then the stored shortcuts, cut to [count]. */
    fun tiles(stored: List<WidgetShortcut>, count: Int): List<WidgetShortcut> =
        (listOf(likedSongs()) + stored).take(count)
}

/**
 * The widget's up-next rows. Each row's id names its absolute queue row and its song
 * ("row:songId"), so a song queued twice is told apart and a jump plays the occurrence that was
 * shown. Used by the playback service and by the widget's own refresh.
 */
internal object WidgetUpNext {

    /** The rows shown after [index] in a widget. */
    const val ROWS = 6

    /** Up to [ROWS] rows after [index] of [queue]; only those rows are read, not the rest of the queue. */
    fun rows(queue: List<com.music.spotui.data.entity.SongsModel>, index: Int): List<WidgetShortcut> {
        val from = (index + 1).coerceIn(0, queue.size)
        val to = (from + ROWS).coerceAtMost(queue.size)
        return queue.subList(from, to).mapIndexed { offset, song ->
            WidgetShortcut(key(from + offset, song.id), WidgetLinks.KIND_TRACK, song.title, song.coverUri, song.singer)
        }
    }

    /** The id of the row [row] holding the song with id [songId]. */
    fun key(row: Int, songId: Int): String = "$row:$songId"

    /**
     * The row of [queue] that [key] names while that row still holds the song, else the first row
     * after [currentIndex] holding it, else its first row anywhere, or -1. A key without a row (a
     * plain song id from an older widget) is looked up the same way.
     */
    fun resolve(queue: List<com.music.spotui.data.entity.SongsModel>, key: String, currentIndex: Int): Int {
        val split = key.indexOf(':')
        val row = if (split > 0) key.substring(0, split).toIntOrNull() ?: -1 else -1
        val songId = (if (split > 0) key.substring(split + 1) else key).toIntOrNull() ?: return -1
        if (row in queue.indices && queue[row].id == songId) return row
        val after = (currentIndex + 1 until queue.size).firstOrNull { queue[it].id == songId }
        return after ?: queue.indexOfFirst { it.id == songId }
    }
}
