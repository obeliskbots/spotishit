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

/**
 * The colours one widget is drawn with.
 *
 * [fill] and [gradient] are the two background layers with their opacity (0 to 255; a gradient
 * opacity of 0 hides that layer). [artwork] shows the blurred cover under them. [text] and
 * [secondary] are for the title and the smaller lines, [icon] for the plain buttons, [accent] and
 * [onAccent] for the round play button, and [chip] with [chipAlpha] for pills and the DJ chip.
 * [lightProgress] selects the progress bar drawn for dark backgrounds.
 */
internal data class WidgetColors(
    val fill: Int,
    val fillAlpha: Int,
    val gradient: Int,
    val gradientAlpha: Int,
    val artwork: Boolean,
    val text: Int,
    val secondary: Int,
    val icon: Int,
    val accent: Int,
    val onAccent: Int,
    val chip: Int,
    val chipAlpha: Int,
    val lightProgress: Boolean,
)

/**
 * Colours the style choices need from outside: the current cover's tint ends and accent, the
 * app theme, and the wallpaper colours on Android 12 and later.
 */
internal data class ColorSources(
    val albumTop: Int,
    val albumBottom: Int,
    /** A vivid colour from the cover, or null when the cover has none. */
    val albumAccent: Int?,
    val appSurface: Int,
    val appBackground: Int,
    val appAccent: Int,
    /** Wallpaper colours: neutral background, accent and a deeper accent, or null below Android 12. */
    val systemNeutral: Int? = null,
    val systemAccent: Int? = null,
    val systemDeep: Int? = null,
    /** True while the system is in dark mode. */
    val night: Boolean = true,
    /** The wallpaper's main colour (Android 8.1 and later), or null when it is not known. */
    val wallpaper: Int? = null,
)

/** Turns a [WidgetStyle] and the [ColorSources] into [WidgetColors]. Pure, so it is unit tested. */
internal object WidgetPalette {
    private val NEAR_WHITE = 0xfff5f5f7.toInt()
    private val NEAR_BLACK = 0xff121214.toInt()

    /** Stand-in for a wallpaper whose colour is not known; most home screens are dark. */
    private val DARK_WALLPAPER = 0xff202020.toInt()

    fun resolve(style: WidgetStyle, sources: ColorSources): WidgetColors {
        val opacity = (style.opacity.coerceIn(0, 100) * 255) / 100
        val wall = sources.wallpaper?.let { it or 0xff000000.toInt() } ?: DARK_WALLPAPER
        // An accent chosen in the studio replaces the cover's or the theme's.
        val pick = style.accent.takeIf { it != 0 }
        return when (style.theme) {
            WidgetConfig.THEME_ARTWORK -> {
                // The cover shows through; the dark layer keeps white text readable at any opacity.
                val dim = 60 + (style.opacity.coerceIn(0, 100) * 120) / 100
                val cover = mix(sources.albumTop, sources.albumBottom)
                build(0xff000000.toInt(), dim, sources.albumBottom, dim / 2, artwork = true, under = cover, accentFrom = pick ?: sources.albumAccent)
            }
            WidgetConfig.THEME_APP ->
                build(sources.appSurface, opacity, sources.appBackground, opacity, under = wall, accentFrom = pick ?: sources.appAccent)
            WidgetConfig.THEME_SYSTEM -> {
                val neutral = sources.systemNeutral ?: sources.appSurface
                val deep = sources.systemDeep ?: sources.appBackground
                build(neutral, opacity, deep, opacity / 2, under = wall, accentFrom = pick ?: sources.systemAccent ?: sources.appAccent)
            }
            WidgetConfig.THEME_DARK ->
                build(0xff1d1d21.toInt(), opacity, 0xff0d0d0f.toInt(), opacity, under = wall, accentFrom = pick ?: sources.albumAccent)
            WidgetConfig.THEME_BLACK ->
                build(0xff000000.toInt(), opacity, 0, 0, under = wall, accentFrom = pick ?: sources.albumAccent)
            WidgetConfig.THEME_LIGHT ->
                build(0xfff7f7f9.toInt(), opacity, 0xffe6e6ec.toInt(), opacity, under = wall, accentFrom = pick ?: sources.albumAccent)
            WidgetConfig.THEME_CLEAR -> {
                val alpha = (style.opacity.coerceIn(0, 100) * 110) / 100
                build(0xff000000.toInt(), alpha, 0, 0, under = wall, accentFrom = pick ?: sources.albumAccent)
            }
            else -> build(sources.albumTop, opacity, sources.albumBottom, opacity, under = wall, accentFrom = pick ?: sources.albumAccent)
        }
    }

