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
import android.os.Build
import kotlin.math.roundToInt

/**
 * How a widget looks and what it shows. Each placed widget keeps its own style, set in the widget
 * studio ([WidgetConfigureActivity]); a widget that was never styled uses the style the user picked
 * last, so a new widget starts out like the previous one.
 */
data class WidgetStyle(
    /** The Look this style started from: one of the LOOK_ constants, or [WidgetConfig.LOOK_CUSTOM]. */
    val look: Int = WidgetConfig.LOOK_SPOTISHIT,
    /** Background colours: one of the THEME_ constants in [WidgetConfig]. */
    val theme: Int = WidgetConfig.THEME_ALBUM,
    /** Background opacity in percent, 0 to 100. */
    val opacity: Int = 94,
    /** Corner roundness: one of the CORNERS_ constants. */
    val corners: Int = WidgetConfig.CORNERS_AUTO,
    /** Text size: one of the TEXT_ constants. */
    val text: Int = WidgetConfig.TEXT_DEFAULT,
    /** Colour of the play button, progress bar and lyrics; 0 takes it from the cover or the theme. */
    val accent: Int = 0,
    /** How the cover is drawn: one of the ART_ constants. */
    val art: Int = WidgetConfig.ART_ROUNDED,
    /** A soft light in the cover's colour around the artwork. */
    val glow: Boolean = false,
    /** The current line of the synced lyrics while music plays. */
    val lyrics: Boolean = true,
    /** The progress bar and the elapsed and total time. */
    val progress: Boolean = true,
    /** The heart that adds the track to Liked Songs. */
    val like: Boolean = true,
    /** The shuffle and repeat buttons on the larger players. */
    val modes: Boolean = true,
    /**
     * The small button that opens the app. Off by default; stored as "appButton" so the old "app"
     * value, which defaulted to on, no longer applies.
     */
    val app: Boolean = false,
    /** The list of the next tracks on the tallest player. */
    val upNext: Boolean = true,
    /** When nothing plays: the last track with a resume button. */
    val resume: Boolean = true,
    /** When nothing plays: playlists and albums to jump back into. */
    val jump: Boolean = true,
    /** Songs picked for this time of day from the listening history on the device. */
    val picks: Boolean = true,
    /** The account's Made For You mixes from the Home feed. */
    val madeForYou: Boolean = true,
    /** Liked Songs and the pinned and recent Library items. */
    val library: Boolean = false,
    /** The DJ button. */
    val dj: Boolean = true,
    /** True: tapping a suggestion plays it. False: it opens in the app. */
    val tilePlays: Boolean = true,
) {
    /** This style for a song that [savable] says can be in Liked Songs; another song has no heart, as in the app. */
    fun forSong(savable: Boolean): WidgetStyle = if (savable) this else copy(like = false)
}

/**
 * Stores [WidgetStyle] values. The defaults are kept under plain keys; a widget with its own
 * style keeps a full copy under keys that start with "w<id>.", and a flag "w<id>.custom".
 */
object WidgetConfig {
    const val THEME_ALBUM = 0
    const val THEME_ARTWORK = 1
    const val THEME_APP = 2
    const val THEME_SYSTEM = 3
    const val THEME_DARK = 4
    const val THEME_BLACK = 5
    const val THEME_LIGHT = 6
    const val THEME_CLEAR = 7

    const val ART_ROUNDED = 0
    const val ART_CIRCLE = 1
    const val ART_SQUARE = 2
    const val ART_VINYL = 3

    const val LOOK_CUSTOM = -1
    const val LOOK_SPOTISHIT = 0
    const val LOOK_GLASS = 1
    const val LOOK_VINYL = 2
    const val LOOK_POSTER = 3
    const val LOOK_MIDNIGHT = 4
    const val LOOK_NEON = 5
    const val LOOK_YOU = 6
    const val LOOK_PAPER = 7

    /** Spotishit red, the colour of the DJ. */
    const val RED = 0xffff3b4a.toInt()

    /**
     * Accent choices in the studio, after "From the cover" (0): Spotishit red, green, sky,
     * violet, pink, amber and white.
     */
    val ACCENTS = intArrayOf(
        0,
        RED,
        0xff1ed760.toInt(),
        0xff4cc2ff.toInt(),
        0xff9b7bff.toInt(),
        0xffff6fb5.toInt(),
        0xffffc247.toInt(),
        0xfff5f5f7.toInt(),
    )

    /** Art shape names in the order of their constants. */
    val ART_NAMES = listOf("Rounded", "Circle", "Square", "Vinyl")

    /** One ready-made look: its name, a one-line description, and what it changes in a style. */
    class Look(val id: Int, val name: String, val about: String, val apply: (WidgetStyle) -> WidgetStyle)

