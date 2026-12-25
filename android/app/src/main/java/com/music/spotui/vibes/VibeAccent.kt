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

/**
 * The colours that belong to a set of Vibes choices, for drawings that should match the vibe,
 * such as the AI DJ's border around the mini player. The hanging decoration decides first, then
 * the falling effect, then the snow on the mini player. Returns null when no vibe effect is on,
 * so the drawing keeps its own colours.
 */
object VibeAccent {
    private val FESTIVE = intArrayOf(0xFFE8393F.toInt(), 0xFFFFC94D.toInt(), 0xFF3DBE72.toInt())
    private val ICE = intArrayOf(0xFFBFE9FF.toInt(), 0xFFFFFFFF.toInt(), 0xFF7CC4FF.toInt())
    private val PARTY = intArrayOf(0xFFFF4D6D.toInt(), 0xFFFFD23F.toInt(), 0xFF3FA7FF.toInt(), 0xFF3FD98B.toInt())
    private val GOLD_NIGHT = intArrayOf(0xFFFFE08A.toInt(), 0xFF8C9EFF.toInt())
    private val DISCO = intArrayOf(0xFFFF4FD8.toInt(), 0xFF4FD8FF.toInt(), 0xFFFFE14F.toInt())
    private val LANTERN = intArrayOf(0xFFFF7043.toInt(), 0xFFFFCA28.toInt())
    private val LOVE = intArrayOf(0xFFFF4F8B.toInt(), 0xFFFF9EC4.toInt())
    private val BLOSSOM = intArrayOf(0xFFFFB7D5.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF80AB.toInt())
    private val WISTERIA = intArrayOf(0xFFC9A7FF.toInt(), 0xFFF3E6FF.toInt(), 0xFF8A5CF0.toInt())
    private val SUNNY = intArrayOf(0xFFFFE14D.toInt(), 0xFFFFFFFF.toInt(), 0xFF9BD65A.toInt())
    private val LEAFY = intArrayOf(0xFF7ED957.toInt(), 0xFF2FAE66.toInt(), 0xFFFF6F91.toInt())
    private val AUTUMN = intArrayOf(0xFFFF8F00.toInt(), 0xFFD84315.toInt(), 0xFFFFC107.toInt())
    private val SPOOKY = intArrayOf(0xFFB04BFF.toInt(), 0xFFFF9800.toInt())
    private val PUMPKIN = intArrayOf(0xFFFF9800.toInt(), 0xFFFFC107.toInt())
    private val RAIN = intArrayOf(0xFF90CAF9.toInt(), 0xFFB0BEC5.toInt())
    private val SEA = intArrayOf(0xFF00E5FF.toInt(), 0xFFE040FB.toInt())
    private val GLOW = intArrayOf(0xFFFFEB3B.toInt(), 0xFFFFC107.toInt())
    private val EMBER = intArrayOf(0xFFFF5722.toInt(), 0xFFFFAB40.toInt())
    private val BUBBLE = intArrayOf(0xFF80DEEA.toInt(), 0xFFB39DDB.toInt())

    /** The colours for [settings], or null when none of its effects is on. */
    fun colours(settings: VibeSettings): IntArray? = when (settings.decor) {
        Decor.LIGHTS, Decor.BAUBLES, Decor.TINSEL, Decor.HOLLY -> FESTIVE
        Decor.ICICLES, Decor.SNOWFLAKES, Decor.CRYSTALS -> ICE
        Decor.STARS, Decor.MOON, Decor.PLANETS -> GOLD_NIGHT
        Decor.BUNTING -> PARTY
        Decor.DISCO, Decor.STAGE, Decor.NEON -> DISCO
        Decor.LANTERNS, Decor.MARIGOLDS, Decor.CANDLES -> LANTERN
        Decor.HEARTS -> LOVE
        Decor.BLOSSOM, Decor.ROSES, Decor.CHERRY, Decor.ORCHIDS -> BLOSSOM
        Decor.WISTERIA, Decor.DREAMCATCHERS -> WISTERIA
        Decor.DAISIES, Decor.LEMONS, Decor.SUNFLOWERS -> SUNNY
        Decor.IVY, Decor.TROPICAL, Decor.GARDENS -> LEAFY
        Decor.BUTTERFLIES, Decor.CRANES, Decor.RECORDS, Decor.UMBRELLAS, Decor.BALLOONS -> PARTY
        Decor.LEAVES, Decor.MAPLE -> AUTUMN
        Decor.COBWEB, Decor.BATS -> SPOOKY
        Decor.PUMPKINS -> PUMPKIN
        Decor.CLOUDS -> RAIN
        Decor.JELLYFISH, Decor.AURORA -> SEA
        Decor.JARS -> GLOW
        Decor.NOTES, Decor.NONE, Decor.SEASONAL -> fromParticles(settings)
    }

    private fun fromParticles(settings: VibeSettings): IntArray? = when (settings.particles.takeIf { settings.falling }) {
        Particles.SNOW -> ICE
        Particles.RAIN -> RAIN
        Particles.HEARTS -> LOVE
        Particles.CONFETTI, Particles.FIREWORKS -> PARTY
        Particles.STARS -> GOLD_NIGHT
        Particles.BUBBLES -> BUBBLE
        Particles.FIREFLIES -> GLOW
        Particles.PETALS -> BLOSSOM
        Particles.LEAVES -> AUTUMN
        Particles.EMBERS -> EMBER
        Particles.BATS -> SPOOKY
        Particles.NOTES, Particles.OFF, Particles.SEASONAL, null -> if (settings.snowcap) ICE else null
    }
}
