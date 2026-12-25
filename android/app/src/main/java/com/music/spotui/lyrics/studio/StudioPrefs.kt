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

package com.music.spotui.lyrics.studio

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import org.json.JSONObject

/**
 * How the Studio lyrics are drawn and how they behave, read from the lyrics settings. The first
 * group of values is shared with the Classic renderer; the rest are Studio options. Every value
 * defaults to the look the Studio had before the options existed.
 */
data class StudioConfig(
    val sizePercent: Int = 100,
    val align: Int = 0,
    val spacing: Int = 1,
    val dim: Int = 1,
    val bold: Boolean = true,
    val blur: Boolean = true,
    val glow: Boolean = true,
    val lift: Boolean = true,
    val dots: Boolean = true,
    val backing: Boolean = true,
    val smooth: Boolean = true,
    val romanized: Boolean = false,
    /** Whether a translation is shown under each line. */
    val translate: Boolean = false,
    /** Whether songs without a translation of their own are sent to the online translator. */
    val translateOnline: Boolean = true,
    /** The chosen translation language tag; empty follows the app language. */
    val translateTo: String = "",
    val offsetMs: Int = 0,
    val lightEffects: Boolean = false,
    val autoTiming: Boolean = true,
    val catalogConfigured: Boolean = false,
    val catalogShared: Boolean = false,
    /** Where the line being sung rests: [StudioPrefs.POSITION_TOP], upper third or centre. */
    val position: Int = StudioPrefs.POSITION_TOP,
    /** Whether lines already sung fade away or stay dimmed above the current line. */
    val past: Int = StudioPrefs.PAST_HIDE,
    /** The cover, title and artist above the lyrics: full, compact or hidden. */
    val header: Int = StudioPrefs.HEADER_FULL,
    /** Whether the transport stays on screen or hides while music plays. */
    val controls: Int = StudioPrefs.CONTROLS_AUTO,
    /** Whether the lyrics source and timing notes appear after the last line. */
    val credits: Boolean = true,
    /** Whether a second singer's lines sit on the opposite side or with the first singer's. */
    val duet: Int = StudioPrefs.DUET_SPLIT,
    /** Side margins: narrow, normal or wide. */
    val margin: Int = 1,
    /** The typeface of the lyric lines, an index into [StudioPrefs.FONT_NAMES]. */
    val font: Int = StudioPrefs.FONT_LYRICS,
    /** Letter case: as written, upper case or lower case. */
    val letterCase: Int = StudioPrefs.CASE_AS_WRITTEN,
    /** Letter spacing: tight, normal or wide. */
    val tracking: Int = 1,
    /** A soft shadow under the letters, for bright covers. */
    val shadow: Boolean = false,
    /** The colour of the words being sung, an index into [StudioPrefs.HIGHLIGHT_NAMES]. */
    val highlight: Int = 0,
    /** How bright the words of the current line that are not yet sung are: faint, normal or bright. */
    val unsung: Int = 1,
    /** What is drawn behind the lyrics: moving colours, the blurred cover, dark or black. */
    val background: Int = StudioPrefs.BACKGROUND_MOVING,
    /** Extra darkening over the background, in percent. */
    val darken: Int = 0,
    /** How the sung part is lit: a smooth sweep, word by word, or the whole line at once. */
    val sweep: Int = StudioPrefs.SWEEP_SMOOTH,
    /** Strength of the glow on sung words: soft, normal or strong. */
    val glowStrength: Int = 1,
    /** How quickly the list moves to the next line: gentle, normal or quick. */
    val scrollSpeed: Int = 1,
    /** How much smaller the lines that are not being sung are drawn: off, subtle or strong. */
    val emphasis: Int = 1,
    /**
     * When the screen stays on while full screen lyrics are open: never, while music plays, or
     * always. The lyrics host applies it ([com.music.spotui.lyrics.SpicyLyrics]).
     */
    val awake: Int = StudioPrefs.AWAKE_PLAYING,
    /** A tap on a synced line seeks to its start. */
    val tapSeek: Boolean = true,
    /** Two fingers change the text size on the full screen lyrics. */
    val pinch: Boolean = true,
    /** How long after the listener scrolls away the list returns to the playing line. */
    val resume: Int = 1,
    /** A long press on a line opens copy and share actions. */
    val lineMenu: Boolean = true,
    /** Classic: its own text size, whose 100 % is smaller than the Studio's. */
    val classicSize: Int = 100,
    /** Classic: whether the lines follow each other from left to right instead of downwards. */
    val horizontal: Boolean = false,
    /** Classic: how long before a line starts the list moves to it. */
    val scrollLeadMs: Int = 0,
    /** Classic: whether a tapped line starts a moment early, so its first word is heard. */
    val seekCompensation: Boolean = true,
) {
    /** Seconds after browsing before the list follows the music again. */
    val resumeSeconds: Int get() = StudioPrefs.RESUME_SECONDS[resume.coerceIn(0, StudioPrefs.RESUME_SECONDS.lastIndex)]
}

