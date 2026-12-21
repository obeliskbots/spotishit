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

package com.music.spotui.podcast

/**
 * Reads the frames of an MPEG audio Layer III stream (an MP3 file) as its bytes arrive and keeps a
 * 64-bit hash of each frame, with the frame's byte offset.
 *
 * Podcast hosts that add advertisements to an episode join separately encoded files frame by
 * frame, so the frames of the episode itself are byte-identical in every copy, while the added
 * parts differ. Comparing frame hashes ([InsertedAdMatcher]) finds the added parts without decoding
 * any audio. Frame `i` starts `i * samplesPerFrame / sampleRate` seconds into the episode, which is
 * also how the player counts the position.
 *
 * ID3v2 tags (at the start or between frames), an ID3v1 tag at the end and stray bytes are
 * skipped. A Xing, Info or VBRI header in the first frame is not counted, because the player does
 * not play it either. Only frames with the version, layer and sample rate of the first frame are
 * accepted, which keeps random bytes from being taken for a frame.
 *
 * [recordOffsets] keeps each frame's byte offset; a copy used only for comparison can leave it off.
 */
class Mp3FrameHashes(private val recordOffsets: Boolean = true) {
    /** Samples per second of the first frame, 0 until a frame was read. */
    var sampleRate = 0
        private set

    /** Samples in each frame (1152 for MPEG-1, 576 for MPEG-2 and 2.5), 0 until a frame was read. */
    var samplesPerFrame = 0
        private set

    /** Whether the stream is not MPEG audio Layer III (for example an MP4 file). */
    var unsupported = false
        private set

    /** Whether every frame so far had the same bit rate and no VBR header was seen. */
    var constantBitrate = true
        private set

    /** Frames read so far. */
    var count = 0
        private set

    /** Bytes given to [feed] so far, counted from the start of the file. */
    var bytesRead = 0L
        private set

    private var hashes = LongArray(4096)
    private var offsets = if (recordOffsets) LongArray(4096) else LongArray(0)

    // Header fields every later frame must share with the first one.
    private var version = -1
    private var layerBits = -1
    private var sampleRateIndex = -1
    private var firstBitrate = -1
    private var firstFrameSeen = false

    // Bytes not consumed yet, starting at file offset [bufferStart].
    private var buffer = ByteArray(64 * 1024)
    private var bufferLength = 0
    private var bufferStart = 0L

    /** Bytes of a tag still to be skipped. */
    private var skipRemaining = 0L
    private var finished = false

    /** The hash of frame [index]. */
    fun hash(index: Int): Long = hashes[index]

    /** The byte offset of frame [index] in the file (only with [recordOffsets]). */
    fun offset(index: Int): Long = offsets[index]

    /**
     * The array that holds the hashes; only the first [count] entries are meaningful. It is
     * replaced when it grows, so use it only on the thread that calls [feed].
     */
    internal fun hashesInPlace(): LongArray = hashes

    /** Where frame [index] starts, in milliseconds from the start of the episode. */
    fun timeMs(index: Int): Long = framesToMs(index.toLong(), samplesPerFrame, sampleRate)

    /** The length of the frames read so far, in milliseconds. */
    fun durationMs(): Long = timeMs(count)

    /** Frames that make up [ms] milliseconds, rounded down (0 until a frame was read). */
    fun msToFrames(ms: Long): Int =
        if (samplesPerFrame <= 0 || sampleRate <= 0) 0 else ((ms * sampleRate) / (samplesPerFrame * 1000L)).toInt()

