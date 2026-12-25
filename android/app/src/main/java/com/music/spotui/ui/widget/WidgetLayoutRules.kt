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

/** The three widgets Spotishit offers in the launcher's widget list. */
internal enum class WidgetKind {
    /** The resizable player (CompactWidget). */
    PLAYER,

    /** The player with the DJ and suggestions (LibraryWidget). */
    FOR_YOU,

    /** Full-bleed artwork with controls on top (CoverWidget). */
    COVER,
}

/** The layout files a widget can be drawn with. Each one is fluid within its size range. */
internal enum class WidgetLayout {
    STRIP,
    CARD,
    FULL,

    /** The tall player for a song without synced lyrics: the large cover beside the track. */
    FULL_ART,
    COVER_SMALL,
    COVER,
    FOR_YOU,

    /** The player while the AI DJ talks, two rows high: the DJ ring beside what it says. */
    DJ,

    /** The player while the AI DJ talks, taller or narrow: the DJ ring above what it says. */
    DJ_TALL,
}

/** Which buttons a one-row player has room for, left to right after the title. */
internal data class StripButtons(
    val like: Boolean,
    val previous: Boolean,
    val next: Boolean,
    val app: Boolean,
)

/**
 * What the two- and three-row players have room for: the artwork beside the text, the shuffle and
 * repeat buttons, and the AI DJ ring beside the title.
 */
internal data class ControlsPlan(
    val art: Boolean,
    val modes: Boolean,
    val dj: Boolean,
)

/**
 * How the For you widget fills its height: whether the header and the current track are shown,
 * how many rows of jump-back-in pills fit, and how many cover rows follow with how many covers
 * each.
 */
internal data class ForYouPlan(
    val header: Boolean,
    val nowPlaying: Boolean,
    val pillRows: Int,
    val coverRows: Int,
    val coversPerRow: Int,
)

/**
 * Size rules for every widget. All values are in dp. The functions are pure so they are covered
 * by JVM unit tests; the cut-off points match the fixed sizes in the layout files.
 */
internal object WidgetLayoutRules {
    /**
     * Below this height the player is one row (the strip). Launchers report the size the widget is
     * laid out at (One UI then scales the finished widget down on screen, which changes nothing
     * here): about 98 dp for one row and 217 dp for two on One UI.
     */
    const val STRIP_MAX_HEIGHT = 150

    /** Below this height, and at least [STRIP_MAX_HEIGHT], the player is the card; from it, the tall player. */
    const val CARD_MAX_HEIGHT = 290

    /** The card shows the small label above the title from this height when the song has no lyrics. */
    const val CARD_EYEBROW_HEIGHT = 190

    /** The cover widget shows the lyrics line from this height. */
    const val COVER_LYRIC_HEIGHT = 240

    /** Below this width a player taller than a strip uses the small cover layout. */
    const val NARROW_WIDTH = 200

    /** The narrowest widget (dp) that still gets the full cover layout when it is tall. */
    const val NARROW_TALL_MIN_WIDTH = 120

    /**
     * A narrow widget at least [COVER_LYRIC_HEIGHT] high has room for the lyrics line, the
     * transport and the progress bar, so it uses the full cover layout instead of the small one.
     */
    private fun narrowTall(widthDp: Int, heightDp: Int): Boolean =
        widthDp >= NARROW_TALL_MIN_WIDTH && heightDp >= COVER_LYRIC_HEIGHT

    /** Below this size in either direction the cover widget uses its small layout. */
    const val COVER_SMALL_SIDE = 165

    /** Height of one list row in the full player layout, with its padding. */
    const val LIST_ROW = 46

    /** Height the tall layout uses besides its lyrics and list: padding, header, margins, progress and buttons. */
    private const val FULL_FIXED = 14 + 8 + 50 + 12 + 6 + 18 + 4 + 56

    /** The lyrics or the large cover of the tall layout keep at least this height before list rows are added. */
    const val MIN_HERO = 150

    /** Height of the list label in the tall layout. */
    private const val LIST_LABEL = 22

    /** Most rows the full layout and the For you pills have room for in their layout files. */
    const val MAX_LIST_ROWS = 6
    const val MAX_PILL_ROWS = 3
    const val MAX_COVER_ROWS = 2
    const val MAX_COVERS = 6

    /** Smallest and largest cover width in a For you row, so the covers stay recognisable. */
    private const val MIN_COVER = 64
    private const val MAX_COVER = 104

    /** The layout for a widget of [kind] at [widthDp] by [heightDp]. */
    fun layout(kind: WidgetKind, widthDp: Int, heightDp: Int): WidgetLayout = when (kind) {
        WidgetKind.FOR_YOU -> if (heightDp < STRIP_MAX_HEIGHT) WidgetLayout.STRIP else WidgetLayout.FOR_YOU
        WidgetKind.COVER -> when {
            narrowTall(widthDp, heightDp) -> WidgetLayout.COVER
            widthDp < COVER_SMALL_SIDE || heightDp < COVER_SMALL_SIDE -> WidgetLayout.COVER_SMALL
            else -> WidgetLayout.COVER
        }
        WidgetKind.PLAYER -> when {
            heightDp < STRIP_MAX_HEIGHT -> WidgetLayout.STRIP
            widthDp < NARROW_WIDTH -> if (narrowTall(widthDp, heightDp)) WidgetLayout.COVER else WidgetLayout.COVER_SMALL
            heightDp < CARD_MAX_HEIGHT -> WidgetLayout.CARD
            else -> WidgetLayout.FULL
        }
    }

