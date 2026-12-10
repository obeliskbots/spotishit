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
 * Media3 [DataSource] reading audio bytes from a plugin-supplied [ParcelFileDescriptor].
 *
 * Supports both non-seekable stream pipes (`TRANSPORT_PIPE_FD`) and seekable file descriptors
 * (`TRANSPORT_SEEKABLE_FD`). Closing this data source closes the underlying [ParcelFileDescriptor]
 * unless [closeFdOnClose] is disabled.
 *
 * With [growing] set, the seekable file is still being written by the extension. Its final size is
 * [declaredLengthBytes]; a read past the bytes written so far waits until the file grows, and
 * fails after [stallTimeoutMs] without growth.
 */
@OptIn(UnstableApi::class)
class ParcelFileDescriptorDataSource(
    private val parcelFileDescriptor: ParcelFileDescriptor,
    private val seekable: Boolean,
    private val declaredLengthBytes: Long = C.LENGTH_UNSET.toLong(),
    private val closeFdOnClose: Boolean = true,
    private val growing: Boolean = false,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
) : BaseDataSource(/* isNetwork = */ false) {

    private var uri: Uri? = null
    private var openFd: ParcelFileDescriptor? = null
    private var inputStream: FileInputStream? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var readPosition: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)

        if (!seekable && dataSpec.position > 0L) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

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

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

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
            return C.RESULT_END_OF_INPUT
        }
        readPosition += bytesRead

        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead.toLong()
        }
        bytesTransferred(bytesRead)
        return bytesRead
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
            if (read > 0) return read
            val waiting = growing && declaredLengthBytes > 0L && readPosition < declaredLengthBytes
            if (!waiting) return if (read == 0) 0 else -1
            val size = runCatching { channel.size() }.getOrDefault(-1L)
            val now = System.nanoTime() / 1_000_000L
            if (size != lastSize) {
                lastSize = size
                lastGrowthMs = now
            } else if (now - lastGrowthMs >= stallTimeoutMs) {
                throw DataSourceException(
                    IOException("Progressive stream stopped growing at $size of $declaredLengthBytes bytes"),
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                )
            }
            try {
                Thread.sleep(GROWTH_POLL_MS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw java.io.InterruptedIOException("Progressive read interrupted")
            }
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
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
    }

    private companion object {
        const val DEFAULT_STALL_TIMEOUT_MS: Long = 15_000L
        const val GROWTH_POLL_MS: Long = 15L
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
) : DataSource.Factory {

    override fun createDataSource(): DataSource = ParcelFileDescriptorDataSource(
        parcelFileDescriptor = parcelFileDescriptor,
        seekable = seekable,
        declaredLengthBytes = declaredLengthBytes,
        closeFdOnClose = closeFdOnClose,
        growing = growing,
    )
}
