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
import org.json.JSONObject

/**
 * A premade design: a whole look, with colours, bars, corners, fonts, glow, seek bar, buttons,
 * effects and the styles of Home, Your Library and Now Playing made for each other. A design may
 * hang something along the top of the screen, but nothing falls across it. Choosing one
 * replaces all of these. The order of Home and Vibrate on taps stay as the listener set them.
 */
internal class Design(
    val name: String,
    /** The name of a colour theme in [ThemeStore.NAMES], or colours in its text format. */
    colours: String,
    val glow: Int,
    /** The ready-made bars ([Looks.PRESETS]) the design starts from. */
    private val bars: String = "Classic",
    private val seek: String? = null,
    val fonts: FontChoice = FontChoice(),
    val vibes: VibeSettings = VibeSettings(decor = Decor.NONE, snow = SnowCap.OFF),
    pages: PageStyle = PageStyle(),
    private val tune: Looks.Look.() -> Unit = {},
) {
    /** The styles of the pages. Covers have the same shape on Home as in Your Library. */
    val pages: PageStyle = pages.copy(homeCovers = pages.libraryCovers)

    /** The name the colours are saved under, and the colours. */
    val paletteName: String = if (ThemeStore.paletteNamed(colours) != null) colours else name
    val palette: String = ThemeStore.paletteNamed(colours) ?: colours

    /** The interface style of the design. */
    val look: Looks.Look by lazy {
        val base = Looks.preset(Looks.PRESETS.indexOf(bars).coerceAtLeast(0)).copy(name)
        base.palette = null
        base.paletteName = null
        base.tune()
        Looks.sane(base)
    }

    private val seekIndex: Int
        get() = (0 until SeekStudio.presetCount()).firstOrNull { SeekStudio.presetName(it) == seek } ?: -1

    /** Puts the design on the app. */
    fun apply(context: Context) {
        Appearance.applyPalette(context, paletteName, palette)
        if (ThemeStore.amoled(context)) ThemeStore.amoled(context, false)
        if (Looks.save(context, look)) LookUi.init(context)
        HomeGlow.set(context, glow)
        if (seekIndex >= 0) SeekStudio.applyInAccent(context, seekIndex) else SeekStudio.restore(context, "")
        Vibes.save(context, vibes.copy(haptics = Vibes.saved.haptics))
        AppFonts.save(context, fonts.copy(size = AppFonts.choice.size))
        PageStyles.save(context, pages)
    }

    /** True while the app looks like this design. */
    fun inUse(now: AppearanceSnapshot): Boolean =
        now.palette == palette &&
            now.pages == pages &&
            (if (seekIndex >= 0) now.seek.contains("\"name\":\"$seek\"") else now.seek.isEmpty()) &&
            !now.amoled &&
            now.glow == glow &&
            now.fonts.text == fonts.text &&
            now.fonts.titles == fonts.titles &&
            now.vibes.copy(haptics = false) == vibes.copy(haptics = false) &&
            hasLook(now)

    private fun hasLook(now: AppearanceSnapshot): Boolean {
        val saved = now.look ?: return false
        val current = runCatching { Looks.parse(JSONObject(saved)) }.getOrNull() ?: return false
        return current.name == look.name && current.same(look)
    }

    companion object {
        /** The effects a design starts from: nothing hangs, falls or lies on the bars. */
        private fun quiet() = VibeSettings(decor = Decor.NONE, snow = SnowCap.OFF)

        /**
         * The designs in the order the editor lists them. Every value stands on a line of its own,
         * in the order [VibeSettings] and [PageStyle] declare them, so two designs can be compared
         * line by line. A value that is not named stays as those classes set it.
         */
        val ALL: List<Design> by lazy {
            listOf(
                Design(
                    name = "Midnight Iris",
                    colours = "Midnight Iris",
                    glow = HomeGlow.DEFAULT,
                    bars = "Bubblegum",
                    vibes = VibeSettings(),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "OG Spotify",
                    colours = ThemeStore.OG_SPOTIFY,
                    glow = HomeGlow.DARK,
                    bars = "Classic",
                    fonts = FontChoice("figtree"),
                    vibes = quiet().copy(
                        glyph = Glyph.FADE,
                        press = Press.OFF,
                        likeBurst = false,
                        tabBounce = false,
                        chips = ChipStyle.CLASSIC,
                    ),
                    pages = PageStyle(
                        playerBackdrop = PlayerBackdrop.GRADIENT,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                    set(Looks.CORNERS, 0.7f)
                },
                Design(
                    name = "Liquid Glass",
                    colours = "000000 0E0E10 1C1C1E 2C2C2E F5F5F7 A1A1A6 FFFFFF 3A3A3C FF375F B8B8BE",
                    glow = 0xFF3B3F9A.toInt(),
                    bars = "Liquid Glass",
                    seek = "Fine line",
                    fonts = FontChoice("figtree"),
                    vibes = quiet().copy(
                        button = ButtonStyle.GLASS,
                        press = Press.JELLY,
                        likeEffect = LikeEffect.RINGS,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryChips = LibraryChips.GLASS,
                        libraryBackdrop = LibraryBackdrop.COVERS,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ),
                Design(
                    name = "Pitch Black",
                    colours = "000000 0A0A0B 141416 1E1E21 FFFFFF 9A9AA0 FFFFFF 2A2A2E FF4D6A B4B4BA",
                    glow = HomeGlow.DARK,
                    bars = "Classic",
                    seek = "Minimal",
                    fonts = FontChoice("outfit"),
                    vibes = quiet().copy(
                        button = ButtonStyle.MINIMAL,
                        glyph = Glyph.MORPH,
                        tabBounce = false,
                        chips = ChipStyle.OUTLINE,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.COMPACT,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryChips = LibraryChips.TEXT,
                        libraryBackdrop = LibraryBackdrop.PLAIN,
                        playerBackdrop = PlayerBackdrop.PLAIN,
                        coverSize = CoverSize.LARGE,
                    ),
                ) {
                    set(Looks.NAV_LABELS, Looks.HIDDEN.toFloat())
                    set(Looks.NAV_INDICATOR, Looks.DOT.toFloat())
                    set(Looks.NAV_MATERIAL, Looks.SOLID.toFloat())
                    set(Looks.MINI_SHAPE, Looks.DOCK.toFloat())
                    set(Looks.MINI_MATERIAL, Looks.SOLID.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_OFF.toFloat())
                    set(Looks.CORNERS, 0.5f)
                    set(Looks.MINI_ART, 0f)
                },
                Design(
                    name = "Daylight",
                    colours = "FFFFFF F5F5F7 ECECEF E0E0E5 111113 66666C 1A1A1D D2D2D8 E5484D 4E4E54",
                    glow = HomeGlow.DARK,
                    bars = "Classic",
                    seek = "Minimal",
                    fonts = FontChoice("figtree"),
                    vibes = quiet().copy(
                        button = ButtonStyle.MINIMAL,
                        glyph = Glyph.MORPH,
                        likeEffect = LikeEffect.RINGS,
                        chips = ChipStyle.CLASSIC,
                    ),
                    pages = PageStyle(
                        libraryTitle = LibraryTitle.LARGE,
                        libraryBackdrop = LibraryBackdrop.PLAIN,
                        playerBackdrop = PlayerBackdrop.BLUR,
                        coverShadow = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                    set(Looks.NAV_MATERIAL, Looks.SOLID.toFloat())
                },
                Design(
                    name = "Synthwave",
                    colours = "Synthwave",
                    glow = 0xFF7D1F86.toInt(),
                    bars = "Halo",
                    seek = "Prism",
                    fonts = FontChoice("grotesk", "orbitron"),
                    vibes = quiet().copy(
                        decor = Decor.STAGE,
                        button = ButtonStyle.NEON,
                        press = Press.RIPPLE,
                        skip = Skip.ZOOM,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.SPARKS,
                        chips = ChipStyle.NEON,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.OUTLINE,
                        libraryTitle = LibraryTitle.GRADIENT,
                        libraryChips = LibraryChips.OUTLINE,
                        enter = LibraryEnter.SLIDE,
                        playerBackdrop = PlayerBackdrop.DUOTONE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                    set(Looks.CORNERS, 0.8f)
                },
                Design(
                    name = "Spring",
                    colours = "FFF6F8 FFEAEF FFDDE5 FBCCD8 3A1622 82505F B82E60 EFB9C7 C2386A 6B3B4A",
                    glow = 0xFFFFC9D8.toInt(),
                    bars = "Bubble",
                    seek = "Dots",
                    fonts = FontChoice("nunito", "quicksand"),
                    vibes = quiet().copy(
                        decor = Decor.CHERRY,
                        button = ButtonStyle.GRADIENT,
                        glyph = Glyph.POP,
                        press = Press.JELLY,
                        likeEffect = LikeEffect.HEARTS,
                        chips = ChipStyle.CLASSIC,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.FLOWER,
                        libraryTitle = LibraryTitle.LARGE,
                        enter = LibraryEnter.POP,
                        playerBackdrop = PlayerBackdrop.BLUR,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Lilac",
                    colours = "F9F6FF F0EAFE E6DDFC D9CDF8 21163D 5F5380 6B3FD0 CBBBF2 A23FC4 4C4070",
                    glow = 0xFFD3C2FF.toInt(),
                    bars = "Bubblegum",
                    seek = "Fine line",
                    fonts = FontChoice("outfit"),
                    vibes = quiet().copy(
                        decor = Decor.WISTERIA,
                        button = ButtonStyle.GRADIENT,
                        press = Press.BOUNCE,
                        likeEffect = LikeEffect.SPARKS,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.COLOUR,
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryTitle = LibraryTitle.GRADIENT,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.GRADIENT,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                },
                Design(
                    name = "Lemonade",
                    colours = "FFFCEE FFF6D6 FDEDBB F8E19C 2E2708 6B5F33 846300 E8D28A D9480F 564B22",
                    glow = 0xFFFFE680.toInt(),
                    bars = "Halo",
                    seek = "Waveform",
                    fonts = FontChoice("lexend", "baloo"),
                    vibes = quiet().copy(
                        decor = Decor.LEMONS,
                        button = ButtonStyle.SQUARE,
                        glyph = Glyph.SPIN,
                        press = Press.JELLY,
                        skip = Skip.FLIP,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.CLASSIC,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.CIRCLE,
                        libraryTitle = LibraryTitle.LARGE,
                        enter = LibraryEnter.POP,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                    set(Looks.CORNERS, 1.4f)
                },
                Design(
                    name = "Paper",
                    colours = "F6F2E9 EEE8DA E5DDCB D9CFB8 26221A 665E4C 2F6B45 CFC4AB B0502E 4C4536",
                    glow = HomeGlow.DARK,
                    bars = "Classic",
                    seek = "Minimal",
                    fonts = FontChoice("lora", "playfair"),
                    vibes = quiet().copy(
                        decor = Decor.IVY,
                        button = ButtonStyle.RING,
                        glyph = Glyph.FADE,
                        press = Press.OFF,
                        tabBounce = false,
                        chips = ChipStyle.OUTLINE,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.OUTLINE,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryChips = LibraryChips.TEXT,
                        libraryBackdrop = LibraryBackdrop.PLAIN,
                        playerBackdrop = PlayerBackdrop.PLAIN,
                        coverShadow = true,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.SURFACES, 2f)
                    set(Looks.CORNERS, 0.6f)
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                    set(Looks.NAV_MATERIAL, Looks.SOLID.toFloat())
                },
                Design(
                    name = "Vinyl Café",
                    colours = "Lo-fi Café",
                    glow = 0xFF8A4A22.toInt(),
                    bars = "Bubble",
                    seek = "Minimal",
                    fonts = FontChoice("lora", "playfair"),
                    vibes = quiet().copy(
                        decor = Decor.RECORDS,
                        button = ButtonStyle.RING,
                        skip = Skip.SPIN,
                        art = Art.VINYL,
                        chips = ChipStyle.TABS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.CIRCLE,
                        libraryTitle = LibraryTitle.LARGE,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.NAV_INDICATOR, Looks.LINE.toFloat())
                    set(Looks.NAV_COLOR, 1f)
                    set(Looks.CORNERS, 1.3f)
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Sakura",
                    colours = "Sakura",
                    glow = 0xFF8C2F5E.toInt(),
                    bars = "Bubblegum",
                    seek = "Waveform",
                    fonts = FontChoice("nunito", "fredoka"),
                    vibes = quiet().copy(
                        decor = Decor.BLOSSOM,
                        button = ButtonStyle.GRADIENT,
                        press = Press.JELLY,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.LARGE,
                        libraryCovers = CoverShape.FLOWER,
                        enter = LibraryEnter.RISE,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Hanami Night",
                    colours = "0F0B18 19132A 251C3B 35294F FBF2FA C3AECB FFA9CC 4A3A66 B79BFF D9C6E0",
                    glow = 0xFF3B2468.toInt(),
                    bars = "Halo",
                    seek = "Prism",
                    fonts = FontChoice("quicksand", "lora"),
                    vibes = quiet().copy(
                        decor = Decor.CHERRY,
                        button = ButtonStyle.NEON,
                        skip = Skip.FADE,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.HEARTS,
                        chips = ChipStyle.NEON,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.OUTLINE,
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryTitle = LibraryTitle.GLOW,
                        libraryChips = LibraryChips.OUTLINE,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Wisteria Lane",
                    colours = "120E1C 1D1730 2A2244 3A3059 F6F0FF BFB1DC C6A5FF 4C3F73 8FD694 D3C6EC",
                    glow = 0xFF5B3F9E.toInt(),
                    bars = "Bubblegum",
                    seek = "Wide dots",
                    fonts = FontChoice("quicksand", "playfair"),
                    vibes = quiet().copy(
                        decor = Decor.WISTERIA,
                        button = ButtonStyle.GLASS,
                        press = Press.JELLY,
                        art = Art.BREATHE,
                        likeEffect = LikeEffect.HEARTS,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryChips = LibraryChips.GLASS,
                        enter = LibraryEnter.RISE,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Rose Garden",
                    colours = "160B10 23121A 321B26 452636 FFF1F3 D9AEB9 FF7C99 5E3445 7FC38B E3C1CA",
                    glow = 0xFF7D1F3D.toInt(),
                    bars = "Bubble",
                    seek = "Waveform",
                    fonts = FontChoice("lora", "playfair"),
                    vibes = quiet().copy(
                        decor = Decor.ROSES,
                        button = ButtonStyle.GRADIENT,
                        skip = Skip.FADE,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.HEARTS,
                        chips = ChipStyle.TABS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.LARGE,
                        libraryCovers = CoverShape.CIRCLE,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryChips = LibraryChips.OUTLINE,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        coverShadow = true,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                    set(Looks.CORNERS, 1.3f)
                },
                Design(
                    name = "Sunflower",
                    colours = "14110A 201B0F 2E2716 423821 FFF9E6 D3C294 FFC52E 5C4E2B 7FB24A E2D5AF",
                    glow = 0xFF7A5A10.toInt(),
                    bars = "Bubble",
                    seek = "Wide dots",
                    fonts = FontChoice("nunito", "fredoka"),
                    vibes = quiet().copy(
                        decor = Decor.SUNFLOWERS,
                        button = ButtonStyle.GRADIENT,
                        glyph = Glyph.SPIN,
                        press = Press.JELLY,
                        skip = Skip.SPIN,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.ICONS,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.LARGE,
                        libraryCovers = CoverShape.FLOWER,
                        enter = LibraryEnter.POP,
                        playerBackdrop = PlayerBackdrop.LIVING,
                        playerCover = CoverShape.FLOWER,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Orchid",
                    colours = "150C17 211425 301E36 432B4B FFF2FC D3AED2 F07BD0 5A3C63 FFC48A E2C6E2",
                    glow = 0xFF6E2470.toInt(),
                    bars = "Liquid Glass",
                    seek = "Fine line",
                    fonts = FontChoice("figtree", "playfair"),
                    vibes = quiet().copy(
                        decor = Decor.ORCHIDS,
                        button = ButtonStyle.GLASS,
                        press = Press.RIPPLE,
                        skip = Skip.FADE,
                        art = Art.BREATHE,
                        likeEffect = LikeEffect.SPARKS,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.CIRCLE,
                        libraryTitle = LibraryTitle.GRADIENT,
                        libraryChips = LibraryChips.GLASS,
                        playerBackdrop = PlayerBackdrop.BLUR,
                        playerCover = CoverShape.SQUIRCLE,
                        coverShadow = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Lemon Grove",
                    colours = "10170F 1A2418 263424 344731 FBFBE8 B9C7A4 FFDC3E 47603F 8FD15F D2DCC0",
                    glow = 0xFF3F6B2A.toInt(),
                    bars = "Halo",
                    seek = "Fine line",
                    fonts = FontChoice("nunito", "baloo"),
                    vibes = quiet().copy(
                        decor = Decor.LEMONS,
                        button = ButtonStyle.RING,
                        glyph = Glyph.POP,
                        press = Press.JELLY,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.ICONS,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.LEAF,
                        enter = LibraryEnter.POP,
                        playerBackdrop = PlayerBackdrop.LIVING,
                        playerCover = CoverShape.LEAF,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                    set(Looks.NAV_INDICATOR, Looks.CAPSULE.toFloat())
                },
                Design(
                    name = "Jungle",
                    colours = "07130E 0F2018 173024 214434 EDFFF4 9FC7B0 5CE08D 2D5A45 FF7F8E B9D8C6",
                    glow = 0xFF0F5C3C.toInt(),
                    bars = "Liquid Glass",
                    seek = "Segments",
                    fonts = FontChoice("outfit", "syne"),
                    vibes = quiet().copy(
                        decor = Decor.TROPICAL,
                        button = ButtonStyle.GLASS,
                        press = Press.RIPPLE,
                        skip = Skip.ZOOM,
                        likeEffect = LikeEffect.STARS,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.COLOUR,
                        libraryCovers = CoverShape.LEAF,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryBackdrop = LibraryBackdrop.COVERS,
                        playerBackdrop = PlayerBackdrop.BLUR,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Glass Garden",
                    colours = "0B110D 131C16 1D2A21 2B3C30 F1FBF2 AAC3AF A8E07A 3E5746 E7C27A C5D8C8",
                    glow = 0xFF24492F.toInt(),
                    bars = "Liquid Glass",
                    seek = "Dots",
                    fonts = FontChoice("lexend", "quicksand"),
                    vibes = quiet().copy(
                        decor = Decor.GARDENS,
                        button = ButtonStyle.GLASS,
                        press = Press.RIPPLE,
                        art = Art.FLOAT,
                        likeEffect = LikeEffect.RINGS,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.CIRCLE,
                        libraryChips = LibraryChips.GLASS,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.BLUR,
                        playerCover = CoverShape.CIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Marigold",
                    colours = "190D05 28160A 3A2211 50311A FFF4E3 DDB98E FFA726 6B4423 FF5E5E E8CBA6",
                    glow = 0xFF9A3F0C.toInt(),
                    bars = "Bubble",
                    seek = "Peaks",
                    fonts = FontChoice("baloo"),
                    vibes = quiet().copy(
                        decor = Decor.MARIGOLDS,
                        button = ButtonStyle.GRADIENT,
                        glyph = Glyph.SPIN,
                        press = Press.BOUNCE,
                        skip = Skip.SPIN,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.CLASSIC,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.FLOWER,
                        libraryTitle = LibraryTitle.GRADIENT,
                        enter = LibraryEnter.POP,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        playerCover = CoverShape.FLOWER,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                },
                Design(
                    name = "Maple",
                    colours = "160C08 24140D 341E14 4A2C1D FFF3EA D8B09A FF8242 63402D FFC04A E5C7B5",
                    glow = 0xFF7F2413.toInt(),
                    bars = "Bubblegum",
                    seek = "Fine line",
                    fonts = FontChoice("figtree", "lora"),
                    vibes = quiet().copy(
                        decor = Decor.MAPLE,
                        button = ButtonStyle.RING,
                        skip = Skip.DROP,
                        art = Art.BREATHE,
                        likeEffect = LikeEffect.STARS,
                        chips = ChipStyle.OUTLINE,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.OUTLINE,
                        libraryCovers = CoverShape.LEAF,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryChips = LibraryChips.OUTLINE,
                        playerBackdrop = PlayerBackdrop.GRADIENT,
                        playerCover = CoverShape.LEAF,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Butterfly",
                    colours = "0C1220 151D33 202B49 2D3B61 F2F6FF AAB9DB 7CB8FF 3D4F80 FF9BD2 C5D0EA",
                    glow = 0xFF2F4F9E.toInt(),
                    bars = "Bubblegum",
                    seek = "Prism",
                    fonts = FontChoice("fredoka"),
                    vibes = quiet().copy(
                        decor = Decor.BUTTERFLIES,
                        button = ButtonStyle.GRADIENT,
                        press = Press.JELLY,
                        skip = Skip.FLIP,
                        art = Art.FLOAT,
                        likeEffect = LikeEffect.HEARTS,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.OUTLINE,
                        libraryCovers = CoverShape.CIRCLE,
                        libraryTitle = LibraryTitle.GRADIENT,
                        enter = LibraryEnter.FLIP,
                        playerBackdrop = PlayerBackdrop.DUOTONE,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Candlelight",
                    colours = "120C07 1D140C 2A1E12 3B2B1B FFF3DD CBB08C FFC163 57411F FF8A4C DCC5A2",
                    glow = HomeGlow.DARK,
                    bars = "Halo",
                    seek = "Fine line",
                    fonts = FontChoice("figtree", "cinzel"),
                    vibes = quiet().copy(
                        decor = Decor.CANDLES,
                        button = ButtonStyle.RING,
                        skip = Skip.FADE,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.SPARKS,
                        tabBounce = false,
                        chips = ChipStyle.OUTLINE,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.OUTLINE,
                        libraryTitle = LibraryTitle.GLOW,
                        libraryChips = LibraryChips.OUTLINE,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        coverShadow = true,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.CORNERS, 0.7f)
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Neon Alley",
                    colours = "08070D 110F1A 1B1829 2A2540 F8F5FF A9A2C6 FF3D81 3B3460 25D8FF C4BEDC",
                    glow = HomeGlow.DARK,
                    bars = "Halo",
                    seek = "Segments",
                    fonts = FontChoice("grotesk", "unbounded"),
                    vibes = quiet().copy(
                        decor = Decor.NEON,
                        button = ButtonStyle.NEON,
                        press = Press.RIPPLE,
                        skip = Skip.ZOOM,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.SPARKS,
                        chips = ChipStyle.NEON,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.OUTLINE,
                        libraryTitle = LibraryTitle.OUTLINE,
                        libraryChips = LibraryChips.OUTLINE,
                        enter = LibraryEnter.SLIDE,
                        playerBackdrop = PlayerBackdrop.DUOTONE,
                    ),
                ) {
                    set(Looks.CORNERS, 0.7f)
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Northern Lights",
                    colours = "060B14 0D1622 152233 203147 EDFBFF 9DBBCB 5BF5C0 2C4660 B48CFF B9D2DE",
                    glow = HomeGlow.DARK,
                    bars = "Liquid Glass",
                    seek = "Prism",
                    fonts = FontChoice("lexend", "syne"),
                    vibes = quiet().copy(
                        decor = Decor.AURORA,
                        button = ButtonStyle.GLASS,
                        press = Press.RIPPLE,
                        skip = Skip.FADE,
                        likeEffect = LikeEffect.STARS,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryTitle = LibraryTitle.GRADIENT,
                        libraryChips = LibraryChips.GLASS,
                        playerBackdrop = PlayerBackdrop.BLUR,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Balloon Ride",
                    colours = "0C1420 14202F 1E2E42 2B405A F3F9FF A9C0D8 6CC4FF 3A5574 FFB45C C6D7E8",
                    glow = 0xFF2A6AA8.toInt(),
                    bars = "Bubblegum",
                    seek = "Fine line",
                    fonts = FontChoice("baloo"),
                    vibes = quiet().copy(
                        decor = Decor.BALLOONS,
                        button = ButtonStyle.GRADIENT,
                        glyph = Glyph.POP,
                        press = Press.JELLY,
                        skip = Skip.DROP,
                        art = Art.FLOAT,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.COLOUR,
                        libraryCovers = CoverShape.SQUIRCLE,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.LIVING,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Umbrella Street",
                    colours = "101116 1A1C24 262934 363A48 FAFAFF B7BBCB FFC02E 494E60 FF6F91 D0D3DF",
                    glow = 0xFF3E4A7A.toInt(),
                    bars = "Bubble",
                    seek = "Prism",
                    fonts = FontChoice("outfit", "fredoka"),
                    vibes = quiet().copy(
                        decor = Decor.UMBRELLAS,
                        button = ButtonStyle.SQUARE,
                        glyph = Glyph.FLIP,
                        press = Press.BOUNCE,
                        skip = Skip.FLIP,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.SEGMENTED,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.COLOUR,
                        libraryTitle = LibraryTitle.LARGE,
                        enter = LibraryEnter.FLIP,
                        playerBackdrop = PlayerBackdrop.GRADIENT,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                },
                Design(
                    name = "Dreamcatcher",
                    colours = "17110F 241B18 332622 463530 FFF6EC D2B7A2 5FD6C8 5E483E FF9FA8 E2CDBB",
                    glow = 0xFF6B3A2E.toInt(),
                    bars = "Bubble",
                    seek = "Dots",
                    fonts = FontChoice("nunito", "lora"),
                    vibes = quiet().copy(
                        decor = Decor.DREAMCATCHERS,
                        button = ButtonStyle.RING,
                        skip = Skip.DROP,
                        art = Art.FLOAT,
                        likeEffect = LikeEffect.RINGS,
                        chips = ChipStyle.SEGMENTED,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.LARGE,
                        libraryCovers = CoverShape.CIRCLE,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.LIVING,
                        playerCover = CoverShape.CIRCLE,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Deep Sea",
                    colours = "Deep Ocean",
                    glow = 0xFF1F5C99.toInt(),
                    bars = "Halo",
                    seek = "Waveform",
                    fonts = FontChoice("quicksand"),
                    vibes = quiet().copy(
                        decor = Decor.JELLYFISH,
                        button = ButtonStyle.GLASS,
                        art = Art.FLOAT,
                        likeEffect = LikeEffect.RINGS,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryChips = LibraryChips.GLASS,
                        libraryBackdrop = LibraryBackdrop.COLOUR,
                        playerBackdrop = PlayerBackdrop.LIVING,
                        playerCover = CoverShape.SQUIRCLE,
                    ),
                ) {
                    set(Looks.MINI_SHAPE, Looks.PILL.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Arcade",
                    colours = "0B0B14 14142A 1E1E3C 29294F F6F6FF A2A2D0 FFE14D 3B3B72 FF4D8D C0C0E4",
                    glow = 0xFF3B3F9A.toInt(),
                    bars = "Classic",
                    seek = "Segments",
                    fonts = FontChoice("pixel"),
                    vibes = quiet().copy(
                        button = ButtonStyle.SQUARE,
                        glyph = Glyph.POP,
                        press = Press.BOUNCE,
                        skip = Skip.DROP,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.ICONS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.SQUARE,
                        enter = LibraryEnter.POP,
                        playerBackdrop = PlayerBackdrop.DUOTONE,
                        playerCover = CoverShape.SQUARE,
                    ),
                ) {
                    set(Looks.CORNERS, 0.3f)
                    set(Looks.NAV_MATERIAL, Looks.SOLID.toFloat())
                    set(Looks.NAV_INDICATOR, Looks.CAPSULE.toFloat())
                    set(Looks.NAV_ROUND, 0f)
                    set(Looks.NAV_COLOR, 3f)
                    set(Looks.MINI_MATERIAL, Looks.TINTED.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                },
                Design(
                    name = "Terminal",
                    colours = "050805 0B110B 121A12 1A251A 8CFF9E 4FA85D 3DFF6E 234D2B B6FF3D 6BC97A",
                    glow = HomeGlow.DARK,
                    bars = "Classic",
                    seek = "Minimal",
                    fonts = FontChoice("jetbrains"),
                    vibes = quiet().copy(
                        button = ButtonStyle.MINIMAL,
                        glyph = Glyph.FADE,
                        press = Press.OFF,
                        skip = Skip.INSTANT,
                        likeBurst = false,
                        tabBounce = false,
                        chips = ChipStyle.OUTLINE,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.COMPACT,
                        libraryCovers = CoverShape.SQUARE,
                        libraryTitle = LibraryTitle.SMALL,
                        libraryChips = LibraryChips.TEXT,
                        libraryBackdrop = LibraryBackdrop.PLAIN,
                        playerBackdrop = PlayerBackdrop.PLAIN,
                        playerCover = CoverShape.SQUARE,
                    ),
                ) {
                    set(Looks.CORNERS, 0.3f)
                    set(Looks.SURFACES, 2f)
                    set(Looks.NAV_MATERIAL, Looks.OUTLINE.toFloat())
                    set(Looks.NAV_INDICATOR, Looks.LINE.toFloat())
                    set(Looks.MINI_MATERIAL, Looks.OUTLINE.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_OFF.toFloat())
                    set(Looks.MINI_ART, 0f)
                },
                Design(
                    name = "Candy",
                    colours = "1D1226 291A36 372448 46305B FFF3FB D6B4DE FF8AD8 5C3F76 7CF0E0 E6CBEA",
                    glow = 0xFF9A1F6C.toInt(),
                    bars = "Bubble",
                    seek = "Wide dots",
                    fonts = FontChoice("fredoka", "baloo"),
                    vibes = quiet().copy(
                        decor = Decor.BUNTING,
                        button = ButtonStyle.CANDY,
                        glyph = Glyph.POP,
                        press = Press.JELLY,
                        skip = Skip.FLIP,
                        art = Art.BREATHE,
                        likeEffect = LikeEffect.CONFETTI,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.PILLS,
                        rows = LibraryRows.COLOUR,
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryTitle = LibraryTitle.GRADIENT,
                        enter = LibraryEnter.POP,
                        playerCover = CoverShape.SQUIRCLE,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Frost",
                    colours = "Frostbite",
                    glow = 0xFF1F6E8C.toInt(),
                    bars = "Liquid Glass",
                    seek = "Fine line",
                    fonts = FontChoice("lexend"),
                    vibes = quiet().copy(
                        decor = Decor.ICICLES,
                        snow = SnowCap.ON,
                        button = ButtonStyle.GLASS,
                        likeEffect = LikeEffect.SPARKS,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        libraryChips = LibraryChips.GLASS,
                        libraryBackdrop = LibraryBackdrop.COVERS,
                        playerBackdrop = PlayerBackdrop.BLUR,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Galaxy",
                    colours = "Galaxy",
                    glow = 0xFF3B2F9A.toInt(),
                    bars = "Halo",
                    seek = "Prism",
                    fonts = FontChoice("outfit", "syne"),
                    vibes = quiet().copy(
                        decor = Decor.PLANETS,
                        button = ButtonStyle.RING,
                        skip = Skip.ZOOM,
                        art = Art.FLOAT,
                        likeEffect = LikeEffect.STARS,
                        chips = ChipStyle.AURORA,
                    ),
                    pages = PageStyle(
                        libraryCovers = CoverShape.CIRCLE,
                        libraryTitle = LibraryTitle.GLOW,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        playerCover = CoverShape.CIRCLE,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.MINI_SHAPE, Looks.PILL.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Champagne",
                    colours = "Champagne",
                    glow = 0xFF7A5A1A.toInt(),
                    bars = "Bubblegum",
                    seek = "Minimal",
                    fonts = FontChoice("figtree", "cinzel"),
                    vibes = quiet().copy(
                        decor = Decor.CRYSTALS,
                        button = ButtonStyle.RING,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.SPARKS,
                        tabBounce = false,
                        chips = ChipStyle.TABS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.LARGE,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryChips = LibraryChips.TEXT,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        coverShadow = true,
                        titleCentred = true,
                    ),
                ) {
                    set(Looks.CORNERS, 0.6f)
                    set(Looks.MINI_COLOUR, Looks.SONG_OFF.toFloat())
                },
                Design(
                    name = "Poster",
                    colours = "101010 1A1A1A 252525 303030 FFFFFF B0B0B0 FF3B30 404040 FFD60A C4C4C4",
                    glow = 0xFF9A1F1F.toInt(),
                    bars = "Classic",
                    seek = "Fine line",
                    fonts = FontChoice("outfit", "unbounded"),
                    vibes = quiet().copy(
                        button = ButtonStyle.SQUARE,
                        press = Press.BOUNCE,
                        skip = Skip.FLIP,
                        likeEffect = LikeEffect.RINGS,
                        chips = ChipStyle.SEGMENTED,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.LARGE,
                        libraryTitle = LibraryTitle.LARGE,
                        playerBackdrop = PlayerBackdrop.GRADIENT,
                        playerCover = CoverShape.SQUARE,
                        coverSize = CoverSize.LARGE,
                        titleSize = TitleSize.HUGE,
                    ),
                ) {
                    set(Looks.CORNERS, 0.3f)
                    set(Looks.NAV_MATERIAL, Looks.SOLID.toFloat())
                    set(Looks.NAV_INDICATOR, Looks.LINE.toFloat())
                    set(Looks.NAV_COLOR, 1f)
                    set(Looks.MINI_SHAPE, Looks.DOCK.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                },
                Design(
                    name = "Sketchbook",
                    colours = "1B1A18 262420 33302A 403C34 F7F2E8 C2B9A8 FFD98A 544F45 FF9E7A D8D0C2",
                    glow = HomeGlow.DARK,
                    bars = "Classic",
                    seek = "Dots",
                    fonts = FontChoice("caveat"),
                    vibes = quiet().copy(
                        decor = Decor.CRANES,
                        button = ButtonStyle.RING,
                        glyph = Glyph.SPIN,
                        chips = ChipStyle.OUTLINE,
                    ),
                    pages = PageStyle(
                        shortcuts = ShortcutStyle.OUTLINE,
                        rows = LibraryRows.OUTLINE,
                        libraryCovers = CoverShape.LEAF,
                        libraryTitle = LibraryTitle.LARGE,
                        libraryChips = LibraryChips.OUTLINE,
                        playerBackdrop = PlayerBackdrop.PLAIN,
                        playerCover = CoverShape.LEAF,
                    ),
                ) {
                    set(Looks.SURFACES, 2f)
                    set(Looks.CORNERS, 1.6f)
                    set(Looks.NAV_LAYOUT, Looks.FLOATING.toFloat())
                    set(Looks.NAV_MATERIAL, Looks.OUTLINE.toFloat())
                    set(Looks.NAV_INDICATOR, Looks.DOT.toFloat())
                    set(Looks.NAV_LIFT, 6f)
                    set(Looks.MINI_MATERIAL, Looks.OUTLINE.toFloat())
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
                Design(
                    name = "Pumpkin Night",
                    colours = "Pumpkin Night",
                    glow = 0xFF8A3A0A.toInt(),
                    bars = "Bubble",
                    seek = "Peaks",
                    fonts = FontChoice("grotesk", "syne"),
                    vibes = quiet().copy(
                        decor = Decor.PUMPKINS,
                        button = ButtonStyle.NEON,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.SPARKS,
                        chips = ChipStyle.NEON,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.COLOUR,
                        libraryCovers = CoverShape.HEXAGON,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_GLOW.toFloat())
                },
                Design(
                    name = "Candy Cane",
                    colours = "Candy Cane",
                    glow = 0xFF7A1428.toInt(),
                    bars = "Bubblegum",
                    seek = "Fine line",
                    fonts = FontChoice("nunito", "baloo"),
                    vibes = quiet().copy(
                        decor = Decor.LIGHTS,
                        snow = SnowCap.ON,
                        button = ButtonStyle.CANDY,
                        chips = ChipStyle.GLASS,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        enter = LibraryEnter.RISE,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_FULL.toFloat())
                },
                Design(
                    name = "Holly",
                    colours = "0A130D 122018 1B2E23 294333 F6FFF6 ACC8B2 FF5A5F 385A45 F5C65B C8DBCB",
                    glow = 0xFF14502C.toInt(),
                    bars = "Halo",
                    seek = "Waveform",
                    fonts = FontChoice("nunito", "playfair"),
                    vibes = quiet().copy(
                        decor = Decor.HOLLY,
                        snow = SnowCap.ON,
                        button = ButtonStyle.GRADIENT,
                        press = Press.BOUNCE,
                        art = Art.GLOW,
                        likeEffect = LikeEffect.STARS,
                        chips = ChipStyle.CLASSIC,
                    ),
                    pages = PageStyle(
                        rows = LibraryRows.CARDS,
                        libraryCovers = CoverShape.SQUIRCLE,
                        libraryTitle = LibraryTitle.LARGE,
                        enter = LibraryEnter.RISE,
                        playerBackdrop = PlayerBackdrop.SPOTLIGHT,
                        coverShadow = true,
                    ),
                ) {
                    set(Looks.MINI_COLOUR, Looks.SONG_SOFT.toFloat())
                },
            )
        }
    }
}