    /**
     * The player layout while the AI DJ talks, for a widget of [widthDp] by [heightDp]; null for the
     * strip, which shows the talk in its own layout.
     */
    fun talk(widthDp: Int, heightDp: Int): WidgetLayout? = when {
        heightDp < STRIP_MAX_HEIGHT -> null
        heightDp < CARD_MAX_HEIGHT && widthDp >= NARROW_WIDTH -> WidgetLayout.DJ
        else -> WidgetLayout.DJ_TALL
    }

    /** The strip's cover size in dp for a widget [heightDp] high. */
    fun stripArt(heightDp: Int): Int = (heightDp - 12).coerceIn(24, 72)

    /**
     * The strip's buttons for [widthDp]. The title keeps at least 90 dp; the play button is always
     * shown, then next, previous, like and the app button as the width allows. The AI DJ ring sits
     * on the cover and needs no room of its own.
     */
    fun stripButtons(widthDp: Int, likeWanted: Boolean, appWanted: Boolean, heightDp: Int = 98): StripButtons {
        // Paddings, the cover and its margin, the play button and 90 dp for the title.
        var room = widthDp - 13 - stripArt(heightDp) - 13 - 44 - 90
        fun take(size: Int, wanted: Boolean = true): Boolean {
            if (!wanted || room < size) return false
            room -= size
            return true
        }
        val next = take(38)
        val previous = take(38)
        val like = take(36, likeWanted)
        val app = take(28, appWanted)
        return StripButtons(like = like, previous = previous, next = next, app = app)
    }

    /** Width in dp left for the strip's title and lyrics with [buttons] shown. */
    fun stripText(widthDp: Int, heightDp: Int, buttons: StripButtons): Int {
        var used = 13 + stripArt(heightDp) + 13 + 44
        if (buttons.next) used += 38
        if (buttons.previous) used += 38
        if (buttons.like) used += 36
        if (buttons.app) used += 28
        return (widthDp - used).coerceAtLeast(40)
    }

    /**
     * The card's plan at [widthDp] by [heightDp]. The square artwork (see [cardArt]) is left out
     * when the text column would get narrower than 150 dp. Shuffle and repeat need 200 dp of
     * column; the DJ ring beside the title needs 160 dp.
     */
    fun card(widthDp: Int, heightDp: Int, modesWanted: Boolean, djWanted: Boolean): ControlsPlan {
        val art = cardArt(widthDp, heightDp)
        var column = widthDp - 22 - 12 - art
        val showArt = column >= 150
        if (!showArt) column = widthDp - 22
        return ControlsPlan(art = showArt, modes = modesWanted && column >= 200, dj = djWanted && column >= 160)
    }

    /**
     * The card's artwork size: its full inner height, at most 40 % of the width, so a wide card
     * shows a large cover and a narrow one keeps room for the title.
     */
    fun cardArt(widthDp: Int, heightDp: Int): Int =
        minOf((heightDp - 19).coerceAtLeast(0), (widthDp * 40) / 100)

    /**
     * The tall player's plan: its button row spans the widget's inner width, so shuffle and repeat
     * fit from 230 dp; the DJ ring sits in the header.
     */
    fun full(widthDp: Int, modesWanted: Boolean, djWanted: Boolean): ControlsPlan {
        val column = widthDp - 30
        return ControlsPlan(art = true, modes = modesWanted && column >= 200, dj = djWanted && column >= 170)
    }

    /** The cover widget shows the progress row from this height and like and shuffle from this width. */
    const val COVER_PROGRESS_HEIGHT = 210
    const val COVER_EXTRAS_WIDTH = 220

    /**
     * Number of list rows the tall layout has room for at [heightDp] while its lyrics or large cover
     * keep [MIN_HERO] dp.
     */
    fun listRows(heightDp: Int): Int {
        val free = heightDp - FULL_FIXED - MIN_HERO - LIST_LABEL
        if (free < LIST_ROW) return 0
        return (free / LIST_ROW).coerceAtMost(MAX_LIST_ROWS)
    }

    /** The tall player puts the cover beside the track (see [WidgetLayout.FULL_ART]) from this width. */
    const val FULL_ART_MIN_WIDTH = 280

    /** The full layout's header shows the small cover beside the title from this width (dp). */
    const val FULL_HEADER_ART_WIDTH = 296

    /** The full layout's header shows the like button from this width (dp). */
    const val FULL_HEADER_LIKE_WIDTH = 230

