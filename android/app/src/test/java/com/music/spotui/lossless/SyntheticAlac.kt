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

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Builds small ALAC files in MP4 for tests: fragmented (as extensions deliver HLS downloads) or
 * regular with sample tables, with iTunes-style tags and a cover. The ALAC packets are stored
 * uncompressed, which every ALAC decoder must accept, so any sample values can be written exactly.
 */
internal object SyntheticAlac {

    /** Tags written into `moov/udta/meta/ilst`. */
    class Tags(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val track: Pair<Int, Int>? = null,
        val isrc: String? = null,
        val cover: ByteArray? = null,
    )

    /** A fragmented MP4 holding [samples] (one array per channel) as ALAC, [packetsPerFragment] packets per `moof`. */
    fun fragmented(
        samples: Array<IntArray>,
        sampleRate: Int,
        bits: Int,
        maxBlock: Int = 4096,
        packetsPerFragment: Int = 3,
        tags: Tags? = null,
        trackId: Int = 1,
    ): ByteArray {
        val packets = packets(samples, bits, maxBlock)
        val out = ByteArrayOutputStream()
        out.write(ftyp())
        out.write(moov(trackId, sampleRate, samples.size, bits, maxBlock, tags, emptyTables()))
        var sequence = 1
        var decodeTime = 0L
        for (group in packets.chunked(packetsPerFragment)) {
            val sizes = group.map { it.size }
            // The moof size does not depend on the data offset value, so it is built twice.
            val probe = moof(sequence, trackId, decodeTime, sizes, 0)
            val moof = moof(sequence, trackId, decodeTime, sizes, probe.size + 8)
            out.write(moof)
            out.write(box("mdat", *group.toTypedArray()))
            sequence++
            decodeTime += group.size.toLong() * maxBlock
        }
        return out.toByteArray()
    }

    /** A regular MP4 holding [samples] as ALAC with sample tables, [perChunk] packets per chunk. */
    fun regular(
        samples: Array<IntArray>,
        sampleRate: Int,
        bits: Int,
        maxBlock: Int = 4096,
        perChunk: Int = 4,
        tags: Tags? = null,
    ): ByteArray {
        val packets = packets(samples, bits, maxBlock)
        val chunks = packets.chunked(perChunk)
        val ftyp = ftyp()
        fun tables(offsets: List<Long>): ByteArray = concat(
            fullBox("stsz", 0, 0, u32(0), u32(packets.size.toLong()), *packets.map { u32(it.size.toLong()) }.toTypedArray()),
            fullBox("stsc", 0, 0, u32(1), u32(1), u32(perChunk.toLong()), u32(1)),
            fullBox("stco", 0, 0, u32(offsets.size.toLong()), *offsets.map { u32(it) }.toTypedArray()),
        )
        val probe = moov(1, sampleRate, samples.size, bits, maxBlock, tags, tables(List(chunks.size) { 0L }))
        val mdatStart = ftyp.size + probe.size + 8L
        val offsets = ArrayList<Long>()
        var pos = mdatStart
        for (chunk in chunks) {
            offsets += pos
            pos += chunk.sumOf { it.size }
        }
        val moov = moov(1, sampleRate, samples.size, bits, maxBlock, tags, tables(offsets))
        check(moov.size == probe.size)
        return concat(ftyp, moov, box("mdat", *packets.toTypedArray()))
    }

    /** The MD5 of [samples] as FLAC's STREAMINFO defines it: interleaved, little-endian, (bits + 7) / 8 bytes each. */
    fun md5(samples: Array<IntArray>, bits: Int): ByteArray {
        val digest = MessageDigest.getInstance("MD5")
        val width = (bits + 7) / 8
        val frame = ByteArray(width * samples.size)
        for (i in samples[0].indices) {
            var p = 0
            for (channel in samples) for (b in 0 until width) frame[p++] = (channel[i] shr (8 * b)).toByte()
            digest.update(frame)
        }
        return digest.digest()
    }

    private fun packets(samples: Array<IntArray>, bits: Int, maxBlock: Int): List<ByteArray> {
        val total = samples[0].size
        val out = ArrayList<ByteArray>()
        var from = 0
        while (from < total) {
            val count = minOf(maxBlock, total - from)
            out += packet(samples, from, count, bits, maxBlock)
            from += count
        }
        return out
    }

    /** One uncompressed ALAC packet: a mono or stereo element followed by the end tag. */
    fun packet(samples: Array<IntArray>, from: Int, count: Int, bits: Int, maxBlock: Int): ByteArray {
        val w = Bits()
        w.put(if (samples.size == 2) 1L else 0L, 3)
        w.put(0, 4)
        w.put(0, 12)
        val hasSize = count != maxBlock
        w.put(if (hasSize) 1L else 0L, 1)
        w.put(0, 2)
        w.put(1, 1)
        if (hasSize) w.put(count.toLong(), 32)
        val mask = (1L shl bits) - 1
        for (i in 0 until count) for (channel in samples) w.put(channel[from + i].toLong() and mask, bits)
        w.put(7, 3)
        return w.bytes()
    }

