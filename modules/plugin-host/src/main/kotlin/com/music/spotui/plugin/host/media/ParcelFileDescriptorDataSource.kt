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
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * The reading position of a pipe, shared by every [ParcelFileDescriptorDataSource] made for it.
 *
 * A pipe is read once, front to back. The player still opens its source several times for one
 * song: once to read the header, again after a seek, and again when playback resumes at a saved
 * position. An open after the bytes already read reads and drops the bytes in between. The last
 * [historyBytes] bytes read are kept in memory, so an open shortly before the reading position
 * (as the steps of a seek search make) is served from them. An open before those bytes fails as
 * out of range.
 */
class PipeCursor(
    private val parcelFileDescriptor: ParcelFileDescriptor,
    private val historyBytes: Int = HISTORY_BYTES,
) {
    private var stream: FileInputStream? = null

    /** The most recent bytes read, stored at `position % size`; grows up to [historyBytes]. */
    private var history: ByteArray? = null

    /** Bytes read from the pipe so far. */
    @get:Synchronized
    var consumed: Long = 0L
        private set

    /** True once the writer closed its end and every byte was read. */
    @get:Synchronized
    var ended: Boolean = false
        private set

    /** The first position that can still be read; earlier bytes are no longer held. */
    @get:Synchronized
    val earliest: Long
        get() = (consumed - (history?.size ?: 0)).coerceAtLeast(0L)

    @Synchronized
    private fun stream(): FileInputStream =
        stream ?: FileInputStream(parcelFileDescriptor.fileDescriptor).also { stream = it }

    /**
     * Makes [position] readable, reading and dropping the bytes before it when it lies ahead.
     * Returns false when the position lies before [earliest], more than [MAX_SKIP_BYTES] ahead,
     * or after the end of the pipe.
     */
    @Synchronized
    fun moveTo(position: Long): Boolean {
        if (position < earliest) return false
        if (position - consumed > MAX_SKIP_BYTES) return false
        if (position <= consumed) return true
        val scratch = ByteArray(SKIP_CHUNK_BYTES)
        while (consumed < position) {
            val want = minOf(scratch.size.toLong(), position - consumed).toInt()
            if (pull(scratch, 0, want) < 0) return false
        }
        return true
    }

    /**
     * Reads bytes starting at [position] into [buffer]: from the kept bytes when the position was
     * read before, otherwise from the pipe. Returns -1 at the end of the pipe.
     */
    @Synchronized
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < earliest) throw IOException("Pipe position $position is no longer held")
        if (position < consumed) {
            val count = minOf(length.toLong(), consumed - position).toInt()
            copyFromHistory(position, buffer, offset, count)
            return count
        }
        if (position > consumed && !moveTo(position)) return -1
        return pull(buffer, offset, length)
    }

    /** The failure the writer reported when it closed its end, once the end was reached. */
    private var failure: PipeProducerException? = null

    private fun pull(buffer: ByteArray, offset: Int, length: Int): Int {
        failure?.let { throw it }
        val read = stream().read(buffer, offset, length)
        if (read < 0) {
            // A writer that closed its end with an error (ParcelFileDescriptor.closeWithError on a
            // reliable pipe), or whose process died, did not finish the stream. The end of the
            // pipe is then a failure the player recovers from, not the end of the song.
            try {
                parcelFileDescriptor.checkError()
            } catch (io: IOException) {
                throw PipeProducerException(io).also { failure = it }
            }
            ended = true
            return -1
        }
        remember(buffer, offset, read)
        consumed += read
        return read
    }

    /** Stores bytes read at [consumed] in the history, growing it until it wraps. */
    private fun remember(source: ByteArray, offset: Int, length: Int) {
        if (historyBytes <= 0 || length <= 0) return
        var ring = history
        if (ring == null || (ring.size < historyBytes && consumed + length > ring.size)) {
            // Before the history first wraps, every byte sits at its own position, so a larger
            // copy keeps the same layout.
            val wanted = maxOf(INITIAL_HISTORY_BYTES.toLong(), (ring?.size ?: 0) * 2L, consumed + length)
            val grown = ByteArray(minOf(historyBytes.toLong(), wanted).toInt())
            ring?.copyInto(grown)
            ring = grown
            history = grown
        }
        val size = ring.size
        val kept = minOf(length, size)
        var from = offset + length - kept
        var index = ((consumed + length - kept) % size).toInt()
        var left = kept
        while (left > 0) {
            val chunk = minOf(left, size - index)
            System.arraycopy(source, from, ring, index, chunk)
            from += chunk
            left -= chunk
            index = 0
        }
    }

    private fun copyFromHistory(position: Long, target: ByteArray, offset: Int, length: Int) {
        val ring = history ?: return
        val size = ring.size
        var index = (position % size).toInt()
        var to = offset
        var left = length
        while (left > 0) {
            val chunk = minOf(left, size - index)
            System.arraycopy(ring, index, target, to, chunk)
            to += chunk
            left -= chunk
            index = 0
        }
    }

    private companion object {
        /** Longest stretch dropped to reach a position: about six minutes of 24-bit stereo FLAC. */
        const val MAX_SKIP_BYTES: Long = 256L * 1024L * 1024L
        const val SKIP_CHUNK_BYTES = 64 * 1024
        /** Bytes kept behind the reading position: several seconds of 24-bit stereo FLAC. */
        const val HISTORY_BYTES = 4 * 1024 * 1024
        const val INITIAL_HISTORY_BYTES = 256 * 1024
    }
}