    /** Whether the colours of [style] change with the wallpaper or with the system's light and dark mode. */
    fun followsPhone(style: WidgetStyle, sources: ColorSources): Boolean {
        fun on(color: Int) = resolve(
            style,
            sources.copy(systemNeutral = color, systemAccent = color, systemDeep = color, wallpaper = color),
        )
        return on(0xff000000.toInt()) != on(0xffffffff.toInt())
    }

    /**
     * The colour the text sits on: [fill] at [fillAlpha] over [gradient] at [gradientAlpha] over
     * [under] (the wallpaper, or the blurred cover for the artwork style).
     */
    fun effective(fill: Int, fillAlpha: Int, gradient: Int, gradientAlpha: Int, under: Int): Int {
        val withGradient = if (gradientAlpha > 0) mix(under, gradient, gradientAlpha.coerceIn(0, 255) / 255f) else under
        return if (fillAlpha > 0) mix(withGradient, fill, fillAlpha.coerceIn(0, 255) / 255f) else withGradient
    }

    /**
     * Builds the colours for the layers drawn over [under]. Text is black or white, whichever
     * reads better on the blended background; the accent is [accentFrom] when it stands out from
     * the background, otherwise the text colour.
     */
    private fun build(
        fill: Int,
        fillAlpha: Int,
        gradient: Int,
        gradientAlpha: Int,
        artwork: Boolean = false,
        under: Int,
        accentFrom: Int?,
    ): WidgetColors {
        val effective = effective(fill, fillAlpha, gradient, gradientAlpha, under)
        val text = onColor(effective)
        val dark = WidgetRules.luminance(text) > 0.5
        val secondary = WidgetRules.withAlpha(text, if (dark) 0xb8 else 0xa8)
        val candidate = accentFrom?.let { readableAccent(it, effective) }
        val accent = candidate ?: text
        val onAccent = onColor(accent)
        return WidgetColors(
            fill = fill,
            fillAlpha = fillAlpha.coerceIn(0, 255),
            gradient = gradient,
            gradientAlpha = gradientAlpha.coerceIn(0, 255),
            artwork = artwork,
            text = text,
            secondary = secondary,
            icon = text,
            accent = accent,
            onAccent = onAccent,
            chip = text,
            chipAlpha = if (dark) 0x24 else 0x16,
            lightProgress = dark,
        )
    }

    /**
     * Black or white text for [background], whichever reads better. The softer near-black and
     * near-white are used when they reach a 4.5:1 contrast; on mid-tones that they cannot serve,
     * pure black or white is used, which always reaches it.
     */
    fun onColor(background: Int): Int {
        val darkText = WidgetRules.contrast(background, NEAR_BLACK) > WidgetRules.contrast(background, NEAR_WHITE)
        val soft = if (darkText) NEAR_BLACK else NEAR_WHITE
        if (WidgetRules.contrast(background, soft) >= 4.5) return soft
        return if (darkText) 0xff000000.toInt() else 0xffffffff.toInt()
    }

    /**
     * Makes [color] usable as the play button colour on [background]: lightened or darkened in
     * steps until it reaches a 2.4:1 contrast, or null when it cannot get there.
     */
    fun readableAccent(color: Int, background: Int): Int? {
        val opaque = color or 0xff000000.toInt()
        if (WidgetRules.contrast(opaque, background) >= 2.4) return opaque
        val lighten = WidgetRules.luminance(background) < 0.25
        var current = opaque
        repeat(6) {
            current = if (lighten) mix(current, 0xffffffff.toInt(), 0.25f) else mix(current, 0xff000000.toInt(), 0.25f)
            if (WidgetRules.contrast(current, background) >= 2.4) return current
        }
        return null
    }

    /**
     * A bright, saturated version of [color] for the light around the artwork; Spotishit red when
     * [color] is null or close to grey, because a grey light reads as a smudge.
     */
    fun vivid(color: Int?): Int {
        if (color == null) return WidgetConfig.RED
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        if (hsv[1] < 0.18f) return WidgetConfig.RED
        hsv[1] = maxOf(hsv[1], 0.78f)
        hsv[2] = maxOf(hsv[2], 0.92f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    /** The colour [amount] of the way from [from] to [to]; 0.5 when [amount] is left out. */
    fun mix(from: Int, to: Int, amount: Float = 0.5f): Int {
        val keep = 1f - amount
        val r = (((from shr 16) and 0xff) * keep + ((to shr 16) and 0xff) * amount).toInt()
        val g = (((from shr 8) and 0xff) * keep + ((to shr 8) and 0xff) * amount).toInt()
        val b = ((from and 0xff) * keep + (to and 0xff) * amount).toInt()
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }
}
