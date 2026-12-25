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

import com.music.spotui.stream.ThemeStore
import kotlin.math.max

/**
 * Makes the ten colours of a theme ([ThemeStore.ROLES]) from the ones the listener picks. A picked
 * page colour is used exactly as it is, black included, and the colours that go with it are chosen
 * so text and controls stay readable on it. A picked text or accent colour is moved only as far as
 * it takes to be seen on the page.
 */
internal object ColourMatch {
    const val BACKGROUND = 0
    const val TEXT = 4
    const val ACCENT = 6
    const val HIGHLIGHT = 8

    private const val TEXT_CONTRAST = 7.0
    private const val SOFT_TEXT_CONTRAST = 4.5
    private const val ACCENT_CONTRAST = 3.0

    /** A whole theme around one colour: its shade tints every surface, and dark picks give dark pages. */
    fun around(seed: Int): IntArray {
        val colour = seed or OPAQUE
        val hsv = ThemeStore.hsv(colour)
        if (hsv[2] < 0.04f) return background(ThemeStore.palette(BLACK), colour)
        // A colour of half brightness or more gives the usual page depth, darker ones go down to black.
        val depth = 0.6f * (hsv[2] / 0.55f).coerceIn(0.05f, 1f)
        val out = ThemeStore.generate(colour, depth, 0.5f, 0.5f, 0)
        out[ACCENT] = visible(if (hsv[2] >= 0.55f) colour else out[ACCENT], out[BACKGROUND])
        return out
    }

    /** [palette] with [colour] behind everything: cards step away from it and text turns light or dark to suit. */
    fun background(palette: IntArray, colour: Int): IntArray {
        val page = colour or OPAQUE
        val out = palette.copyOf()
        val hsv = ThemeStore.hsv(page)
        val light = ThemeStore.luminance(page) > LIGHT
        fun step(amount: Float): Int = if (light) {
            ThemeStore.color(hsv[0], (hsv[1] + amount * 0.25f).coerceAtMost(1f), max(0f, hsv[2] - amount))
        } else {
            ThemeStore.color(hsv[0], hsv[1] * (1f - amount * 1.2f).coerceAtLeast(0f), (hsv[2] + amount).coerceAtMost(1f))
        }
        out[0] = page
        out[1] = step(0.045f)
        out[2] = step(0.09f)
        out[3] = step(0.135f)
        out[7] = step(0.24f)
        val ink = if (light) ThemeStore.color(hsv[0], hsv[1] * 0.6f, 0.1f) else ThemeStore.color(hsv[0], hsv[1] * 0.08f, 0.97f)
        val keepsText = ThemeStore.contrast(out[TEXT], page) >= TEXT_CONTRAST
        if (!keepsText) out[TEXT] = ink
        return withText(out, out[TEXT]).also { it[ACCENT] = visible(it[ACCENT], page) }
    }

    /** [palette] with [colour] for titles; the quieter texts are mixed from it and the page. */
    fun text(palette: IntArray, colour: Int): IntArray = withText(palette, visible(colour or OPAQUE, palette[BACKGROUND]))

    /** [palette] with [colour] for buttons, the chosen tab and everything that is switched on. */
    fun accent(palette: IntArray, colour: Int): IntArray = palette.copyOf().also { it[ACCENT] = visible(colour or OPAQUE, it[BACKGROUND]) }

    /** [palette] with only the colour of [role] changed. */
    fun role(palette: IntArray, role: Int, colour: Int): IntArray = palette.copyOf().also { it[role] = colour or OPAQUE }

    private fun withText(palette: IntArray, ink: Int): IntArray {
        val out = palette.copyOf()
        val page = out[BACKGROUND]
        out[TEXT] = ink
        out[5] = ThemeStore.readable(mix(ink, page, 0.36f), page, SOFT_TEXT_CONTRAST)
        out[9] = ThemeStore.readable(mix(ink, page, 0.24f), page, SOFT_TEXT_CONTRAST)
        return out
    }

    /** [colour], moved towards white or black only as far as it takes to be seen on [page]. */
    private fun visible(colour: Int, page: Int): Int =
        if (ThemeStore.contrast(colour, page) >= ACCENT_CONTRAST) colour else ThemeStore.readable(colour, page, ACCENT_CONTRAST)

    private fun mix(a: Int, b: Int, amount: Float): Int {
        fun channel(shift: Int): Int {
            val p = a shr shift and 255
            val q = b shr shift and 255
            return (p + (q - p) * amount).toInt().coerceIn(0, 255) shl shift
        }
        return OPAQUE or channel(16) or channel(8) or channel(0)
    }

    /** The colour typed as [text] ("#1DB954", "1db954" or "0af"), or null while it is not a whole colour. */
    fun parse(text: String): Int? {
        val digits = text.trim().removePrefix("#")
        if (digits.any { it.digitToIntOrNull(16) == null }) return null
        val six = when (digits.length) {
            3 -> digits.map { "$it$it" }.joinToString("")
            6 -> digits
            else -> return null
        }
        return OPAQUE or six.toInt(16)
    }

    /** [colour] as six hexadecimal digits. */
    fun hex(colour: Int): String = "%06X".format(java.util.Locale.ROOT, colour and 0xFFFFFF)

    /** Pages brighter than this take dark text. */
    const val LIGHT = 0.32
    private const val OPAQUE = 0xFF shl 24
    private const val BLACK = "000000 0E0E10 18181B 222226 F4F4F5 A1A1AA FFFFFF 2E2E33 FF4D6A B8B8C0"
}