    /**
     * The Looks offered in the studio. Each one sets the colours, shape and glow and keeps the
     * buttons and content the user chose.
     */
    val LOOKS: List<Look> = listOf(
        Look(LOOK_SPOTISHIT, "Spotishit", "The cover's colours, like Now Playing") {
            it.copy(look = LOOK_SPOTISHIT, theme = THEME_ALBUM, opacity = 96, corners = CORNERS_AUTO, art = ART_ROUNDED, glow = false, accent = 0)
        },
        Look(LOOK_GLASS, "Glass", "See-through, your wallpaper shows") {
            it.copy(look = LOOK_GLASS, theme = THEME_CLEAR, opacity = 70, corners = CORNERS_LARGE, art = ART_ROUNDED, glow = true, accent = 0)
        },
        Look(LOOK_VINYL, "Vinyl", "The cover on a record") {
            it.copy(look = LOOK_VINYL, theme = THEME_DARK, opacity = 100, corners = CORNERS_AUTO, art = ART_VINYL, glow = true, accent = 0)
        },
        Look(LOOK_POSTER, "Poster", "The blurred cover behind everything") {
            it.copy(look = LOOK_POSTER, theme = THEME_ARTWORK, opacity = 60, corners = CORNERS_AUTO, art = ART_ROUNDED, glow = true, accent = 0)
        },
        Look(LOOK_MIDNIGHT, "Midnight", "True black with Spotishit red") {
            it.copy(look = LOOK_MIDNIGHT, theme = THEME_BLACK, opacity = 100, corners = CORNERS_AUTO, art = ART_ROUNDED, glow = false, accent = RED)
        },
        Look(LOOK_NEON, "Neon", "Black, a round cover and a bright glow") {
            it.copy(look = LOOK_NEON, theme = THEME_BLACK, opacity = 92, corners = CORNERS_LARGE, art = ART_CIRCLE, glow = true, accent = 0)
        },
        Look(LOOK_YOU, "Wallpaper", "Colours from your wallpaper") {
            it.copy(look = LOOK_YOU, theme = if (systemColors) THEME_SYSTEM else THEME_APP, opacity = 100, corners = CORNERS_AUTO, art = ART_ROUNDED, glow = false, accent = 0)
        },
        Look(LOOK_PAPER, "Paper", "Light and clean") {
            it.copy(look = LOOK_PAPER, theme = THEME_LIGHT, opacity = 100, corners = CORNERS_AUTO, art = ART_SQUARE, glow = false, accent = 0)
        },
    )

    /** A random Look with a random accent and art shape, for the studio's Surprise me button. */
    fun surprise(current: WidgetStyle, random: kotlin.random.Random = kotlin.random.Random.Default): WidgetStyle {
        val others = LOOKS.filter { it.id != current.look }
        val look = others[random.nextInt(others.size)]
        val styled = look.apply(current)
        return styled.copy(
            accent = if (random.nextInt(3) == 0) 0 else ACCENTS[1 + random.nextInt(ACCENTS.size - 1)],
            art = if (random.nextBoolean()) styled.art else random.nextInt(ART_NAMES.size),
            glow = if (random.nextBoolean()) styled.glow else !styled.glow,
            look = LOOK_CUSTOM,
        )
    }

    const val CORNERS_AUTO = 0
    const val CORNERS_SQUARE = 1
    const val CORNERS_SMALL = 2
    const val CORNERS_MEDIUM = 3
    const val CORNERS_LARGE = 4

    const val TEXT_SMALL = 0
    const val TEXT_DEFAULT = 1
    const val TEXT_LARGE = 2

    /** Live progress: update every second while the screen is on. */
    const val LIVE_SMOOTH = 0

    /** Live progress: update every five seconds while the screen is on. */
    const val LIVE_SAVER = 1

    /** Live progress: update only when playback changes. */
    const val LIVE_OFF = 2

    private const val PREFS = "spotishit_widget_style"
    private const val KEY_LIVE = "live"

    /** Theme names in the order of their constants, for the settings chips. */
    val THEME_NAMES = listOf("Album colours", "Artwork", "Spotishit theme", "Wallpaper colours", "Dark", "Black", "Light", "See-through")

    /** Corner names in the order of their constants. */
    val CORNER_NAMES = listOf("Automatic", "Square", "Small", "Medium", "Large")

    /** Text size names in the order of their constants. */
    val TEXT_NAMES = listOf("Small", "Default", "Large")

    /** Live progress choices in the order of their constants. */
    val LIVE_NAMES = listOf("Every second", "Every 5 seconds", "Off")

