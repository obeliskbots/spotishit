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

import java.io.IOException

/**
 * Reader for ALAC audio in a fragmented MP4 (whose init segment carries the ALAC magic cookie and
 * whose `moof`/`mdat` fragments carry the compressed frames), and for regular MP4 files with
 * sample tables such as tagged downloads.
 *
 * The decoder follows the ALAC format: Rice-coded prediction errors, the adaptive LPC predictor
 * with its coefficient update, the stereo decorrelation, and the extra low bits some 24-bit
 * streams store separately. The lossless check ([LosslessAnalysis]) uses it the same way it uses
 * [FlacReader] for FLAC files, so lossless MP4 streams can be verified too.
 *
 * Values returned for 20-bit and 24-bit samples are right-aligned (as stored in native FLAC),
 * while the ALAC encoder stores them with the extra bits appended after decorrelation.
 */
object AlacReader {

    /**
     * One decoded ALAC frame: [samples] holds one array per channel, whose first [blockSize] values
     * belong to the frame. The arrays are used again for the next frame.
     */
    class Frame(
        val offset: Long,
        val length: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val blockSize: Int,
        val samples: Array<IntArray>,
    )

    /** The ALAC configuration read from the init segment's `moov` box. */
    data class Config(
        val trackId: Long,
        val maxBlock: Int,
        val bits: Int,
        val channels: Int,
        val sampleRate: Int,
        val riceHistoryMult: Int,
        val riceInitialHistory: Int,
        val riceLimit: Int,
    )

    private class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private fun beU32(buf: ByteArray, pos: Int): Long =
        ((buf[pos].toLong() and 0xFF) shl 24) or
            ((buf[pos + 1].toLong() and 0xFF) shl 16) or
            ((buf[pos + 2].toLong() and 0xFF) shl 8) or
            (buf[pos + 3].toLong() and 0xFF)

    private fun beU64(buf: ByteArray, pos: Int): Long =
        (beU32(buf, pos) shl 32) or beU32(buf, pos + 4)

    private fun typeAt(buf: ByteArray, pos: Int): String =
        String(buf, pos, 4, Charsets.ISO_8859_1)

    private fun children(buf: ByteArray, start: Int, rangeEnd: Int): List<Box> {
        val out = ArrayList<Box>()
        var pos = start
        val end = minOf(rangeEnd, buf.size)
        while (pos + 8 <= end) {
            val size32 = beU32(buf, pos)
            val type = typeAt(buf, pos + 4)
            val length: Long
            val header: Int
            when (size32) {
                0L -> { length = (end - pos).toLong(); header = 8 }
                1L -> {
                    if (pos + 16 > end) break
                    length = beU64(buf, pos + 8)
                    header = 16
                }
                else -> { length = size32; header = 8 }
            }
            if (length < header || length > (end - pos).toLong()) break
            out += Box(type, pos, pos + header, pos + length.toInt())
            pos += length.toInt()
        }
        return out
    }

    private fun find(buf: ByteArray, start: Int, end: Int, type: String): Box? =
        children(buf, start, end).firstOrNull { it.type == type }

    /**
     * Reads the ALAC configuration from the bytes' `moov` box, or null when the bytes hold no
     * recognizable ALAC track. Only the beginning of a file or cached stream is needed.
     */
    fun config(data: ByteArray, length: Int = data.size): Config? {
        val end = minOf(length, data.size)
        val moov = children(data, 0, end).firstOrNull { it.type == "moov" } ?: return null
        val tracks = children(data, moov.body, moov.end).filter { it.type == "trak" }
        for (trak in tracks) {
            val trackId = trackId(data, trak) ?: continue
            val mdia = find(data, trak.body, trak.end, "mdia") ?: continue
            val minf = find(data, mdia.body, mdia.end, "minf") ?: continue
            val stbl = find(data, minf.body, minf.end, "stbl") ?: continue
            val stsd = find(data, stbl.body, stbl.end, "stsd") ?: continue
            if (stsd.body + 8 > stsd.end) continue
            val count = beU32(data, stsd.body + 4)
            val entries = children(data, stsd.body + 8, stsd.end)
            if (entries.size.toLong() != count) continue
            for (entry in entries) {
                val config = entryConfig(data, entry, trackId) ?: continue
                return config
            }
        }
        return null
    }

