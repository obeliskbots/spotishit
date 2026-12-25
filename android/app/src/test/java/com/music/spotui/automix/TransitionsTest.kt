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

package com.music.spotui.automix

import com.music.spotui.stream.CrossfadeTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.abs

class TransitionsTest {
    private fun entryOf(style: TransitionStyle) = when (style) {
        TransitionStyle.RISE -> 0.55f
        TransitionStyle.ECHO -> 0.12f
        TransitionStyle.BRAKE -> 0.87f
        TransitionStyle.CUT -> 0.5f
        else -> 0f
    }

    @Before
    fun clear() = Transitions.forgetRecent()

    @Test
    fun everyStyleGoesFromTheOutgoingSongToTheIncomingOne() {
        for (style in TransitionStyle.CONCRETE) {
            val first = Transitions.frame(style, 0f, 0, entryOf(style))
            val last = Transitions.frame(style, 1f, 0, entryOf(style))
            assertEquals("$style starts with the outgoing song", 1f, first.outgoingVolume * first.outgoingDry, 0.01f)
            assertEquals("$style starts without the incoming song", 0f, first.incomingVolume, 0.01f)
            assertEquals("$style ends without the outgoing song", 0f, last.outgoingVolume, 0.01f)
            assertEquals("$style ends with the incoming song", 1f, last.incomingVolume, 0.01f)
            assertTrue("$style plays the incoming song at the end", last.incomingPlays)
        }
    }

    @Test
    fun aBeatCutNeverOverlapsTheTwoSongs() {
        for (i in 0..1000) {
            val frame = Transitions.frame(TransitionStyle.CUT, i / 1000f, 0, 0.5f)
            assertEquals("overlap at ${i / 1000f}", 0f, frame.outgoingVolume * frame.incomingVolume, 1e-6f)
        }
    }

    @Test
    fun theEchoCarriesOnAfterTheSongStops() {
        val early = Transitions.frame(TransitionStyle.ECHO, 0.1f, 0, 0.12f)
        assertEquals(1f, early.outgoingDry, 0.001f)
        assertEquals(1f, early.outgoingEchoSend, 0.001f)
        val later = Transitions.frame(TransitionStyle.ECHO, 0.4f, 0, 0.12f)
        assertEquals(0f, later.outgoingDry, 0.001f)
        assertEquals(0f, later.outgoingEchoSend, 0.001f)
        // The player stays up so the echo is heard, and the incoming song is already in.
        assertEquals(1f, later.outgoingVolume, 0.001f)
        assertTrue(later.incomingVolume > 0.4f)
    }

    @Test
    fun aTapeStopSlowsDownBeforeTheNextSongStarts() {
        var rate = 1f
        for (i in 0..87) {
            val frame = Transitions.frame(TransitionStyle.BRAKE, i / 100f, 0, 0.87f)
            assertTrue("speed rises at ${i / 100f}", frame.outgoingRate <= rate + 1e-6f)
            rate = frame.outgoingRate
            if (i < 87) assertFalse("the next song waits at ${i / 100f}", frame.incomingPlays)
        }
        assertEquals(0f, rate, 0.001f)
        assertTrue(Transitions.frame(TransitionStyle.BRAKE, 0.9f, 0, 0.87f).incomingPlays)
    }

