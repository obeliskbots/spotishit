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
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SeekStudio
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.FontChoice
import kotlin.math.abs

/**
 * Everything the Customize editor can change, read from the stores that hold it: the Vibes
 * choices, the colour theme and black mode, the interface style, the Home glow, the seek bar, the
 * Home layout, the fonts and the styles of Your Library and Now Playing.
 * Two snapshots are equal when the app looks the same, which is how the editor knows whether a
 * tap changed anything, what Undo puts back and whether Cancel has anything to discard.
 */
internal data class AppearanceSnapshot(
    val vibes: VibeSettings,
    val palette: String,
    val paletteName: String,
    val amoled: Boolean,
    val look: String?,
    val glow: Int?,
    val glowCustom: Int?,
    val seek: String,
    /** The Home layout ([com.music.spotui.home.HomeModules.Arrangement.encode]). */
    val home: String = "",
    val fonts: FontChoice = FontChoice(),
    /** The choices for Your Library and Now Playing. */
    val pages: PageStyle = PageStyle(),
    /** Whether Your Library is shown as a grid. */
    val grid: Boolean = false,
) : java.io.Serializable

/** Reads, changes and restores the appearance stores for the Customize editor. */
internal object Appearance {
    private const val LOOK_KEY = "active"
    private const val GLOW_CUSTOM = "custom"

    /** Reads the current appearance. */
    fun capture(context: Context): AppearanceSnapshot {
        Vibes.load(context)
        val glow = HomeGlow.prefs(context)
        return AppearanceSnapshot(
            vibes = Vibes.saved,
            palette = ThemeStore.current(context),
            paletteName = ThemeStore.currentName(context),
            amoled = ThemeStore.amoled(context),
            look = Looks.prefs(context).getString(LOOK_KEY, null),
            glow = if (glow.contains(HomeGlow.KEY)) glow.getInt(HomeGlow.KEY, HomeGlow.DEFAULT) else null,
            glowCustom = if (glow.contains(GLOW_CUSTOM)) glow.getInt(GLOW_CUSTOM, 0) else null,
            seek = SeekStudio.state(context),
            home = com.music.spotui.home.HomeModules.let { it.init(context); it.state.value.encode() },
            fonts = AppFonts.let { it.load(context); it.choice },
            pages = PageStyles.let { it.load(context); it.current },
            grid = PageStyles.grid,
        )
    }

    /** Puts every store back to [snapshot]. Stores that already match are not written. */
    fun restore(context: Context, snapshot: AppearanceSnapshot) {
        if (Vibes.saved != snapshot.vibes) Vibes.save(context, snapshot.vibes)
        if (ThemeStore.current(context) != snapshot.palette || ThemeStore.currentName(context) != snapshot.paletteName) {
            ThemeStore.apply(context, snapshot.paletteName, snapshot.palette)
        }
        if (ThemeStore.amoled(context) != snapshot.amoled) ThemeStore.amoled(context, snapshot.amoled)
        val looks = Looks.prefs(context)
        if (looks.getString(LOOK_KEY, null) != snapshot.look) {
            val edit = looks.edit()
            if (snapshot.look != null) edit.putString(LOOK_KEY, snapshot.look) else edit.remove(LOOK_KEY)
            edit.commit()
            LookUi.init(context)
        }
        val glow = HomeGlow.prefs(context).edit()
        if (snapshot.glow != null) glow.putInt(HomeGlow.KEY, snapshot.glow) else glow.remove(HomeGlow.KEY)
        if (snapshot.glowCustom != null) glow.putInt(GLOW_CUSTOM, snapshot.glowCustom) else glow.remove(GLOW_CUSTOM)
        glow.apply()
        SeekStudio.restore(context, snapshot.seek)
        if (AppFonts.choice != snapshot.fonts) AppFonts.save(context, snapshot.fonts)
        if (PageStyles.current != snapshot.pages) PageStyles.save(context, snapshot.pages)
        if (PageStyles.grid != snapshot.grid) PageStyles.setGrid(context, snapshot.grid)
        if (snapshot.home.isNotEmpty() && com.music.spotui.home.HomeModules.state.value.encode() != snapshot.home) {
            com.music.spotui.home.HomeModules.restore(context, snapshot.home)
        }
    }

    /**
     * Puts the whole look back to how a new install starts: seasonal decorations and no falling
     * effects, Midnight Iris without black mode, the default style, the default Home glow and the
     * default seek bar, Montserrat, and the standard Library and Now Playing. Vibrate on taps, the
     * order of Home and the grid or list of Your Library are the listener's own and are kept.
     */
    fun resetAll(context: Context) {
        Vibes.save(context, VibeSettings(haptics = Vibes.saved.haptics))
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
        if (ThemeStore.amoled(context)) ThemeStore.amoled(context, false)
        Looks.prefs(context).edit().remove(LOOK_KEY).commit()
        LookUi.init(context)
        HomeGlow.prefs(context).edit().remove(HomeGlow.KEY).remove(GLOW_CUSTOM).apply()
        SeekStudio.restore(context, "")
        AppFonts.save(context, FontChoice())
        PageStyles.save(context, PageStyle())
    }