    private fun trackId(data: ByteArray, trak: Box): Long? {
        val tkhd = find(data, trak.body, trak.end, "tkhd") ?: return null
        if (tkhd.body >= tkhd.end) return null
        val version = data[tkhd.body].toInt() and 0xFF
        val offset = when (version) {
            0 -> 12
            1 -> 20
            else -> return null
        }
        if (tkhd.body + offset + 4 > tkhd.end) return null
        return beU32(data, tkhd.body + offset)
    }

    private fun entryConfig(init: ByteArray, entry: Box, trackId: Long): Config? {
        if (entry.body + 28 > entry.end) return null
        if (entry.type != "alac") {
            if (entry.type != "enca") return null
            val sinf = find(init, entry.body + 28, entry.end, "sinf") ?: return null
            val frma = find(init, sinf.body, sinf.end, "frma") ?: return null
            if (frma.body + 4 > frma.end || typeAt(init, frma.body) != "alac") return null
        }
        val cookie = find(init, entry.body + 28, entry.end, "alac") ?: return null
        if (cookie.end - cookie.body < 28) return null
        val off = cookie.body + 4
        if (init[off + 4].toInt() and 0xFF != 0) return null
        val maxBlock = beU32(init, off).toInt()
        val bits = init[off + 5].toInt() and 0xFF
        val historyMult = init[off + 6].toInt() and 0xFF
        val initialHistory = init[off + 7].toInt() and 0xFF
        val riceLimit = init[off + 8].toInt() and 0xFF
        val channels = init[off + 9].toInt() and 0xFF
        val sampleRate = beU32(init, off + 20).toInt()
        if (maxBlock !in 1..65_536) return null
        if (channels !in 1..2) return null
        if (bits != 16 && bits != 20 && bits != 24) return null
        if (sampleRate <= 0) return null
        return Config(
            trackId = trackId,
            maxBlock = maxBlock,
            bits = bits,
            channels = channels,
            sampleRate = sampleRate,
            riceHistoryMult = historyMult,
            riceInitialHistory = initialHistory,
            riceLimit = riceLimit,
        )
    }

    /** Returns stream information for the ALAC stream, or null when no ALAC track is present. */
    fun streamInfo(data: ByteArray, length: Int = data.size): FlacReader.StreamInfo? {
        val config = config(data, length) ?: return null
        return FlacReader.StreamInfo(
            sampleRate = config.sampleRate,
            channels = config.channels,
            bitsPerSample = config.bits,
            totalSamples = 0L,
            md5 = ByteArray(16),
        )
    }

    /**
     * Decodes every complete ALAC frame of the MP4 in [file] and passes it to [sink]. Both
     * fragmented MP4 (the decrypted HLS stream, with `moof` boxes) and regular MP4 with sample
     * tables (a tagged download, with `stsz`/`stsc`/`stco`) are supported. Decoding stops when
     * [sink] returns false, when a truncated final box or sample is reached, or at the end of the
     * bytes.
     */
    internal fun decode(file: SlidingBytes, config: Config, sink: (Frame) -> Boolean) {
        val decoder = PacketDecoder(config)
        var moov: ByteArray? = null
        var fragmented = false
        var position = 0L
        while (true) {
            val (type, size) = topBox(file, position) ?: break
            if (type == "moof") {
                fragmented = true
                val moof = file.copy(position, size) ?: return
                if (!decodeMoof(file, moof, position, config, decoder, sink)) return
            } else if (type == "moov" && moov == null) {
                moov = file.copy(position, size)
            }
            position += size
        }
        if (!fragmented && moov != null) decodeRegular(file, moov, config, decoder, sink)
    }