/**
 * The lyrics settings shared by the Settings page, the in-player sheet and the renderer: their
 * keys, defaults and allowed values, the option names shown to the listener, and the Quick looks
 * that set many of them at once. Values live in `settings_prefs` as `spicy_lyrics_<key>`.
 */
object StudioPrefs {
    const val PREFS = "settings_prefs"
    const val PREFIX = "spicy_lyrics_"

    const val POSITION_TOP = 0
    const val POSITION_THIRD = 1
    const val POSITION_CENTRE = 2
    const val PAST_HIDE = 0
    const val PAST_DIM = 1
    const val HEADER_FULL = 0
    const val HEADER_COMPACT = 1
    const val HEADER_HIDDEN = 2
    const val CONTROLS_ALWAYS = 0
    const val CONTROLS_AUTO = 1
    const val DUET_SPLIT = 0
    const val DUET_SAME = 1
    const val FONT_LYRICS = 0
    const val FONT_APP = 1
    const val FONT_SYSTEM = 2
    const val FONT_SERIF = 3
    const val FONT_MONO = 4
    const val FONT_CONDENSED = 5
    const val CASE_AS_WRITTEN = 0
    const val CASE_UPPER = 1
    const val CASE_LOWER = 2
    const val HIGHLIGHT_WHITE = 0
    const val HIGHLIGHT_COVER = 1
    const val BACKGROUND_MOVING = 0
    const val BACKGROUND_COVER = 1
    const val BACKGROUND_DARK = 2
    const val BACKGROUND_BLACK = 3
    const val SWEEP_SMOOTH = 0
    const val SWEEP_WORD = 1
    const val SWEEP_LINE = 2
    const val AWAKE_OFF = 0
    const val AWAKE_PLAYING = 1
    const val AWAKE_ALWAYS = 2

    @JvmField val POSITION_NAMES = arrayOf("Top", "Upper third", "Centre")
    @JvmField val PAST_NAMES = arrayOf("Fade away", "Keep dimmed")
    @JvmField val HEADER_NAMES = arrayOf("Full", "Compact", "Hidden")
    @JvmField val CONTROL_NAMES = arrayOf("Always", "Hide while playing")
    @JvmField val DUET_NAMES = arrayOf("Opposite sides", "Same side")
    @JvmField val MARGIN_NAMES = arrayOf("Narrow", "Normal", "Wide")
    @JvmField val FONT_NAMES = arrayOf("Lyrics", "Montserrat", "System", "Serif", "Mono", "Condensed")
    @JvmField val CASE_NAMES = arrayOf("As written", "UPPERCASE", "lowercase")
    @JvmField val TRACKING_NAMES = arrayOf("Tight", "Normal", "Wide")
    @JvmField val HIGHLIGHT_NAMES = arrayOf("White", "Cover colour", "Sunshine", "Rose", "Aqua", "Lime", "Lilac", "Coral")

