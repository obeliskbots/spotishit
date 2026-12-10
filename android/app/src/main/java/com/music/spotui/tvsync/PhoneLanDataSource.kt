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

package com.music.spotui.tvsync

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Media3 [DataSource] that streams a downloaded audio file directly from the paired Spotishit
 * Mobile phone over the local Wi-Fi network with full HTTP byte-range seeking and HMAC-SHA256
 * request authentication.
 */
@UnstableApi
class PhoneLanDataSource(
    private val stream: ConfirmedPhoneStream,
    private val connectTimeoutMs: Int = 2_000,
    private val readTimeoutMs: Int = 10_000,
) : BaseDataSource(/* isNetwork= */ true) {

    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)

        val sock = Socket()
        try {
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(stream.host, stream.port), connectTimeoutMs)
            sock.soTimeout = readTimeoutMs

            val extra = LinkedHashMap<String, String>()
            val pos = dataSpec.position
            val reqLen = dataSpec.length
            if (pos > 0L || reqLen != C.LENGTH_UNSET.toLong()) {
                val range = if (reqLen != C.LENGTH_UNSET.toLong()) {
                    "bytes=$pos-${pos + reqLen - 1L}"
                } else {
                    "bytes=$pos-"
                }
                extra["Range"] = range
            }
            val headers = TvLanHttp.signedHeaders(
                pairId = stream.pairId,
                pairKey = stream.pairKey,
                method = "GET",
                pathAndQuery = stream.pathAndQuery,
                extra = extra,
            )

            val out = BufferedOutputStream(sock.getOutputStream())
            val sb = StringBuilder()
            sb.append("GET ").append(stream.pathAndQuery).append(" HTTP/1.1\r\n")
            sb.append("Host: ").append(stream.host).append(':').append(stream.port).append("\r\n")
            sb.append("Connection: close\r\n")
            for ((k, v) in headers) {
                sb.append(k).append(": ").append(v).append("\r\n")
            }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
            out.flush()

            val bufferedIn = BufferedInputStream(sock.getInputStream(), 64 * 1024)
            val headerBlock = TvLanHttp.readHeaderBlock(bufferedIn)
                ?: throw IOException("Empty response from paired phone")
            val lines = headerBlock.split("\r\n")
            val statusParts = lines[0].split(' ', limit = 3)
            val statusCode = statusParts.getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed status line from paired phone")
            if (statusCode != 200 && statusCode != 206) {
                throw IOException("Paired phone refused track stream (HTTP $statusCode)")
            }

            val respHeaders = LinkedHashMap<String, String>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                respHeaders[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                    line.substring(colon + 1).trim()
            }

            // If server ignored Range and returned 200 for a non-zero offset, skip forward safely.
            if (statusCode == 200 && pos > 0L) {
                var toSkip = pos
                val skipBuf = ByteArray(8192)
                while (toSkip > 0L) {
                    val skipped = bufferedIn.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                    if (skipped < 0) throw IOException("EOF while seeking phone stream")
                    toSkip -= skipped
                }
            }

            val contentLength = respHeaders["content-length"]?.toLongOrNull()
            bytesRemaining = when {
                dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                contentLength != null -> if (statusCode == 200 && pos > 0L) (contentLength - pos).coerceAtLeast(0L) else contentLength
                stream.contentLength > 0L -> (stream.contentLength - pos).coerceAtLeast(0L)
                else -> C.LENGTH_UNSET.toLong()
            }

            socket = sock
            input = bufferedIn
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: IOException) {
            runCatching { sock.close() }
            throw e
        } catch (t: Throwable) {
            runCatching { sock.close() }
            throw IOException("Phone stream open failed: ${t.message}", t)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val streamIn = input ?: return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            minOf(length.toLong(), bytesRemaining).toInt()
        } else {
            length
        }
        val read = streamIn.read(buffer, offset, toRead)
        if (read == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= read
        }
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        try {
            input?.close()
        } finally {
            input = null
            try {
                socket?.close()
            } finally {
                socket = null
                if (opened) {
                    opened = false
                    transferEnded()
                }
            }
        }
    }

    /** Factory creating [PhoneLanDataSource] instances for one confirmed phone track stream. */
    class Factory(private val stream: ConfirmedPhoneStream) : DataSource.Factory {
        override fun createDataSource(): DataSource = PhoneLanDataSource(stream)
    }
}