/**
 * The writer of a pipe stopped before the end of its stream: it closed its end with an error or
 * its process died. The player treats it as an interrupted transfer, so playback opens the
 * stream again at the same moment instead of ending the song early.
 */
class PipeProducerException(cause: IOException) : IOException("The extension stopped its stream early: ${cause.message}", cause)

/** The playback error code for a failed pipe read: an interrupted transfer when the writer failed. */
internal fun pipeErrorCode(error: IOException): Int =
    if (error is PipeProducerException) PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED else PlaybackException.ERROR_CODE_IO_UNSPECIFIED

/**
 * Media3 [DataSource] reading audio bytes from a plugin-supplied [ParcelFileDescriptor].
 *
 * Supports both non-seekable stream pipes (`TRANSPORT_PIPE_FD`) and seekable file descriptors
 * (`TRANSPORT_SEEKABLE_FD`). Closing this data source closes the underlying seekable
 * [ParcelFileDescriptor] unless [closeFdOnClose] is disabled. A pipe stays open when the source
 * closes, so a later open can continue forward through [pipe]; the owner of the stream
 * (`Media3StreamSource`) closes it.
 *
 * With [growing] set, the seekable file is still being written by the extension. Its final size is
 * [declaredLengthBytes]; a read past the bytes written so far waits until the file grows, and
 * fails after [stallTimeoutMs] without growth. The first [QUICK_BYTES] after an open, with which a
 * song starts or goes on after a seek, are passed on as soon as they are written. Later ones are
 * collected for a moment, so that the player does not wake up for every few kilobytes.
 *
 * [producerLease] keeps the extension bound while it still produces bytes. It is released when the
 * producer is done (the end of a pipe, or a growing file that reached its declared length), when a
 * growing file stops growing, and when a pipe source is closed, because a pipe cannot be opened
 * again.
 */
