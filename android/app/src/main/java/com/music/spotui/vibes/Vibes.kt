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
import android.content.SharedPreferences
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import java.util.Calendar

/**
 * Particles that fall or float over the app. [SEASONAL] shows the current holiday's particles
 * (snow in December, fireworks at New Year, bats at Halloween, hearts on Valentine's Day) and
 * nothing on other days.
 */
enum class Particles(val label: String) {
    OFF("Off"), SEASONAL("Seasonal"), SNOW("Snow"), RAIN("Rain"), HEARTS("Hearts"), CONFETTI("Confetti"), STARS("Stars"),
    BUBBLES("Bubbles"), FIREFLIES("Fireflies"), PETALS("Petals"), LEAVES("Leaves"), EMBERS("Embers"),
    NOTES("Music notes"), BATS("Bats"), FIREWORKS("Fireworks"),
}

/** How many particles are drawn. */
enum class Amount(val label: String, val scale: Float) { LIGHT("Few", 0.55f), MEDIUM("Medium", 1f), HEAVY("Many", 1.6f) }

/** The screens on which particles and decorations are drawn. */
enum class Where(val label: String) { EVERYWHERE("Everywhere"), PLAYER("Now Playing"), TABS("Not on Now Playing") }

/**
 * A decoration that hangs along the top of the screen. [SEASONAL] hangs the current holiday's
 * decoration (fairy lights in December, stars at New Year, pumpkin lights at Halloween, a heart
 * garland on Valentine's Day) and nothing on other days.
 */
enum class Decor(val label: String) {
    NONE("None"), SEASONAL("Seasonal"),
    BLOSSOM("Cherry blossom"), CHERRY("Weeping cherry"), WISTERIA("Wisteria"), ROSES("Roses"), SUNFLOWERS("Sunflowers"), ORCHIDS("Orchids"),
    DAISIES("Daisies"), IVY("Ivy"), MAPLE("Maple"), HOLLY("Holly"), LEMONS("Lemons"), NEON("Neon signs"), UMBRELLAS("Umbrellas"),
    GARDENS("Glass gardens"), BALLOONS("Hot-air balloons"),
    MARIGOLDS("Marigolds"), TROPICAL("Tropical"), BUTTERFLIES("Butterflies"), CRANES("Paper cranes"), CANDLES("Floating candles"),
    AURORA("Northern lights"), CRYSTALS("Crystals"), PLANETS("Planets"), STAGE("Stage lights"), RECORDS("Records"), DREAMCATCHERS("Dreamcatchers"),
    LIGHTS("Fairy lights"), BAUBLES("Baubles"), ICICLES("Icicles"), SNOWFLAKES("Paper snowflakes"),
    STARS("Hanging stars"), TINSEL("Tinsel"), BUNTING("Party flags"), DISCO("Disco balls"), LANTERNS("Paper lanterns"),
    HEARTS("Heart garland"), LEAVES("Autumn leaves"), COBWEB("Cobweb"), BATS("Hanging bats"),
    PUMPKINS("Pumpkin lights"), MOON("Moon and stars"), CLOUDS("Rain clouds"), JELLYFISH("Jellyfish"), JARS("Firefly jars"),
    NOTES("Music notes"),
}

/** Snow on top of the mini player: never, in December only, or always. */
enum class SnowCap(val label: String) { OFF("Off"), SEASONAL("In December"), ON("Always") }

/** The look of the play button and the other transport controls. */
enum class ButtonStyle(val label: String) {
    CLASSIC("Classic"), GLASS("Liquid glass"), NEON("Neon"), COVER("Album colour"), GRADIENT("Gradient"),
    RING("Ring"), MINIMAL("Minimal"), CANDY("Candy cane"), DISCO("Disco ball"), SQUARE("Soft square"),
}

/** How the play and pause symbols change into each other. */
enum class Glyph(val label: String) { FADE("Fade"), MORPH("Morph"), SPIN("Spin"), FLIP("Flip"), POP("Pop") }

/** How a control reacts to a tap. */
enum class Press(val label: String) { OFF("Off"), BOUNCE("Bounce"), JELLY("Jelly"), RIPPLE("Ripple") }

/** How the Now Playing cover changes when the song changes from a button. */
enum class Skip(val label: String) {
    INSTANT("Instant"), SLIDE("Slide"), ZOOM("Zoom"), FLIP("Card flip"), SPIN("Spin"), DROP("Drop"), FADE("Fade"),
}

/** How the Now Playing cover moves while music plays. */
enum class Art(val label: String) { STILL("Still"), BREATHE("Breathe"), FLOAT("Float"), VINYL("Vinyl"), GLOW("Glow") }

