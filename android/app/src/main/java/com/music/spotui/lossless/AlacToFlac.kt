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

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Converts ALAC audio in an MP4 file (fragmented, as extensions deliver HLS downloads, or regular
 * with sample tables) into a FLAC file with exactly the same samples.
 *
 * The file is read packet by packet: the `moov` box and one `moof` box at a time are held in
 * memory, never the whole song, and each ALAC packet is decoded with [AlacReader] and passed to
 * [FlacEncoder]. Text tags and the cover found in the MP4 (`ilst`) are carried over as Vorbis
 * comments and a PICTURE block, so a later tagging step that copies the source's tags keeps them.
 *
 * Before the result is accepted, the written FLAC file is decoded again with [FlacReader] and the
 * MD5 of its samples is compared with the MD5 of the samples [AlacReader] produced (the value
 * stored in STREAMINFO). Any packet that cannot be decoded, any sample count or MD5 difference,
 * and any truncated input ends the conversion with an [IOException]; the caller then keeps the
 * original file.
 */
object AlacToFlac {

    /** What a finished conversion produced. */
    class Result(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val totalSamples: Long,
        val md5: ByteArray,
        val bytes: Long,
        /** Time spent decoding ALAC and encoding FLAC, in ms. */
        val encodeMs: Long,
        /** Time spent decoding the written FLAC file again to compare it, in ms. */
        val verifyMs: Long,
    ) {
        /** The FLAC content key that [LosslessCheck] stores results under. */
        val contentKey: String?
            get() = LosslessCheck.contentKey(FlacReader.StreamInfo(sampleRate, channels, bitsPerSample, totalSamples, md5))
    }

    private const val MAX_MOOV_BYTES = 64 * 1024 * 1024
    private const val MAX_MOOF_BYTES = 16 * 1024 * 1024
    private const val READ_WINDOW = 1 shl 20
    private const val VERIFY_WINDOW = 4 shl 20

    /** True when [file] is an MP4 file whose first audio track is ALAC. Reads only the box headers and `moov`. */
    fun isAlac(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { raf -> readConfig(raf, topBoxes(raf))?.first != null }
    }.getOrDefault(false)

    /**
     * Writes the ALAC audio of [source] as FLAC to [target] and returns what was written, or null
     * when [source] holds no ALAC track (nothing is written then). [cancelled] is polled between
     * packets; when it returns true a [CancellationException] is thrown. [target] is overwritten.
     */
    @Throws(IOException::class)
    fun convert(source: File, target: File, cancelled: () -> Boolean = { false }): Result? {
        val started = System.nanoTime()
        RandomAccessFile(source, "r").use { raf ->
            val boxes = topBoxes(raf)
            val (config, moov) = readConfig(raf, boxes) ?: return null
            if (config == null || moov == null) return null
            val tags = Mp4Tags.read(moov)
            val reader = WindowReader(raf)
            val decoder = AlacReader.PacketDecoder(config)
            val channels = Array(config.channels) { decoder.channel(it) }
            val file = FileOutputStream(target)
            val streamInfo: ByteArray
            val encoder: FlacEncoder
            try {
                val out = BufferedOutputStream(file, 256 * 1024)
                encoder = FlacEncoder(
                    out = out,
                    sampleRate = config.sampleRate,
                    channels = config.channels,
                    bitsPerSample = config.bits,
                    vendor = "Spotishit (from ALAC)",
                    comments = tags.comments,
                    pictures = listOfNotNull(tags.cover),
                )
                val visit: (Long, Long) -> Boolean = { position, size ->
                    if (cancelled()) throw CancellationException("ALAC to FLAC conversion stopped")
                    val (buffer, offset) = reader.read(position, size.toInt())
                    val count = decoder.decode(buffer, offset, size.toInt())
                    encoder.write(channels, count)
                    true
                }
                // Samples in the sample tables come first; a fragmented file usually has none there.
                val fragments = boxes.filter { it.type == "moof" }
                val tables = AlacReader.tableSamples(moov, 0, moov.size, config.trackId, visit)
                if (!tables && fragments.isEmpty()) throw IOException("The MP4 sample tables are damaged")
                for (moof in fragments) {
                    if (moof.size > MAX_MOOF_BYTES) throw IOException("MP4 fragment too large")
                    val bytes = ByteArray(moof.size.toInt())
                    raf.seek(moof.start)
                    raf.readFully(bytes)
                    if (!AlacReader.fragmentSamples(bytes, 0, bytes.size, moof.start, config.trackId, visit)) {
                        throw IOException("An MP4 fragment is damaged")
                    }
                }
                streamInfo = encoder.finish()
                out.flush()
                file.fd.sync()
            } finally {
                file.close()
            }
            if (encoder.totalSamples <= 0L) throw IOException("The MP4 file holds no ALAC audio")
            val audioStart = encoder.headerBytes
            RandomAccessFile(target, "rw").use { out ->
                out.seek(FlacEncoder.STREAMINFO_OFFSET)
                out.write(streamInfo)
                out.fd.sync()
            }
            val encoded = System.nanoTime()
            val info = encoder.streamInfoValue()
            val (md5, samples) = decodeFlac(target, audioStart, info, cancelled)
            if (samples != info.totalSamples || !md5.contentEquals(info.md5)) {
                throw IOException("The FLAC copy does not decode to the ALAC samples")
            }
            val done = System.nanoTime()
            return Result(
                sampleRate = config.sampleRate,
                channels = config.channels,
                bitsPerSample = config.bits,
                totalSamples = info.totalSamples,
                md5 = info.md5,
                bytes = target.length(),
                encodeMs = (encoded - started) / 1_000_000,
                verifyMs = (done - encoded) / 1_000_000,
            )
        }
    }

