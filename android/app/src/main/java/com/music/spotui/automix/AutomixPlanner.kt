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

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** How a transition was chosen. */
enum class AutomixStyle {
    /** Both songs have a clear, matching tempo; the blend starts on a beat. */
    BEAT,
    /** The blend covers a quiet ending or a soft intro. */
    SMOOTH,
    /** Two full-volume edges meet; a short blend keeps them from clashing. */
    QUICK,
    /** No shape is known yet; the blend starts from what the meter hears now. */
    LIVE,
}

/**
 * One planned transition. The blend starts when the outgoing song reaches [mixOutAtMs], lasts
 * [fadeMs], and the incoming song starts at [incomingStartMs]. With [bassSwap] the low end of
 * the incoming song is held back until the middle of the blend and then exchanged with the low
 * end of the outgoing song.
 */
data class AutomixPlan(
    val mixOutAtMs: Long,
    val fadeMs: Int,
    val incomingStartMs: Long,
    val bassSwap: Boolean,
    val style: AutomixStyle,
    /** Length of one beat of the outgoing song in a beat-aligned blend, otherwise 0. */
    val beatMs: Double = 0.0,
    /**
     * Speed of the incoming song during the blend. Tempo match sets it so both songs play at the
     * outgoing song's tempo; afterwards the incoming song returns to its own speed.
     */
    val incomingSpeed: Float = 1f,
) {
    /** Time before the end of a song of [durationMs] at which the blend starts. */
    fun leadMs(durationMs: Long): Long = (durationMs - mixOutAtMs).coerceAtLeast(0)

    fun describe(): String = String.format(
        Locale.ROOT, "%s blend %.1f s at %s, next from %s%s%s",
        style.name.lowercase(Locale.ROOT), fadeMs / 1000.0, clock(mixOutAtMs), clock(incomingStartMs),
        if (bassSwap) ", bass swap" else "",
        if (abs(incomingSpeed - 1f) > 0.001f) String.format(Locale.ROOT, ", next at %.1f %% speed", incomingSpeed * 100) else "",
    )

    private fun clock(ms: Long): String = String.format(Locale.ROOT, "%d:%04.1f", ms / 60_000, (ms % 60_000) / 1000.0)
}

/**
 * Chooses when and how two songs blend, from the shapes Automix has learned.
 *
 * The rules follow BitChord's transition policy: a song's loud reference is its 85th percentile
 * level, music counts as audible within 10 dB of that reference, at most [MAX_DISCARDED_MS] of
 * audible music is cut from the end of the outgoing song, and tempos are compared after folding
 * them into the same octave. Without tempo match neither song changes speed, so a beat-aligned
 * blend is only chosen when the tempos match closely enough that the beats drift apart by at most
 * [MAX_BEAT_DRIFT_MS] over the blend. With tempo match the incoming song may play up to
 * [Transitions.MAX_TEMPO_CHANGE] faster or slower during the blend, so its beats stay on the
 * outgoing song's beats.
 */
object AutomixPlanner {
    /** Longest blend when the Crossfade setting is off. */
    const val DEFAULT_FADE_MS = 8_000
    const val MIN_FADE_MS = 2_000
    const val QUICK_FADE_MS = 3_000
    /** Most audible music that may be cut from the end of the outgoing song (BitChord: 12 s). */
    const val MAX_DISCARDED_MS = 12_000L
    /** Longest silent intro that is skipped. */
    const val MAX_INTRO_SKIP_MS = 15_000L
    /** Within this much of the end, the live rule may start a blend early. */
    const val LIVE_WINDOW_MS = 20_000L
    const val MAX_BEAT_DRIFT_MS = 60.0
    const val MIN_TEMPO_CONFIDENCE = 0.5f
    /** Below the loud reference by this much, a passage belongs to a quiet ending or soft intro. */
    const val QUIET_DB = 6.0
    /** Below the loud reference by this much, a passage counts as silence. */
    const val SILENT_DB = 30.0
    /** Within this much of the loud reference, music is audible (BitChord: 0.1 of the energy). */
    const val AUDIBLE_DB = 10.0
    /** An edge shorter than this is treated as abrupt. */
    private const val SOFT_EDGE_MS = 1_500L
    private const val STEP = TrackShape.STEP_MS

    /** How the outgoing song ends, on its own timeline. */
    data class Ending(val contentEndMs: Long, val outroStartMs: Long, val refDb: Double, val loud: Boolean)

    /** How the incoming song begins, on its own timeline. */
    data class Opening(val audibleStartMs: Long, val introEndMs: Long, val refDb: Double)

