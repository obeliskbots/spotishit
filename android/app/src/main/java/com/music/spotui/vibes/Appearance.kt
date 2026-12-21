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

/**
 * Everything the Customize editor can change, read from the stores that hold it: the Vibes
 * choices, the colour theme and black mode, the interface style, the Home glow and the seek bar.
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
)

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
        if (snapshot.home.isNotEmpty() && com.music.spotui.home.HomeModules.state.value.encode() != snapshot.home) {
            com.music.spotui.home.HomeModules.restore(context, snapshot.home)
        }
    }

    /**
     * Puts the whole look back to how a new install starts: seasonal decorations and no falling
     * effects, Midnight Iris without black mode, the default style, the default Home glow and the
     * default seek bar. Vibrate on taps is the listener's own preference and is kept.
     */
    fun resetAll(context: Context) {
        Vibes.save(context, VibeSettings(haptics = Vibes.saved.haptics))
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
        if (ThemeStore.amoled(context)) ThemeStore.amoled(context, false)
        Looks.prefs(context).edit().remove(LOOK_KEY).commit()
        LookUi.init(context)
        HomeGlow.prefs(context).edit().remove(HomeGlow.KEY).remove(GLOW_CUSTOM).apply()
        SeekStudio.restore(context, "")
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
    fun grow(seed: Int): String = ThemeStore.encode(ThemeStore.generate(seed, 0.6f, 0.5f, 0.5f, 0))

    /** The seed colour of a hue picked on the rainbow strip, from 0 to 360. */
    fun seedForHue(hue: Float): Int = ThemeStore.color(hue, 0.62f, 1f)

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

    /** Applies ready-made interface style [index] ([Looks.PRESETS]) without its colours. */
    fun applyStyle(context: Context, index: Int) {
        if (index !in Looks.PRESETS.indices) return
        if (!Looks.save(context, Looks.sane(Looks.preset(index)))) return
        LookUi.init(context)
    }

    /** Applies the colours [palette] (in [ThemeStore] text format) under [name]. */
    fun applyPalette(context: Context, name: String, palette: String) {
        if (ThemeStore.current(context) != palette || ThemeStore.currentName(context) != name) ThemeStore.apply(context, name, palette)
    }

    /** The black and green colours of the classic Spotify client. */
    val ogSpotifyPalette: String get() = ThemeStore.paletteNamed(ThemeStore.OG_SPOTIFY) ?: ThemeStore.DEFAULT_PALETTE

    /**
     * Makes the app look like the classic Spotify client: its black and green colours, the plain
     * Classic style (a docked tab bar and a plain mini player), no glow behind Home, the thin seek
     * bar, a plain white play button, solid Classic filter chips, and no decorations, falling
     * effects, snow or tap animations.
     * Vibrate on taps is kept. One Undo step puts everything back.
     */
    fun ogSpotify(context: Context) {
        applyPalette(context, ThemeStore.OG_SPOTIFY, ogSpotifyPalette)
        if (ThemeStore.amoled(context)) ThemeStore.amoled(context, false)
        applyStyle(context, Looks.PRESETS.indexOf("Classic").coerceAtLeast(0))
        HomeGlow.set(context, HomeGlow.DARK)
        SeekStudio.restore(context, "")
        Vibes.save(context, VibeSettings(
            decor = Decor.NONE, snow = SnowCap.OFF, particles = Particles.OFF, button = ButtonStyle.CLASSIC,
            glyph = Glyph.FADE, press = Press.OFF, skip = Skip.SLIDE, art = Art.STILL, likeBurst = false,
            tabBounce = false, haptics = Vibes.saved.haptics, chips = ChipStyle.CLASSIC,
        ))
    }

    /** True while the OG Spotify colours are in use. */
    fun isOgSpotify(context: Context): Boolean = ThemeStore.current(context) == ogSpotifyPalette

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
        Decor.NONE, Decor.SEASONAL, Decor.LIGHTS, Decor.DISCO, Decor.STARS, Decor.BUNTING, Decor.BLOSSOM, Decor.JELLYFISH,
    )

    /** The falling effects shown before "See all". */
    val FEATURED_PARTICLES = listOf(
        Particles.OFF, Particles.SEASONAL, Particles.SNOW, Particles.HEARTS, Particles.CONFETTI, Particles.STARS,
        Particles.BUBBLES, Particles.PETALS,
    )

    /** How many glow colours show before "See all": the first seven presets and no glow. */
    const val FEATURED_GLOWS = 8
}