    /** Adds the next [length] bytes of the file. */
    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        if (finished || unsupported || length <= 0) return
        bytesRead += length
        var from = offset
        var left = length
        if (skipRemaining > 0L) {
            val skip = minOf(skipRemaining, left.toLong()).toInt()
            skipRemaining -= skip
            from += skip
            left -= skip
            bufferStart += skip
        }
        if (left <= 0) return
        ensureCapacity(bufferLength + left)
        System.arraycopy(bytes, from, buffer, bufferLength, left)
        bufferLength += left
        parse(endOfStream = false)
    }

    /** Reads what is left after the last bytes were given. */
    fun finish() {
        if (finished) return
        parse(endOfStream = true)
        finished = true
    }

    private fun ensureCapacity(size: Int) {
        if (size <= buffer.size) return
        var next = buffer.size * 2
        while (next < size) next *= 2
        buffer = buffer.copyOf(next)
    }

    private fun parse(endOfStream: Boolean) {
        var p = 0
        val n = bufferLength
        val b = buffer
        while (p < n) {
            // ID3v2 tag: "ID3", version, flags, then a 28-bit size.
            if (n - p >= 3 && b[p] == 'I'.code.toByte() && b[p + 1] == 'D'.code.toByte() && b[p + 2] == '3'.code.toByte()) {
                if (n - p < 10) {
                    if (endOfStream) p = n
                    break
                }
                val size = ((b[p + 6].toInt() and 0x7F) shl 21) or ((b[p + 7].toInt() and 0x7F) shl 14) or
                    ((b[p + 8].toInt() and 0x7F) shl 7) or (b[p + 9].toInt() and 0x7F)
                val footer = if ((b[p + 5].toInt() and 0x10) != 0) 10 else 0
                val total = 10L + size + footer
                val available = (n - p).toLong()
                if (total <= available) {
                    p += total.toInt()
                } else {
                    skipRemaining = total - available
                    p = n
                }
                continue
            }
            // ID3v1 tag at the end of the file.
            if (n - p >= 3 && b[p] == 'T'.code.toByte() && b[p + 1] == 'A'.code.toByte() && b[p + 2] == 'G'.code.toByte() && firstFrameSeen) {
                if (n - p < 128 && !endOfStream) break
                p = minOf(n, p + 128)
                continue
            }
            if (count == 0 && !firstFrameSeen && n - p >= 8 && looksLikeMp4(b, p)) {
                unsupported = true
                p = n
                break
            }
            if (n - p < 4) {
                if (endOfStream) p = n
                break
            }
            val size = frameSize(b, p)
            if (size <= 0) {
                p++
                continue
            }
            if (n - p < size) {
                if (endOfStream) p = n
                break
            }
            // Before the first frame, a second header right after it confirms the sync.
            if (!firstFrameSeen) {
                val next = p + size
                if (next + 4 <= n) {
                    if (frameSizeLike(b, next, b, p) <= 0) {
                        p++
                        continue
                    }
                } else if (!endOfStream) {
                    break
                }
            }
            accept(b, p, size)
            p += size
        }
        if (p > 0) {
            System.arraycopy(b, p, b, 0, n - p)
            bufferLength = n - p
            bufferStart += p
        }
        // A stream that shows no frame in its first part is not MPEG audio Layer III.
        if (!firstFrameSeen && bytesRead > NO_FRAME_LIMIT) unsupported = true
    }

    private fun accept(b: ByteArray, p: Int, size: Int) {
        val header = header(b, p)
        if (!firstFrameSeen) {
            firstFrameSeen = true
            version = (header ushr 19) and 3
            layerBits = (header ushr 17) and 3
            sampleRateIndex = (header ushr 10) and 3
            firstBitrate = (header ushr 12) and 15
            sampleRate = SAMPLE_RATES[version][sampleRateIndex]
            samplesPerFrame = if (version == VERSION_1) 1152 else 576
            val vbrHeader = vbrHeaderAt(b, p, header, size)
            if (vbrHeader != null) {
                // The player skips this frame; it describes the file instead of holding audio.
                if (vbrHeader != "Info") constantBitrate = false
                return
            }
        } else if (((header ushr 12) and 15) != firstBitrate) {
            constantBitrate = false
        }
        if (count == hashes.size) {
            hashes = hashes.copyOf(count * 2)
            if (recordOffsets) offsets = offsets.copyOf(count * 2)
        }
        hashes[count] = frameHash(b, p, size)
        if (recordOffsets) offsets[count] = bufferStart + p
        count++
    }

    /** The size of the frame at [p], or 0 when no acceptable frame header is there. */
    private fun frameSize(b: ByteArray, p: Int): Int {
        if (!firstFrameSeen) return rawFrameSize(b, p)
        val header = header(b, p)
        if (((header ushr 19) and 3) != version || ((header ushr 17) and 3) != layerBits ||
            ((header ushr 10) and 3) != sampleRateIndex
        ) {
            return 0
        }
        return rawFrameSize(b, p)
    }

    /** The size of the frame at [p] when it shares version, layer and sample rate with the one at [q]. */
    private fun frameSizeLike(b: ByteArray, p: Int, a: ByteArray, q: Int): Int {
        val size = rawFrameSize(b, p)
        if (size <= 0) return 0
        val h = header(b, p)
        val first = header(a, q)
        val mask = (3 shl 19) or (3 shl 17) or (3 shl 10)
        return if ((h and mask) == (first and mask)) size else 0
    }

    private fun looksLikeMp4(b: ByteArray, p: Int): Boolean =
        b[p + 4] == 'f'.code.toByte() && b[p + 5] == 't'.code.toByte() && b[p + 6] == 'y'.code.toByte() && b[p + 7] == 'p'.code.toByte()

    /** "Xing", "Info" or "VBRI" when the frame at [p] carries such a header, else null. */
    private fun vbrHeaderAt(b: ByteArray, p: Int, header: Int, size: Int): String? {
        val mono = ((header ushr 6) and 3) == 3
        val sideInfo = if (version == VERSION_1) (if (mono) 17 else 32) else (if (mono) 9 else 17)
        val at = p + 4 + sideInfo
        if (at + 4 <= p + size) {
            val tag = String(b, at, 4, Charsets.ISO_8859_1)
            if (tag == "Xing" || tag == "Info") return tag
        }
        val vbri = p + 36
        if (vbri + 4 <= p + size && String(b, vbri, 4, Charsets.ISO_8859_1) == "VBRI") return "VBRI"
        return null
    }

    companion object {
        private const val VERSION_1 = 3
        private const val LAYER_3 = 1

        /** Bytes read without finding a frame after which the stream counts as unsupported. */
        private const val NO_FRAME_LIMIT = 512L * 1024L

        /** Sample rates by version bits (2.5, reserved, 2, 1) and sample rate index. */
        private val SAMPLE_RATES = arrayOf(
            intArrayOf(11025, 12000, 8000, 0),
            intArrayOf(0, 0, 0, 0),
            intArrayOf(22050, 24000, 16000, 0),
            intArrayOf(44100, 48000, 32000, 0),
        )
        private val BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        private val BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

        fun framesToMs(frames: Long, samplesPerFrame: Int, sampleRate: Int): Long =
            if (sampleRate <= 0) 0L else frames * samplesPerFrame * 1000L / sampleRate

        private fun header(b: ByteArray, p: Int): Int =
            ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or
                ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)

        /** The size of a Layer III frame whose header starts at [p], or 0 when it is not one. */
        internal fun rawFrameSize(b: ByteArray, p: Int): Int {
            if (p + 4 > b.size) return 0
            val h = header(b, p)
            if (((h ushr 21) and 0x7FF) != 0x7FF) return 0
            val version = (h ushr 19) and 3
            if (version == 1) return 0
            if (((h ushr 17) and 3) != LAYER_3) return 0
            val bitrateIndex = (h ushr 12) and 15
            if (bitrateIndex == 0 || bitrateIndex == 15) return 0
            val rateIndex = (h ushr 10) and 3
            if (rateIndex == 3) return 0
            if ((h and 3) == 2) return 0 // reserved emphasis value
            val padding = (h ushr 9) and 1
            val sampleRate = SAMPLE_RATES[version][rateIndex]
            val bitrate = (if (version == VERSION_1) BITRATES_V1 else BITRATES_V2)[bitrateIndex] * 1000
            val coefficient = if (version == VERSION_1) 144 else 72
            return coefficient * bitrate / sampleRate + padding
        }

        /** A 64-bit hash of a frame's bytes (FNV-1a, then mixed so every bit depends on every byte). */
        internal fun frameHash(b: ByteArray, p: Int, size: Int): Long {
            var h = -0x340d631b7bdddcdbL // FNV-1a offset basis
            for (i in p until p + size) {
                h = (h xor (b[i].toLong() and 0xFF)) * 0x100000001b3L
            }
            h = (h xor (h ushr 33)) * -0xae502812aa7333L
            h = (h xor (h ushr 33)) * -0x3b314601e57a13adL
            h = h xor (h ushr 33)
            return if (h == 0L) 1L else h
        }
    }
}