    /** The highlight colours as ARGB; the cover colour entry is worked out from the artwork. */
    @JvmField val HIGHLIGHT_COLORS = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD54F.toInt(), 0xFFFF8FB1.toInt(),
        0xFF5CE1E6.toInt(), 0xFFB9F27C.toInt(), 0xFFC9A8FF.toInt(), 0xFFFF9E7A.toInt(),
    )
    @JvmField val UNSUNG_NAMES = arrayOf("Faint", "Normal", "Bright")
    @JvmField val UNSUNG_ALPHA = floatArrayOf(0.3f, 0.45f, 0.62f)
    @JvmField val BACKGROUND_NAMES = arrayOf("Moving colours", "Blurred cover", "Dark", "Black")
    @JvmField val SWEEP_NAMES = arrayOf("Smooth sweep", "Word by word", "Whole line")
    @JvmField val STRENGTH_NAMES = arrayOf("Soft", "Normal", "Strong")
    @JvmField val SPEED_NAMES = arrayOf("Gentle", "Normal", "Quick")
    @JvmField val EMPHASIS_NAMES = arrayOf("Off", "Subtle", "Strong")
    @JvmField val RESUME_NAMES = arrayOf("3 s", "5 s", "10 s")
    @JvmField val RESUME_SECONDS = intArrayOf(3, 5, 10)
    @JvmField val AWAKE_NAMES = arrayOf("Off", "While playing", "Always")

    /** One stored setting: its key after [PREFIX], its default, and for numbers the allowed range. */
    class Option internal constructor(val key: String, val default: Any, val range: IntRange? = null)

    private fun int(key: String, default: Int, range: IntRange) = Option(key, default, range)
    private fun bool(key: String, default: Boolean) = Option(key, default)

    /**
     * The Studio text at 100 % is this much larger than in earlier builds, whose 130 % became the
     * new 100 %. [migrateSize] keeps the look of sizes saved before the change.
     */
    const val STUDIO_SCALE = 1.3f
    @JvmField val SIZE_RANGE = 50..200
    /** Classic: milliseconds the list may move ahead of a line. */
    @JvmField val SCROLL_LEAD_RANGE = 0..800
    private const val SIZE_SCALED = PREFIX + "size_scaled"
    private const val CONTROLS_SET_AUTO = PREFIX + "controls_auto_v1"
    /** The switch that [AWAKE_KEY] replaced: true kept the screen on while music played. */
    private const val OLD_AWAKE = PREFIX + "awake"
    private const val AWAKE_KEY = PREFIX + "awake_mode"

    /** Settings that change how the lyrics look; a Quick look sets all of them. */
    @JvmField val LOOK_OPTIONS: List<Option> = listOf(
        int("size", 100, SIZE_RANGE),
        int("align", 0, 0..2),
        int("spacing", 1, 0..2),
        int("dim", 1, 0..2),
        bool("bold", true),
        bool("blur", true),
        bool("glow", true),
        bool("lift", true),
        int("position", POSITION_TOP, 0..2),
        int("past", PAST_HIDE, 0..1),
        int("header", HEADER_FULL, 0..2),
        int("controls", CONTROLS_AUTO, 0..1),
        bool("credits", true),
        int("margin", 1, 0..2),
        int("font", FONT_LYRICS, 0..FONT_NAMES.lastIndex),
        int("letter_case", CASE_AS_WRITTEN, 0..2),
        int("tracking", 1, 0..2),
        bool("shadow", false),
        int("highlight", HIGHLIGHT_WHITE, 0..HIGHLIGHT_NAMES.lastIndex),
        int("unsung", 1, 0..2),
        int("background", BACKGROUND_MOVING, 0..3),
        int("darken", 0, 0..70),
        int("sweep", SWEEP_SMOOTH, 0..2),
        int("glow_strength", 1, 0..2),
        int("scroll_speed", 1, 0..2),
        int("emphasis", 1, 0..2),
    )

    /** Settings about what the lyrics do, which Quick looks leave as they are. */
    @JvmField val BEHAVIOUR_OPTIONS: List<Option> = listOf(
        int("duet", DUET_SPLIT, 0..1),
        int("awake_mode", AWAKE_PLAYING, 0..AWAKE_NAMES.lastIndex),
        bool("tap_seek", true),
        bool("pinch", true),
        int("resume", 1, 0..RESUME_SECONDS.lastIndex),
        bool("line_menu", true),
    )

    /**
     * Settings only the Classic renderer reads, among them its own text size, whose 100 % was not
     * enlarged.
     */
    @JvmField val CLASSIC_OPTIONS: List<Option> = listOf(
        int("classic_size", 100, SIZE_RANGE),
        bool("horizontal", false),
        int("scroll_lead", 0, SCROLL_LEAD_RANGE),
        bool("seek_compensation", true),
    )

    private val OPTIONS: Map<String, Option> = (LOOK_OPTIONS + BEHAVIOUR_OPTIONS + CLASSIC_OPTIONS).associateBy { it.key }

    /**
     * Converts a text size saved before [STUDIO_SCALE] to the new scale, in steps of 5 %, so
     * the lyrics keep the size the listener chose.
     */
    @JvmStatic fun scaledSize(saved: Int): Int =
        (Math.round(saved / STUDIO_SCALE / 5f) * 5).coerceIn(SIZE_RANGE)

    /**
     * Runs once: a size saved on the old scale becomes Classic's size unchanged and Studio's size
     * on the new scale. Listeners who never chose a size get the larger Studio default.
     */
    @JvmStatic fun migrateSize(prefs: SharedPreferences) {
        migrateControls(prefs)
        migrateAwake(prefs)
        if (prefs.getBoolean(SIZE_SCALED, false)) return
        val edit = prefs.edit()
        val key = PREFIX + "size"
        if (prefs.contains(key)) {
            val saved = runCatching { prefs.getInt(key, 100) }.getOrDefault(100)
            if (!prefs.contains(PREFIX + "classic_size")) edit.putInt(PREFIX + "classic_size", saved.coerceIn(SIZE_RANGE))
            edit.putInt(key, scaledSize(saved))
        }
        edit.putBoolean(SIZE_SCALED, true).apply()
    }

    /**
     * Runs once: the full-screen transport now hides while music plays by default, and a saved
     * "Always" from earlier builds (where it was the default, also written by every Quick look)
     * is switched to it. The listener can choose Always again in the lyrics settings.
     */
    @JvmStatic fun migrateControls(prefs: SharedPreferences) {
        if (prefs.getBoolean(CONTROLS_SET_AUTO, false)) return
        prefs.edit().putInt(PREFIX + "controls", CONTROLS_AUTO).putBoolean(CONTROLS_SET_AUTO, true).apply()
    }

    /**
     * Runs once: the earlier "Keep the screen on" switch becomes the three-way choice. A switch
     * that was off stays Off; on (the default) becomes While playing, which is what it did.
     */
    @JvmStatic fun migrateAwake(prefs: SharedPreferences) {
        if (!prefs.contains(OLD_AWAKE)) return
        val wasOn = runCatching { prefs.getBoolean(OLD_AWAKE, true) }.getOrDefault(true)
        val edit = prefs.edit().remove(OLD_AWAKE)
        if (!prefs.contains(AWAKE_KEY)) edit.putInt(AWAKE_KEY, if (wasOn) AWAKE_PLAYING else AWAKE_OFF)
        edit.apply()
    }

    /** The saved keep-screen-on choice, one of [AWAKE_OFF], [AWAKE_PLAYING] or [AWAKE_ALWAYS]. */
    @JvmStatic fun awakeMode(prefs: SharedPreferences): Int {
        migrateAwake(prefs)
        return getInt(prefs, "awake_mode")
    }

    /** A named set of look settings. */
    class Look internal constructor(val name: String, val hint: String, val values: Map<String, Any>)

    @JvmField val LOOKS: List<Look> = listOf(
        Look("Studio", "Glowing words that rise as they are sung", emptyMap()),
        Look(
            "Karaoke", "Big centred lines with coloured words to sing along to",
            mapOf(
                "size" to 115, "align" to 1, "position" to POSITION_CENTRE, "past" to PAST_DIM,
                "highlight" to 4, "unsung" to 0, "glow_strength" to 2, "emphasis" to 2,
                "header" to HEADER_COMPACT, "background" to BACKGROUND_DARK,
            ),
        ),
        Look(
            "Minimal", "Just the words, with nothing moving around them",
            mapOf(
                "glow" to false, "lift" to false, "blur" to false, "emphasis" to 0,
                "header" to HEADER_HIDDEN, "controls" to CONTROLS_AUTO, "credits" to false,
                "background" to BACKGROUND_BLACK,
            ),
        ),
        Look(
            "Reading", "Calm, smaller text with each line lit as a whole",
            mapOf(
                "size" to 80, "spacing" to 2, "dim" to 2, "bold" to false, "font" to FONT_SYSTEM,
                "position" to POSITION_THIRD, "past" to PAST_DIM, "sweep" to SWEEP_LINE,
                "glow" to false, "lift" to false, "blur" to false, "emphasis" to 0,
            ),
        ),
        Look(
            "Big and clear", "Large, heavy lines that read well from across the room",
            mapOf(
                "size" to 140, "dim" to 2, "font" to FONT_APP, "shadow" to true, "blur" to false,
                "header" to HEADER_COMPACT, "emphasis" to 0, "unsung" to 2, "margin" to 0,
            ),
        ),
        Look(
            "Night", "Pure black with soft light, easy on the eyes and the battery",
            mapOf(
                "background" to BACKGROUND_BLACK, "dim" to 0, "glow_strength" to 0, "unsung" to 0,
                "blur" to false, "header" to HEADER_COMPACT,
            ),
        ),
        Look(
            "Cover", "The song's artwork behind the words, with its colour on the sung part",
            mapOf(
                "background" to BACKGROUND_COVER, "darken" to 20, "highlight" to HIGHLIGHT_COVER,
                "shadow" to true,
            ),
        ),
    )

    @JvmStatic fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, 0).also { migrateSize(it) }

    /** Reads one Studio option, clamped to its allowed values. */
    @JvmStatic fun getInt(prefs: SharedPreferences, key: String): Int {
        val option = OPTIONS[key] ?: return 0
        val value = runCatching { prefs.getInt(PREFIX + key, option.default as Int) }.getOrDefault(option.default as Int)
        return option.range?.let { value.coerceIn(it) } ?: value
    }

    @JvmStatic fun getBool(prefs: SharedPreferences, key: String): Boolean {
        val option = OPTIONS[key] ?: return false
        return runCatching { prefs.getBoolean(PREFIX + key, option.default as Boolean) }.getOrDefault(option.default as Boolean)
    }

    @JvmStatic fun putInt(prefs: SharedPreferences, key: String, value: Int) {
        val option = OPTIONS[key] ?: return
        prefs.edit().putInt(PREFIX + key, option.range?.let { value.coerceIn(it) } ?: value).apply()
    }

    /** Adds every Studio option to the settings sent to the renderer. */
    @JvmStatic fun fill(prefs: SharedPreferences, json: JSONObject) {
        for (option in OPTIONS.values) {
            if (option.default is Boolean) json.put(option.key, getBool(prefs, option.key))
            else json.put(option.key, getInt(prefs, option.key))
        }
    }

    /** The Quick look whose settings all match the saved ones, or -1 for a custom mix. */
    @JvmStatic fun lookIndex(prefs: SharedPreferences): Int = LOOKS.indexOfFirst { look ->
        LOOK_OPTIONS.all { option ->
            val wanted = look.values[option.key] ?: option.default
            val saved: Any = if (option.default is Boolean) getBool(prefs, option.key) else getInt(prefs, option.key)
            saved == wanted
        }
    }

    /** Sets every look option to the Quick look's value, or its default where the look has none. */
    @JvmStatic fun applyLook(prefs: SharedPreferences, index: Int) {
        val look = LOOKS.getOrNull(index) ?: return
        val edit = prefs.edit()
        for (option in LOOK_OPTIONS) {
            when (val value = look.values[option.key] ?: option.default) {
                is Boolean -> edit.putBoolean(PREFIX + option.key, value)
                is Int -> edit.putInt(PREFIX + option.key, value)
            }
        }
        edit.apply()
    }

    /** Removes every saved Studio option, so each returns to its default. */
    @JvmStatic fun reset(prefs: SharedPreferences) {
        val edit = prefs.edit()
        for (key in OPTIONS.keys) edit.remove(PREFIX + key)
        edit.apply()
    }

    /** The Android typeface for a font choice, used by the settings preview and lyric cards. */
    @JvmStatic fun typeface(context: Context, font: Int, bold: Boolean): Typeface {
        val style = if (bold) Typeface.BOLD else Typeface.NORMAL
        return runCatching {
            when (font) {
                FONT_APP -> com.music.spotui.ui.theme.AppFonts.face(context, if (bold) 700 else 400)
                FONT_SYSTEM -> Typeface.create(Typeface.SANS_SERIF, style)
                FONT_SERIF -> Typeface.create(Typeface.SERIF, style)
                FONT_MONO -> Typeface.create(Typeface.MONOSPACE, style)
                FONT_CONDENSED -> Typeface.create("sans-serif-condensed", style)
                else -> Typeface.createFromAsset(context.assets, if (bold) "spicy/LyricsBold.ttf" else "spicy/LyricsRegular.ttf")
            }
        }.getOrNull() ?: Typeface.create(Typeface.SANS_SERIF, style)
    }
}