@OptIn(UnstableApi::class)
class ParcelFileDescriptorDataSource(
    private val parcelFileDescriptor: ParcelFileDescriptor,
    private val seekable: Boolean,
    private val declaredLengthBytes: Long = C.LENGTH_UNSET.toLong(),
    private val closeFdOnClose: Boolean = true,
    private val growing: Boolean = false,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
    private val producerLease: ProducerLease? = null,
    private val pipe: PipeCursor? = if (seekable) null else PipeCursor(parcelFileDescriptor),
    /** Waits the given milliseconds for a growing file; tests count these waits. */
    private val pause: (Long) -> Unit = Thread::sleep,
) : BaseDataSource(/* isNetwork = */ false) {

    private var uri: Uri? = null
    private var openFd: ParcelFileDescriptor? = null
    private var inputStream: FileInputStream? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var readPosition: Long = 0L

    /** Where the last [open] began to read. */
    private var openedAt: Long = 0L
    private var opened: Boolean = false
    /** Monotonic time (ms) at which a growing file was last checked for completion. */
    private var completionCheckedMs: Long = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)

        if (!seekable) return openPipe(dataSpec)

        try {
            openFd?.let {
                try {
                    it.close()
                } catch (_: IOException) {
                }
                openFd = null
            }
            // For seekable streams, duplicate the FD on each open so closing FileInputStream on
            // seek/retry never invalidates the master ParcelFileDescriptor held by the bridge.
            val dupFd = if (seekable) {
                try {
                    parcelFileDescriptor.dup()?.takeIf { it.fd != parcelFileDescriptor.fd }
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            openFd = dupFd
            val targetFd = dupFd ?: parcelFileDescriptor
            val fis = if (seekable && dupFd == null) {
                object : FileInputStream(targetFd.fileDescriptor) {
                    override fun close() {
                        // Preserve master FD when dup() is unavailable (e.g., JVM test shadows).
                    }
                }
            } else {
                FileInputStream(targetFd.fileDescriptor)
            }
            inputStream = fis

            val totalLength: Long = if (seekable) {
                val channel = fis.channel
                val channelSize = try {
                    channel.size()
                } catch (_: IOException) {
                    -1L
                }
                val progressive = growing && declaredLengthBytes > 0L
                if (progressive && channelSize >= declaredLengthBytes) producerLease?.release()
                val limit = if (progressive) declaredLengthBytes else channelSize
                if (limit >= 0L && dataSpec.position > limit) {
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                }
                val knownTotal = when {
                    progressive -> declaredLengthBytes
                    channelSize >= 0L -> channelSize
                    targetFd.statSize >= 0L -> targetFd.statSize
                    declaredLengthBytes > 0L -> declaredLengthBytes
                    else -> C.LENGTH_UNSET.toLong()
                }
                if (knownTotal == C.LENGTH_UNSET.toLong()) {
                    C.LENGTH_UNSET.toLong()
                } else {
                    (knownTotal - dataSpec.position).coerceAtLeast(0L)
                }
            } else {
                if (declaredLengthBytes > 0L) declaredLengthBytes else C.LENGTH_UNSET.toLong()
            }

            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                totalLength
            }
            readPosition = dataSpec.position
            openedAt = dataSpec.position
        } catch (ds: DataSourceException) {
            closeQuietly()
            throw ds
        } catch (io: IOException) {
            closeQuietly()
            throw DataSourceException(io, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    /** Opens the pipe at [dataSpec]'s position, moving forward through it when needed. */
    private fun openPipe(dataSpec: DataSpec): Long {
        val cursor = pipe ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        val reached = try {
            cursor.moveTo(dataSpec.position)
        } catch (io: IOException) {
            throw DataSourceException(io, pipeErrorCode(io))
        }
        if (!reached) {
            if (cursor.ended) producerLease?.release()
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        val total = if (declaredLengthBytes > 0L) (declaredLengthBytes - dataSpec.position).coerceAtLeast(0L) else C.LENGTH_UNSET.toLong()
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else total
        readPosition = dataSpec.position
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val cursor = pipe
        if (!seekable && cursor != null) return readPipe(cursor, buffer, offset, length)

        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val bytesToRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }

        val bytesRead = try {
            if (seekable) {
                readAt(stream, buffer, offset, bytesToRead)
            } else {
                stream.read(buffer, offset, bytesToRead)
            }
        } catch (ds: DataSourceException) {
            throw ds
        } catch (io: IOException) {
            throw DataSourceException(io, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }

        if (bytesRead == -1) {
            // The writer closed its end of the pipe, so the extension has finished this stream.
            if (!seekable) producerLease?.release()
            return C.RESULT_END_OF_INPUT
        }
        readPosition += bytesRead
        // Bytes at the declared end can only be read once the extension has written all of them,
        // so the hold ends here without waiting for the next throttled size check.
        if (seekable && growing && declaredLengthBytes > 0L && readPosition >= declaredLengthBytes) {
            producerLease?.release()
        }

        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead.toLong()
        }
        bytesTransferred(bytesRead)
        return bytesRead
    }

    private fun readPipe(cursor: PipeCursor, buffer: ByteArray, offset: Int, length: Int): Int {
        if (!opened) return C.RESULT_END_OF_INPUT
        val wanted = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(bytesRemaining, length.toLong()).toInt()
        val read = try {
            cursor.read(readPosition, buffer, offset, wanted)
        } catch (io: IOException) {
            throw DataSourceException(io, pipeErrorCode(io))
        }
        if (read < 0) {
            // The writer closed its end of the pipe, so the extension has finished this stream.
            producerLease?.release()
            return C.RESULT_END_OF_INPUT
        }
        readPosition += read
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read.toLong()
        bytesTransferred(read)
        return read
    }

    /**
     * Reads at [readPosition]. For a growing file, waits while the requested bytes are not written
     * yet and the declared length has not been reached.
     */
    private fun readAt(stream: FileInputStream, buffer: ByteArray, offset: Int, length: Int): Int {
        val channel = stream.channel
        var lastSize = -1L
        var lastGrowthMs = System.nanoTime() / 1_000_000L
        while (true) {
            // Duplicated descriptors share the underlying file offset, so reads are positional.
            val read = channel.read(ByteBuffer.wrap(buffer, offset, length), readPosition)
            if (read > 0) {
                checkCompletion(channel)
                return read
            }
            val waiting = growing && declaredLengthBytes > 0L && readPosition < declaredLengthBytes
            if (!waiting) return if (read == 0) 0 else -1
            val size = runCatching { channel.size() }.getOrDefault(-1L)
            val now = System.nanoTime() / 1_000_000L
            if (size != lastSize) {
                lastSize = size
                lastGrowthMs = now
            } else if (now - lastGrowthMs >= stallTimeoutMs) {
                // The extension stopped writing; the hold ends with the failed read, and the
                // ordinary idle window applies to the extension from now on.
                producerLease?.release()
                throw DataSourceException(
                    IOException("Progressive stream stopped growing at $size of $declaredLengthBytes bytes"),
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                )
            }
            try {
                pause(if (readPosition - openedAt < QUICK_BYTES) GROWTH_POLL_MS else SETTLED_POLL_MS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw java.io.InterruptedIOException("Progressive read interrupted")
            }
        }
    }

    /**
     * Releases [producerLease] once a growing file has reached its declared length. The size is
     * read at most once a second, so reads from a complete stretch of the file stay cheap.
     */
    private fun checkCompletion(channel: java.nio.channels.FileChannel) {
        val lease = producerLease ?: return
        if (!growing || declaredLengthBytes <= 0L || lease.isReleased) return
        val now = System.nanoTime() / 1_000_000L
        if (completionCheckedMs != 0L && now - completionCheckedMs < COMPLETION_CHECK_MS) return
        completionCheckedMs = now
        val size = runCatching { channel.size() }.getOrDefault(-1L)
        if (size >= declaredLengthBytes) lease.release()
    }

    /**
     * Checks a growing file's size once more before the reader goes away. A file that completed
     * within the last throttled check would otherwise keep the extension bound until the bridge
     * closes the whole stream or the hold reaches its time limit.
     */
    private fun releaseIfComplete() {
        val lease = producerLease ?: return
        if (!seekable || !growing || declaredLengthBytes <= 0L || lease.isReleased) return
        val stream = inputStream ?: return
        val size = runCatching { stream.channel.size() }.getOrDefault(-1L)
        if (size >= declaredLengthBytes) lease.release()
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        if (!seekable && pipe != null) {
            // The pipe stays open for a later open further on; its owner closes it.
            if (opened) {
                opened = false
                transferEnded()
            }
            return
        }
        releaseIfComplete()
        try {
            inputStream?.close()
        } catch (io: IOException) {
            throw DataSourceException(io, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        } finally {
            inputStream = null
            try {
                openFd?.close()
            } catch (_: IOException) {
            } finally {
                openFd = null
            }
            if (!seekable && closeFdOnClose) {
                try {
                    parcelFileDescriptor.close()
                } catch (_: IOException) {
                }
            }
            // A pipe cannot be read again after it is closed, so the producer is no longer needed.
            if (!seekable) producerLease?.release()
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun closeQuietly() {
        try {
            inputStream?.close()
        } catch (_: IOException) {
        } finally {
            inputStream = null
        }
        try {
            openFd?.close()
        } catch (_: IOException) {
        } finally {
            openFd = null
        }
        if (!seekable && closeFdOnClose) {
            try {
                parcelFileDescriptor.close()
            } catch (_: IOException) {
            }
        }
        if (!seekable) producerLease?.release()
    }

    private companion object {
        const val DEFAULT_STALL_TIMEOUT_MS: Long = 15_000L
        const val GROWTH_POLL_MS: Long = 15L

        /** The wait for more of a file once [QUICK_BYTES] were read; the player holds seconds of sound by then. */
        const val SETTLED_POLL_MS: Long = 100L

        /** More than the player needs to begin: over three seconds of 24-bit FLAC at 192 kHz. */
        const val QUICK_BYTES: Long = 2L * 1024L * 1024L
        const val COMPLETION_CHECK_MS: Long = 1_000L
    }
}

/**
 * Media3 [DataSource.Factory] creating [ParcelFileDescriptorDataSource] instances for a resolved
 * plugin `ParcelFileDescriptor` stream.
 */
@OptIn(UnstableApi::class)
class ParcelFileDescriptorDataSourceFactory(
    private val parcelFileDescriptor: ParcelFileDescriptor,
    private val seekable: Boolean,
    private val declaredLengthBytes: Long = C.LENGTH_UNSET.toLong(),
    private val closeFdOnClose: Boolean = true,
    private val growing: Boolean = false,
    private val producerLease: ProducerLease? = null,
) : DataSource.Factory {

    /** One reading position for the pipe, shared by every source this factory makes. */
    private val pipe: PipeCursor? = if (seekable) null else PipeCursor(parcelFileDescriptor)

    override fun createDataSource(): DataSource = ParcelFileDescriptorDataSource(
        parcelFileDescriptor = parcelFileDescriptor,
        seekable = seekable,
        declaredLengthBytes = declaredLengthBytes,
        closeFdOnClose = closeFdOnClose,
        growing = growing,
        producerLease = producerLease,
        pipe = pipe,
    )
}
