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
package com.music.spotui.karaoke

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Takes the vocal out of the audio one player plays. It runs inside the sound processor on the
 * audio thread, before the equalizer and effects, so it sees the decoded song at its own rate.
 *
 * With a separated vocal from [KaraokeStems] for the frame being played, the output is
 * `mix − (1 − level) × 1.035 × vocal`. Without one (the model is not ready, the song is protected,
 * or separation has not caught up after a seek) and once [Karaoke] allows it, a simpler reduction
 * removes the centre of the stereo image between 150 Hz and 7 kHz, where most lead vocals sit. The
 * two are crossfaded over 50 ms so switching is not heard as a click.
 */
class KaraokeStage internal constructor(private val stems: KaraokeStems?) {

    private var rate = 0
    private var ratio = 1.0
    private var frame = 0L
    private var epoch = 0

    private var capture: FloatArray? = null
    private var captureFill = 0
    private var captureFrame = 0L
    private var captureHint = 0L
    private var nextCapture = 0L

    private var remove = 0f
    private var targetRemove = 0f
    private var smooth = 0f
    private var step = 0f
    private var aiMix = 0f
    private var simpleMix = 0f
    private var simpleAllowed = false
    private var aligned: KaraokeStems.Alignment? = null
    private var segment: KaraokeStems.Segment? = null
    private var segmentIndex = -1

    private val highPass = Biquad()
    private val lowPass = Biquad()

    /** True while the separated vocal is being taken out; read by [Karaoke] for its status. */
    @Volatile var separating = false
        private set

    /** Reads the shared settings once per buffer. Audio thread. */
    fun begin(sampleRate: Int) {
        if (sampleRate != rate && sampleRate > 0) configure(sampleRate)
        targetRemove = 1f - Karaoke.level.coerceIn(0f, 1f)
        simpleAllowed = Karaoke.simpleAllowed()
        val stems = stems ?: return
        val latest = stems.alignment
        if (latest != null && latest.epoch == epoch && latest !== aligned) aligned = latest
        val a = aligned
        stems.playPosition = if (a != null) (a.model + (frame - a.frame) * ratio).toLong() else hintModel()
        separating = aiMix > 0.5f
    }

    /** Called when the samples no longer follow the last ones, which happens on every seek. Audio thread. */
    fun flush() {
        epoch++
        frame = 0L
        aligned = null
        segment = null
        segmentIndex = -1
        capture = null
        captureFill = 0
        nextCapture = 0L
        aiMix = 0f
        highPass.reset()
        lowPass.reset()
    }

    private fun configure(sampleRate: Int) {
        rate = sampleRate
        ratio = MdxStft.SAMPLE_RATE.toDouble() / sampleRate
        smooth = (1.0 - exp(-1.0 / (0.03 * sampleRate))).toFloat()
        step = (1.0 / (0.05 * sampleRate)).toFloat()
        highPass.highPass(150.0, sampleRate)
        lowPass.lowPass(7_000.0, sampleRate)
        flush()
    }

