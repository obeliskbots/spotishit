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

import android.content.Context
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Separates the vocal of the playing song a little ahead of the player, on one worker thread.
 *
 * The song is decoded a second time by [KaraokeDecoder], converted to 44.1 kHz and cut into segments
 * of [MdxStft.KEEP] frames (about 5.8 s); each is separated with [MdxSeparator] together with
 * [MdxStft.TRIM] frames of context on either side, and its vocal is kept as 16-bit stereo. Segments
 * from just behind the play position to [AHEAD] segments ahead are kept; a jump elsewhere restarts
 * the decoder there.
 *
 * The audio stage cannot be told which moment of the song a buffer holds, so it sends a short
 * capture of what it plays ([requestAlignment]); the worker finds that capture in its own decode by
 * normalised cross-correlation near the player's reported position and publishes the match as
 * [alignment].
 */
internal class KaraokeStems(
    private val context: Context,
    private val input: KaraokeInput,
    private val events: Events,
) {
    /** Receives the worker's progress. Called on the worker thread. */
    interface Events {
        fun preparing(what: String, done: Long, total: Long)
        fun ready()
        fun failed()
    }

    /** One separated segment: [KEEP] frames of interleaved stereo vocal at 44.1 kHz. */
    class Segment(val index: Int, val vocal: ShortArray)

    /** A capture of the stage's input, with the stage's flush count and first frame. */
    class Capture(val epoch: Int, val frame: Long, val rate: Int, val samples: FloatArray, val hintModel: Long)

    /** The model-rate position [model] that the stage's frame [frame] plays, for flush count [epoch]. */
    class Alignment(val epoch: Int, val frame: Long, val model: Double, val score: Float)

    val segments = ConcurrentHashMap<Int, Segment>()
    private val mixes = ConcurrentHashMap<Int, Mix>()

    /** The model-rate frame the stage is playing, or -1 when not known yet. */
    @Volatile var playPosition: Long = -1L

    @Volatile var alignment: Alignment? = null
        private set

    @Volatile private var capture: Capture? = null
    @Volatile private var stopped = false
    @Volatile var songEnd: Long = Long.MAX_VALUE
        private set

    private var thread: Thread? = null

    fun start() {
        thread = Thread({ run() }, "KaraokeStems").apply {
            priority = Thread.NORM_PRIORITY
            start()
        }
    }

    fun stop() {
        stopped = true
        thread?.interrupt()
        thread = null
        segments.clear()
        mixes.clear()
    }

    fun requestAlignment(value: Capture) {
        capture = value
    }

    private val pcm = Pcm(MdxStft.CHUNK + 2 * MdxStft.KEEP)
    private var decoder: KaraokeDecoder? = null
    private var resampler: Linear? = null
    private var nextOut = 0L
    private var dropUntil = 0L
    private var decoderDone = false

    private fun run() {
        var separator: MdxSeparator? = null
        try {
            if (!OnnxRuntimeLoaderBridge.supported()) throw IllegalStateException("Vocal separation is not part of this build")
            OnnxRuntimeLoaderBridge.ensure(context) { done, total -> events.preparing("runtime", done, total) }
            if (!KaraokeModel.installed(context)) {
                KaraokeModel.download(context) { done, total -> events.preparing("model", done, total) }
            }
            if (stopped) return
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
            val model = KaraokeModel.file(context)
            separator = try {
                MdxSeparator(model.absolutePath, threads)
            } catch (error: Throwable) {
                KaraokeModel.removeDamaged(model)
                throw error
            }
            val left = FloatArray(MdxStft.CHUNK)
            val right = FloatArray(MdxStft.CHUNK)
            val vocalLeft = FloatArray(MdxStft.CHUNK)
            val vocalRight = FloatArray(MdxStft.CHUNK)
            var announced = false
            while (!stopped) {
                val position = playPosition
                if (position < 0L) {
                    Thread.sleep(50)
                    continue
                }
                val playing = (position / MdxStft.KEEP).toInt()
                tryAlign()
                val need = (playing..playing + AHEAD).firstOrNull { !segments.containsKey(it) && it.toLong() * MdxStft.KEEP < songEnd }
                evict(playing)
                if (need == null) {
                    Thread.sleep(80)
                    continue
                }
                if (!fill(need, position)) {
                    if (stopped) break
                    Thread.sleep(80)
                    continue
                }
                tryAlign()
                chunk(need, left, right)
                if (stopped || !wanted(need)) continue
                val started = System.nanoTime()
                separator.separate(left, right, vocalLeft, vocalRight)
                val vocal = ShortArray(MdxStft.KEEP * 2)
                for (i in 0 until MdxStft.KEEP) {
                    vocal[2 * i] = toShort(vocalLeft[MdxStft.TRIM + i])
                    vocal[2 * i + 1] = toShort(vocalRight[MdxStft.TRIM + i])
                }
                segments[need] = Segment(need, vocal)
                if (!announced) {
                    announced = true
                    Log.i(TAG, "First segment separated in ${(System.nanoTime() - started) / 1_000_000} ms")
                    events.ready()
                }
            }
        } catch (interrupted: InterruptedException) {
            // Stopped.
        } catch (error: Throwable) {
            if (!stopped) {
                Log.w(TAG, "Vocal separation stopped: ${error.message ?: error.javaClass.simpleName}")
                events.failed()
            }
        } finally {
            runCatching { separator?.close() }
            runCatching { decoder?.close() }
            decoder = null
        }
    }

    private fun wanted(index: Int): Boolean {
        val position = playPosition
        if (position < 0) return true
        val playing = (position / MdxStft.KEEP).toInt()
        return index in (playing - 1)..(playing + AHEAD)
    }

    private fun evict(playing: Int) {
        segments.keys.filter { it < playing - BEHIND || it > playing + AHEAD + 1 }.forEach { segments.remove(it) }
        mixes.keys.filter { it < playing - BEHIND - 1 || it > playing + AHEAD + 2 }.forEach { mixes.remove(it) }
    }

    /**
     * Makes the decoded buffer hold the whole chunk of segment [index], restarting the decoder when
     * the chunk is behind the buffer or far ahead of it. Returns false when the song ended first.
     */
    private fun fill(index: Int, position: Long): Boolean {
        val chunkStart = index.toLong() * MdxStft.KEEP - MdxStft.TRIM
        val chunkEnd = chunkStart + MdxStft.CHUNK
        val bufferStart = pcm.start
        val bufferEnd = pcm.start + pcm.count
        val restart = decoder == null || chunkStart.coerceAtLeast(0L) < bufferStart ||
            chunkStart > bufferEnd + MdxStft.SAMPLE_RATE * 8L
        // A restart begins early enough that the stage's first capture can be found in the decode.
        if (restart) restartAt(min(chunkStart, position - ALIGN_RADIUS).coerceAtLeast(0L))
        while (!stopped && pcm.start + pcm.count < min(chunkEnd, songEnd)) {
            if (!wanted(index)) return false
            if (!decodeBlock()) break
        }
        return pcm.start + pcm.count >= min(chunkEnd, songEnd) || decoderDone
    }

    private fun restartAt(frame: Long) {
        val current = decoder ?: KaraokeDecoder(context, input) { stopped }.also {
            // A decoder that fails to open is closed here: it is not stored, so nothing else would
            // release its extractor and codec.
            try {
                it.open()
            } catch (error: Throwable) {
                runCatching { it.close() }
                throw error
            }
            decoder = it
            if (it.durationUs > 0) songEnd = it.durationUs * MdxStft.SAMPLE_RATE / 1_000_000L
        }
        if (frame > 0L || pcm.count > 0) current.seek(frame * 1_000_000L / MdxStft.SAMPLE_RATE)
        pcm.reset(frame)
        resampler = null
        dropUntil = frame
        nextOut = -1L
        decoderDone = false
    }

    /** Decodes one block into the buffer. Returns false at the end of the song. */
    private fun decodeBlock(): Boolean {
        val current = decoder ?: return false
        if (decoderDone) return false
        val more = current.next { l, r, n, timeUs ->
            val rate = current.sampleRate
            var linear = resampler
            if (linear == null || linear.rate != rate) {
                linear = Linear(rate)
                resampler = linear
                nextOut = (timeUs * MdxStft.SAMPLE_RATE / 1_000_000.0).roundToLong()
                // A decoder that starts after the wanted frame leaves silence before it.
                while (pcm.start + pcm.count < nextOut && pcm.start + pcm.count >= dropUntil) pcm.append(0f, 0f)
            }
            linear.feed(l, r, n) { a, b ->
                if (nextOut >= dropUntil && nextOut == pcm.start + pcm.count) pcm.append(a, b)
                nextOut++
            }
        }
        if (!more) {
            decoderDone = true
            songEnd = pcm.start + pcm.count
        }
        storeMixes()
        return more
    }

    /**
     * Keeps a mono copy of every segment the buffer holds up to its end (or up to the end of the
     * song), for alignment. A segment whose start was not decoded keeps the frames it has.
     */
    private fun storeMixes() {
        if (pcm.count == 0) return
        val bufferEnd = pcm.start + pcm.count
        val first = (pcm.start / MdxStft.KEEP).toInt()
        val last = ((bufferEnd - 1) / MdxStft.KEEP).toInt()
        for (s in first..last) {
            val from = s.toLong() * MdxStft.KEEP
            val complete = bufferEnd >= from + MdxStft.KEEP || decoderDone
            if (!complete) continue
            val validFrom = (pcm.start - from).coerceIn(0L, MdxStft.KEEP.toLong()).toInt()
            val known = mixes[s]
            if (known != null && known.from <= validFrom) continue
            val mono = ShortArray(MdxStft.KEEP)
            for (i in validFrom until MdxStft.KEEP) {
                val at = from + i - pcm.start
                if (at < pcm.count) mono[i] = toShort((pcm.left[at.toInt()] + pcm.right[at.toInt()]) * 0.5f)
            }
            mixes[s] = Mix(validFrom, mono)
        }
    }

    /** A mono copy of one segment; frames before [from] were not decoded. */
    private class Mix(val from: Int, val data: ShortArray)

    /** Copies the chunk of segment [index] out of the buffer, with silence outside the song. */
    private fun chunk(index: Int, left: FloatArray, right: FloatArray) {
        val chunkStart = index.toLong() * MdxStft.KEEP - MdxStft.TRIM
        for (i in 0 until MdxStft.CHUNK) {
            val frame = chunkStart + i
            val at = frame - pcm.start
            if (frame < 0 || frame >= songEnd || at < 0 || at >= pcm.count) {
                left[i] = 0f; right[i] = 0f
            } else {
                left[i] = pcm.left[at.toInt()]; right[i] = pcm.right[at.toInt()]
            }
        }
        // The next segment's chunk starts KEEP frames later; nothing before it is needed again.
        pcm.dropBefore(chunkStart + MdxStft.KEEP)
    }

    /** Matches a pending capture against the decoded mix near its hint. */
    private fun tryAlign() {
        val request = capture ?: return
        val samples = resampleMono(request.samples, request.rate)
        val radius = ALIGN_RADIUS
        val from = request.hintModel - radius
        val length = (2 * radius + samples.size).toInt()
        val reference = FloatArray(length)
        var missing = 0
        for (i in 0 until length) {
            val frame = from + i
            val value = mixAt(frame)
            if (value == null) {
                missing++
            } else {
                reference[i] = value
            }
        }
        if (missing > length / 3) {
            // The decode has not reached this part of the song yet; the request stays pending.
            return
        }
        capture = null
        val match = correlate(samples, reference) ?: run {
            Log.d(TAG, "No alignment near ${request.hintModel / 44.1} ms; asking again")
            return
        }
        val model = (from + match.first).toDouble()
        alignment = Alignment(request.epoch, request.frame, model, match.second)
        Log.i(TAG, "Aligned: stage frame ${request.frame} plays ${"%.0f".format(model / 44.1)} ms (score ${"%.2f".format(match.second)}, hint ${request.hintModel / 44.1} ms)")
    }

    private fun mixAt(frame: Long): Float? {
        if (frame < 0) return 0f
        if (frame >= songEnd) return 0f
        val at = frame - pcm.start
        if (at >= 0 && at < pcm.count) return (pcm.left[at.toInt()] + pcm.right[at.toInt()]) * 0.5f
        val mix = mixes[(frame / MdxStft.KEEP).toInt()] ?: return null
        val offset = (frame % MdxStft.KEEP).toInt()
        if (offset < mix.from) return null
        return mix.data[offset] / 32768f
    }

    private fun resampleMono(samples: FloatArray, rate: Int): FloatArray {
        if (rate == MdxStft.SAMPLE_RATE) return samples
        val out = ArrayList<Float>(samples.size)
        Linear(rate).feed(samples, samples, samples.size) { a, _ -> out.add(a) }
        return out.toFloatArray()
    }

    /** Converts decoded audio to 44.1 kHz by linear interpolation, block by block. */
    private class Linear(val rate: Int) {
        private val step = rate.toDouble() / MdxStft.SAMPLE_RATE
        private var position = -1.0
        private var previousLeft = 0f
        private var previousRight = 0f
        private var primed = false

        fun feed(left: FloatArray, right: FloatArray, count: Int, out: (Float, Float) -> Unit) {
            if (count <= 0) return
            if (rate == MdxStft.SAMPLE_RATE) {
                for (i in 0 until count) out(left[i], right[i])
                return
            }
            if (!primed) {
                previousLeft = left[0]; previousRight = right[0]; primed = true
            }
            while (position <= count - 1) {
                val i = floor(position).toInt()
                val frac = (position - i).toFloat()
                val l0 = if (i < 0) previousLeft else left[i]
                val r0 = if (i < 0) previousRight else right[i]
                val l1 = if (i + 1 < 0) previousLeft else left[min(i + 1, count - 1)]
                val r1 = if (i + 1 < 0) previousRight else right[min(i + 1, count - 1)]
                out(l0 + (l1 - l0) * frac, r0 + (r1 - r0) * frac)
                position += step
            }
            position -= count
            previousLeft = left[count - 1]; previousRight = right[count - 1]
        }
    }

    /** Stereo float frames at 44.1 kHz with an absolute first frame. */
    private class Pcm(capacity: Int) {
        val left = FloatArray(capacity)
        val right = FloatArray(capacity)
        var start = 0L
        var count = 0

        fun reset(frame: Long) {
            start = frame
            count = 0
        }

        fun append(l: Float, r: Float) {
            if (count == left.size) dropBefore(start + left.size / 4)
            left[count] = l; right[count] = r
            count++
        }

        fun dropBefore(frame: Long) {
            val drop = (frame - start).coerceIn(0L, count.toLong()).toInt()
            if (drop == 0) return
            System.arraycopy(left, drop, left, 0, count - drop)
            System.arraycopy(right, drop, right, 0, count - drop)
            count -= drop
            start += drop
        }
    }

    companion object {
        const val TAG = "SpotishitKaraoke"
        /** Separated segments kept ahead of the play position (about 29 s). */
        const val AHEAD = 5
        const val BEHIND = 1
        /** How far from the reported position a capture is searched for: 2.5 s at 44.1 kHz. */
        const val ALIGN_RADIUS = 110_250L
        private const val DECIMATE = 8
        /** Lowest normalised correlation accepted as the same audio. */
        const val MIN_SCORE = 0.5f

        private fun toShort(value: Float): Short = (value * 32767f).coerceIn(-32768f, 32767f).toInt().toShort()

        /**
         * Finds where [capture] best matches inside [reference]: first on both signals averaged over
         * [DECIMATE] frames, then sample by sample around the best coarse lag. Returns the lag in
         * frames and its normalised correlation, or null when nothing reaches [MIN_SCORE] or the
         * capture is too quiet to tell.
         */
        fun correlate(capture: FloatArray, reference: FloatArray): Pair<Int, Float>? {
            if (reference.size < capture.size) return null
            var energy = 0.0
            for (v in capture) energy += v * v
            if (sqrt(energy / capture.size) < 1e-3) return null
            val cd = decimate(capture)
            val rd = decimate(reference)
            val lags = rd.size - cd.size + 1
            if (lags <= 0) return null
            var cdEnergy = 0.0
            for (v in cd) cdEnergy += v * v
            val prefix = DoubleArray(rd.size + 1)
            for (i in rd.indices) prefix[i + 1] = prefix[i] + rd[i] * rd[i]
            var bestLag = -1
            var best = -1.0
            for (lag in 0 until lags) {
                var sum = 0.0
                for (i in cd.indices) sum += cd[i] * rd[lag + i]
                val windowEnergy = prefix[lag + cd.size] - prefix[lag]
                if (windowEnergy <= 1e-12) continue
                val score = sum / sqrt(cdEnergy * windowEnergy)
                if (score > best) { best = score; bestLag = lag }
            }
            if (bestLag < 0) return null
            val centre = bestLag * DECIMATE
            var fineLag = -1
            var fine = -1.0
            for (lag in max(0, centre - DECIMATE)..min(reference.size - capture.size, centre + DECIMATE)) {
                var sum = 0.0
                var refEnergy = 0.0
                for (i in capture.indices) {
                    val r = reference[lag + i]
                    sum += capture[i] * r
                    refEnergy += r * r
                }
                if (refEnergy <= 1e-12) continue
                val score = sum / sqrt(energy * refEnergy)
                if (score > fine) { fine = score; fineLag = lag }
            }
            if (fineLag < 0 || fine < MIN_SCORE) return null
            return fineLag to fine.toFloat()
        }

        private fun decimate(values: FloatArray): FloatArray {
            val out = FloatArray(values.size / DECIMATE)
            for (i in out.indices) {
                var sum = 0f
                val base = i * DECIMATE
                for (j in 0 until DECIMATE) sum += values[base + j]
                out[i] = sum / DECIMATE
            }
            return out
        }
    }
}

/** Keeps the ONNX Runtime calls in one place, so builds without it never load the model classes. */
internal object OnnxRuntimeLoaderBridge {
    fun supported(): Boolean = com.music.spotui.dj.OnnxRuntimeLoader.supported()

    fun ensure(context: Context, progress: (Long, Long) -> Unit) {
        com.music.spotui.dj.OnnxRuntimeLoader.ensure(context) { done, total -> progress(done, total) }
    }
}