    /** Height of the space above the progress and buttons in [WidgetLayout.FULL_ART] with [rows] list rows. */
    private fun fullArtSpace(heightDp: Int, rows: Int): Int {
        val list = if (rows > 0) LIST_LABEL + rows * LIST_ROW else 0
        return heightDp - 14 - 8 - 6 - (18 + 4) - 56 - list
    }

    /**
     * The cover size of [WidgetLayout.FULL_ART] at [widthDp] by [heightDp] with [rows] list rows:
     * the height above the progress and buttons, at most half the inner width, so the title
     * beside it keeps room.
     */
    fun fullArtCover(widthDp: Int, heightDp: Int, rows: Int): Int =
        minOf(fullArtSpace(heightDp, rows), (widthDp - 30) / 2).coerceAtLeast(48)

    /** The space above and below a cover of [coverDp] in [WidgetLayout.FULL_ART], so the text beside it matches its height. */
    fun fullArtInset(heightDp: Int, rows: Int, coverDp: Int): Int =
        ((fullArtSpace(heightDp, rows) - coverDp) / 2).coerceAtLeast(0)

    /** Number of covers in one For you row: as many as fit at [MIN_COVER] dp, at least three. */
    fun coversPerRow(widthDp: Int): Int {
        val inner = widthDp - 24
        val count = inner / (MIN_COVER + 6)
        return count.coerceIn(3, MAX_COVERS)
    }

    /** The width of one cover in a For you row, used to plan the rows and size the bitmaps. */
    fun coverSize(widthDp: Int): Int {
        val count = coversPerRow(widthDp)
        return ((widthDp - 24) / count - 6).coerceIn(MIN_COVER - 16, MAX_COVER)
    }

    /**
     * Plans the For you widget for [widthDp] by [heightDp]. The header comes first when there is
     * room, then the current track when [hasTrack], then the jump-back-in pills (when [pills] has
     * any) and the cover rows (up to [coverSections]) while they fit.
     */
    fun forYou(
        widthDp: Int,
        heightDp: Int,
        hasTrack: Boolean,
        pills: Int,
        coverSections: Int,
    ): ForYouPlan {
        var free = heightDp - 24
        val header = free >= 150
        if (header) free -= 36
        val nowPlaying = hasTrack && free >= 66
        if (nowPlaying) free -= 66
        var pillRows = 0
        if (pills > 0 && free >= 20 + 52) {
            free -= 20
            val wanted = ((pills + 1) / 2).coerceAtMost(MAX_PILL_ROWS)
            while (pillRows < wanted && free >= 52) {
                pillRows++
                free -= 52
            }
        }
        val coverRow = 10 + 21 + coverSize(widthDp) + 4 + 16
        var coverRows = 0
        while (coverRows < coverSections.coerceAtMost(MAX_COVER_ROWS) && free >= coverRow) {
            coverRows++
            free -= coverRow
        }
        return ForYouPlan(
            header = header,
            nowPlaying = nowPlaying,
            pillRows = pillRows,
            coverRows = coverRows,
            coversPerRow = coversPerRow(widthDp),
        )
    }

    /**
     * The size the widget is shown at now, from the launcher's reported range: on a portrait
     * screen the narrowest width and the tallest height, on a landscape screen the reverse. A
     * launcher that reports nothing gets [fallbackWidth] by [fallbackHeight].
     */
    fun currentSize(
        minWidth: Int,
        maxWidth: Int,
        minHeight: Int,
        maxHeight: Int,
        portrait: Boolean,
        fallbackWidth: Int,
        fallbackHeight: Int,
    ): Pair<Int, Int> {
        val width = (if (portrait) minWidth else maxWidth).takeIf { it > 0 } ?: maxOf(minWidth, maxWidth)
        val height = (if (portrait) maxHeight else minHeight).takeIf { it > 0 } ?: maxOf(minHeight, maxHeight)
        return (width.takeIf { it > 0 } ?: fallbackWidth) to (height.takeIf { it > 0 } ?: fallbackHeight)
    }

    /**
     * The text size of the times beside the progress bar, in sp. Their row has a fixed height, in
     * which digits of [TIME_MAX_DP] fit; with the phone's large text sizes they stop growing there.
     */
    fun timeSp(fontScale: Float): Float = minOf(10f, TIME_MAX_DP / fontScale)

    private const val TIME_MAX_DP = 13.5f

    /** "m:ss", or "h:mm:ss" from one hour, for a position in milliseconds. */
    fun time(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        // Built by hand: this runs on the UI thread every second while widgets show progress, and
        // String.format parses its pattern on every call.
        val out = StringBuilder(8)
        if (hours > 0) out.append(hours).append(':').append(if (minutes < 10) "0" else "")
        out.append(minutes).append(':')
        if (seconds < 10) out.append('0')
        return out.append(seconds).toString()
    }

    /** Progress on a 0..1000 scale, the range the layouts' progress bars use. */
    fun progress(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs.coerceIn(0L, durationMs) * 1000L) / durationMs).toInt()
    }

    /**
     * The greeting for the hour of the day (0 to 23), matching the Home screen: morning from 5,
     * afternoon from 12, evening from 17 and night from 22.
     */
    fun greeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Good night"
    }
}