    @Test
    fun theFilterStylesSweepTheWayTheirNamesSay() {
        val start = Transitions.frame(TransitionStyle.FILTER, 0f, 0, 0f)
        val end = Transitions.frame(TransitionStyle.FILTER, 1f, 0, 0f)
        assertFalse(start.outgoingFilter!!.highPass)
        assertTrue(end.outgoingFilter!!.cutoffHz < start.outgoingFilter!!.cutoffHz)
        assertTrue(end.incomingFilter!!.cutoffHz < start.incomingFilter!!.cutoffHz)
        // The bass swap trades the low ends in the middle of the blend.
        val before = Transitions.frame(TransitionStyle.SWAP, 0.35f, 0, 0f)
        val after = Transitions.frame(TransitionStyle.SWAP, 0.65f, 0, 0f)
        assertTrue(before.outgoingFilter!!.cutoffHz < before.incomingFilter!!.cutoffHz)
        assertTrue(after.outgoingFilter!!.cutoffHz > after.incomingFilter!!.cutoffHz)
        // The rise thins out the outgoing song as it builds.
        val rising = Transitions.frame(TransitionStyle.RISE, 0.5f, 0, 0.55f)
        val built = Transitions.frame(TransitionStyle.RISE, 0.8f, 0, 0.55f)
        assertTrue(rising.outgoingFilter!!.highPass)
        assertTrue(built.outgoingFilter!!.cutoffHz > rising.outgoingFilter!!.cutoffHz)
        assertTrue(built.outgoingFilter!!.cutoffHz > 600f)
        assertFalse(rising.incomingPlays)
    }

    @Test
    fun everyBlendEndsByTheEndOfTheOutgoingSong() {
        for (style in TransitionStyle.CONCRETE) {
            for (start in longArrayOf(150_000, 196_000, 199_000)) {
                val t = Transitions.shape(style, start, 3_000, 3_000, 200_000, 0, 500.0, 1f)
                assertTrue("$style from $start: ${t.mixOutAtMs} + ${t.fadeMs}", t.mixOutAtMs + t.fadeMs <= 200_000)
                assertTrue(t.mixOutAtMs >= 0)
            }
        }
    }

    @Test
    fun aBlendEndsWithTheOutgoingSongAtEverySpeed() {
        for (speed in floatArrayOf(0.5f, 1f, 1.25f, 2f)) {
            // A song of 200 seconds and a blend of 12 seconds by the clock, as the crossfade watcher plans it.
            val clock = Transitions.timing(null, null, null, CrossfadeTiming.clockTime(200_000, speed), 12_000, 12_000, 0)
            assertEquals(12_000, clock.fadeMs)
            val song = clock.inSongTime(speed)
            assertEquals(200_000.0, (song.mixOutAtMs + song.fadeMs).toDouble(), 2.0)
            assertEquals(12_000.0 * speed, song.fadeMs.toDouble(), 1.0)
        }
    }

    @Test
    fun aRiseDropsTheNextSongOnABar() {
        val t = Transitions.shape(TransitionStyle.RISE, 150_000, 8_000, 8_000, 200_000, 0, 500.0, 1f)
        val entryMs = t.incomingEntry * t.fadeMs
        assertEquals(0.0, (entryMs % 2_000.0).let { minOf(it, 2_000.0 - it) }, 1.0)
    }

    @Test
    fun theIncomingSongStartsEarlyWhenItHasRoom() {
        val late = TransitionTiming(TransitionStyle.CUT, 100_000, 2_000, 10_000, 0.5f, 500.0, 1f)
        assertEquals(9_000L, late.standbyStartMs)
        assertTrue(late.playsFromStart)
        val fromTheTop = late.copy(incomingStartMs = 0)
        assertEquals(0L, fromTheTop.standbyStartMs)
        assertFalse(fromTheTop.playsFromStart)
        assertTrue(late.copy(incomingEntry = 0f).playsFromStart)
    }

    @Test
    fun theEchoFollowsTheBeat() {
        assertEquals(500.0, Transitions.echoDelayMs(500.0), 0.001)
        assertEquals(600.0, Transitions.echoDelayMs(1_200.0), 0.001)
        assertEquals(400.0, Transitions.echoDelayMs(200.0), 0.001)
        assertEquals(Transitions.DEFAULT_ECHO_MS, Transitions.echoDelayMs(0.0), 0.001)
    }

    private fun shape(bpm: Float, refDb: Float = -12f) = TrackShape(
        "k", 200_000, ByteArray(0), ByteArray(0), ByteArray(0), ByteArray(0), 200_000,
        refDb, 1, bpm, if (bpm > 0) 0.9f else 0f, 0, 0, 1,
    )

    private fun plan(style: AutomixStyle, bassSwap: Boolean = false) =
        AutomixPlan(190_000, 4_000, 0, bassSwap, style, if (style == AutomixStyle.BEAT) 500.0 else 0.0)

