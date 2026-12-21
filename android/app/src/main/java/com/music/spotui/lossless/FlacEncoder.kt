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

import java.io.OutputStream
import java.security.MessageDigest

/**
 * A lossless FLAC encoder for decoded PCM, used to store ALAC downloads as FLAC (see [AlacToFlac]).
 *
 * The output follows the FLAC format specification (RFC 9639) with a fixed block size:
 *  - each subframe is CONSTANT when every sample is the same, otherwise the cheaper of VERBATIM
 *    and a FIXED predictor of order 0 to 4, chosen per subframe from the residual sizes, with
 *    the wasted (always zero) low bits removed first;
 *  - residuals use partitioned Rice coding with partition orders up to 8, a Rice parameter
 *    chosen per partition, and escaped (raw) partitions where those are smaller;
 *  - a stereo frame is stored as left/right, left/side, side/right or mid/side, whichever needs
 *    the fewest bits.
 *
 * The encoder writes `fLaC`, a STREAMINFO block, a VORBIS_COMMENT block, any PICTURE blocks and
 * a PADDING block when it is created, then one frame per [blockSize] samples. STREAMINFO is
 * written as a placeholder because its frame sizes, sample count and MD5 are known only at the
 * end: [finish] returns the completed 34-byte block, which the caller writes at
 * [STREAMINFO_OFFSET]. The MD5 is computed as FLAC defines it, over the signed samples in
 * little-endian byte order, interleaved by channel, each in `(bitsPerSample + 7) / 8` bytes.
 *
 * Supported: 1 to 8 channels, 4 to 24 bits per sample, and sample rates up to 655,350 Hz.
 */
