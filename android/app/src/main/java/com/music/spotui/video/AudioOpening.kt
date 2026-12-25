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

package com.music.spotui.video

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.metrolist.music.utils.YTPlayerUtils
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/**
 * Reads the opening of the YouTube audio stream [sound] and reduces it to the energy envelope that
 * [VersionAligner] compares. The file is read in bounded ranges with the headers of the client
 * that issued the address, as the media servers expect. Only the opening is read, in one request
 * where its size is known: about 400 KB of a small sound for 45 seconds. What was read is kept
 * until [close], so a longer opening asks only for the rest.
 */
internal class AudioOpening(private val sound: YTPlayerUtils.OpeningSound) : Closeable {
    private val source = RangedHttpSource(sound.url, sound.headers, sound.format.contentLength ?: -1L)

    /**
     * The envelope of the first [ms] of the sound, or null when it cannot be read or decoded.
     * Blocking; call it off the main thread.
     */
    fun envelope(ms: Long = OPENING_MS): FloatArray? {
        source.wanted = openingBytes(sound.format.contentLength ?: -1L, sound.lengthMs, ms)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val energies = Energies(ms)
            // The app's own decoder runs in this process and is many times faster than the platform's.
            if (FfmpegLibrary.supportsFormat(mime)) decode(extractor, format, energies) else decode(extractor, format, mime, energies)
            return energies.envelope()
        } catch (e: Exception) {
            Log.w(TAG, "could not read the opening of a stream: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    override fun close() = source.clear()

    /** The bytes that the next sample needs: its own size, or before Android 9 that of the largest one. */
    private fun nextSize(extractor: MediaExtractor, format: MediaFormat): Long = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> extractor.sampleSize
        format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) -> format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).toLong()
        else -> LARGEST_SAMPLE
    }

    /** Decodes [format] with the bundled FFmpeg until [energies] is full or the sound ends. */
    @OptIn(UnstableApi::class)
    private fun decode(extractor: MediaExtractor, format: MediaFormat, energies: Energies) {
        val decoder = FfmpegAudioDecoder(MediaFormatUtil.createFormatFromMediaFormat(format), BUFFERS, BUFFERS, BUFFER_BYTES, false)
        try {
            var inputDone = false
            val deadline = deadline()
            while (!energies.full && System.nanoTime() < deadline) {
                val input = if (inputDone) null else decoder.dequeueInputBuffer()
                if (input != null) {
                    input.ensureSpaceForWrite(maxOf(nextSize(extractor, format), 0L).toInt())
                    val data = checkNotNull(input.data)
                    val size = extractor.readSampleData(data, 0)
                    if (size < 0) {
                        input.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        data.position(0).limit(size)
                        input.timeUs = extractor.sampleTime
                        extractor.advance()
                    }
                    decoder.queueInputBuffer(input)
                }
                val output = decoder.dequeueOutputBuffer()
                if (output != null) {
                    val ended = output.isEndOfStream
                    if (!ended) output.data?.let { energies.add(it, decoder.channelCount, decoder.sampleRate, floats = false) }
                    output.release()
                    if (ended) return
                } else if (input == null) {
                    Thread.sleep(1)
                }
            }
        } finally {
            decoder.release()
        }
    }

    /** Decodes [format] with the platform's decoder until [energies] is full or the sound ends. */
    private fun decode(extractor: MediaExtractor, format: MediaFormat, mime: String, energies: Energies) {
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floats = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            val deadline = deadline()
            while (!energies.full && System.nanoTime() < deadline) {
                val index = if (inputDone) -1 else codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(index) ?: return, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val out = codec.dequeueOutputBuffer(info, 10_000)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val decoded = codec.outputFormat
                    sampleRate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floats = decoded.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (out >= 0) {
                    codec.getOutputBuffer(out)?.let { data ->
                        data.position(info.offset).limit(info.offset + info.size)
                        energies.add(data.slice(), channels, sampleRate, floats)
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun deadline() = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)

    /** The energy of decoded sound, summed in steps of [VersionAligner.HOP_MS], for the first [ms] of it. */
    private class Energies(ms: Long) {
        private val values = DoubleArray((ms / VersionAligner.HOP_MS).toInt() + VersionAligner.WINDOW_HOPS)
        private var hopSamples = 0
        private var hop = 0
        private var inHop = 0
        private var sum = 0.0

        val full: Boolean get() = hop >= values.size

        /** Adds the samples of [pcm], 16-bit or [floats], mixed to one channel. */
        fun add(pcm: ByteBuffer, channels: Int, sampleRate: Int, floats: Boolean) {
            if (channels <= 0 || sampleRate <= 0) return
            hopSamples = (sampleRate * VersionAligner.HOP_MS / 1000).coerceAtLeast(1)
            val data = pcm.order(ByteOrder.nativeOrder())
            val samples = if (floats) {
                FloatArray(data.remaining() / 4).also { data.asFloatBuffer().get(it) }
            } else {
                val shorts = ShortArray(data.remaining() / 2).also { data.asShortBuffer().get(it) }
                FloatArray(shorts.size) { shorts[it] / 32768f }
            }
            var at = 0
            while (at + channels <= samples.size && !full) {
                var mono = 0.0
                for (c in 0 until channels) mono += samples[at + c]
                mono /= channels
                at += channels
                sum += mono * mono
                if (++inHop >= hopSamples) {
                    values[hop++] = sum
                    inHop = 0
                    sum = 0.0
                }
            }
        }

        /** The envelope of what was added, or null when it is too short to compare. */
        fun envelope(): FloatArray? =
            if (hop < VersionAligner.MIN_OVERLAP_MS / VersionAligner.HOP_MS) null
            else VersionAligner.envelope(values.copyOf(hop), hopSamples)
    }

    /**
     * A media source over HTTP that reads ranges of [BLOCK_BYTES] on demand and keeps the blocks
     * it read, so the extractor's small reads cost one request per block. A request inside the
     * first [wanted] bytes takes all that is missing of them at once.
     */
    private class RangedHttpSource(
        private val url: String,
        private val headers: Map<String, String>,
        private var length: Long,
    ) : MediaDataSource() {
        private val blocks = HashMap<Long, ByteArray>()
        private var fetched = 0L

        @Volatile
        var wanted = BLOCK_BYTES

        override fun getSize(): Long = length

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (length in 0..position) return -1
            var copied = 0
            var at = position
            while (copied < size) {
                if (length in 0..at) break
                val index = at / BLOCK_BYTES
                val block = blocks[index] ?: fetch(index) ?: break
                val within = (at - index * BLOCK_BYTES).toInt()
                if (within >= block.size) break
                val count = minOf(size - copied, block.size - within)
                System.arraycopy(block, within, buffer, offset + copied, count)
                copied += count
                at += count
                if (block.size < BLOCK_BYTES) break
            }
            return if (copied == 0) -1 else copied
        }

        private fun fetch(index: Long): ByteArray? {
            if (fetched >= MAX_BYTES) throw IOException("opening read limit reached")
            val start = index * BLOCK_BYTES
            var end = maxOf(start + BLOCK_BYTES, wanted.toLong()) - 1
            if (length > 0) end = minOf(end, length - 1)
            val request = okhttp3.Request.Builder().url(url).header("Range", "bytes=$start-$end")
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            YTPlayerUtils.mediaCalls.newCall(request).execute().use { answer ->
                if (answer.code != 206) throw IOException("HTTP ${answer.code}")
                if (length < 0) {
                    answer.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.let { length = it }
                }
                val bytes = VideoBandwidth.reading { answer.body.bytes() }
                fetched += bytes.size
                var from = 0
                while (from < bytes.size) {
                    blocks[index + from / BLOCK_BYTES] = bytes.copyOfRange(from, minOf(from + BLOCK_BYTES, bytes.size))
                    from += BLOCK_BYTES
                }
                return blocks[index]
            }
        }

        /** The extractor closes its source when it is released; the blocks stay for a longer opening. */
        override fun close() = Unit

        fun clear() = blocks.clear()
    }

    companion object {
        private const val TAG = "SpotishitVideo"

        /** Length of the opening that is measured first. */
        const val OPENING_MS = 45_000L

        /** Size of one range request. */
        private const val BLOCK_BYTES = 64 * 1024

        /** Most bytes one sound may take, so an unexpected file layout cannot read a whole video. */
        private const val MAX_BYTES = 6L * 1024 * 1024

        private const val BUFFERS = 16
        private const val BUFFER_BYTES = 4 * 1024

        /** Room for a sample of a file that does not name its largest one. */
        private const val LARGEST_SAMPLE = 256 * 1024L

        /**
         * How many bytes of a file of [length] bytes and [lengthMs] hold its first [openingMs], with
         * a tenth more for passages that need more than the average, in whole blocks; one block when
         * unknown.
         */
        internal fun openingBytes(length: Long, lengthMs: Long, openingMs: Long): Int {
            if (length <= 0L || lengthMs <= 0L) return BLOCK_BYTES
            val share = length.toDouble() * (openingMs + 2_000L) / lengthMs * 1.1
            val blocks = ceil(minOf(share, length.toDouble()) / BLOCK_BYTES).toLong()
            return (blocks.coerceIn(1L, MAX_BYTES / BLOCK_BYTES) * BLOCK_BYTES).toInt()
        }
    }
}