    /** The type and size of the box at [position], or null when no complete box begins there. */
    private fun topBox(file: SlidingBytes, position: Long): Pair<String, Int>? {
        val left = file.length - position
        val head = file.at(position, 8)
        if (head < 0) return null
        val type = typeAt(file.bytes, head + 4)
        val size = when (val size32 = beU32(file.bytes, head)) {
            0L -> left
            1L -> file.at(position, 16).let { if (it < 0) return null else beU64(file.bytes, it + 8) }
            else -> size32
        }
        return if (size < 8L || size > left || size > Int.MAX_VALUE) null else type to size.toInt()
    }

    /**
     * Decodes the samples of the `moof` box [moof], which lies at [position] in [file]. A sample
     * that is not completely in the file ends this fragment: the bytes after it have not arrived
     * (a stream that is still being cached, or a stretch read from the start of a file), and every
     * later sample of the fragment lies further on. Returns false when [sink] asked to stop.
     */
    private fun decodeMoof(
        file: SlidingBytes,
        moof: ByteArray,
        position: Long,
        config: Config,
        decoder: PacketDecoder,
        sink: (Frame) -> Boolean,
    ): Boolean {
        var stopped = false
        fragmentSamples(moof, 0, moof.size, position, config.trackId) { at, size ->
            val start = file.at(at, size.toInt())
            if (start < 0) return@fragmentSamples false
            stopped = !decodePacket(file.bytes, start, at, size.toInt(), config, decoder, sink)
            !stopped
        }
        return !stopped
    }

    private fun decodeRegular(
        file: SlidingBytes,
        moov: ByteArray,
        config: Config,
        decoder: PacketDecoder,
        sink: (Frame) -> Boolean,
    ) {
        tableSamples(moov, 0, moov.size, config.trackId) { at, size ->
            val start = file.at(at, size.toInt())
            // Samples that are not in the available bytes are passed over, as in a file read in part.
            start < 0 || decodePacket(file.bytes, start, at, size.toInt(), config, decoder, sink)
        }
    }

    /** Passes the packet at `data[start, start + size)` to [sink] and returns its answer; a damaged packet is passed over. */
    private fun decodePacket(
        data: ByteArray,
        start: Int,
        position: Long,
        size: Int,
        config: Config,
        decoder: PacketDecoder,
        sink: (Frame) -> Boolean,
    ): Boolean {
        val decoded = try {
            decoder.decode(data, start, size)
        } catch (_: IOException) {
            0
        }
        if (decoded <= 0) return true
        return sink(
            Frame(
                offset = position,
                length = size,
                sampleRate = config.sampleRate,
                bitsPerSample = config.bits,
                blockSize = decoded,
                samples = decoder.channels,
            ),
        )
    }