/** What flies out of the like button when a song is saved. */
enum class LikeEffect(val label: String) { HEARTS("Hearts"), STARS("Stars"), SPARKS("Sparks"), CONFETTI("Confetti"), RINGS("Rings") }

/**
 * The look of the filter chips at the top of Home (All, Music, Podcasts, Audiobooks and, at the
 * end of the year, Wrapped), drawn by [com.music.spotui.home.FilterChipBar]. Each style moves
 * only when a chip is tapped; the Wrapped chip keeps its own gradient in every style. Glass is
 * the default: frosted pills with a lens that glides to the chosen one. Classic is solid pills,
 * Segmented a track with a sliding thumb, Tabs words over a stretching underline, Neon pills that
 * light up, Aurora a sweep of colour, Icons small pictures that pop, and Outline a drawn tick.
 */
enum class ChipStyle(val label: String) {
    CLASSIC("Classic"),
    GLASS("Glass"),
    SEGMENTED("Segmented"),
    TABS("Tabs"),
    NEON("Neon"),
    AURORA("Aurora"),
    ICONS("Icons"),
    OUTLINE("Outline"),
}

/**
 * Every Vibes choice. [enabled] is the master switch: while it is off the app shows its standard
 * look (see [Vibes.standard]) and the other choices are kept; changing any part switches it on
 * again. Falling effects are off until the listener picks one; [Particles.SEASONAL],
 * [Decor.SEASONAL] and [SnowCap.SEASONAL] follow the holidays (see [Vibes.effectiveFor]).
 */
data class VibeSettings(
    val enabled: Boolean = true,
    val particles: Particles = Particles.OFF,
    val amount: Amount = Amount.MEDIUM,
    val where: Where = Where.EVERYWHERE,
    val decor: Decor = Decor.SEASONAL,
    val snow: SnowCap = SnowCap.SEASONAL,
    val button: ButtonStyle = ButtonStyle.CLASSIC,
    val glyph: Glyph = Glyph.MORPH,
    val press: Press = Press.BOUNCE,
    val skip: Skip = Skip.SLIDE,
    val art: Art = Art.STILL,
    val shrink: Boolean = false,
    val likeBurst: Boolean = true,
    val likeEffect: LikeEffect = LikeEffect.HEARTS,
    val tabBounce: Boolean = true,
    val haptics: Boolean = false,
    val chips: ChipStyle = ChipStyle.GLASS,
) : java.io.Serializable {
    /** True when a falling effect is chosen. */
    val falling: Boolean get() = particles != Particles.OFF

    /** True when snow sits on the mini player; seasonal snow counts only after [Vibes.effectiveFor]. */
    val snowcap: Boolean get() = snow == SnowCap.ON
}

/** The decorations the seasonal choices show on a holiday. */
class Holiday(val name: String, val particles: Particles, val decor: Decor, val snowcap: Boolean)

/**
 * Stores the Vibes choices (preferences `spotishit_vibes`) and exposes them as Compose state, so
 * every screen that reads [current] follows a change at once without restarting the app.
 */
object Vibes {
    private const val PREFS = "spotishit_vibes"

    /**
     * Version of the stored choices. Version 2 made falling effects opt-in and covers still.
     * Version 3 added the master switch and the seasonal choices, which replaced the "Holiday
     * surprises" switch, the falling-effects switch and the record of hand-picked parts.
     */
    private const val VERSION = 3

    private var state by mutableStateOf(VibeSettings())
    private var loaded = false

    /** The saved choices, also while Vibes are switched off, for the studio. */
    val saved: VibeSettings get() = state

    /**
     * The choices the app shows now, before seasonal choices are resolved: the saved choices
     * while Vibes are on, otherwise the standard look.
     */
    val current: VibeSettings get() = state.let { if (it.enabled) it else standard(it) }

    /**
     * Spotishit's standard look, shown while Vibes are off: no falling effects, decorations or
     * snow, classic buttons, no tap animation, instant song changes and no like hearts or tab
     * bounce. Vibrate on taps is a separate preference of the listener and is kept from [s].
     */
    fun standard(s: VibeSettings = VibeSettings()): VibeSettings = VibeSettings(
        enabled = false, decor = Decor.NONE, snow = SnowCap.OFF, glyph = Glyph.FADE, press = Press.OFF,
        skip = Skip.INSTANT, likeBurst = false, tabBounce = false, haptics = s.haptics,
    )

