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
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import java.io.Closeable
import java.io.IOException
import java.nio.ByteOrder

/**
 * Where the song that is playing can be read again for karaoke: its address and, when the player
 * stores it in the playback cache, the cache key. Protected streams cannot be read a second time
 * and are marked [readable] false.
 */
internal class KaraokeInput(val uri: Uri?, val cacheKey: String?, val readable: Boolean) {
    companion object {
        /** Describes the player's current item. */
        @OptIn(UnstableApi::class)
        fun of(item: MediaItem?): KaraokeInput? {
            val config = item?.localConfiguration ?: return null
            val uri = config.uri
            val key = config.customCacheKey?.takeIf { it.isNotBlank() }
            val mime = config.mimeType.orEmpty()
            val adaptive = mime.contains("mpegurl", ignoreCase = true) || mime.contains("dash", ignoreCase = true)
            val scheme = uri.scheme?.lowercase()
            val plain = scheme == null || scheme == "file" || scheme == "content" || scheme == "http" || scheme == "https"
            val readable = config.drmConfiguration == null && !adaptive && (key != null || plain)
            return KaraokeInput(uri, key, readable)
        }
    }
}

/**
 * Decodes the playing song a second time, ahead of the player, so its vocal can be separated before
 * it is heard. A song in the playback cache is read from the cache only, so this adds no network
 * use: when the bytes it needs are not stored yet it waits for the player to load them. Other songs
 * are read from their file, content address or HTTP address. Output is stereo float PCM in blocks,
 * at the file's own sample rate. Worker thread only.
 */
