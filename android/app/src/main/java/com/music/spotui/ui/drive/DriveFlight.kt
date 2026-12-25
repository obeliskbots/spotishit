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
package com.music.spotui.ui.drive

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

internal const val TURN = 2f * PI.toFloat()

/** How far [t] is on its way from [from] to [to], from 0 to 1. */
internal fun part(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

internal fun mix(a: Float, b: Float, x: Float): Float = a + (b - a) * x

/** Slow at both ends. */
internal fun smooth(x: Float): Float = if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f

/** Slow at the end. */
internal fun settle(x: Float): Float = 1f - (1f - x).pow(3)

/** Goes a little too far and comes back. */
internal fun spring(x: Float): Float = 1f + 2.9f * (x - 1f).pow(3) + 1.9f * (x - 1f).pow(2)

/** Where the picture stands on the page: the middle of the ball and of Drive's mark, and its scale in pixels. */
internal data class DriveStage(val x: Float, val ballY: Float, val driveY: Float, val unit: Float)

/**
 * The movement of the Google Drive page as a function of time, without anything that is drawn. The
 * mirror ball sends three strands of light upwards, which become Drive's mark. Things of the app
 * then circle the ball, and one after another they wind along the strands into the mark.
 */
internal class DriveFlight(private val stage: DriveStage, private val things: Int) {

    /** A place on the page. [z] is 1 at the front of a circle and -1 at its back. */
    class Spot(val x: Float, val y: Float, val z: Float, val rise: Float = 0f)

    /** Where a thing is. [trail] is how far it is on its way to Drive, or -1 while it circles. */
    class Place(val spot: Spot, val scale: Float, val spin: Float, val alpha: Float, val trail: Float)

    private val round = EVERY * things

    /** Strand [k] at the height [s], from 0 at the ball to 1 at Drive. */
    fun strand(k: Int, s: Float, t: Float): Spot {
        val turn = s * 1.35f * TURN - t * 1.5f + k * TURN / 3f
        val wide = stage.unit * 62f * sin(PI.toFloat() * s.coerceIn(0f, 1f)).coerceAtLeast(0f).pow(0.8f)
        return Spot(
            x = stage.x + sin(turn) * wide,
            y = mix(stage.ballY - stage.unit * 34f, stage.driveY + stage.unit * 26f, s),
            z = cos(turn),
        )
    }

    /** Where thing [i] is at [t], or null while Drive holds it. */
    fun place(i: Int, t: Float): Place? {
        val run = t - READY
        if (run < 0f) return null
        val since = (run - i * EVERY).mod(round)
        val waiting = run < i * EVERY
        if (!waiting && since in FLIGHT..FLIGHT + PAUSE) return null
        if (!waiting && since < FLIGHT) {
            val q = since / FLIGHT
            val spot = wind(i, t - since, q)
            val near = (spot.z + 1f) / 2f
            return Place(
                spot = spot,
                scale = mix(0.7f, 1.06f, near) * (1f - part(q, 0.35f, 1f).pow(1.8f) * 0.88f),
                spin = sin(q * 5f) * 0.25f,
                alpha = 1f - part(q, 0.95f, 1f),
                trail = q,
            )
        }
        val born = spring(part(if (waiting) run - i * 0.07f else since - FLIGHT - PAUSE, 0f, 0.8f))
        val spot = circle(i, t)
        return Place(
            spot = Spot(
                mix(stage.x, spot.x, born),
                mix(stage.ballY, spot.y, born),
                if (born < 0.6f) -0.2f else spot.z,
            ),
            scale = mix(0.7f, 1.06f, (spot.z + 1f) / 2f) * born.coerceIn(0f, 1.2f),
            spin = sin(t * 1.1f + i) * 0.08f,
            alpha = (born * 1.6f).coerceIn(0f, 1f) * mix(0.62f, 1f, (spot.z + 1f) / 2f),
            trail = -1f,
        )
    }

    private fun angle(i: Int, t: Float) = i * TURN / things + t * 0.62f + 0.5f

    private fun circle(i: Int, t: Float): Spot {
        val a = angle(i, t)
        val z = sin(a)
        return Spot(stage.x + cos(a) * stage.unit * 142f, stage.ballY + stage.unit * (z * 50f + 10f), z)
    }

    /** The spiral that thing [i], which left at [start], follows; [q] runs from 0 at the ball to 1 at Drive. */
    fun wind(i: Int, start: Float, q: Float): Spot {
        val s = smooth(q) * 0.85f + q * q * q * 0.15f
        val a = angle(i, start + q * FLIGHT) + s * 1.35f * TURN
        val z = sin(a)
        val radius = stage.unit * (142f * (1f - s).coerceAtLeast(0f).pow(0.8f) + 30f * sin(PI.toFloat() * s))
        val height = mix(stage.ballY + stage.unit * 10f, stage.driveY, s.coerceAtLeast(0f).pow(1.15f))
        return Spot(stage.x + cos(a) * radius, height + z * radius * 0.35f, z, s)
    }

    /** The start of the flight that thing [i] is on at [t]. */
    fun started(i: Int, t: Float): Float = t - (t - READY - i * EVERY).mod(round)

    companion object {
        /** When the mark is complete, and when the things leave the ball, in seconds. */
        const val BUILT = 2.12f
        const val READY = 2.5f

        /** A thing leaves for Drive in this distance, and takes this long. */
        const val EVERY = 1.25f
        const val FLIGHT = 2.1f
        private const val PAUSE = 0.15f

        /** How long ago a thing reached Drive, or -1 before the first one did. */
        fun landed(t: Float): Float {
            val run = t - READY - FLIGHT * 0.94f
            return if (run < 0f) -1f else run.mod(EVERY)
        }

        /** Which of [things] reached Drive last. */
        fun arrival(t: Float, things: Int): Int = ((t - READY - FLIGHT * 0.94f) / EVERY).toInt() % things

        /** The beat of the mark after something arrived, from 1 down to 0. */
        fun beat(t: Float): Float = landed(t).let { if (it < 0f) 0f else exp(-it * 5f) }
    }
}