    /**
     * Lists, in order, the samples of track [trackId] that the `moof` box at `buf[moofStart,
     * moofEnd)` describes, and passes each sample's position and size to [sink]. Positions are
     * file positions when [moofPosition] is the file position of the box (positions inside [buf]
     * when the buffer holds the file from its first byte). Listing stops when [sink] returns
     * false, at the first malformed entry, or at the end of a truncated box. Returns false only
     * when malformed or truncated data ended the listing.
     */
    internal fun fragmentSamples(
        buf: ByteArray,
        moofStart: Int,
        moofEnd: Int,
        moofPosition: Long,
        trackId: Long,
        sink: (position: Long, size: Long) -> Boolean,
    ): Boolean {
        val moof = children(buf, moofStart, moofEnd).firstOrNull { it.type == "moof" } ?: return false
        for (traf in children(buf, moof.body, moof.end)) {
            if (traf.type != "traf") continue
            var trafTrack = -1L
            var baseOffset = moofPosition
            var defaultSize = -1L
            var nextData = moofPosition
            try {
                for (box in children(buf, traf.body, traf.end)) {
                    when (box.type) {
                        "tfhd" -> {
                            val r = Reader(buf, box.body, box.end)
                            val flags = (r.u32().toInt() and 0xFFFFFF)
                            trafTrack = r.u32()
                            if (flags and 0x01 != 0) baseOffset = r.u64()
                            if (flags and 0x02 != 0) r.u32()
                            if (flags and 0x08 != 0) r.u32()
                            if (flags and 0x10 != 0) defaultSize = r.u32()
                            if (flags and 0x20 != 0) r.u32()
                            // Without a data offset, the first run starts at the base data offset.
                            nextData = baseOffset
                        }
                        "trun" -> {
                            if (trafTrack != -1L && trafTrack != trackId) continue
                            val r = Reader(buf, box.body, box.end)
                            val flags = (r.u32().toInt() and 0xFFFFFF)
                            val count = r.u32()
                            if (count > MAX_SAMPLES) return false
                            // The data offset is a signed 32-bit value.
                            var pos = if (flags and 0x01 != 0) baseOffset + r.u32().toInt() else nextData
                            if (flags and 0x04 != 0) r.u32()
                            var i = 0L
                            while (i < count) {
                                if (flags and 0x100 != 0) r.u32()
                                val size = if (flags and 0x200 != 0) {
                                    r.u32()
                                } else {
                                    if (defaultSize < 0L) return false
                                    defaultSize
                                }
                                if (flags and 0x400 != 0) r.u32()
                                if (flags and 0x800 != 0) r.u32()
                                if (size <= 0L || size > MAX_SAMPLE_BYTES) return false
                                if (!sink(pos, size)) return true
                                pos += size
                                i++
                            }
                            nextData = pos
                        }
                    }
                }
            } catch (_: IOException) {
                // A truncated or malformed box: the samples listed so far stand.
                return false
            }
        }
        return true
    }

    /**
     * Lists, in order, the samples of track [trackId] in a regular MP4 file from the sample
     * tables (`stsz`, `stsc`, `stco` or `co64`) of the `moov` box found in `data[start, end)`,
     * and passes each sample's file position and size to [sink] until it returns false. Returns
     * false when the tables are missing or damaged, or a sample has an impossible size.
     */
    internal fun tableSamples(
        data: ByteArray,
        start: Int,
        end: Int,
        trackId: Long,
        sink: (position: Long, size: Long) -> Boolean,
    ): Boolean {
        val moov = children(data, start, end).firstOrNull { it.type == "moov" } ?: return false
        val trak = children(data, moov.body, moov.end)
            .firstOrNull { it.type == "trak" && trackId(data, it) == trackId } ?: return false
        val mdia = find(data, trak.body, trak.end, "mdia") ?: return false
        val minf = find(data, mdia.body, mdia.end, "minf") ?: return false
        val stbl = find(data, minf.body, minf.end, "stbl") ?: return false
        val stsz = find(data, stbl.body, stbl.end, "stsz") ?: return false
        val stsc = find(data, stbl.body, stbl.end, "stsc") ?: return false
        val stco = find(data, stbl.body, stbl.end, "stco")
            ?: find(data, stbl.body, stbl.end, "co64") ?: return false
        val sizes = sampleSizes(data, stsz) ?: return false
        val entries = sampleToChunk(data, stsc) ?: return false
        val chunks = chunkOffsets(data, stco) ?: return false
        var sampleIndex = 0
        for (i in entries.indices) {
            val entry = entries[i]
            val nextFirst = entries.getOrNull(i + 1)?.firstChunk ?: (chunks.size + 1).toLong()
            val first = entry.firstChunk.coerceAtLeast(1L)
            val last = minOf(nextFirst - 1L, chunks.size.toLong())
            var chunk = first
            while (chunk <= last && sampleIndex < sizes.size) {
                var offset = chunks[(chunk - 1).toInt()]
                var inChunk = 0L
                while (inChunk < entry.samplesPerChunk && sampleIndex < sizes.size) {
                    val size = sizes[sampleIndex]
                    if (size !in 1..MAX_SAMPLE_BYTES) return false
                    if (!sink(offset, size)) return true
                    offset += size
                    sampleIndex++
                    inChunk++
                }
                chunk++
            }
        }
        // Every sample must belong to a chunk; samples left over mean damaged tables.
        return sampleIndex == sizes.size
    }

