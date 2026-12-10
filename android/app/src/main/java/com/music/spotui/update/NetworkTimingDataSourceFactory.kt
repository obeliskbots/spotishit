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

package com.music.spotui.update

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/**
 * Wraps a Media3 [DataSource.Factory] to report HTTP time-to-first-byte and network timeouts to
 * [NetworkNotice] without touching local or file-descriptor sources.
 */
@OptIn(UnstableApi::class)
class NetworkTimingDataSourceFactory(
    private val delegate: DataSource.Factory,
    private val sourceLabel: String,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        TimingDataSource(delegate.createDataSource(), sourceLabel)

    private class TimingDataSource(
        private val upstream: DataSource,
        private val sourceLabel: String,
    ) : DataSource {
        private var trackTiming = false
        private var openAtMs = 0L
        private var firstByteReported = false

        override fun addTransferListener(transferListener: TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme
            trackTiming = scheme.equals("http", ignoreCase = true) ||
                scheme.equals("https", ignoreCase = true)
            openAtMs = if (trackTiming) SystemClock.elapsedRealtime() else 0L
            firstByteReported = false
            return try {
                upstream.open(dataSpec)
            } catch (error: IOException) {
                if (trackTiming && isTimeoutFailure(error)) {
                    NetworkNotice.recordTimeout(sourceLabel)
                }
                throw error
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = try {
                upstream.read(buffer, offset, length)
            } catch (error: IOException) {
                if (trackTiming && isTimeoutFailure(error)) {
                    NetworkNotice.recordTimeout(sourceLabel)
                }
                throw error
            }
            if (trackTiming && !firstByteReported && count > 0) {
                firstByteReported = true
                val elapsed = (SystemClock.elapsedRealtime() - openAtMs).coerceAtLeast(0L)
                if (elapsed >= NetworkQualityEngine.DEFAULT_SLOW_FIRST_BYTE_MS) {
                    NetworkNotice.recordSlowFirstBytes(sourceLabel, elapsed)
                } else if (elapsed < NetworkQualityEngine.DEFAULT_HEALTHY_TRANSFER_MS) {
                    NetworkNotice.recordHealthyTransfer(sourceLabel, elapsed)
                }
            }
            return count
        }

        override fun getUri(): Uri? = upstream.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            trackTiming = false
            upstream.close()
        }
    }

    companion object {
        fun isTimeoutFailure(error: Throwable?): Boolean {
            var current = error
            var depth = 0
            while (current != null && depth < 6) {
                // Only actual socket timeouts represent network stalls; generic
                // InterruptedIOException also fires when playback switches tracks or cancels.
                if (current is SocketTimeoutException) {
                    return true
                }
                if (current is HttpDataSource.HttpDataSourceException &&
                    current.cause is SocketTimeoutException
                ) {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }
    }
}