class FlacEncoder(
    private val out: OutputStream,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val blockSize: Int = DEFAULT_BLOCK_SIZE,
    vendor: String = "Spotishit",
    comments: List<Pair<String, String>> = emptyList(),
    pictures: List<Picture> = emptyList(),
    paddingBytes: Int = DEFAULT_PADDING,
) {
    /** A picture for a PICTURE metadata block; [type] 3 is the front cover. */
    class Picture(
        val mimeType: String,
        val data: ByteArray,
        val type: Int = 3,
        val description: String = "",
        val width: Int = 0,
        val height: Int = 0,
        val depth: Int = 0,
    )

    init {
        require(channels in 1..8) { "FLAC holds 1 to 8 channels" }
        require(bitsPerSample in 4..24) { "This encoder takes 4 to 24 bits per sample" }
        require(sampleRate in 1..655_350) { "Unsupported sample rate $sampleRate" }
        require(blockSize in 16..65_535) { "Unsupported block size $blockSize" }
    }

    private val pending = Array(channels) { IntArray(blockSize) }
    private var fill = 0
    private var frameNumber = 0L
    private var minFrame = Int.MAX_VALUE
    private var maxFrame = 0
    private val md5 = MessageDigest.getInstance("MD5")
    private val sampleBytes = (bitsPerSample + 7) / 8
    private val pcm = ByteArray(blockSize * channels * sampleBytes)
    private val writer = BitWriter(blockSize * channels * 4 + 64)
    private val plans = Array(4) { Subframe(blockSize) }
    private val side = IntArray(blockSize)
    private val mid = IntArray(blockSize)
    private var finished = false

    /** Samples per channel written so far. */
    var totalSamples: Long = 0L
        private set

    /** Bytes written to the stream so far, including the metadata blocks. */
    var bytesWritten: Long = 0L
        private set

    /** Length of `fLaC` and the metadata blocks: where the first frame starts. */
    val headerBytes: Long

    init {
        writeHeader(vendor, comments, pictures, paddingBytes)
        headerBytes = bytesWritten
    }

    /**
     * Adds [count] samples per channel from `samples[ch][offset, offset + count)`. The values
     * must fit in [bitsPerSample] signed bits.
     */
    fun write(samples: Array<IntArray>, count: Int, offset: Int = 0) {
        check(!finished) { "The encoder is finished" }
        require(samples.size >= channels)
        val low = -(1 shl (bitsPerSample - 1))
        val high = (1 shl (bitsPerSample - 1)) - 1
        var done = 0
        while (done < count) {
            val take = minOf(count - done, blockSize - fill)
            for (ch in 0 until channels) {
                val source = samples[ch]
                val from = offset + done
                for (i in from until from + take) {
                    val v = source[i]
                    // A value outside the sample width would not survive a round trip through
                    // other decoders, so such input is refused rather than stored.
                    require(v in low..high) { "Sample $v does not fit in $bitsPerSample bits" }
                }
                System.arraycopy(source, from, pending[ch], fill, take)
            }
            fill += take
            done += take
            if (fill == blockSize) {
                encodeFrame(blockSize)
                fill = 0
            }
        }
    }

    /**
     * Writes the last, possibly shorter, frame and returns the completed STREAMINFO block (34
     * bytes) for [STREAMINFO_OFFSET]. The output stream is flushed but not closed.
     */
    fun finish(): ByteArray {
        check(!finished) { "The encoder is finished" }
        if (fill > 0) encodeFrame(fill)
        fill = 0
        finished = true
        out.flush()
        digest = md5.digest()
        return streamInfo()
    }

    private var digest: ByteArray? = null

    /** The MD5 of the decoded audio; available after [finish]. */
    val md5Signature: ByteArray get() = checkNotNull(digest) { "The encoder is not finished" }.copyOf()

    /** The stream description for [FlacReader] and the lossless check; available after [finish]. */
    fun streamInfoValue(): FlacReader.StreamInfo =
        FlacReader.StreamInfo(sampleRate, channels, bitsPerSample, totalSamples, md5Signature)

    private fun streamInfo(): ByteArray {
        val w = BitWriter(40)
        val declared = if (totalSamples >= blockSize) blockSize else maxOf(16L, totalSamples).toInt()
        w.write(declared.toLong(), 16)
        w.write(declared.toLong(), 16)
        w.write(if (frameNumber == 0L) 0L else minFrame.toLong(), 24)
        w.write(maxFrame.toLong(), 24)
        w.write(sampleRate.toLong(), 20)
        w.write((channels - 1).toLong(), 3)
        w.write((bitsPerSample - 1).toLong(), 5)
        w.write(totalSamples ushr 32, 4)
        w.write(totalSamples and 0xFFFFFFFFL, 32)
        val bytes = w.toByteArray()
        return bytes + (digest ?: ByteArray(16))
    }

    // ---------------------------------------------------------------------------------------
    // Metadata blocks
    // ---------------------------------------------------------------------------------------

    private fun writeHeader(vendor: String, comments: List<Pair<String, String>>, pictures: List<Picture>, padding: Int) {
        emit("fLaC".toByteArray(Charsets.US_ASCII))
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        blocks += 0 to ByteArray(STREAMINFO_LENGTH)
        blocks += 4 to vorbisComment(vendor, comments)
        for (picture in pictures) blocks += 6 to pictureBlock(picture)
        if (padding > 0) blocks += 1 to ByteArray(padding)
        for ((index, block) in blocks.withIndex()) {
            val (type, body) = block
            require(body.size < (1 shl 24)) { "Metadata block too large" }
            val last = index == blocks.lastIndex
            emit(
                byteArrayOf(
                    ((if (last) 0x80 else 0) or type).toByte(),
                    (body.size ushr 16).toByte(),
                    (body.size ushr 8).toByte(),
                    body.size.toByte(),
                ),
            )
            emit(body)
        }
    }

    private fun vorbisComment(vendor: String, comments: List<Pair<String, String>>): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        fun le32(value: Int) {
            buffer.write(value)
            buffer.write(value ushr 8)
            buffer.write(value ushr 16)
            buffer.write(value ushr 24)
        }
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        le32(vendorBytes.size)
        buffer.write(vendorBytes)
        val entries = comments.filter { (name, value) -> name.isNotBlank() && value.isNotEmpty() && '=' !in name }
        le32(entries.size)
        for ((name, value) in entries) {
            val bytes = "$name=$value".toByteArray(Charsets.UTF_8)
            le32(bytes.size)
            buffer.write(bytes)
        }
        return buffer.toByteArray()
    }

    private fun pictureBlock(picture: Picture): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(buffer)
        val mime = picture.mimeType.toByteArray(Charsets.US_ASCII)
        val description = picture.description.toByteArray(Charsets.UTF_8)
        data.writeInt(picture.type)
        data.writeInt(mime.size)
        data.write(mime)
        data.writeInt(description.size)
        data.write(description)
        data.writeInt(picture.width)
        data.writeInt(picture.height)
        data.writeInt(picture.depth)
        data.writeInt(0)
        data.writeInt(picture.data.size)
        data.write(picture.data)
        data.flush()
        return buffer.toByteArray()
    }

    private fun emit(bytes: ByteArray, length: Int = bytes.size) {
        out.write(bytes, 0, length)
        bytesWritten += length
    }

    // ---------------------------------------------------------------------------------------
    // Frames
    // ---------------------------------------------------------------------------------------

    private fun encodeFrame(n: Int) {
        updateMd5(n)
        val w = writer
        w.reset()
        // Choose the channel layout and the subframe of each channel before writing anything.
        val assignment: Int
        val chosen: Array<Subframe>
        val sources: Array<IntArray>
        val widths: IntArray
        if (channels == 2) {
            val left = pending[0]
            val right = pending[1]
            for (i in 0 until n) {
                val l = left[i]
                val r = right[i]
                side[i] = l - r
                mid[i] = (l + r) shr 1
            }
            analyse(left, n, bitsPerSample, plans[0])
            analyse(right, n, bitsPerSample, plans[1])
            analyse(side, n, bitsPerSample + 1, plans[2])
            analyse(mid, n, bitsPerSample, plans[3])
            val independent = plans[0].bits + plans[1].bits
            val leftSide = plans[0].bits + plans[2].bits
            val sideRight = plans[2].bits + plans[1].bits
            val midSide = plans[3].bits + plans[2].bits
            val best = minOf(minOf(independent, leftSide), minOf(sideRight, midSide))
            when (best) {
                independent -> {
                    assignment = 1
                    chosen = arrayOf(plans[0], plans[1]); sources = arrayOf(left, right)
                    widths = intArrayOf(bitsPerSample, bitsPerSample)
                }
                leftSide -> {
                    assignment = 8
                    chosen = arrayOf(plans[0], plans[2]); sources = arrayOf(left, side)
                    widths = intArrayOf(bitsPerSample, bitsPerSample + 1)
                }
                sideRight -> {
                    assignment = 9
                    chosen = arrayOf(plans[2], plans[1]); sources = arrayOf(side, right)
                    widths = intArrayOf(bitsPerSample + 1, bitsPerSample)
                }
                else -> {
                    assignment = 10
                    chosen = arrayOf(plans[3], plans[2]); sources = arrayOf(mid, side)
                    widths = intArrayOf(bitsPerSample, bitsPerSample + 1)
                }
            }
        } else {
            assignment = channels - 1
            chosen = Array(channels) { ch -> if (ch < plans.size) plans[ch] else Subframe(blockSize) }
            sources = Array(channels) { pending[it] }
            widths = IntArray(channels) { bitsPerSample }
        }
        if (channels != 2) for (ch in 0 until channels) analyse(sources[ch], n, bitsPerSample, chosen[ch])

        writeFrameHeader(w, n, assignment)
        for (ch in 0 until channels) writeSubframe(w, chosen[ch], sources[ch], n, widths[ch])
        w.alignToByte()
        val crc = FlacReader.crc16(w.buffer, 0, w.length)
        w.write(crc.toLong(), 16)
        val size = w.length
        emit(w.buffer, size)
        if (size < minFrame) minFrame = size
        if (size > maxFrame) maxFrame = size
        frameNumber++
        totalSamples += n
    }

    private fun updateMd5(n: Int) {
        var p = 0
        val buf = pcm
        when (sampleBytes) {
            1 -> for (i in 0 until n) for (ch in 0 until channels) buf[p++] = pending[ch][i].toByte()
            2 -> for (i in 0 until n) for (ch in 0 until channels) {
                val v = pending[ch][i]
                buf[p++] = v.toByte()
                buf[p++] = (v shr 8).toByte()
            }
            else -> for (i in 0 until n) for (ch in 0 until channels) {
                val v = pending[ch][i]
                buf[p++] = v.toByte()
                buf[p++] = (v shr 8).toByte()
                buf[p++] = (v shr 16).toByte()
            }
        }
        md5.update(buf, 0, p)
    }

    private fun writeFrameHeader(w: BitWriter, n: Int, assignment: Int) {
        w.write(0xFFF8L, 16) // sync code, reserved bit, fixed block size
        val sizeCode = blockSizeCode(n)
        val rateCode = sampleRateCode(sampleRate)
        w.write(sizeCode.toLong(), 4)
        w.write(rateCode.toLong(), 4)
        w.write(assignment.toLong(), 4)
        w.write(sampleSizeCode(bitsPerSample).toLong(), 3)
        w.write(0L, 1)
        writeUtf8(w, frameNumber)
        when (sizeCode) {
            6 -> w.write((n - 1).toLong(), 8)
            7 -> w.write((n - 1).toLong(), 16)
        }
        when (rateCode) {
            12 -> w.write((sampleRate / 1000).toLong(), 8)
            13 -> w.write(sampleRate.toLong(), 16)
            14 -> w.write((sampleRate / 10).toLong(), 16)
        }
        // The header is a whole number of bytes here; its CRC-8 follows.
        w.write(FlacReader.crc8(w.buffer, 0, w.length).toLong(), 8)
    }

    private fun writeUtf8(w: BitWriter, value: Long) {
        when {
            value < 0x80L -> w.write(value, 8)
            else -> {
                val extra = when {
                    value < 0x800L -> 1
                    value < 0x10000L -> 2
                    value < 0x200000L -> 3
                    value < 0x4000000L -> 4
                    value < 0x80000000L -> 5
                    else -> 6
                }
                // The first byte starts with one 1 bit per byte of the code, then a 0 bit.
                val lead = (0xFF00 ushr (extra + 1)) and 0xFF
                w.write((lead or (value ushr (6 * extra)).toInt()).toLong() and 0xFF, 8)
                for (i in extra - 1 downTo 0) w.write(0x80L or ((value ushr (6 * i)) and 0x3F), 8)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Subframes
    // ---------------------------------------------------------------------------------------

    /** The chosen coding of one subframe and its exact size in bits. */
    private class Subframe(maxBlock: Int) {
        var type = CONSTANT
        var order = 0
        var wasted = 0
        var bits = 0L
        var partitionOrder = 0
        var method = 0
        val residual = IntArray(maxBlock)
        val work = IntArray(maxBlock)
        val params = IntArray(1 shl MAX_PARTITION_ORDER)
        val raw = IntArray(1 shl MAX_PARTITION_ORDER)
        val sums = Array(MAX_PARTITION_ORDER + 1) { LongArray(1 shl it) }
        val estimate = LongArray(MAX_PARTITION_ORDER + 1)
    }

    /** Chooses the coding of `src[0, n)` stored in [bps] bits and records it in [plan]. */
    private fun analyse(src: IntArray, n: Int, bps: Int, plan: Subframe) {
        val first = src[0]
        var same = true
        var or = 0
        for (i in 0 until n) {
            val v = src[i]
            or = or or v
            if (v != first) same = false
        }
        if (same) {
            plan.type = CONSTANT
            plan.wasted = 0
            plan.bits = 8L + bps
            return
        }
        val wasted = Integer.numberOfTrailingZeros(or)
        val width = bps - wasted
        val x: IntArray
        if (wasted > 0) {
            x = plan.work
            for (i in 0 until n) x[i] = src[i] shr wasted
        } else {
            x = src
        }
        val header = 8L + wasted
        val verbatim = header + n.toLong() * width
        val order = bestFixedOrder(x, n)
        computeResidual(x, n, order, plan.residual)
        val riceBits = planResidual(plan, n, order)
        val fixed = header + order.toLong() * width + riceBits
        plan.wasted = wasted
        if (fixed < verbatim) {
            plan.type = FIXED
            plan.order = order
            plan.bits = fixed
        } else {
            plan.type = VERBATIM
            plan.bits = verbatim
        }
    }

    /** The fixed predictor order (0 to 4) with the smallest sum of absolute residuals. */
    private fun bestFixedOrder(x: IntArray, n: Int): Int {
        val maxOrder = minOf(MAX_FIXED_ORDER, n - 1)
        if (maxOrder <= 0) return 0
        var s0 = 0L
        var s1 = 0L
        var s2 = 0L
        var s3 = 0L
        var s4 = 0L
        val start = maxOrder
        var a = x[start - 1]
        var b = if (start >= 2) x[start - 2] else 0
        var c = if (start >= 3) x[start - 3] else 0
        var d = if (start >= 4) x[start - 4] else 0
        for (i in start until n) {
            val v = x[i]
            val e1 = v - a
            val e2 = e1 - (a - b)
            val e3 = e2 - ((a - b) - (b - c))
            val e4 = e3 - (((a - b) - (b - c)) - ((b - c) - (c - d)))
            s0 += if (v < 0) -v.toLong() else v.toLong()
            s1 += if (e1 < 0) -e1.toLong() else e1.toLong()
            s2 += if (e2 < 0) -e2.toLong() else e2.toLong()
            s3 += if (e3 < 0) -e3.toLong() else e3.toLong()
            s4 += if (e4 < 0) -e4.toLong() else e4.toLong()
            d = c
            c = b
            b = a
            a = v
        }
        var best = 0
        var bestSum = s0
        if (maxOrder >= 1 && s1 < bestSum) { best = 1; bestSum = s1 }
        if (maxOrder >= 2 && s2 < bestSum) { best = 2; bestSum = s2 }
        if (maxOrder >= 3 && s3 < bestSum) { best = 3; bestSum = s3 }
        if (maxOrder >= 4 && s4 < bestSum) { best = 4 }
        return best
    }

    private fun computeResidual(x: IntArray, n: Int, order: Int, r: IntArray) {
        when (order) {
            0 -> System.arraycopy(x, 0, r, 0, n)
            1 -> for (i in 1 until n) r[i] = x[i] - x[i - 1]
            2 -> for (i in 2 until n) r[i] = x[i] - 2 * x[i - 1] + x[i - 2]
            3 -> for (i in 3 until n) r[i] = x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
            4 -> for (i in 4 until n) r[i] = x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
        }
    }

    /**
     * Chooses the partition order and each partition's Rice parameter (or raw width) for the
     * residuals in `plan.residual[order, n)`. Returns the exact size of the residual section in
     * bits, including its 6-bit header.
     */
    private fun planResidual(plan: Subframe, n: Int, order: Int): Long {
        val r = plan.residual
        var maxOrder = 0
        while (maxOrder < MAX_PARTITION_ORDER && n % (2 shl maxOrder) == 0 && (n shr (maxOrder + 1)) > order) maxOrder++
        // Sums of the zigzag-mapped residuals for the finest partitioning, then merged upwards.
        val finest = plan.sums[maxOrder]
        val parts = 1 shl maxOrder
        val size = n shr maxOrder
        for (j in 0 until parts) {
            val from = if (j == 0) order else j * size
            val until = (j + 1) * size
            var sum = 0L
            for (i in from until until) {
                val v = r[i]
                sum += ((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL
            }
            finest[j] = sum
        }
        for (p in maxOrder - 1 downTo 0) {
            val upper = plan.sums[p + 1]
            val lower = plan.sums[p]
            for (j in 0 until (1 shl p)) lower[j] = upper[2 * j] + upper[2 * j + 1]
        }
        var bestOrder = 0
        var bestEstimate = Long.MAX_VALUE
        for (p in 0..maxOrder) {
            val count = n shr p
            var total = 0L
            var wide = false
            val sums = plan.sums[p]
            for (j in 0 until (1 shl p)) {
                val c = if (j == 0) count - order else count
                val k = riceEstimate(sums[j], c)
                if (k > 14) wide = true
                total += riceCost(sums[j], c, k)
            }
            total += (1L shl p) * (if (wide) 5 else 4)
            if (total < bestEstimate) {
                bestEstimate = total
                bestOrder = p
            }
        }
        // Exact sizes for the chosen partitioning: the Rice parameters around the estimate, and
        // a raw (escaped) partition, whichever is smallest.
        val parts2 = 1 shl bestOrder
        val count = n shr bestOrder
        var dataBits = 0L
        var wide = false
        for (j in 0 until parts2) {
            val from = if (j == 0) order else j * count
            val until = (j + 1) * count
            val c = until - from
            val estimate = riceEstimate(plan.sums[bestOrder][j], c)
            val k0 = (estimate - 1).coerceAtLeast(0)
            val k1 = estimate
            val k2 = (estimate + 1).coerceAtMost(MAX_RICE)
            var q0 = 0L
            var q1 = 0L
            var q2 = 0L
            var maxBits = 0
            for (i in from until until) {
                val v = r[i]
                val u = ((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL
                q0 += u ushr k0
                q1 += u ushr k1
                q2 += u ushr k2
                val needed = if (v == 0) 0 else 33 - Integer.numberOfLeadingZeros(if (v < 0) v.inv() else v)
                if (needed > maxBits) maxBits = needed
            }
            val c0 = q0 + c.toLong() * (k0 + 1)
            val c1 = q1 + c.toLong() * (k1 + 1)
            val c2 = q2 + c.toLong() * (k2 + 1)
            var k = k0
            var cost = c0
            if (c1 < cost) { k = k1; cost = c1 }
            if (c2 < cost) { k = k2; cost = c2 }
            val rawCost = 5L + c.toLong() * maxBits
            if (rawCost < cost) {
                plan.params[j] = ESCAPE
                plan.raw[j] = maxBits
                cost = rawCost
            } else {
                plan.params[j] = k
                if (k > 14) wide = true
            }
            dataBits += cost
        }
        plan.partitionOrder = bestOrder
        plan.method = if (wide) 1 else 0
        return 6L + parts2.toLong() * (if (wide) 5 else 4) + dataBits
    }

    private fun riceEstimate(sum: Long, count: Int): Int {
        if (count <= 0 || sum <= count) return 0
        val mean = sum / count
        return (63 - java.lang.Long.numberOfLeadingZeros(mean)).coerceIn(0, MAX_RICE)
    }

    private fun riceCost(sum: Long, count: Int, k: Int): Long =
        count.toLong() * (k + 1) + (sum ushr k)

    private fun writeSubframe(w: BitWriter, plan: Subframe, src: IntArray, n: Int, bps: Int) {
        when (plan.type) {
            CONSTANT -> {
                w.write(0L, 8)
                w.writeSigned(src[0], bps)
                return
            }
            // A zero bit, then the 6-bit type: 000001 for VERBATIM, 001xxx for FIXED of order xxx.
            VERBATIM -> w.write(0x01L, 7)
            else -> w.write(0x08L or plan.order.toLong(), 7)
        }
        val wasted = plan.wasted
        if (wasted > 0) {
            w.write(1L, 1)
            w.writeUnary(wasted - 1)
        } else {
            w.write(0L, 1)
        }
        val width = bps - wasted
        if (plan.type == VERBATIM) {
            for (i in 0 until n) w.writeSigned(src[i] shr wasted, width)
            return
        }
        for (i in 0 until plan.order) w.writeSigned(src[i] shr wasted, width)
        writeResidual(w, plan, n)
    }

    private fun writeResidual(w: BitWriter, plan: Subframe, n: Int) {
        val r = plan.residual
        val method = plan.method
        val paramBits = if (method == 1) 5 else 4
        val escape = (1 shl paramBits) - 1
        w.write(method.toLong(), 2)
        w.write(plan.partitionOrder.toLong(), 4)
        val parts = 1 shl plan.partitionOrder
        val size = n shr plan.partitionOrder
        for (j in 0 until parts) {
            val from = if (j == 0) plan.order else j * size
            val until = (j + 1) * size
            val k = plan.params[j]
            if (k == ESCAPE) {
                val raw = plan.raw[j]
                w.write(escape.toLong(), paramBits)
                w.write(raw.toLong(), 5)
                if (raw > 0) for (i in from until until) w.writeSigned(r[i], raw)
            } else {
                w.write(k.toLong(), paramBits)
                for (i in from until until) {
                    val v = r[i]
                    w.writeRice(((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL, k)
                }
            }
        }
    }

    /** Writes bits most significant first into a growable byte array. */
    private class BitWriter(initial: Int) {
        var buffer = ByteArray(initial)
            private set
        var length = 0
            private set
        private var acc = 0L
        private var accBits = 0

        fun reset() {
            length = 0
            acc = 0L
            accBits = 0
        }

        /** Writes the low [count] bits of [value]; [count] is at most 56. */
        fun write(value: Long, count: Int) {
            if (count == 0) return
            acc = (acc shl count) or (value and ((1L shl count) - 1))
            accBits += count
            while (accBits >= 8) {
                accBits -= 8
                put((acc ushr accBits).toInt())
            }
        }

        fun writeSigned(value: Int, count: Int) = write(value.toLong(), count)

        /** Writes [zeros] zero bits followed by a one bit. */
        fun writeUnary(zeros: Int) {
            var left = zeros
            while (left > 32) {
                write(0L, 32)
                left -= 32
            }
            write(1L, left + 1)
        }

        /** Writes [u] as a Rice code with parameter [k]: the quotient in unary, then the low [k] bits. */
        fun writeRice(u: Long, k: Int) {
            var q = (u ushr k).toInt()
            while (q + k + 1 > 56) {
                val chunk = minOf(q, 32)
                write(0L, chunk)
                q -= chunk
            }
            write((1L shl k) or (u and ((1L shl k) - 1)), q + k + 1)
        }

        fun alignToByte() {
            if (accBits > 0) write(0L, 8 - accBits)
        }

        fun toByteArray(): ByteArray {
            alignToByte()
            return buffer.copyOf(length)
        }

        private fun put(byte: Int) {
            if (length == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
            buffer[length++] = byte.toByte()
        }
    }

    companion object {
        /** Samples per channel in each frame: the size reference encoders use for 44.1 to 192 kHz. */
        const val DEFAULT_BLOCK_SIZE = 4_096

        /** Empty space left after the metadata so tags can be added in place. */
        const val DEFAULT_PADDING = 8_192

        /** Where STREAMINFO's 34 bytes start: after `fLaC` and the block header. */
        const val STREAMINFO_OFFSET = 8L

        /** Length of the STREAMINFO block body. */
        const val STREAMINFO_LENGTH = 34

        private const val CONSTANT = 0
        private const val VERBATIM = 1
        private const val FIXED = 2
        private const val MAX_FIXED_ORDER = 4
        private const val MAX_PARTITION_ORDER = 8
        private const val MAX_RICE = 30
        private const val ESCAPE = -1

        internal fun blockSizeCode(n: Int): Int = when (n) {
            192 -> 1
            576 -> 2
            1152 -> 3
            2304 -> 4
            4608 -> 5
            256 -> 8
            512 -> 9
            1024 -> 10
            2048 -> 11
            4096 -> 12
            8192 -> 13
            16384 -> 14
            32768 -> 15
            else -> if (n <= 256) 6 else 7
        }

        internal fun sampleRateCode(rate: Int): Int = when (rate) {
            88_200 -> 1
            176_400 -> 2
            192_000 -> 3
            8_000 -> 4
            16_000 -> 5
            22_050 -> 6
            24_000 -> 7
            32_000 -> 8
            44_100 -> 9
            48_000 -> 10
            96_000 -> 11
            else -> when {
                rate % 1000 == 0 && rate / 1000 <= 255 -> 12
                rate <= 65_535 -> 13
                rate % 10 == 0 && rate / 10 <= 65_535 -> 14
                else -> 0
            }
        }

        internal fun sampleSizeCode(bits: Int): Int = when (bits) {
            8 -> 1
            12 -> 2
            16 -> 4
            20 -> 5
            24 -> 6
            32 -> 7
            else -> 0
        }
    }
}