    /** Preferences that hold the Vibes choices. */
    @JvmStatic
    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, 0)

    /** Reads the saved choices once per process. */
    @JvmStatic
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(context)
        // Theme presets were removed: the record of the colours a theme replaced and the switch
        // for theme colours have no use any more. The colours in use are kept as they are.
        if (p.contains("palette_before") || p.contains("use_colours")) {
            p.edit().remove("palette_before").remove("palette_before_name").remove("use_colours").apply()
        }
        val version = p.getInt("version", 1)
        if (p.contains("vibe") && version < VERSION) {
            save(context, upgrade(version, read(p), Legacy.read(p)))
        } else {
            state = read(p)
        }
        // The switch that turned every theme element off left the Customize editor. Choices made
        // while it was off are replaced by what the app showed, so the editor shows what the app
        // shows and every element can be changed from there.
        if (!state.enabled) save(context, standard(state).copy(enabled = true))
    }

    /** Reads the saved choices again after a backup replaced them. */
    @JvmStatic
    fun restored(context: Context) {
        loaded = false
        load(context)
    }

    /**
     * The settings of versions 1 and 2 that version 3 replaced: whether falling effects were
     * wanted, the "Holiday surprises" switch, the parts chosen by hand (prefs key `picked`) and
     * the snow switch.
     */
    internal data class Legacy(val falling: Boolean, val holidays: Boolean, val picked: Set<String>, val snowcap: Boolean) {
        companion object {
            fun read(p: SharedPreferences) = Legacy(
                falling = p.getBoolean("falling", false),
                holidays = p.getBoolean("holidays", true),
                picked = p.getString("picked", "")?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: emptySet(),
                snowcap = p.getBoolean("snowcap", false),
            )
        }
    }

    /**
     * Brings choices saved by an earlier build up to date, keeping the look the listener sees.
     * Version 1 choices are first brought to version 2 (falling effects kept as stored, holiday
     * surprises on). Then, with holiday surprises on, every part the holidays used to fill (a
     * decoration of None, falling effects switched on without a choice, snow switched off) becomes
     * seasonal unless the listener had chosen it by hand; with holiday surprises off those parts
     * stay off. Vibes are switched on.
     */
    internal fun upgrade(version: Int, saved: VibeSettings, legacy: Legacy): VibeSettings {
        val s = saved
        val old = if (version < 2) legacy.copy(falling = saved.particles != Particles.OFF, holidays = true, picked = emptySet()) else legacy
        val seasonal = old.holidays
        val particles = when {
            !old.falling -> Particles.OFF
            s.particles != Particles.OFF -> s.particles
            seasonal && "particles" !in old.picked -> Particles.SEASONAL
            else -> Particles.OFF
        }
        val decor = when {
            s.decor != Decor.NONE && s.decor != Decor.SEASONAL -> s.decor
            seasonal && "decor" !in old.picked -> Decor.SEASONAL
            else -> Decor.NONE
        }
        val snow = when {
            old.snowcap -> SnowCap.ON
            seasonal && "snowcap" !in old.picked -> SnowCap.SEASONAL
            else -> SnowCap.OFF
        }
        return s.copy(enabled = true, particles = particles, decor = decor, snow = snow)
    }

    private inline fun <reified T : Enum<T>> SharedPreferences.choice(key: String, fallback: T): T =
        getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback

    private fun read(p: SharedPreferences): VibeSettings {
        val d = VibeSettings()
        // Before version 3 a decoration of None was the empty value that holidays filled; the
        // upgrade decides what it becomes, so it is read as stored.
        val legacy = p.contains("vibe") && p.getInt("version", 1) < VERSION
        val storedDecor = if (legacy) p.choice("decor", Decor.NONE) else p.choice("decor", d.decor)
        return VibeSettings(
            enabled = p.getBoolean("enabled", d.enabled),
            particles = p.choice("particles", d.particles),
            amount = p.choice("amount", d.amount),
            where = p.choice("where", d.where),
            decor = storedDecor,
            snow = p.choice("snow", d.snow),
            button = p.choice("button", d.button),
            glyph = p.choice("glyph", d.glyph),
            press = p.choice("press", d.press),
            skip = p.choice("skip", d.skip),
            art = p.choice("art", d.art),
            shrink = p.getBoolean("shrink", d.shrink),
            likeBurst = p.getBoolean("like_burst", d.likeBurst),
            likeEffect = p.choice("like_effect", d.likeEffect),
            tabBounce = p.getBoolean("tab_bounce", d.tabBounce),
            haptics = p.getBoolean("haptics", d.haptics),
            // Saved under "chip_style": test builds wrote "chips" before Glass became the default,
            // and a value written there was never a choice of the listener's.
            chips = p.choice("chip_style", d.chips),
        )
    }

    /** Saves [next] and makes it the current choice. */
    fun save(context: Context, next: VibeSettings) {
        loaded = true
        state = next
        prefs(context).edit()
            .putBoolean("enabled", next.enabled)
            .putString("particles", next.particles.name)
            .putString("amount", next.amount.name)
            .putString("where", next.where.name)
            .putString("decor", next.decor.name)
            .putString("snow", next.snow.name)
            .putString("button", next.button.name)
            .putString("glyph", next.glyph.name)
            .putString("press", next.press.name)
            .putString("skip", next.skip.name)
            .putString("art", next.art.name)
            .putBoolean("shrink", next.shrink)
            .putBoolean("like_burst", next.likeBurst)
            .putString("like_effect", next.likeEffect.name)
            .putBoolean("tab_bounce", next.tabBounce)
            .putBoolean("haptics", next.haptics)
            .putString("chip_style", next.chips.name)
            .remove("chips")
            .remove("vibe").remove("holidays").remove("falling").remove("picked").remove("snowcap")
            .putInt("version", VERSION)
            .apply()
    }

    /**
     * Changes one or more choices. A change made while Vibes are off switches them on, so the
     * listener sees it.
     */
    fun edit(context: Context, change: (VibeSettings) -> VibeSettings) {
        save(context, change(state).copy(enabled = true))
    }

    /** Chooses a falling effect; Off switches falling effects off. */
    fun setParticles(context: Context, particles: Particles) = edit(context) { it.copy(particles = particles) }

    /** Chooses the hanging decoration, None and Seasonal included. */
    fun setDecor(context: Context, decor: Decor) = edit(context) { it.copy(decor = decor) }

    /** Chooses when snow sits on the mini player. */
    fun setSnow(context: Context, snow: SnowCap) = edit(context) { it.copy(snow = snow) }

    /**
     * The choices the app shows, with the seasonal choices resolved for today (see
     * [effectiveFor]). While Vibes are off this is the standard look.
     */
    val effective: VibeSettings get() = effectiveFor(current)

    /**
     * [s] with its seasonal choices resolved for [calendar]: a seasonal decoration, falling
     * effect or snow shows the holiday's own (December hangs fairy lights and puts snow on the
     * mini player, New Year's Eve hangs stars, late October hangs pumpkin lights and Valentine's
     * Day hangs a heart garland) and nothing on other days.
     */
    fun effectiveFor(s: VibeSettings, calendar: Calendar = Calendar.getInstance()): VibeSettings {
        if (s.decor != Decor.SEASONAL && s.particles != Particles.SEASONAL && s.snow != SnowCap.SEASONAL) return s
        val h = holiday(calendar)
        var out = s
        if (s.decor == Decor.SEASONAL) out = out.copy(decor = h?.decor ?: Decor.NONE)
        if (s.particles == Particles.SEASONAL) out = out.copy(particles = h?.particles ?: Particles.OFF, amount = Amount.LIGHT)
        if (s.snow == SnowCap.SEASONAL) out = out.copy(snow = if (h?.snowcap == true) SnowCap.ON else SnowCap.OFF)
        return out
    }

    /** Today's holiday, if any. */
    fun holiday(calendar: Calendar = Calendar.getInstance()): Holiday? {
        val month = calendar.get(Calendar.MONTH)
        val day = calendar.get(Calendar.DAY_OF_MONTH)
        return when {
            month == Calendar.DECEMBER && day == 31 || month == Calendar.JANUARY && day == 1 ->
                Holiday("New Year", Particles.FIREWORKS, Decor.STARS, false)
            month == Calendar.DECEMBER -> Holiday("Christmas", Particles.SNOW, Decor.LIGHTS, true)
            month == Calendar.OCTOBER && day >= 24 -> Holiday("Halloween", Particles.BATS, Decor.PUMPKINS, false)
            month == Calendar.FEBRUARY && day in 12..14 -> Holiday("Valentine's Day", Particles.HEARTS, Decor.HEARTS, false)
            else -> null
        }
    }

    /** The name of today's holiday, for the editor's note on seasonal choices. */
    fun holidayName(): String? = holiday()?.name

    /** True when the system asks apps to remove animations, or a battery saving mode is on. */
    @JvmStatic
    fun reducedMotion(context: Context): Boolean = com.music.spotui.power.PowerMode.saving(context) || try {
        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Throwable) {
        false
    }

    /** True on phones where effects run at a lower frame rate with fewer particles. */
    @JvmStatic
    fun lite(context: Context): Boolean {
        val saver = try {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
        } catch (_: Throwable) {
            false
        }
        return saver || com.music.spotui.cache.BackgroundBudget.lowEndDevice(context)
    }

    /** One line for the Customize row in Settings: the colours, then the style. */
    @JvmStatic
    fun themeSummary(context: Context): String {
        val style = Lang.t(Looks.active(context).name ?: Looks.PRESETS[0])
        val colours = Lang.t(ThemeStore.currentName(context))
        // A premade design can give its colours and its style the same name.
        return if (colours == style) style else "$colours · $style"
    }
}