    /**
     * Decodes the FLAC frames of [file] from [audioStart] to its end and returns the MD5 of the
     * decoded samples (as STREAMINFO defines it) and their count. Every frame must follow the
     * previous one directly; a frame that cannot be decoded ends the check with an [IOException].
     */
    internal fun decodeFlac(
        file: File,
        audioStart: Long,
        info: FlacReader.StreamInfo,
        cancelled: () -> Boolean = { false },
    ): Pair<ByteArray, Long> {
        val md5 = MessageDigest.getInstance("MD5")
        val width = (info.bitsPerSample + 7) / 8
        var pcm = ByteArray(0)
        var total = 0L
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val window = ByteArray(VERIFY_WINDOW)
            var pos = audioStart
            while (pos < length) {
                if (cancelled()) throw CancellationException("FLAC check stopped")
                val len = minOf(window.size.toLong(), length - pos).toInt()
                raf.seek(pos)
                raf.readFully(window, 0, len)
                var next = 0
                FlacReader.decode(window, 0, len, info) { frame ->
                    if (frame.offset != next) return@decode false
                    val needed = frame.blockSize * info.channels * width
                    if (pcm.size < needed) pcm = ByteArray(needed)
                    var p = 0
                    for (i in 0 until frame.blockSize) {
                        for (ch in 0 until info.channels) {
                            val v = frame.samples[ch][i]
                            for (b in 0 until width) pcm[p++] = (v shr (8 * b)).toByte()
                        }
                    }
                    md5.update(pcm, 0, p)
                    total += frame.blockSize
                    next = frame.offset + frame.length
                    true
                }
                if (next == 0) throw IOException("A FLAC frame at byte $pos could not be decoded")
                pos += next
            }
        }
        return md5.digest() to total
    }

    // ---------------------------------------------------------------------------------------
    // MP4 structure
    // ---------------------------------------------------------------------------------------

    internal class TopBox(val type: String, val start: Long, val size: Long)

    /** The top-level boxes of the file, in order. A last box that runs past the end is cut at the end. */
    internal fun topBoxes(raf: RandomAccessFile): List<TopBox> {
        val out = ArrayList<TopBox>()
        val length = raf.length()
        val header = ByteArray(16)
        var pos = 0L
        while (pos + 8 <= length) {
            raf.seek(pos)
            raf.readFully(header, 0, minOf(16L, length - pos).toInt())
            val size32 = u32(header, 0)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            var size = when (size32) {
                0L -> length - pos
                1L -> if (pos + 16 <= length) u64(header, 8) else break
                else -> size32
            }
            if (size < 8L) break
            if (pos + size > length) size = length - pos
            out += TopBox(type, pos, size)
            pos += size
        }
        return out
    }

    /** Reads `moov` and its ALAC configuration; null when the file has no `moov` box. */
    private fun readConfig(raf: RandomAccessFile, boxes: List<TopBox>): Pair<AlacReader.Config?, ByteArray?>? {
        val box = boxes.firstOrNull { it.type == "moov" } ?: return null
        if (box.size > MAX_MOOV_BYTES) throw IOException("MP4 header too large")
        val moov = ByteArray(box.size.toInt())
        raf.seek(box.start)
        raf.readFully(moov)
        return AlacReader.config(moov) to moov
    }

    /**
     * Serves byte ranges of a file from a window that is read ahead, so the mostly sequential
     * packets of an `mdat` box cost one read per [READ_WINDOW] bytes rather than one per packet.
     */
    private class WindowReader(private val raf: RandomAccessFile) {
        private var buffer = ByteArray(READ_WINDOW)
        private var start = -1L
        private var length = 0
        private val fileLength = raf.length()

        fun read(position: Long, size: Int): Pair<ByteArray, Int> {
            if (position < 0L || size < 0 || position + size > fileLength) {
                throw IOException("An ALAC packet lies past the end of the file")
            }
            if (start < 0L || position < start || position + size > start + length) {
                if (size > buffer.size) buffer = ByteArray(size)
                val take = minOf(buffer.size.toLong(), fileLength - position).toInt()
                raf.seek(position)
                raf.readFully(buffer, 0, take)
                start = position
                length = take
            }
            return buffer to (position - start).toInt()
        }
    }

    private fun u32(b: ByteArray, p: Int): Long =
        ((b[p].toLong() and 0xFF) shl 24) or ((b[p + 1].toLong() and 0xFF) shl 16) or
            ((b[p + 2].toLong() and 0xFF) shl 8) or (b[p + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, p: Int): Long = (u32(b, p) shl 32) or u32(b, p + 4)

    /**
     * The iTunes-style tags of an MP4 `moov` box (`udta/meta/ilst`) as Vorbis comments, and its
     * first cover image.
     */
    internal class Mp4Tags(val comments: List<Pair<String, String>>, val cover: FlacEncoder.Picture?) {
        companion object {
            private val TEXT = mapOf(
                "\u00A9nam" to "TITLE",
                "\u00A9ART" to "ARTIST",
                "\u00A9alb" to "ALBUM",
                "aART" to "ALBUMARTIST",
                "\u00A9day" to "DATE",
                "\u00A9gen" to "GENRE",
                "\u00A9wrt" to "COMPOSER",
                "\u00A9cmt" to "COMMENT",
                "\u00A9lyr" to "LYRICS",
                "\u00A9grp" to "GROUPING",
                "cprt" to "COPYRIGHT",
                "desc" to "DESCRIPTION",
                "soar" to "ARTISTSORT",
                "sonm" to "TITLESORT",
                "soal" to "ALBUMSORT",
            )

            fun read(moov: ByteArray): Mp4Tags {
                val comments = ArrayList<Pair<String, String>>()
                var cover: FlacEncoder.Picture? = null
                val ilst = findIlst(moov) ?: return Mp4Tags(comments, null)
                for (item in boxes(moov, ilst.first, ilst.second)) {
                    val (type, body, end) = item
                    when {
                        type == "covr" -> if (cover == null) {
                            val data = boxes(moov, body, end).firstOrNull { it.first == "data" } ?: continue
                            if (data.third - data.second <= 8) continue
                            val kind = u32(moov, data.second).toInt() and 0xFFFFFF
                            val image = moov.copyOfRange(data.second + 8, data.third)
                            val mime = when {
                                kind == 14 || image.startsWith(PNG) -> "image/png"
                                else -> "image/jpeg"
                            }
                            cover = FlacEncoder.Picture(mimeType = mime, data = image, description = "Album cover")
                        }
                        type == "trkn" || type == "disk" -> {
                            val data = dataPayload(moov, body, end) ?: continue
                            if (data.second - data.first < 6) continue
                            val number = ((moov[data.first + 2].toInt() and 0xFF) shl 8) or (moov[data.first + 3].toInt() and 0xFF)
                            val total = ((moov[data.first + 4].toInt() and 0xFF) shl 8) or (moov[data.first + 5].toInt() and 0xFF)
                            val prefix = if (type == "trkn") "TRACK" else "DISC"
                            if (number > 0) comments += "${prefix}NUMBER" to number.toString()
                            if (total > 0) comments += "${prefix}TOTAL" to total.toString()
                        }
                        type == "----" -> {
                            var name: String? = null
                            var value: String? = null
                            for (child in boxes(moov, body, end)) {
                                when (child.first) {
                                    "name" -> if (child.third - child.second > 4) {
                                        name = String(moov, child.second + 4, child.third - child.second - 4, Charsets.UTF_8)
                                    }
                                    "data" -> if (child.third - child.second > 8 && (u32(moov, child.second).toInt() and 0xFFFFFF) == 1) {
                                        value = String(moov, child.second + 8, child.third - child.second - 8, Charsets.UTF_8)
                                    }
                                }
                            }
                            val key = name?.trim()?.uppercase()?.takeIf { it.matches(Regex("[A-Z0-9_ ]{1,64}")) }
                            if (key != null && !value.isNullOrBlank()) comments += key to value.trim()
                        }
                        else -> {
                            val key = TEXT[type] ?: continue
                            val data = dataPayload(moov, body, end, text = true) ?: continue
                            val value = String(moov, data.first, data.second - data.first, Charsets.UTF_8).trim()
                            if (value.isNotEmpty()) comments += key to value
                        }
                    }
                }
                return Mp4Tags(comments, cover)
            }

            private val PNG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

            private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
                size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

            /** The payload range of an item's first `data` box; with [text], only UTF-8 text. */
            private fun dataPayload(b: ByteArray, from: Int, until: Int, text: Boolean = false): Pair<Int, Int>? {
                val data = boxes(b, from, until).firstOrNull { it.first == "data" } ?: return null
                if (data.third - data.second < 8) return null
                if (text && (u32(b, data.second).toInt() and 0xFFFFFF) != 1) return null
                return (data.second + 8) to data.third
            }

            /** Finds `ilst` under `moov/udta/meta` or `moov/meta`; returns its body range. */
            private fun findIlst(moov: ByteArray): Pair<Int, Int>? {
                val top = boxes(moov, 0, moov.size).firstOrNull { it.first == "moov" } ?: return null
                val metas = ArrayList<Triple<String, Int, Int>>()
                for (child in boxes(moov, top.second, top.third)) {
                    if (child.first == "meta") metas += child
                    if (child.first == "udta") metas += boxes(moov, child.second, child.third).filter { it.first == "meta" }
                }
                for (meta in metas) {
                    // An ISO `meta` box is a full box (4 bytes of version and flags); some writers omit them.
                    for (skip in intArrayOf(4, 0)) {
                        val ilst = boxes(moov, meta.second + skip, meta.third).firstOrNull { it.first == "ilst" }
                        if (ilst != null) return ilst.second to ilst.third
                    }
                }
                return null
            }

            /** Child boxes of `b[from, until)` as (type, body start, end). */
            private fun boxes(b: ByteArray, from: Int, until: Int): List<Triple<String, Int, Int>> {
                val out = ArrayList<Triple<String, Int, Int>>()
                var pos = from
                val end = minOf(until, b.size)
                while (pos + 8 <= end) {
                    val size = u32(b, pos)
                    if (size < 8L || pos + size > end) break
                    out += Triple(String(b, pos + 4, 4, Charsets.ISO_8859_1), pos + 8, pos + size.toInt())
                    pos += size.toInt()
                }
                return out
            }
        }
    }
}