    /** The ten colours the app draws with now, black mode included, in [ThemeStore.ROLES] order. */
    fun palette(): IntArray = IntArray(ThemeStore.DEFAULT.size) { ThemeStore.map(ThemeStore.DEFAULT[it]) }

    /** The ten colours of [palette] (in [ThemeStore] text format) as they would show, black mode included. */
    fun shown(context: Context, palette: String): IntArray {
        val colors = try { ThemeStore.palette(palette) } catch (_: Throwable) { ThemeStore.DEFAULT.clone() }
        return if (ThemeStore.amoled(context) || com.music.spotui.power.PowerMode.extreme(context)) ThemeStore.black(colors) else colors
    }

    /** Name given to colours made from one picked colour. */
    const val OWN_COLOURS = "Your colour"

    /** A full colour theme grown from one [seed] colour, with the editor's balanced settings. */
    fun grow(seed: Int): String = ThemeStore.encode(ColourMatch.around(seed))

    /**
     * Changes the interface style by hand. The result is saved as a style of the listener's own
     * (named Custom), checked by [Looks.sane] so labels and bars keep their room, and applied to
     * the tab bar and mini player at once.
     */
    fun editLook(context: Context, change: (Looks.Look) -> Unit) {
        val look = Looks.active(context).copy("Custom")
        change(look)
        if (!Looks.save(context, Looks.sane(look))) return
        LookUi.init(context)
    }

    /**
     * The settings a ready-made bar style changes: the tab bar, the Now Playing bar and their
     * glass. The song colour of the Now Playing bar, the corners and the cards are chosen on their
     * own.
     */
    private val BAR_KEYS = Looks.KEYS.indices.filter { i ->
        i != Looks.MINI_COLOUR && Looks.KEYS[i].id !in Looks.HIDDEN_KEYS && Looks.KEYS[i].section.let { it == Looks.NAV || it == Looks.MINI || it == Looks.GLASS }
    } + Looks.STRIP

    /** Whether [look] has the bars of [style], with what [Looks.sane] adjusts for the rest of the look. */
    fun hasBars(look: Looks.Look, style: Looks.Look): Boolean =
        withBars(look, style).let { wanted -> BAR_KEYS.all { abs(look.f(it) - wanted.f(it)) < 1e-3f } }

    /** [look] with the bars of [style]. */
    fun withBars(look: Looks.Look, style: Looks.Look): Looks.Look {
        val next = look.copy("Custom")
        BAR_KEYS.forEach { next.set(it, style.f(it)) }
        // The gap at the sides follows the tab bar, except in the classic look, which has its own.
        next.set(Looks.MINI_MARGIN, style.f(Looks.MINI_MARGIN))
        return Looks.sane(next)
    }

    /** Applies the bars of [style] and leaves everything else as it is. */
    fun applyBars(context: Context, style: Looks.Look) {
        if (Looks.save(context, withBars(Looks.active(context), style))) LookUi.init(context)
    }

    /** Applies the colours [palette] (in [ThemeStore] text format) under [name]. */
    fun applyPalette(context: Context, name: String, palette: String) {
        if (ThemeStore.current(context) != palette || ThemeStore.currentName(context) != name) ThemeStore.apply(context, name, palette)
    }

    /** A glow colour for a hue picked on the glow strip, from 0 to 360. */
    fun glowForHue(hue: Float): Int = ThemeStore.color(hue, 0.78f, 0.55f)

    /** The interface style in use. */
    fun look(context: Context): Looks.Look = Looks.active(context)

    /** The Home glow colour in use. */
    fun glow(context: Context): Int = HomeGlow.color(context)

    /** Corner scales offered in the editor, from nearly square to very round. */
    val CORNERS = floatArrayOf(0.5f, 1f, 1.6f, 2.2f)
    val CORNER_NAMES = listOf("Sharp", "Soft", "Round", "Extra round")

    /** The colours shown before "See all", in order: the default first, then OG Spotify. */
    val FEATURED_COLOURS = listOf(
        ThemeStore.DEFAULT_NAME, ThemeStore.OG_SPOTIFY, "Forest Glass", "Warm Vinyl", "Deep Ocean",
        "Rose Noir", "Neon Arcade", "Ember", "Aurora", "Teal",
    )

    /** The hanging decorations shown before "See all". */
    val FEATURED_DECOR = listOf(
        Decor.NONE, Decor.SEASONAL, Decor.CHERRY, Decor.WISTERIA, Decor.ROSES, Decor.SUNFLOWERS, Decor.HOLLY, Decor.NEON, Decor.BALLOONS, Decor.BUTTERFLIES,
        Decor.CANDLES, Decor.AURORA,
    )

    /** The falling effects shown before "See all". */
    val FEATURED_PARTICLES = listOf(
        Particles.OFF, Particles.SEASONAL, Particles.SNOW, Particles.HEARTS, Particles.CONFETTI, Particles.STARS,
        Particles.BUBBLES, Particles.PETALS,
    )
}
