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

package com.music.spotui.audio

import com.metrolist.spotify.models.SpotifyAnalysisInterval
import com.metrolist.spotify.models.SpotifyAnalysisSection
import com.metrolist.spotify.models.SpotifyAnalysisSegment
import com.metrolist.spotify.models.SpotifyAudioAnalysis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/**
 * A visualizer timeline built from the provider's audio analysis for one track.
 *
 * Beats, bars, tatums, sections and segments keep their start times in milliseconds. The
 * timeline turns those values into a five-band [TimelineVisualizerFrame] for any playback
 * position, so the playing indicator can follow the track without live audio capture.
 */
class SpotifyBeatTimeline private constructor(
    val durationMs: Long,
    private val beats: List<Cue>,
    private val bars: List<Cue>,
    private val tatums: List<Cue>,
    private val sections: List<Section>,
    private val segments: List<Segment>,
    private val timbreScale: FloatArray,
    private val quietestSectionDb: Float,
    private val loudestSectionDb: Float,
) {
    private data class Cue(
        val startMs: Long,
        val durationMs: Long,
        val confidence: Float,
    )

    private data class Section(
        val startMs: Long,
        val durationMs: Long,
        val confidence: Float,
        val loudnessDb: Float,
    )

    private data class Segment(
        val startMs: Long,
        val durationMs: Long,
        val confidence: Float,
        val loudnessStartDb: Float,
        val loudnessMaxDb: Float,
        val loudnessMaxAtMs: Long,
        val loudnessEndDb: Float,
        val pitches: FloatArray,
        val timbre: FloatArray,
    )

    /**
     * Builds the frame for [positionMs]. A position before the track start or after its end is
     * clamped to the track. When the analysis has no segment at the position, the bands follow
     * the beat and tatum pulses alone.
     */
    fun frameAt(positionMs: Long): TimelineVisualizerFrame {
        val position = positionMs.coerceIn(0L, if (durationMs > 0L) durationMs else Long.MAX_VALUE)
        val beatPulse = cuePulse(beats, position, 8.8f)
        val barPulse = cuePulse(bars, position, 12.0f)
        val tatumPulse = cuePulse(tatums, position, 10.5f)
        val section = currentAt(sections, position) { it.startMs }
        val segment = currentAt(segments, position) { it.startMs }

        val loudnessLevel = if (section != null) {
            val range = max(loudestSectionDb - quietestSectionDb, 1.0f)
            val normalized = ((section.loudnessDb - quietestSectionDb) / range).coerceIn(0.0f, 1.0f)
            (normalized * 0.38f) + 0.72f
        } else {
            0.88f
        }
        val sectionEnvelope = if (section != null) {
            val elapsed = (position - section.startMs).coerceAtLeast(0L)
            exp(-elapsed / 230.0).toFloat() * ((section.confidence * 0.45f) + 0.55f)
        } else {
            0.0f
        }

        var segmentEnvelope = 0.0f
        val levels = FloatArray(5)
        if (segment != null) {
            val localMs = (position - segment.startMs).coerceIn(0L, segment.durationMs)
            val loudnessDb = if (localMs <= segment.loudnessMaxAtMs) {
                lerp(
                    segment.loudnessStartDb,
                    segment.loudnessMaxDb,
                    localMs.toFloat() / segment.loudnessMaxAtMs.coerceAtLeast(1L).toFloat(),
                )
            } else {
                lerp(
                    segment.loudnessMaxDb,
                    segment.loudnessEndDb,
                    (localMs - segment.loudnessMaxAtMs).toFloat() /
                        (segment.durationMs - segment.loudnessMaxAtMs).coerceAtLeast(1L).toFloat(),
                )
            }
            val visualLevel = dbToVisualLevel(loudnessDb)
            val rise = ((segment.loudnessMaxDb - segment.loudnessStartDb) / 30.0f)
                .coerceIn(0.0f, 1.0f)
            segmentEnvelope = exp(-abs(localMs - segment.loudnessMaxAtMs) / 65.0).toFloat() *
                rise * ((segment.confidence * 0.55f) + 0.45f)

            for (band in 0 until 5) {
                val pitch = pitchGroup(segment.pitches, band)
                val timbreIndex = band + 1
                val timbre = if (timbreIndex in segment.timbre.indices) {
                    abs(segment.timbre[timbreIndex])
                } else {
                    0.0f
                }
                val timbreAmount = (timbre / timbreScale[band]).coerceIn(0.0f, 1.0f)
                val base = ((pitch * 0.34f) + 0.2f + (timbreAmount * 0.3f)) *
                    visualLevel * loudnessLevel
                val beatWeight = BEAT_WEIGHTS[band]
                val tatumWeight = TATUM_WEIGHTS[band]
                val envelopeWeight = if (band % 2 == 0) 0.34f else 0.22f
                val barWeight = if (band == 0) 0.22f else 0.06f
                levels[band] = (
                    base + 0.06f +
                        (beatWeight * beatPulse) +
                        (tatumWeight * tatumPulse) +
                        (envelopeWeight * segmentEnvelope) +
                        (barWeight * barPulse)
                    ).coerceIn(0.0f, 1.0f)
            }
        } else {
            for (band in 0 until 5) {
                val index = band.toFloat()
                levels[band] = (
                    ((0.7f - (0.09f * index)) * beatPulse) +
                        0.08f +
                        (((index * 0.04f) + 0.05f) * tatumPulse)
                    ).coerceIn(0.0f, 1.0f)
            }
        }

        val beat = max(max(beatPulse, barPulse), max(segmentEnvelope, sectionEnvelope))
            .coerceIn(0.0f, 1.0f)
        return TimelineVisualizerFrame(levels, beat)
    }

    /** Strength of the current cue, decaying over the fraction of its duration that has elapsed. */
    private fun cuePulse(cues: List<Cue>, positionMs: Long, decay: Float): Float {
        val cue = currentAt(cues, positionMs) { it.startMs } ?: return 0.0f
        val elapsed = (positionMs - cue.startMs).toFloat() /
            cue.durationMs.coerceAtLeast(1L).toFloat()
        return exp(-decay * elapsed.coerceIn(0.0f, 1.0f)) *
            ((cue.confidence.coerceIn(0.0f, 1.0f) * 0.45f) + 0.55f)
    }

    /** Average pitch strength for one band, using the provider's twelve pitch classes. */
    private fun pitchGroup(pitches: FloatArray, bandIndex: Int): Float {
        if (pitches.isEmpty()) return 0.0f
        val group = PITCH_GROUPS[bandIndex]
        var total = 0.0f
        for (index in group) {
            total += if (index in pitches.indices) pitches[index] else 0.0f
        }
        return (total / group.size).coerceIn(0.0f, 1.0f)
    }

    /** Last item whose start time is at or before [positionMs], found by binary search. */
    private inline fun <T> currentAt(
        items: List<T>,
        positionMs: Long,
        start: (T) -> Long,
    ): T? {
        if (items.isEmpty()) return null
        var low = 0
        var high = items.lastIndex
        var found = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (start(items[middle]) <= positionMs) {
                low = middle + 1
                found = middle
            } else {
                high = middle - 1
            }
        }
        return items.getOrNull(found)
    }

    private fun dbToVisualLevel(db: Float): Float {
        val normalized = ((db.coerceIn(-54.0f, -2.0f) + 54.0f) / 52.0f).coerceIn(0.0f, 1.0f)
        return normalized.toDouble().pow(0.68).toFloat()
    }

    private fun lerp(start: Float, end: Float, amount: Float): Float =
        start + ((end - start) * amount.coerceIn(0.0f, 1.0f))

    companion object {
        private val PITCH_GROUPS = arrayOf(
            intArrayOf(0, 1, 2),
            intArrayOf(3, 4),
            intArrayOf(5, 6),
            intArrayOf(7, 8, 9),
            intArrayOf(10, 11),
        )
        private val BEAT_WEIGHTS = floatArrayOf(0.64f, 0.46f, 0.34f, 0.25f, 0.19f)
        private val TATUM_WEIGHTS = floatArrayOf(0.04f, 0.08f, 0.13f, 0.19f, 0.25f)

        /**
         * Builds a timeline from [analysis], or returns null when the analysis has neither beats
         * nor segments. Section loudness bounds fall back to the track loudness when there are
         * no sections.
         */
        fun from(analysis: SpotifyAudioAnalysis): SpotifyBeatTimeline? {
            if (analysis.beats.isEmpty() && analysis.segments.isEmpty()) return null

            val segments = analysis.segments.mapIndexed { index, segment ->
                val nextStart = analysis.segments.getOrNull(index + 1)?.loudnessStart
                val loudnessEnd = segment.loudnessEnd.takeIf { it < -0.01f }
                Segment(
                    startMs = secondsToMs(segment.start),
                    durationMs = secondsToMs(segment.duration).coerceAtLeast(1L),
                    confidence = segment.confidence.coerceIn(0.0f, 1.0f),
                    loudnessStartDb = segment.loudnessStart,
                    loudnessMaxDb = segment.loudnessMax,
                    loudnessMaxAtMs = secondsToMs(segment.loudnessMaxTime).coerceAtLeast(0L),
                    loudnessEndDb = loudnessEnd ?: nextStart ?: segment.loudnessMax,
                    pitches = segment.pitches.toFloatArray(),
                    timbre = segment.timbre.toFloatArray(),
                )
            }

            val timbreScale = FloatArray(5) { band ->
                val timbreIndex = band + 1
                val values = segments.map { segment ->
                    if (timbreIndex in segment.timbre.indices) abs(segment.timbre[timbreIndex]) else 0.0f
                }.sorted()
                val percentile = ((values.size - 1) * 0.9f).toInt().coerceAtLeast(0)
                (values.getOrNull(percentile) ?: 1.0f).coerceAtLeast(1.0f)
            }

            val sections = analysis.sections.map { section ->
                Section(
                    startMs = secondsToMs(section.start),
                    durationMs = secondsToMs(section.duration).coerceAtLeast(1L),
                    confidence = section.confidence.coerceIn(0.0f, 1.0f),
                    loudnessDb = section.loudness,
                )
            }

            val trackDurationMs = secondsToMs(analysis.track.duration)
            val lastSegment = segments.lastOrNull()
            val duration = max(
                trackDurationMs,
                lastSegment?.let { it.startMs + it.durationMs } ?: 0L,
            )

            fun cues(intervals: List<SpotifyAnalysisInterval>): List<Cue> = intervals.map { interval ->
                Cue(
                    startMs = secondsToMs(interval.start),
                    durationMs = secondsToMs(interval.duration).coerceAtLeast(1L),
                    confidence = interval.confidence.coerceIn(0.0f, 1.0f),
                )
            }

            val loudnessValues = sections.map { it.loudnessDb }
            return SpotifyBeatTimeline(
                durationMs = duration,
                beats = cues(analysis.beats),
                bars = cues(analysis.bars),
                tatums = cues(analysis.tatums),
                sections = sections,
                segments = segments,
                timbreScale = timbreScale,
                quietestSectionDb = loudnessValues.minOrNull() ?: analysis.track.loudness,
                loudestSectionDb = loudnessValues.maxOrNull() ?: analysis.track.loudness,
            )
        }

        private fun secondsToMs(seconds: Float): Long =
            (seconds * 1000.0f).toLong().coerceAtLeast(0L)
    }
}