    /** Processes one frame in place. Audio thread. */
    fun process(x: FloatArray, channels: Int) {
        if (rate == 0) return
        val l = x[0]
        val r = if (channels > 1) x[1] else l
        if (stems != null) captureFrame(l, r)
        remove += (targetRemove - remove) * smooth
        var vl = 0f
        var vr = 0f
        var have = false
        val a = aligned
        if (a != null && stems != null) {
            val p = a.model + (frame - a.frame) * ratio
            if (p >= 0.0) {
                val index = p.toLong()
                val seg = (index / MdxStft.KEEP).toInt()
                val off = (index % MdxStft.KEEP).toInt()
                if (seg != segmentIndex || segment == null) {
                    segment = stems.segments[seg]
                    segmentIndex = seg
                }
                val s = segment
                if (s != null) {
                    val next = min(off + 1, MdxStft.KEEP - 1)
                    val frac = (p - index).toFloat()
                    val v = s.vocal
                    val l0 = v[2 * off].toFloat(); val l1 = v[2 * next].toFloat()
                    val r0 = v[2 * off + 1].toFloat(); val r1 = v[2 * next + 1].toFloat()
                    vl = (l0 + (l1 - l0) * frac) / 32768f
                    vr = (r0 + (r1 - r0) * frac) / 32768f
                    have = true
                }
            }
        }
        aiMix = if (have) min(1f, aiMix + step) else max(0f, aiMix - step)
        simpleMix = if (simpleAllowed && !have) min(1f, simpleMix + step) else max(0f, simpleMix - step)
        var outL = l
        var outR = r
        if (aiMix > 0f) {
            val k = remove * aiMix * MdxSeparator.COMPENSATE
            outL -= k * vl
            outR -= k * vr
        }
        val band = lowPass.run(highPass.run(((l + r) * 0.5f).toDouble())).toFloat()
        if (simpleMix > 0f && channels > 1) {
            val k = remove * simpleMix
            outL -= k * band
            outR -= k * band
        }
        x[0] = outL
        if (channels > 1) x[1] = outR
        frame++
    }

    private fun captureFrame(l: Float, r: Float) {
        val stems = stems ?: return
        var buffer = capture
        if (buffer == null) {
            if (frame < nextCapture) return
            buffer = FloatArray(CAPTURE_FRAMES)
            capture = buffer
            captureFill = 0
            captureFrame = frame
            val a = aligned
            captureHint = if (a != null) (a.model + (frame - a.frame) * ratio).toLong() else hintModel()
        }
        buffer[captureFill++] = (l + r) * 0.5f
        if (captureFill == buffer.size) {
            if (captureHint >= 0) {
                stems.requestAlignment(KaraokeStems.Capture(epoch, captureFrame, rate, buffer, captureHint))
            }
            capture = null
            // Until a match is found another capture follows after a second; then one every 30 s
            // confirms that the separated vocal still lines up.
            nextCapture = frame + rate.toLong() * if (aligned == null) 1 else RECHECK_SECONDS
        }
    }

    /** The song position, in 44.1 kHz frames, that the player's reported position suggests for this frame. */
    private fun hintModel(): Long {
        val hint = Karaoke.hint ?: return -1L
        val elapsedMs = if (hint.playing) (System.nanoTime() - hint.atNanos) / 1_000_000.0 * hint.speed else 0.0
        val ms = hint.positionMs + elapsedMs + LEAD_MS
        return (ms * MdxStft.SAMPLE_RATE / 1000.0).toLong().coerceAtLeast(0L)
    }

    /** A second-order filter (RBJ cookbook) for the simple reduction's vocal band. */
    private class Biquad {
        private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
        private var z1 = 0.0; private var z2 = 0.0

        fun highPass(frequency: Double, rate: Int) = design(frequency, rate, high = true)
        fun lowPass(frequency: Double, rate: Int) = design(frequency, rate, high = false)

        private fun design(frequency: Double, rate: Int, high: Boolean) {
            val w = 2.0 * PI * min(frequency, rate * 0.45) / rate
            val alpha = sin(w) / (2.0 * 0.7071)
            val c = cos(w)
            val a0 = 1.0 + alpha
            if (high) {
                b0 = (1.0 + c) / 2.0 / a0; b1 = -(1.0 + c) / a0; b2 = b0
            } else {
                b0 = (1.0 - c) / 2.0 / a0; b1 = (1.0 - c) / a0; b2 = b0
            }
            a1 = -2.0 * c / a0; a2 = (1.0 - alpha) / a0
            reset()
        }

        fun reset() { z1 = 0.0; z2 = 0.0 }

        fun run(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    companion object {
        /** Frames sent for alignment: about 0.37 s at 44.1 kHz. */
        const val CAPTURE_FRAMES = 16_384
        const val RECHECK_SECONDS = 30
        /** How far the processor usually runs ahead of what is heard. */
        const val LEAD_MS = 250.0
    }
}