/** Reads the settings the host sends to the Studio renderer. */
internal fun studioConfigFrom(json: JSONObject): StudioConfig {
    fun int(key: String, default: Int, range: IntRange) = json.optInt(key, default).coerceIn(range)
    return StudioConfig(
        sizePercent = int("size", 100, StudioPrefs.SIZE_RANGE),
        align = int("align", 0, 0..2),
        spacing = int("spacing", 1, 0..2),
        dim = int("dim", 1, 0..2),
        bold = json.optBoolean("bold", true),
        blur = json.optBoolean("blur", true),
        glow = json.optBoolean("glow", true),
        lift = json.optBoolean("lift", true),
        dots = json.optBoolean("dots", true),
        backing = json.optBoolean("backing", true),
        smooth = json.optBoolean("smooth", true),
        romanized = json.optBoolean("romanized", false),
        translate = json.optBoolean("translate", false),
        translateOnline = json.optBoolean("translate_online", true),
        translateTo = json.optString("translate_to", ""),
        offsetMs = int("offset", 0, -2000..2000),
        lightEffects = json.optBoolean("lightEffects", false),
        autoTiming = json.optBoolean("autoTiming", true),
        catalogConfigured = json.optBoolean("catalogConfigured"),
        catalogShared = json.optBoolean("catalogShared"),
        position = int("position", StudioPrefs.POSITION_TOP, 0..2),
        past = int("past", StudioPrefs.PAST_HIDE, 0..1),
        header = int("header", StudioPrefs.HEADER_FULL, 0..2),
        controls = int("controls", StudioPrefs.CONTROLS_AUTO, 0..1),
        credits = json.optBoolean("credits", true),
        duet = int("duet", StudioPrefs.DUET_SPLIT, 0..1),
        margin = int("margin", 1, 0..2),
        font = int("font", StudioPrefs.FONT_LYRICS, 0..StudioPrefs.FONT_NAMES.lastIndex),
        letterCase = int("letter_case", StudioPrefs.CASE_AS_WRITTEN, 0..2),
        tracking = int("tracking", 1, 0..2),
        shadow = json.optBoolean("shadow", false),
        highlight = int("highlight", StudioPrefs.HIGHLIGHT_WHITE, 0..StudioPrefs.HIGHLIGHT_NAMES.lastIndex),
        unsung = int("unsung", 1, 0..2),
        background = int("background", StudioPrefs.BACKGROUND_MOVING, 0..3),
        darken = int("darken", 0, 0..70),
        sweep = int("sweep", StudioPrefs.SWEEP_SMOOTH, 0..2),
        glowStrength = int("glow_strength", 1, 0..2),
        scrollSpeed = int("scroll_speed", 1, 0..2),
        emphasis = int("emphasis", 1, 0..2),
        awake = int("awake_mode", StudioPrefs.AWAKE_PLAYING, 0..StudioPrefs.AWAKE_NAMES.lastIndex),
        tapSeek = json.optBoolean("tap_seek", true),
        pinch = json.optBoolean("pinch", true),
        resume = int("resume", 1, 0..StudioPrefs.RESUME_SECONDS.lastIndex),
        lineMenu = json.optBoolean("line_menu", true),
        classicSize = int("classic_size", 100, StudioPrefs.SIZE_RANGE),
        horizontal = json.optBoolean("horizontal"),
        scrollLeadMs = int("scroll_lead", 0, StudioPrefs.SCROLL_LEAD_RANGE),
        seekCompensation = json.optBoolean("seek_compensation", true),
    )
}