    /**
     * The position just past the top-level `moov` box when its header lies in `data[0, length)`,
     * even if the box itself continues past [length]; -1 when no `moov` box header is found.
     * Lets a caller that read only the start of a file tell how much more it needs for the
     * stream description.
     */
    internal fun moovEnd(data: ByteArray, length: Int = data.size): Long {
        val end = minOf(length, data.size)
        var pos = 0L
        while (pos + 8 <= end) {
            val p = pos.toInt()
            val size32 = beU32(data, p)
            val type = typeAt(data, p + 4)
            val size = when (size32) {
                0L -> return if (type == "moov") Long.MAX_VALUE else -1L
                1L -> if (p + 16 <= end) beU64(data, p + 8) else return -1L
                else -> size32
            }
            if (size < 8L) return -1L
            if (type == "moov") return pos + size
            pos += size
        }
        return -1L
    }

    private data class StscEntry(val firstChunk: Long, val samplesPerChunk: Long)

    private fun sampleSizes(data: ByteArray, box: Box): LongArray? {
        if (box.body + 12 > box.end) return null
        val fixed = beU32(data, box.body + 4)
        val count = beU32(data, box.body + 8)
        if (count > MAX_SAMPLES) return null
        val sizes = LongArray(count.toInt())
        if (fixed > 0L) {
            sizes.fill(fixed)
            return sizes
        }
        if (box.body.toLong() + 12 + count * 4L > box.end) return null
        for (i in sizes.indices) sizes[i] = beU32(data, box.body + 12 + i * 4)
        return sizes
    }

    private fun sampleToChunk(data: ByteArray, box: Box): List<StscEntry>? {
        if (box.body + 8 > box.end) return null
        val count = beU32(data, box.body + 4)
        if (count > MAX_SAMPLES || box.body.toLong() + 8 + count * 12L > box.end) return null
        val entries = ArrayList<StscEntry>(count.toInt())
        for (i in 0 until count.toInt()) {
            val at = box.body + 8 + i * 12
            entries += StscEntry(beU32(data, at), beU32(data, at + 4))
        }
        return entries
    }

    private fun chunkOffsets(data: ByteArray, box: Box): LongArray? {
        if (box.body + 8 > box.end) return null
        val count = beU32(data, box.body + 4)
        val wide = box.type == "co64"
        val entryBytes = if (wide) 8L else 4L
        if (count > MAX_SAMPLES || box.body.toLong() + 8 + count * entryBytes > box.end) return null
        val offsets = LongArray(count.toInt())
        for (i in offsets.indices) {
            val at = box.body + 8 + i * entryBytes.toInt()
            offsets[i] = if (wide) beU64(data, at) else beU32(data, at)
        }
        return offsets
    }

    private const val MAX_SAMPLES = 10_000_000L

    /** Largest compressed sample accepted, in bytes: far above any real ALAC packet. */
    internal const val MAX_SAMPLE_BYTES = 16L * 1024 * 1024

    /**
     * Decodes single ALAC packets for one [Config]. [decode] returns the number of samples per
     * channel, which [channels] then holds; the arrays are reused by the next packet.
     */
    internal class PacketDecoder(private val config: Config) {
        /** The samples of the last packet, one array per channel. */
        val channels = Array(config.channels) { IntArray(config.maxBlock) }
        private val error = Array(2) { IntArray(config.maxBlock) }
        private val extra = Array(2) { IntArray(config.maxBlock) }
        private val output = Array(2) { IntArray(config.maxBlock) }
        private val coefficients = Array(2) { IntArray(32) }

