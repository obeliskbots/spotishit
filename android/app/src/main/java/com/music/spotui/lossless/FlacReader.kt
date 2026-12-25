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

package com.music.spotui.lossless

/**
 * A FLAC decoder for the lossless check, written for bytes that may begin or end in the middle of
 * a frame.
 *
 * It reads the stream description (STREAMINFO) from a native FLAC file (`fLaC`) or from the `dfLa`
 * box of a FLAC track in an MP4 container, then finds frames by their sync code. A frame is used
 * only when its header checksum (CRC-8) and its whole-frame checksum (CRC-16) are both correct, so
 * damaged data, cut-off frames and false sync codes inside compressed data are skipped.
 *
 * Decoding follows the FLAC format specification (RFC 9639): constant, verbatim, fixed-predictor and
 * LPC subframes, Rice and escaped residual partitions, wasted bits, and the left/side, side/right and
 * mid/side channel layouts.
 */
object FlacReader {

    /** The stream description from STREAMINFO. Zero means the value was not stated. */
    data class StreamInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val totalSamples: Long,
        val md5: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is StreamInfo && sampleRate == other.sampleRate && channels == other.channels &&
                bitsPerSample == other.bitsPerSample && totalSamples == other.totalSamples && md5.contentEquals(other.md5)

        override fun hashCode(): Int = ((sampleRate * 31 + channels) * 31 + bitsPerSample) * 31 + totalSamples.hashCode()
    }

    /**
     * One decoded frame: [samples] holds one array per channel, each [blockSize] long. The arrays are
     * used again for the next frame, so whoever receives a frame copies what is needed later.
     */
    class Frame(
        val offset: Int,
        val length: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val blockSize: Int,
        val samples: Array<IntArray>,
        /** Fewest wasted (always zero) low bits among this frame's non-constant subframes; -1 if all were constant. */
        val wastedBits: Int,
    )

    /**
     * Reads STREAMINFO from the start of a native FLAC file (after an ID3 tag, if one comes first),
     * or from the first `dfLa` box found in [data] for FLAC in MP4. Returns null when neither is present.
     */
    fun streamInfo(data: ByteArray, length: Int = data.size): StreamInfo? {
        val marker = indexOf(data, minOf(length, MARKER_SEARCH), FLAC_MARKER)
        if (marker >= 0) return metadataBlocks(data, marker + 4, length)
        val box = indexOf(data, length, DFLA)
        if (box >= 0) return metadataBlocks(data, box + 4 + 4, length)
        return null
    }

    private fun metadataBlocks(data: ByteArray, start: Int, length: Int): StreamInfo? {
        if (start + 4 + 34 > length) return null
        val type = data[start].toInt() and 0x7F
        val size = u24(data, start + 1)
        if (type != 0 || size < 34) return null
        val p = start + 4
        val packed = u64(data, p + 10)
        val rate = (packed ushr 44).toInt() and 0xFFFFF
        val channels = ((packed ushr 41).toInt() and 0x7) + 1
        val bits = ((packed ushr 36).toInt() and 0x1F) + 1
        val total = packed and 0xFFFFFFFFFL
        return StreamInfo(rate, channels, bits, total, data.copyOfRange(p + 18, p + 34))
    }

    /**
     * Decodes every valid frame in `data[from, until)` in order and passes it to [sink]. Decoding
     * stops when [sink] returns false. [info] supplies values that a frame header may leave to
     * STREAMINFO and rejects frames that disagree with it.
     */
    fun decode(data: ByteArray, from: Int, until: Int, info: StreamInfo?, sink: (Frame) -> Boolean) {
        var pos = from.coerceAtLeast(0)
        val end = until.coerceAtMost(data.size)
        val reader = BitReader(data, end)
        val blocks = Blocks()
        while (pos + 6 < end) {
            if (data[pos] != 0xFF.toByte() || (data[pos + 1].toInt() and 0xFE) != 0xF8) {
                pos++
                continue
            }
            val frame = try {
                decodeFrame(reader, pos, end, info, blocks)
            } catch (_: Corrupt) {
                null
            } catch (_: ArrayIndexOutOfBoundsException) {
                null
            }
            if (frame == null) {
                pos++
                continue
            }
            if (!sink(frame)) return
            pos += frame.length
        }
    }

    /**
     * Streams FLAC frames from [readNext] using a bounded sliding buffer so multi-megabyte files
     * do not need to be loaded into a single array. While more input remains, decoding pauses at
     * [TAIL_RESERVE] bytes before the end of the buffer so every frame up to the maximum FLAC block
     * size is seen whole, producing the same frames as [decode] over the entire byte array.
     */
    fun decodeChunked(
        info: StreamInfo?,
        bufferBytes: Int = CHUNK_BYTES,
        tailReserveBytes: Int = TAIL_RESERVE,
        readNext: (ByteArray, Int, Int) -> Int,
        sink: (Frame) -> Boolean,
    ) {
        val reserve = tailReserveBytes.coerceAtLeast(16 * 1024)
        val cap = bufferBytes.coerceAtLeast(reserve + 16 * 1024)
        val buf = ByteArray(cap)
        val blocks = Blocks()
        var filled = 0
        var eof = false
        while (true) {
            while (!eof && filled < buf.size) {
                val n = readNext(buf, filled, buf.size - filled)
                if (n <= 0) {
                    eof = true
                } else {
                    filled += n
                }
            }
            val limit = if (eof) filled else (filled - reserve).coerceAtLeast(0)
            val reader = BitReader(buf, filled)
            var pos = 0
            while (pos + 6 < filled && (eof || pos < limit)) {
                if (buf[pos] != 0xFF.toByte() || (buf[pos + 1].toInt() and 0xFE) != 0xF8) {
                    pos++
                    continue
                }
                val frame = try {
                    decodeFrame(reader, pos, filled, info, blocks)
                } catch (_: Corrupt) {
                    null
                } catch (_: ArrayIndexOutOfBoundsException) {
                    null
                }
                if (frame == null) {
                    pos++
                    continue
                }
                if (!sink(frame)) return
                pos += frame.length
            }
            if (eof) return
            val remaining = filled - pos
            if (remaining > 0 && pos > 0) {
                System.arraycopy(buf, pos, buf, 0, remaining)
            }
            filled = remaining
        }
    }

    private const val CHUNK_BYTES = 1024 * 1024
    private const val TAIL_RESERVE = 512 * 1024

    private class Corrupt : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** The sample arrays of the frames of one stream. Nearly all of its frames have the same size and share them. */
    private class Blocks {
        private var arrays = emptyArray<IntArray>()

        fun of(channels: Int, blockSize: Int): Array<IntArray> {
            if (arrays.size != channels || arrays[0].size != blockSize) arrays = Array(channels) { IntArray(blockSize) }
            return arrays
        }
    }

    private fun decodeFrame(r: BitReader, start: Int, end: Int, info: StreamInfo?, blocks: Blocks): Frame? {
        r.seek(start)
        r.bits(16)
        val bsCode = r.bits(4)
        val rateCode = r.bits(4)
        val channelCode = r.bits(4)
        val sizeCode = r.bits(3)
        if (r.bits(1) != 0) return null
        if (bsCode == 0 || rateCode == 15 || channelCode > 10 || sizeCode == 3) return null
        // Frame or sample number, coded like UTF-8 with up to 7 bytes.
        val first = r.bits(8)
        val extra = when {
            first and 0x80 == 0 -> 0
            first and 0xE0 == 0xC0 -> 1
            first and 0xF0 == 0xE0 -> 2
            first and 0xF8 == 0xF0 -> 3
            first and 0xFC == 0xF8 -> 4
            first and 0xFE == 0xFC -> 5
            first == 0xFE -> 6
            else -> return null
        }
        repeat(extra) { if (r.bits(8) and 0xC0 != 0x80) return null }
        val blockSize = when (bsCode) {
            1 -> 192
            in 2..5 -> 576 shl (bsCode - 2)
            6 -> r.bits(8) + 1
            7 -> r.bits(16) + 1
            else -> 256 shl (bsCode - 8)
        }
        val sampleRate = when (rateCode) {
            0 -> info?.sampleRate ?: return null
            1 -> 88_200
            2 -> 176_400
            3 -> 192_000
            4 -> 8_000
            5 -> 16_000
            6 -> 22_050
            7 -> 24_000
            8 -> 32_000
            9 -> 44_100
            10 -> 48_000
            11 -> 96_000
            12 -> r.bits(8) * 1000
            13 -> r.bits(16)
            else -> r.bits(16) * 10
        }
        val bps = when (sizeCode) {
            0 -> info?.bitsPerSample ?: return null
            1 -> 8
            2 -> 12
            4 -> 16
            5 -> 20
            6 -> 24
            else -> 32
        }
        val headerEnd = r.bytePosition()
        if (headerEnd >= end) return null
        if (crc8(r.data, start, headerEnd) != (r.data[headerEnd].toInt() and 0xFF)) return null
        r.seek(headerEnd + 1)
        val channels = if (channelCode < 8) channelCode + 1 else 2
        if (info != null) {
            if (info.sampleRate > 0 && sampleRate != info.sampleRate) return null
            if (info.channels > 0 && channels != info.channels) return null
            if (info.bitsPerSample > 0 && bps != info.bitsPerSample) return null
        }
        if (blockSize > 65_536 || sampleRate <= 0) return null
        val samples = blocks.of(channels, blockSize)
        var minWasted = Int.MAX_VALUE
        for (ch in 0 until channels) {
            val side = (channelCode == 8 && ch == 1) || (channelCode == 9 && ch == 0) || (channelCode == 10 && ch == 1)
            val wasted = subframe(r, samples[ch], blockSize, if (side) bps + 1 else bps)
            if (wasted >= 0) minWasted = minOf(minWasted, wasted)
        }
        r.alignToByte()
        val crcAt = r.bytePosition()
        if (crcAt + 2 > end) throw Corrupt()
        val expected = ((r.data[crcAt].toInt() and 0xFF) shl 8) or (r.data[crcAt + 1].toInt() and 0xFF)
        if (crc16(r.data, start, crcAt) != expected) return null
        decorrelate(channelCode, samples, blockSize)
        return Frame(
            offset = start,
            length = crcAt + 2 - start,
            sampleRate = sampleRate,
            bitsPerSample = bps,
            blockSize = blockSize,
            samples = samples,
            wastedBits = if (minWasted == Int.MAX_VALUE) -1 else minWasted,
        )
    }

    /** Decodes one subframe into [out]. Returns its wasted-bit count, or -1 for a constant subframe. */
    private fun subframe(r: BitReader, out: IntArray, blockSize: Int, bits: Int): Int {
        if (r.bits(1) != 0) throw Corrupt()
        val type = r.bits(6)
        var wasted = 0
        if (r.bits(1) == 1) wasted = r.unary() + 1
        val size = bits - wasted
        if (size <= 0 || size > 33) throw Corrupt()
        when {
            type == 0 -> {
                val v = r.signed(size)
                out.fill(v, 0, blockSize)
                return -1
            }
            type == 1 -> for (i in 0 until blockSize) out[i] = r.signed(size)
            type in 8..12 -> {
                val order = type - 8
                if (order > blockSize) throw Corrupt()
                for (i in 0 until order) out[i] = r.signed(size)
                residual(r, out, blockSize, order)
                fixed(out, blockSize, order)
            }
            type >= 32 -> {
                val order = type - 31
                if (order > blockSize) throw Corrupt()
                for (i in 0 until order) out[i] = r.signed(size)
                val precision = r.bits(4) + 1
                if (precision == 16) throw Corrupt()
                val shift = r.signed(5)
                if (shift < 0) throw Corrupt()
                val coefficients = IntArray(order) { r.signed(precision) }
                residual(r, out, blockSize, order)
                lpc(out, blockSize, coefficients, shift)
            }
            else -> throw Corrupt()
        }
        if (wasted > 0) for (i in 0 until blockSize) out[i] = out[i] shl wasted
        return wasted
    }

    private fun residual(r: BitReader, out: IntArray, blockSize: Int, order: Int) {
        val method = r.bits(2)
        if (method > 1) throw Corrupt()
        val paramBits = if (method == 0) 4 else 5
        val escape = (1 shl paramBits) - 1
        val partitionOrder = r.bits(4)
        val partitions = 1 shl partitionOrder
        if (blockSize % partitions != 0) throw Corrupt()
        val perPartition = blockSize shr partitionOrder
        if (perPartition < order) throw Corrupt()
        var i = order
        for (p in 0 until partitions) {
            val count = if (p == 0) perPartition - order else perPartition
            val param = r.bits(paramBits)
            if (param == escape) {
                val raw = r.bits(5)
                for (k in 0 until count) out[i++] = if (raw == 0) 0 else r.signed(raw)
            } else {
                for (k in 0 until count) {
                    val q = r.unary()
                    val u = (q.toLong() shl param) or (if (param > 0) r.bits(param).toLong() else 0L)
                    out[i++] = ((u ushr 1) xor -(u and 1L)).toInt()
                }
            }
        }
    }

    private fun fixed(s: IntArray, n: Int, order: Int) {
        when (order) {
            0 -> Unit
            1 -> for (i in 1 until n) s[i] += s[i - 1]
            2 -> for (i in 2 until n) s[i] += 2 * s[i - 1] - s[i - 2]
            3 -> for (i in 3 until n) s[i] += 3 * s[i - 1] - 3 * s[i - 2] + s[i - 3]
            4 -> for (i in 4 until n) s[i] += 4 * s[i - 1] - 6 * s[i - 2] + 4 * s[i - 3] - s[i - 4]
        }
    }

    private fun lpc(s: IntArray, n: Int, c: IntArray, shift: Int) {
        val order = c.size
        for (i in order until n) {
            var sum = 0L
            for (j in 0 until order) sum += c[j].toLong() * s[i - 1 - j]
            s[i] += (sum shr shift).toInt()
        }
    }

    private fun decorrelate(code: Int, s: Array<IntArray>, n: Int) {
        when (code) {
            8 -> for (i in 0 until n) s[1][i] = s[0][i] - s[1][i]
            9 -> for (i in 0 until n) s[0][i] = s[0][i] + s[1][i]
            10 -> for (i in 0 until n) {
                val side = s[1][i]
                val mid = (s[0][i] shl 1) or (side and 1)
                s[0][i] = (mid + side) shr 1
                s[1][i] = (mid - side) shr 1
            }
        }
    }

    /** Reads bits most significant first from a byte array. */
    private class BitReader(val data: ByteArray, private val end: Int) {
        private var byte = 0
        private var bit = 0

        fun seek(position: Int) {
            byte = position
            bit = 0
        }

        fun bytePosition(): Int = byte

        fun alignToByte() {
            if (bit != 0) {
                bit = 0
                byte++
            }
        }

        fun bits(count: Int): Int {
            var value = 0
            var left = count
            while (left > 0) {
                if (byte >= end) throw Corrupt()
                val available = 8 - bit
                val take = minOf(available, left)
                val current = data[byte].toInt() and 0xFF
                val chunk = (current ushr (available - take)) and ((1 shl take) - 1)
                value = (value shl take) or chunk
                left -= take
                bit += take
                if (bit == 8) {
                    bit = 0
                    byte++
                }
            }
            return value
        }

        fun signed(count: Int): Int {
            if (count > 32) {
                // A 33-bit side channel of 32-bit audio; values that need all 33 bits do not occur in practice.
                val high = bits(count - 32)
                val low = bits(32)
                return if (high and 1 != 0 && low >= 0) low or Int.MIN_VALUE else low
            }
            val raw = if (count == 32) (bits(16) shl 16) or bits(16) else bits(count)
            return if (count == 32) raw else (raw shl (32 - count)) shr (32 - count)
        }

        /** Counts zero bits up to the next one bit and consumes that one bit. */
        fun unary(): Int {
            var zeros = 0
            while (true) {
                if (byte >= end) throw Corrupt()
                val current = (data[byte].toInt() shl bit) and 0xFF
                if (current == 0) {
                    zeros += 8 - bit
                    bit = 0
                    byte++
                    if (zeros > 1 shl 20) throw Corrupt()
                    continue
                }
                val lead = Integer.numberOfLeadingZeros(current) - 24
                zeros += lead
                bit += lead + 1
                if (bit >= 8) {
                    bit -= 8
                    byte++
                }
                return zeros
            }
        }
    }

    private val DFLA = byteArrayOf('d'.code.toByte(), 'f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte())
    private val FLAC_MARKER = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())

    /** How far into the data the `fLaC` marker is looked for: past a large ID3 tag with cover art. */
    private const val MARKER_SEARCH = 1024 * 1024

    private fun indexOf(data: ByteArray, length: Int, needle: ByteArray): Int {
        outer@ for (i in 0..(length - needle.size)) {
            for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun u24(d: ByteArray, p: Int): Int =
        ((d[p].toInt() and 0xFF) shl 16) or ((d[p + 1].toInt() and 0xFF) shl 8) or (d[p + 2].toInt() and 0xFF)

    private fun u64(d: ByteArray, p: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (d[p + i].toLong() and 0xFF)
        return v
    }

    private val CRC8 = IntArray(256) { n ->
        var c = n
        repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF }
        c
    }

    private val CRC16 = IntArray(256) { n ->
        var c = n shl 8
        repeat(8) { c = if (c and 0x8000 != 0) ((c shl 1) xor 0x8005) and 0xFFFF else (c shl 1) and 0xFFFF }
        c
    }

    internal fun crc8(d: ByteArray, from: Int, until: Int): Int {
        var c = 0
        for (i in from until until) c = CRC8[c xor (d[i].toInt() and 0xFF)]
        return c
    }

    internal fun crc16(d: ByteArray, from: Int, until: Int): Int {
        var c = 0
        for (i in from until until) c = ((c shl 8) and 0xFFFF) xor CRC16[((c ushr 8) xor (d[i].toInt() and 0xFF)) and 0xFF]
        return c
    }
}