    @Test
    fun smartReadsEachPairOfSongs() {
        assertEquals(TransitionStyle.FADE, Transitions.smartStyle(null, null, null))
        assertEquals(TransitionStyle.FADE, Transitions.smartStyle(plan(AutomixStyle.SMOOTH), shape(120f), shape(120f)))
        assertEquals(TransitionStyle.SWAP, Transitions.smartStyle(plan(AutomixStyle.BEAT, bassSwap = true), shape(120f), shape(120f)))
        assertEquals(TransitionStyle.RISE, Transitions.smartStyle(plan(AutomixStyle.BEAT), shape(120f), shape(120f, refDb = -8f)))
        assertEquals(TransitionStyle.FILTER, Transitions.smartStyle(plan(AutomixStyle.BEAT), shape(120f), shape(120f)))
        assertEquals(TransitionStyle.ECHO, Transitions.smartStyle(plan(AutomixStyle.QUICK), shape(120f), shape(124f)))
        assertEquals(TransitionStyle.BRAKE, Transitions.smartStyle(plan(AutomixStyle.QUICK), shape(120f), shape(90f)))
        assertEquals(TransitionStyle.FADE, Transitions.smartStyle(plan(AutomixStyle.LIVE), shape(120f), shape(120f)))
    }

    @Test
    fun smartDoesNotRepeatAnEffectRightAway() {
        Transitions.used(TransitionStyle.ECHO)
        assertEquals(TransitionStyle.CUT, Transitions.smartStyle(plan(AutomixStyle.QUICK), shape(120f), shape(124f)))
        Transitions.used(TransitionStyle.BRAKE)
        // A large tempo jump right after a tape stop gets a different style.
        assertTrue(Transitions.smartStyle(plan(AutomixStyle.QUICK), shape(120f), shape(90f)) != TransitionStyle.BRAKE)
    }

    @Test
    fun tempoMatchBlendsCloseTemposOnTheBeat() {
        val step = TrackShape.STEP_MS
        val steps = (60_000L / step).toInt()
        fun levels(level: (Long) -> Double, from: Long) = ByteArray(steps) { AutomixLevels.quantize(level(from + it * step)) }
        val outLevel: (Long) -> Double = { t -> if (t < 195_000) -12.0 else -100.0 }
        val outgoing = TrackShape(
            "a", 200_000, levels(outLevel, 0), levels({ outLevel(it) - 8 }, 0), levels(outLevel, 140_000), levels({ outLevel(it) - 8 }, 140_000),
            200_000, -12f, 20_000, 120f, 0.8f, -1, 150_000, 1,
        )
        val incoming = TrackShape(
            "b", 180_000, levels({ -12.0 }, 0), levels({ -20.0 }, 0), levels({ -12.0 }, 120_000), levels({ -20.0 }, 120_000),
            180_000, -12f, 20_000, 126f, 0.8f, 0, -1, 1,
        )
        assertEquals(AutomixStyle.QUICK, AutomixPlanner.plan(outgoing, incoming, 200_000, 8_000)!!.style)
        val matched = AutomixPlanner.plan(outgoing, incoming, 200_000, 8_000, tempoMatch = true)
        assertNotNull(matched)
        assertEquals(AutomixStyle.BEAT, matched!!.style)
        assertEquals(120f / 126f, matched.incomingSpeed, 0.001f)
        assertEquals(500.0, matched.beatMs, 0.001)
        // Too far apart even for tempo match.
        val far = TrackShape(
            "c", 180_000, incoming.head, incoming.headLow, incoming.tail, incoming.tailLow,
            180_000, -12f, 20_000, 140f, 0.8f, 0, -1, 1,
        )
        val unmatched = AutomixPlanner.plan(outgoing, far, 200_000, 8_000, tempoMatch = true)!!
        assertEquals(1f, unmatched.incomingSpeed, 0f)
        assertTrue(abs(unmatched.beatMs) < 1e-9 || unmatched.style == AutomixStyle.BEAT)
    }
}