        /** Decodes the packet in `data[start, start + length)`; throws [IOException] for a damaged packet. */
        fun decode(data: ByteArray, start: Int, length: Int): Int {
            val r = BitReader(data, start, start + length)
            var gotEnd = false
            var nbSamples = 0
            var channelOffset = 0
            while (r.bitsLeft() >= 3) {
                val element = r.bits(3)
                if (element == 7) {
                    gotEnd = true
                    break
                }
                val elementChannels = when (element) {
                    0, 3 -> 1
                    1 -> 2
                    else -> throw IOException("Unsupported ALAC element $element")
                }
                if (channelOffset + elementChannels > config.channels) {
                    throw IOException("Too many ALAC channels in a packet")
                }
                val samples = decodeElement(r, elementChannels)
                if (nbSamples == 0) nbSamples = samples
                else if (samples != nbSamples) throw IOException("ALAC elements disagree on sample count")
                for (ch in 0 until elementChannels) {
                    System.arraycopy(output[ch], 0, channels[channelOffset + ch], 0, samples)
                }
                channelOffset += elementChannels
            }
            if (!gotEnd) throw IOException("Incomplete ALAC packet")
            if (channelOffset != config.channels || nbSamples <= 0) {
                throw IOException("ALAC packet has the wrong number of channels")
            }
            return nbSamples
        }

        private fun decodeElement(r: BitReader, elementChannels: Int): Int {
            r.skipBits(4) // element instance tag
            r.skipBits(12) // unused header bits
            val hasSize = r.bits(1) != 0
            val extraBits = r.bits(2) shl 3
            val bps = config.bits - extraBits + elementChannels - 1
            if (bps > 32 || bps < 1) throw IOException("Invalid ALAC sample width $bps")
            val compressed = r.bits(1) == 0
            val samples = if (hasSize) r.readLong(32).toInt() else config.maxBlock
            if (samples <= 0 || samples > config.maxBlock) throw IOException("Invalid ALAC sample count $samples")
            var decorrShift = 0
            var decorrLeftWeight = 0
            if (compressed) {
                if (config.riceLimit == 0) throw IOException("ALAC stream has no Rice limit")
                decorrShift = r.bits(8)
                decorrLeftWeight = r.bits(8)
                if (elementChannels == 2 && decorrLeftWeight != 0 && decorrShift > 31) {
                    throw IOException("Invalid ALAC decorrelation shift")
                }
                val predictionType = IntArray(elementChannels)
                val lpcQuant = IntArray(elementChannels)
                val lpcOrder = IntArray(elementChannels)
                val riceHistoryMult = IntArray(elementChannels)
                for (ch in 0 until elementChannels) {
                    predictionType[ch] = r.bits(4)
                    lpcQuant[ch] = r.bits(4)
                    riceHistoryMult[ch] = r.bits(3)
                    lpcOrder[ch] = r.bits(5)
                    if (lpcOrder[ch] >= config.maxBlock || lpcQuant[ch] == 0) {
                        throw IOException("Invalid ALAC predictor")
                    }
                    for (i in lpcOrder[ch] - 1 downTo 0) {
                        coefficients[ch][i] = r.signed(16)
                    }
                }
                if (extraBits != 0) {
                    for (i in 0 until samples) {
                        if (r.bitsLeft() <= 0) throw IOException("Truncated ALAC extra bits")
                        for (ch in 0 until elementChannels) {
                            extra[ch][i] = r.bits(extraBits)
                        }
                    }
                }
                for (ch in 0 until elementChannels) {
                    val mult = riceHistoryMult[ch] * config.riceHistoryMult / 4
                    riceDecompress(r, error[ch], samples, bps, mult)
                    if (predictionType[ch] == 15) {
                        lpcPredict(error[ch], error[ch], samples, bps, null, 31, 0)
                    }
                    lpcPredict(
                        error[ch],
                        output[ch],
                        samples,
                        bps,
                        coefficients[ch],
                        lpcOrder[ch],
                        lpcQuant[ch],
                    )
                }
            } else {
                for (i in 0 until samples) {
                    if (r.bitsLeft() <= 0) throw IOException("Truncated ALAC uncompressed packet")
                    for (ch in 0 until elementChannels) {
                        output[ch][i] = r.signed(config.bits)
                    }
                }
            }
            if (elementChannels == 2) {
                if (decorrLeftWeight != 0) {
                    decorrelateStereo(output[0], output[1], samples, decorrShift, decorrLeftWeight)
                }
                if (extraBits != 0) {
                    for (ch in 0 until 2) appendExtraBits(output[ch], extra[ch], samples, extraBits)
                }
            } else if (extraBits != 0) {
                appendExtraBits(output[0], extra[0], samples, extraBits)
            }
            return samples
        }

