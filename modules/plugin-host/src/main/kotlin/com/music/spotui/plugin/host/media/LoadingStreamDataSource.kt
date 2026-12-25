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
package com.music.spotui.plugin.host.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.InterruptedIOException

/**
 * Makes a song seekable while an extension still loads it through a pipe.
 *
 * A pipe is read once, front to back, and its length is unknown until its end. The player finds a
 * moment of a FLAC file by its length, so without one every seek would lead to the beginning. This
 * source states the most the song can have ([atMost], from the extension) until the end was read.
 *
 * A seek past the part read so far reads everything up to there through [inner], so the playback
 * cache keeps it, and the player's search can step back into it. A seek to a part that was read
 * before is answered from the cache.
 */
@OptIn(UnstableApi::class)
class LoadingStreamDataSource private constructor(
    private val inner: DataSource,
    private val atMost: Long,
    private val stream: Progress,
) : DataSource {

    /** How far one stream was read in sequence, shared by the sources that are opened for it. */
    private class Progress {
        @Volatile
        var reached = 0L

        /** The length of the stream once its end was read. */
        @Volatile
        var length = C.LENGTH_UNSET.toLong()
    }

    /** Creates the sources of one stream. */
    class Factory(private val inner: DataSource.Factory, private val atMost: Long) : DataSource.Factory {
        private val stream = Progress()

        override fun createDataSource(): DataSource = LoadingStreamDataSource(inner.createDataSource(), atMost, stream)
    }

    private var position = 0L
    private var skipped: ByteArray? = null

    override fun open(dataSpec: DataSpec): Long {
        val wanted = dataSpec.position
        val from = minOf(wanted, stream.reached)
        position = from
        val opened = inner.open(if (from == wanted) dataSpec else dataSpec.buildUpon().setPosition(from).setLength(C.LENGTH_UNSET.toLong()).build())
        while (position < wanted) skipTowards(wanted)
        return when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            opened != C.LENGTH_UNSET.toLong() -> opened - (wanted - from)
            stream.length != C.LENGTH_UNSET.toLong() -> (stream.length - wanted).coerceAtLeast(0L)
            wanted < atMost -> atMost - wanted
            else -> C.LENGTH_UNSET.toLong()
        }
    }

    private fun skipTowards(wanted: Long) {
        // The player interrupts this thread when the listener seeks again meanwhile.
        if (Thread.interrupted()) throw InterruptedIOException("The seek was given up")
        val buffer = skipped ?: ByteArray(SKIP_BYTES).also { skipped = it }
        if (read(buffer, 0, minOf(buffer.size.toLong(), wanted - position).toInt()) == C.RESULT_END_OF_INPUT) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = inner.read(buffer, offset, length)
        if (read == C.RESULT_END_OF_INPUT) {
            stream.length = position
        } else {
            position += read
            if (position > stream.reached) stream.reached = position
        }
        return read
    }

    override fun getUri(): Uri? = inner.uri

    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun close() {
        skipped = null
        inner.close()
    }

    private companion object {
        const val SKIP_BYTES = 64 * 1024
    }
}