    /**
     * Plans the blend from [outgoing] (a song of [durationMs]) into [incoming], with blends no
     * longer than [maxFadeMs]. Returns null when the outgoing song's ending is not known yet; the
     * live rule ([liveFade]) is used then. With [tempoMatch] the incoming song may change speed
     * by up to [Transitions.MAX_TEMPO_CHANGE] so the two songs blend on the beat.
     */
    fun plan(outgoing: TrackShape?, incoming: TrackShape?, durationMs: Long, maxFadeMs: Int, tempoMatch: Boolean = false): AutomixPlan? {
        if (outgoing == null || durationMs <= 0 || maxFadeMs <= 0) return null
        val ending = ending(outgoing, durationMs) ?: return null
        val opening = incoming?.let { opening(it) }
        val maxFade = maxFadeMs.coerceAtLeast(500)
        val minFade = minOf(MIN_FADE_MS, maxFade)
        val outroMs = ending.contentEndMs - ending.outroStartMs
        val introMs = opening?.let { it.introEndMs - it.audibleStartMs } ?: 0L
        var style = AutomixStyle.SMOOTH
        var fade = maxOf(outroMs, introMs).coerceIn(minFade.toLong(), maxFade.toLong()).toInt()
        if (outroMs < SOFT_EDGE_MS && introMs < SOFT_EDGE_MS) {
            style = AutomixStyle.QUICK
            fade = minOf(maxFade, QUICK_FADE_MS)
        }

        // A beat-aligned blend when both tempos are clear and close.
        val outBpm = outgoing.bpm.toDouble()
        val inBpm = incoming?.bpm?.toDouble() ?: 0.0
        var beatMs = 0.0
        var speed = 1f
        if (incoming != null && outBpm > 0 && inBpm > 0 &&
            outgoing.bpmConfidence >= MIN_TEMPO_CONFIDENCE && incoming.bpmConfidence >= MIN_TEMPO_CONFIDENCE &&
            outgoing.tailBeatMs >= 0 && incoming.headBeatMs >= 0
        ) {
            val aligned = AutomixTempo.alignTempoOctave(outBpm, inBpm)
            var ratio = aligned / outBpm
            if (tempoMatch && abs(1 - ratio) > 0.002 && abs(1 - ratio) <= Transitions.MAX_TEMPO_CHANGE) {
                // The incoming song plays at the outgoing song's tempo, so the beats do not drift.
                speed = (outBpm / aligned).toFloat()
                ratio = 1.0
            }
            val longest = if (abs(1 - ratio) < 1e-6) Double.MAX_VALUE else MAX_BEAT_DRIFT_MS / abs(1 - ratio)
            beatMs = 60_000.0 / outBpm
            if (longest >= minOf(minFade.toDouble(), beatMs * 4)) {
                val wanted = if (style == AutomixStyle.QUICK) minOf(maxFade.toDouble(), beatMs * 16) else fade.toDouble()
                val limit = minOf(wanted, longest, maxFade.toDouble())
                val beats = floor(limit / beatMs).toInt()
                if (beats >= 2) {
                    val whole = if (beats >= 4) beats - beats % 4 else beats
                    fade = (whole * beatMs).roundToLong().toInt()
                    style = AutomixStyle.BEAT
                } else {
                    beatMs = 0.0
                }
            } else {
                beatMs = 0.0
            }
        }

        // Start where the ending turns quiet, while cutting at most MAX_DISCARDED_MS of audible music.
        var mixOut = ending.contentEndMs - fade
        if (ending.outroStartMs < mixOut) {
            var candidate = ending.outroStartMs
            while (candidate < mixOut && audibleMs(outgoing, candidate + fade, ending.contentEndMs, ending.refDb) > MAX_DISCARDED_MS) {
                candidate += 250
            }
            mixOut = minOf(candidate, mixOut)
        }
        if (style == AutomixStyle.BEAT && beatMs > 0) {
            val beats = ((mixOut - outgoing.tailBeatMs) / beatMs).let { kotlin.math.round(it) }
            mixOut = (outgoing.tailBeatMs + beats * beatMs).roundToLong()
        }
        mixOut = mixOut.coerceIn((durationMs - TrackShape.TAIL_MS).coerceAtLeast(0), (durationMs - 500).coerceAtLeast(0))

        var incomingStart = opening?.audibleStartMs ?: 0L
        if (style == AutomixStyle.BEAT && incoming != null && incomingStart > 0) {
            val period = 60_000.0 / incoming.bpm
            val index = kotlin.math.ceil((incomingStart - 100 - incoming.headBeatMs) / period)
            val beat = (incoming.headBeatMs + index * period).roundToLong()
            if (beat >= 0 && beat - incomingStart < period) incomingStart = beat
        }

        val bassSwap = style != AutomixStyle.QUICK && fade >= 4_000 &&
            bassHeavy(outgoing.tail, outgoing.tailLow, outgoing.tailStartMs, mixOut, fade, ending.refDb) &&
            incoming != null && opening != null &&
            bassHeavy(incoming.head, incoming.headLow, 0, incomingStart, fade, opening.refDb)
        // A speed change only serves a beat-aligned blend.
        if (style != AutomixStyle.BEAT) speed = 1f
        return AutomixPlan(mixOut, fade, incomingStart, bassSwap, style, if (style == AutomixStyle.BEAT) beatMs else 0.0, speed)
    }