        private fun riceDecompress(r: BitReader, out: IntArray, samples: Int, bps: Int, riceHistoryMult: Int) {
            var history = config.riceInitialHistory
            var signModifier = 0
            var i = 0
            while (i < samples) {
                if (r.bitsLeft() <= 0) throw IOException("Truncated ALAC Rice data")
                var k = floorLog2((history shr 9) + 3)
                k = minOf(k, config.riceLimit)
                var x = decodeScalar(r, k, bps)
                x += signModifier
                signModifier = 0
                out[i] = (x ushr 1) xor -(x and 1)
                history = if (x > 0xffff) {
                    0xffff
                } else {
                    history + x * riceHistoryMult - ((history * riceHistoryMult) ushr 9)
                }
                if (history < 128 && i + 1 < samples) {
                    var kk = 7 - floorLog2(history) + ((history + 16) shr 6)
                    kk = minOf(kk, config.riceLimit)
                    var blockSize = decodeScalar(r, kk, 16)
                    if (blockSize > 0) {
                        if (blockSize >= samples - i) blockSize = samples - i - 1
                        for (j in 1..blockSize) {
                            if (i + j < samples) out[i + j] = 0
                        }
                        i += blockSize
                    }
                    if (blockSize <= 0xffff) signModifier = 1
                    history = 0
                }
                i++
            }
        }

        private fun decodeScalar(r: BitReader, k: Int, bps: Int): Int {
            var x = r.unaryZeroNine().toLong()
            if (x > 8L) {
                x = r.readLong(bps)
            } else if (k != 1) {
                val extraBits = r.peekLong(k)
                x = (x shl k) - x
                if (extraBits > 1L) {
                    x += extraBits - 1L
                    r.skipBits(k)
                } else {
                    r.skipBits(k - 1)
                }
            }
            return x.toInt()
        }

        private fun lpcPredict(
            errorBuffer: IntArray,
            bufferOut: IntArray,
            nbSamples: Int,
            bps: Int,
            coefs: IntArray?,
            order: Int,
            quant: Int,
        ) {
            bufferOut[0] = errorBuffer[0]
            if (nbSamples <= 1) return
            if (order == 0) {
                System.arraycopy(errorBuffer, 1, bufferOut, 1, nbSamples - 1)
                return
            }
            if (order == 31) {
                for (i in 1 until nbSamples) {
                    bufferOut[i] = signExtend(bufferOut[i - 1] + errorBuffer[i], bps)
                }
                return
            }
            val coefficients = coefs ?: IntArray(order)
            var i = 1
            while (i <= order && i < nbSamples) {
                bufferOut[i] = signExtend(bufferOut[i - 1] + errorBuffer[i], bps)
                i++
            }
            var predIndex = 0
            while (i < nbSamples) {
                var value = 0
                var errorVal = errorBuffer[i]
                val d = bufferOut[predIndex++]
                for (j in 0 until order) {
                    value += (bufferOut[predIndex + j] - d) * coefficients[j]
                }
                value = (value + (1 shl (quant - 1))) shr quant
                value += d + errorVal
                bufferOut[i] = signExtend(value, bps)
                val errorSign = signOnly(errorVal)
                if (errorSign != 0) {
                    var j = 0
                    while (j < order && errorVal * errorSign > 0) {
                        var v = d - bufferOut[predIndex + j]
                        val sign = signOnly(v) * errorSign
                        coefficients[j] -= sign
                        v *= sign
                        errorVal -= (v shr quant) * (j + 1)
                        j++
                    }
                }
                i++
            }
        }