    private fun ftyp(): ByteArray = box("ftyp", ascii("M4A "), u32(0), ascii("M4A "), ascii("isom"), ascii("iso6"))

    private fun emptyTables(): ByteArray = concat(
        fullBox("stsz", 0, 0, u32(0), u32(0)),
        fullBox("stsc", 0, 0, u32(0)),
        fullBox("stco", 0, 0, u32(0)),
    )

    private fun moov(trackId: Int, rate: Int, channels: Int, bits: Int, maxBlock: Int, tags: Tags?, tables: ByteArray): ByteArray {
        val cookie = concat(
            u32(maxBlock.toLong()), byteArrayOf(0, bits.toByte(), 40, 10, 14, channels.toByte()), u16(255),
            u32(0), u32(0), u32(rate.toLong()),
        )
        val entry = box(
            "alac",
            ByteArray(6), u16(1), ByteArray(8), u16(channels), u16(bits), u16(0), u16(0), u32((rate.toLong() and 0xFFFF) shl 16),
            fullBox("alac", 0, 0, cookie),
        )
        val stbl = box("stbl", fullBox("stsd", 0, 0, u32(1), entry), fullBox("stts", 0, 0, u32(0)), tables)
        val trak = box(
            "trak",
            fullBox("tkhd", 0, 7, u32(0), u32(0), u32(trackId.toLong()), u32(0), u32(0), ByteArray(60)),
            box("mdia", fullBox("mdhd", 0, 0, u32(0), u32(0), u32(rate.toLong()), u32(0), u32(0)), box("minf", stbl)),
        )
        val parts = arrayListOf(fullBox("mvhd", 0, 0, ByteArray(96)), trak)
        parts += box("mvex", fullBox("trex", 0, 0, u32(trackId.toLong()), u32(1), u32(0), u32(0), u32(0)))
        if (tags != null) parts += box("udta", fullBox("meta", 0, 0, fullBox("hdlr", 0, 0, u32(0), ascii("mdir"), ByteArray(12), byteArrayOf(0)), ilst(tags)))
        return box("moov", *parts.toTypedArray())
    }

    private fun ilst(tags: Tags): ByteArray {
        val items = ArrayList<ByteArray>()
        fun text(type: String, value: String?) {
            if (value != null) items += box(type, box("data", u32(1), u32(0), value.toByteArray(Charsets.UTF_8)))
        }
        text("\u00A9nam", tags.title)
        text("\u00A9ART", tags.artist)
        text("\u00A9alb", tags.album)
        tags.track?.let { (number, total) ->
            items += box("trkn", box("data", u32(0), u32(0), u16(0), u16(number), u16(total), u16(0)))
        }
        tags.isrc?.let {
            items += box(
                "----",
                fullBox("mean", 0, 0, ascii("com.apple.iTunes")),
                fullBox("name", 0, 0, ascii("ISRC")),
                box("data", u32(1), u32(0), it.toByteArray(Charsets.UTF_8)),
            )
        }
        tags.cover?.let { items += box("covr", box("data", u32(14), u32(0), it)) }
        return box("ilst", *items.toTypedArray())
    }

    private fun moof(sequence: Int, trackId: Int, decodeTime: Long, sizes: List<Int>, dataOffset: Int): ByteArray = box(
        "moof",
        fullBox("mfhd", 0, 0, u32(sequence.toLong())),
        box(
            "traf",
            fullBox("tfhd", 0, 0x020000, u32(trackId.toLong())),
            fullBox("tfdt", 1, 0, u64(decodeTime)),
            fullBox("trun", 0, 0x000201, u32(sizes.size.toLong()), u32(dataOffset.toLong()), *sizes.map { u32(it.toLong()) }.toTypedArray()),
        ),
    )

    fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = concat(*parts)
        return concat(u32(body.size + 8L), type.toByteArray(Charsets.ISO_8859_1), body)
    }

    private fun fullBox(type: String, version: Int, flags: Int, vararg parts: ByteArray): ByteArray =
        box(type, u32(((version.toLong() and 0xFF) shl 24) or (flags.toLong() and 0xFFFFFF)), *parts)

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private fun u16(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun u32(value: Long) = byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

    private fun u64(value: Long) = concat(u32(value ushr 32), u32(value and 0xFFFFFFFFL))

    /** A big-endian bit writer for building packets. */
    private class Bits {
        private val out = ByteArrayOutputStream()
        private var acc = 0L
        private var used = 0

        fun put(value: Long, count: Int) {
            for (i in count - 1 downTo 0) {
                acc = (acc shl 1) or ((value ushr i) and 1L)
                used++
                if (used == 8) {
                    out.write(acc.toInt())
                    acc = 0L
                    used = 0
                }
            }
        }

        fun bytes(): ByteArray {
            if (used > 0) put(0, 8 - used)
            return out.toByteArray()
        }
    }
}