@OptIn(UnstableApi::class)
internal class KaraokeDecoder(
    private val context: Context,
    private val input: KaraokeInput,
    private val cancelled: () -> Boolean,
) : Closeable {

    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private var bytes: CacheBytes? = null
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var floatOutput = false

    /** The file's sample rate and channel count; known after [open]. */
    var sampleRate = 0
        private set
    var channels = 0
        private set
    var durationUs = C.TIME_UNSET
        private set

    /** Opens the source and the decoder. Throws when the song cannot be decoded here. */
    fun open() {
        val uri = input.uri
        val key = input.cacheKey
        when {
            key != null -> {
                val cache = com.music.spotui.cache.PlaybackCache.cache(context)
                val factory = CacheDataSource.Factory()
                    .setCache(cache)
                    .setCacheWriteDataSinkFactory(null)
                val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                bytes = CacheBytes(factory, uri ?: Uri.parse("karaoke://cache"), key, length, waitForData = true, cancelled)
                extractor.setDataSource(bytes!!)
            }
            uri == null -> throw IOException("The song has no address")
            uri.scheme == null || uri.scheme.equals("file", ignoreCase = true) ->
                extractor.setDataSource(uri.path ?: throw IOException("The song has no path"))
            uri.scheme.equals("content", ignoreCase = true) -> extractor.setDataSource(context, uri, null)
            uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true) -> {
                val factory = DefaultHttpDataSource.Factory()
                    .setUserAgent(com.music.spotui.di.SongPlayer.STREAM_USER_AGENT)
                    .setConnectTimeoutMs(15_000)
                    .setReadTimeoutMs(20_000)
                    .setAllowCrossProtocolRedirects(true)
                bytes = CacheBytes(factory, uri, null, C.LENGTH_UNSET.toLong(), waitForData = false, cancelled)
                extractor.setDataSource(bytes!!)
            }
            else -> throw IOException("This source cannot be read a second time")
        }
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                track = i; format = f; break
            }
        }
        if (track < 0 || format == null) throw IOException("The song has no audio track")
        extractor.selectTrack(track)
        sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = format.getLong(MediaFormat.KEY_DURATION)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val decoder = MediaCodec.createDecoderByType(mime)
        // Kept before configuring, so close() releases the decoder even if configure or start throws.
        codec = decoder
        if (mime != MediaFormat.MIMETYPE_AUDIO_RAW) {
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
        }
        try {
            decoder.configure(format, null, null, 0)
        } catch (error: Exception) {
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            decoder.configure(format, null, null, 0)
        }
        decoder.start()
        readOutputFormat(decoder.outputFormat)
    }

    /** Moves to [timeUs]; decoding continues from the sync point at or before it. */
    fun seek(timeUs: Long) {
        extractor.seekTo(timeUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec?.flush()
        inputDone = false
        outputDone = false
    }

    /**
     * Decodes the next block and hands it to [sink] as left and right samples, the frame count and
     * the block's presentation time. Returns false at the end of the song.
     */
    fun next(sink: (FloatArray, FloatArray, Int, Long) -> Unit): Boolean {
        val decoder = codec ?: return false
        while (!cancelled()) {
            if (outputDone) return false
            if (!inputDone) {
                val slot = decoder.dequeueInputBuffer(10_000)
                if (slot >= 0) {
                    val buffer = decoder.getInputBuffer(slot)!!
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(slot, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                        extractor.advance()
                    }
                }
            }
            val out = decoder.dequeueOutputBuffer(info, 10_000)
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                readOutputFormat(decoder.outputFormat)
                continue
            }
            if (out < 0) continue
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            var delivered = false
            if (info.size > 0 && channels > 0) {
                val buffer = decoder.getOutputBuffer(out)!!
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                buffer.order(ByteOrder.nativeOrder())
                val width = if (floatOutput) 4 else 2
                val frames = info.size / (width * channels)
                ensure(frames)
                for (f in 0 until frames) {
                    var l = 0f
                    var r = 0f
                    for (c in 0 until channels) {
                        val v = if (floatOutput) buffer.float else buffer.short / 32768f
                        if (c == 0) l = v else if (c == 1) r = v
                    }
                    left[f] = l
                    right[f] = if (channels == 1) l else r
                }
                sink(left, right, frames, info.presentationTimeUs)
                delivered = true
            }
            decoder.releaseOutputBuffer(out, false)
            if (end) outputDone = true
            if (delivered) return true
            if (end) return false
        }
        return false
    }

    private var left = FloatArray(4096)
    private var right = FloatArray(4096)

    private fun ensure(frames: Int) {
        if (left.size < frames) {
            left = FloatArray(frames)
            right = FloatArray(frames)
        }
    }

    private fun readOutputFormat(format: MediaFormat) {
        if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        floatOutput = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { extractor.release() }
        runCatching { bytes?.close() }
    }

    /**
     * Random-access reads over a Media3 data source for [MediaExtractor]. With [waitForData] a read of
     * bytes that are not stored yet waits for them instead of failing, because the player is loading
     * them into the cache.
     */
    private class CacheBytes(
        private val factory: DataSource.Factory,
        private val uri: Uri,
        private val key: String?,
        private var length: Long,
        private val waitForData: Boolean,
        private val cancelled: () -> Boolean,
    ) : MediaDataSource() {
        private var source: DataSource? = null
        private var position = -1L

        override fun readAt(at: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (length >= 0 && at >= length) return -1
            var waited = 0L
            while (true) {
                if (cancelled()) return -1
                try {
                    if (source == null || position != at) {
                        closeSource()
                        val spec = DataSpec.Builder().setUri(uri).setPosition(at).apply { if (key != null) setKey(key) }.build()
                        val opened = factory.createDataSource()
                        val available = opened.open(spec)
                        if (length < 0 && available != C.LENGTH_UNSET.toLong()) length = at + available
                        source = opened
                        position = at
                    }
                    val n = source!!.read(buffer, offset, size)
                    if (n == C.RESULT_END_OF_INPUT) {
                        if (length >= 0 && at < length && waitForData) throw IOException("Not stored yet")
                        return -1
                    }
                    position += n
                    return n
                } catch (error: IOException) {
                    closeSource()
                    if (!waitForData) throw error
                    if (waited >= MAX_WAIT_MS) throw error
                    try {
                        Thread.sleep(WAIT_STEP_MS)
                    } catch (interrupted: InterruptedException) {
                        return -1
                    }
                    waited += WAIT_STEP_MS
                }
            }
        }

        override fun getSize(): Long = length

        private fun closeSource() {
            runCatching { source?.close() }
            source = null
            position = -1L
        }

        override fun close() = closeSource()

        companion object {
            const val WAIT_STEP_MS = 250L
            const val MAX_WAIT_MS = 90_000L
        }
    }
}