        private fun decorrelateStereo(left: IntArray, right: IntArray, nbSamples: Int, shift: Int, weight: Int) {
            for (i in 0 until nbSamples) {
                var a = left[i]
                var b = right[i]
                a -= (b * weight) shr shift
                b += a
                left[i] = b
                right[i] = a
            }
        }

        private fun appendExtraBits(samples: IntArray, extraBitsArray: IntArray, nbSamples: Int, extraBits: Int) {
            for (i in 0 until nbSamples) {
                samples[i] = (samples[i] shl extraBits) or extraBitsArray[i]
            }
        }

        private fun signOnly(value: Int): Int = when {
            value > 0 -> 1
            value < 0 -> -1
            else -> 0
        }

        private fun signExtend(value: Int, bits: Int): Int {
            if (bits >= 32) return value
            return (value shl (32 - bits)) shr (32 - bits)
        }

        private fun floorLog2(value: Int): Int =
            if (value <= 0) 0 else 31 - Integer.numberOfLeadingZeros(value)
    }

    private class Reader(private val buf: ByteArray, start: Int, private val end: Int) {
        private var pos = start

        fun u32(): Long {
            if (pos + 4 > end) throw IOException("Truncated MP4 box")
            val v = beU32(buf, pos)
            pos += 4
            return v
        }

        fun u64(): Long {
            if (pos + 8 > end) throw IOException("Truncated MP4 box")
            val v = beU64(buf, pos)
            pos += 8
            return v
        }
    }

    private class BitReader(private val data: ByteArray, private val start: Int, private val end: Int) {
        private val totalBits = ((end - start).coerceAtLeast(0)) * 8
        private var bitPos = 0

        fun bitsLeft(): Int = totalBits - bitPos

        fun bits(count: Int): Int = readLong(count).toInt()

        /**
         * Reads [count] bits, most significant first, up to a whole byte at a time. Bits past the
         * end of the packet read as zero and still advance the position, so [bitsLeft] turns
         * negative after an overrun and the callers' checks notice it.
         */
        fun readLong(count: Int): Long {
            var value = 0L
            var left = count.coerceAtLeast(0)
            while (left > 0) {
                if (bitPos >= totalBits) {
                    value = value shl left
                    bitPos += left
                    return value
                }
                val bitInByte = bitPos and 7
                val available = 8 - bitInByte
                val take = if (left < available) left else available
                val byte = data[start + (bitPos ushr 3)].toInt() and 0xFF
                val chunk = (byte ushr (available - take)) and ((1 shl take) - 1)
                value = (value shl take) or chunk.toLong()
                bitPos += take
                left -= take
            }
            return value
        }

        fun peekLong(count: Int): Long {
            val saved = bitPos
            val value = readLong(count)
            bitPos = saved
            return value
        }

        fun skipBits(count: Int) {
            if (count > 0) bitPos += count
        }

        fun signed(count: Int): Int {
            if (count <= 0) return 0
            val raw = readLong(count)
            val shift = 64 - count
            return ((raw shl shift) shr shift).toInt()
        }

        /** Reads up to 9 one-bits; returns the count and consumes the terminating zero bit when found. */
        fun unaryZeroNine(): Int {
            var i = 0
            while (i < 9) {
                if (bitPos >= totalBits) {
                    // Past the end every bit reads as zero, which ends the count.
                    bitPos++
                    return i
                }
                val bit = (data[start + (bitPos ushr 3)].toInt() ushr (7 - (bitPos and 7))) and 1
                bitPos++
                if (bit == 0) return i
                i++
            }
            return i
        }
    }
}