    /**
     * Reads how [shape] ends. Returns null when no usable tail is known: a tail that stops before
     * the end of the song is only used when its last two seconds are already quiet.
     */
    fun ending(shape: TrackShape, durationMs: Long): Ending? {
        if (shape.tail.size < 200) return null
        val ref = reference(shape)
        if (ref.isNaN()) return null
        val smooth = AutomixLevels.smoothDb(shape.tail, 1000 / STEP)
        val start = shape.tailStartMs
        if (!shape.tailComplete) {
            val last = AutomixLevels.meanDb(shape.tail, shape.tail.size - 2000 / STEP, shape.tail.size)
            if (last.isNaN() || last >= ref - QUIET_DB) return null
        }
        var end = smooth.size - 1
        while (end >= 0 && smooth[end] < ref - SILENT_DB) end--
        val contentEnd = if (end < 0) start else minOf(start + (end + 1L) * STEP, durationMs)
        var outro = end
        val limit = (end - 45_000 / STEP).coerceAtLeast(0)
        while (outro >= limit && outro >= 0 && smooth[outro] < ref - QUIET_DB) outro--
        val outroStart = if (end < 0) start else start + (outro + 1L) * STEP
        val loud = end >= 0 && smooth[end.coerceAtLeast(0)] >= ref - QUIET_DB
        return Ending(contentEnd, minOf(outroStart, contentEnd), ref, loud)
    }

    /** Reads how [shape] begins, or null when its head is not known. */
    fun opening(shape: TrackShape): Opening? {
        if (shape.head.size < 100) return null
        val ref = reference(shape)
        if (ref.isNaN()) return null
        val quick = AutomixLevels.smoothDb(shape.head, 4)
        var first = 0
        while (first < quick.size && quick[first] < ref - SILENT_DB) first++
        if (first >= quick.size) return null
        var audible = (first.toLong() * STEP - 100).coerceAtLeast(0)
        if (audible < 300) audible = 0
        audible = audible.coerceAtMost(MAX_INTRO_SKIP_MS)
        val smooth = AutomixLevels.smoothDb(shape.head, 1000 / STEP)
        var full = first
        while (full < smooth.size && smooth[full] < ref - QUIET_DB) full++
        val introEnd = maxOf(audible, full.toLong() * STEP)
        return Opening(audible, introEnd, ref)
    }

    /**
     * Seconds of audible music (within [AUDIBLE_DB] of [refDb]) between [fromMs] and [toMs] of the
     * tail, in milliseconds. Adapted from BitChord's audibleSecondsBetween.
     */
    fun audibleMs(shape: TrackShape, fromMs: Long, toMs: Long, refDb: Double): Long {
        if (toMs <= fromMs) return 0
        val start = shape.tailStartMs
        val a = ((fromMs - start) / STEP).toInt().coerceAtLeast(0)
        val b = ((toMs - start) / STEP).toInt().coerceAtMost(shape.tail.size)
        var count = 0L
        for (i in a until b) if (AutomixLevels.dequantize(shape.tail[i]) >= refDb - AUDIBLE_DB) count++
        return count * STEP
    }

    /**
     * The live rule, used while the outgoing song's ending is not known. Returns the blend length
     * to start with now, or 0 to keep waiting. A blend starts when the song falls silent near its
     * end, when it fades well below its own loud level within the last [LIVE_WINDOW_MS], or at the
     * latest [maxFadeMs] before the end.
     */
    fun liveFade(remainingMs: Long, recentDb: Float, earlierDb: Float, refDb: Float, maxFadeMs: Int): Int {
        if (remainingMs <= 0) return 0
        if (remainingMs <= maxFadeMs) return remainingMs.toInt().coerceAtLeast(500)
        if (remainingMs > LIVE_WINDOW_MS || recentDb.isNaN() || refDb.isNaN()) return 0
        if (recentDb < refDb - SILENT_DB) return minOf(QUICK_FADE_MS, maxFadeMs)
        if (recentDb < refDb - AUDIBLE_DB && !earlierDb.isNaN() && recentDb < earlierDb - 1f) return maxFadeMs
        return 0
    }

    /** Where the incoming song should start when only its opening is known. */
    fun incomingStart(incoming: TrackShape?): Long = incoming?.let { opening(it)?.audibleStartMs } ?: 0L

    private fun reference(shape: TrackShape): Double {
        if (shape.refDb.isFinite()) return shape.refDb.toDouble()
        val levels = if (shape.tail.size >= shape.head.size) shape.tail else shape.head
        return AutomixLevels.percentileDb(levels).toDouble()
    }

    private fun bassHeavy(levels: ByteArray, lows: ByteArray, startMs: Long, fromMs: Long, lengthMs: Int, refDb: Double): Boolean {
        val a = ((fromMs - startMs) / STEP).toInt().coerceAtLeast(0)
        val b = ((fromMs + lengthMs - startMs) / STEP).toInt().coerceAtMost(levels.size)
        if (b - a < 20) return false
        val full = AutomixLevels.meanDb(levels, a, b)
        val low = AutomixLevels.meanDb(lows, a, b)
        return full >= refDb - 20 && low >= full - 10
    }
}