    /** True when the device offers wallpaper-based colours (Android 12 and later). */
    val systemColors: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The style of widget [widgetId], or the defaults when [widgetId] is null or follows them. */
    fun load(context: Context, widgetId: Int? = null): WidgetStyle {
        val prefs = prefs(context)
        val prefix = if (widgetId != null && isCustom(context, widgetId)) "w$widgetId." else ""
        val base = WidgetStyle()
        fun int(key: String, fallback: Int) = prefs.getInt(prefix + key, fallback)
        fun bool(key: String, fallback: Boolean) = prefs.getBoolean(prefix + key, fallback)
        val theme = int("theme", base.theme).let {
            if (it == THEME_SYSTEM && !systemColors) THEME_APP else it.coerceIn(0, THEME_NAMES.lastIndex)
        }
        return WidgetStyle(
            look = int("look", base.look).coerceIn(LOOK_CUSTOM, LOOKS.lastIndex),
            theme = theme,
            opacity = int("opacity", base.opacity).coerceIn(0, 100),
            corners = int("corners", base.corners).coerceIn(0, CORNER_NAMES.lastIndex),
            text = int("text", base.text).coerceIn(0, TEXT_NAMES.lastIndex),
            accent = int("accent", base.accent),
            art = int("art", base.art).coerceIn(0, ART_NAMES.lastIndex),
            glow = bool("glow", base.glow),
            lyrics = bool("lyrics", base.lyrics),
            progress = bool("progress", base.progress),
            like = bool("like", base.like),
            modes = bool("modes", base.modes),
            app = bool("appButton", base.app),
            upNext = bool("upNext", base.upNext),
            resume = bool("resume", base.resume),
            jump = bool("jump", base.jump),
            picks = bool("picks", base.picks),
            madeForYou = bool("madeForYou", base.madeForYou),
            library = bool("library", base.library),
            dj = bool("dj", base.dj),
            tilePlays = bool("tilePlays", base.tilePlays),
        )
    }

    /**
     * Saves [style] as widget [widgetId]'s own style, and as the style new widgets start with.
     * With [widgetId] null only the style for new widgets is saved.
     */
    fun save(context: Context, widgetId: Int?, style: WidgetStyle) {
        if (widgetId != null) write(context, widgetId, style)
        write(context, null, style)
    }

    private fun write(context: Context, widgetId: Int?, style: WidgetStyle) {
        val prefix = if (widgetId != null) "w$widgetId." else ""
        prefs(context).edit().apply {
            putInt(prefix + "look", style.look)
            putInt(prefix + "accent", style.accent)
            putInt(prefix + "art", style.art)
            putBoolean(prefix + "glow", style.glow)
            putBoolean(prefix + "lyrics", style.lyrics)
            putInt(prefix + "theme", style.theme)
            putInt(prefix + "opacity", style.opacity)
            putInt(prefix + "corners", style.corners)
            putInt(prefix + "text", style.text)
            putBoolean(prefix + "progress", style.progress)
            putBoolean(prefix + "like", style.like)
            putBoolean(prefix + "modes", style.modes)
            putBoolean(prefix + "appButton", style.app)
            putBoolean(prefix + "upNext", style.upNext)
            putBoolean(prefix + "resume", style.resume)
            putBoolean(prefix + "jump", style.jump)
            putBoolean(prefix + "picks", style.picks)
            putBoolean(prefix + "madeForYou", style.madeForYou)
            putBoolean(prefix + "library", style.library)
            putBoolean(prefix + "dj", style.dj)
            putBoolean(prefix + "tilePlays", style.tilePlays)
            if (widgetId != null) putBoolean("w$widgetId.custom", true)
        }.apply()
    }

    /** True when widget [widgetId] has its own style instead of the defaults. */
    fun isCustom(context: Context, widgetId: Int): Boolean =
        prefs(context).getBoolean("w$widgetId.custom", false)

    /** Removes the own styles of the given widgets, for example after they were removed from the home screen. */
    fun forget(context: Context, widgetIds: IntArray) {
        val prefs = prefs(context)
        val editor = prefs.edit()
        val prefixes = widgetIds.map { "w$it." }
        prefs.all.keys.filter { key -> prefixes.any { key.startsWith(it) } }.forEach { editor.remove(it) }
        editor.apply()
    }

    /** Restores the default style. Widgets with their own style keep it. */
    fun reset(context: Context) {
        write(context, null, WidgetStyle())
        prefs(context).edit().putInt(KEY_LIVE, LIVE_SMOOTH).apply()
    }

    /** How often a playing widget's progress bar moves: one of the LIVE_ constants. */
    fun live(context: Context): Int = prefs(context).getInt(KEY_LIVE, LIVE_SMOOTH).coerceIn(0, LIVE_NAMES.lastIndex)

    fun setLive(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_LIVE, value).apply()
    }

    /** Text scale factor for [text]. */
    fun textScale(text: Int): Float = when (text) {
        TEXT_SMALL -> 0.9f
        TEXT_LARGE -> 1.14f
        else -> 1f
    }

    /** The background corner radius in dp for [style]; Automatic follows the system on Android 12 and later. */
    internal fun cornerDp(context: Context, style: WidgetStyle): Int = when (style.corners) {
        CORNERS_SQUARE -> 0
        CORNERS_SMALL -> 8
        CORNERS_MEDIUM -> 16
        CORNERS_LARGE -> 32
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val px = context.resources.getDimension(android.R.dimen.system_app_widget_background_radius)
                (px / context.resources.displayMetrics.density).roundToInt().coerceIn(0, 40)
            }.getOrDefault(24)
        } else {
            24
        }
    }
}
