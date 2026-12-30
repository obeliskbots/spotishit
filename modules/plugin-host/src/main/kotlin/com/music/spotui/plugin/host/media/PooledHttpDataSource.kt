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
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.HttpUtil
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response

/**
 * Reads HTTP ranges through [calls], the app's own HTTP client, with [headers] on every request.
 * A range that was read to its end leaves its connection open in the client's pool, so the next
 * range, and any other reader of the same server, starts without connecting again. Errors are
 * reported with the player's own HTTP exceptions.
 */
@OptIn(UnstableApi::class)
class PooledHttpDataSource(
    private val calls: Call.Factory,
    private val headers: Map<String, String>,
) : BaseDataSource(/* isNetwork = */ true) {

    private var spec: DataSpec? = null
    private var response: Response? = null
    private var stream: InputStream? = null
    private var remaining = 0L
    private var transferring = false

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        val answer = try {
            answerOf(calls.newCall(requestFor(dataSpec)))
        } catch (e: IOException) {
            throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_OPEN)
        }
        response = answer
        if (answer.code == RANGE_REFUSED && startsAtTheEnd(answer, dataSpec)) {
            // Nothing is left to read, which is the end of the file and no failure.
            remaining = 0L
            transferring = true
            transferStarted(dataSpec)
            return remaining
        }
        if (answer.code != 200 && answer.code != 206) {
            val beyondEnd = if (answer.code == RANGE_REFUSED) {
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            } else {
                null
            }
            val failure = InvalidResponseCodeException(
                answer.code, answer.message, beyondEnd, answer.headers.toMultimap(), dataSpec, ByteArray(0),
            )
            release()
            throw failure
        }
        val body = answer.body
        val input = body.byteStream()
        stream = input
        try {
            // A server that ignores the range sends the file from its start.
            if (answer.code == 200 && dataSpec.position > 0L) skip(input, dataSpec.position)
        } catch (e: IOException) {
            release()
            throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_OPEN)
        }
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            body.contentLength() < 0L -> C.LENGTH_UNSET.toLong()
            answer.code == 200 -> body.contentLength() - dataSpec.position
            else -> body.contentLength()
        }
        transferring = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val input = stream ?: return C.RESULT_END_OF_INPUT
        val wanted = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        if (wanted == 0) return C.RESULT_END_OF_INPUT
        val read = try {
            input.read(buffer, offset, wanted)
        } catch (e: IOException) {
            throw HttpDataSourceException.createForIOException(e, requireNotNull(spec), HttpDataSourceException.TYPE_READ)
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = response?.request?.url?.let { Uri.parse(it.toString()) } ?: spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = response?.headers?.toMultimap().orEmpty()

    override fun close() {
        release()
        if (transferring) {
            transferring = false
            transferEnded()
        }
        spec = null
    }

    private fun release() {
        runCatching { response?.close() }
        response = null
        stream = null
    }

    private fun requestFor(dataSpec: DataSpec): Request = Request.Builder().url(dataSpec.uri.toString()).apply {
        headers.forEach { (name, value) -> header(name, value) }
        dataSpec.httpRequestHeaders.forEach { (name, value) -> header(name, value) }
        // The bytes are counted against the range, so the server must not compress them.
        header("Accept-Encoding", "identity")
        if (dataSpec.position > 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else (dataSpec.position + dataSpec.length - 1).toString()
            header("Range", "bytes=${dataSpec.position}-$end")
        }
    }.build()

    /** Waits for the answer to [call]; the player interrupts its loading thread to stop a load, which cancels the call. */
    /** Whether [answer] refused the range of [dataSpec] only because it begins where the file ends. */
    private fun startsAtTheEnd(answer: Response, dataSpec: DataSpec): Boolean =
        HttpUtil.getDocumentSize(answer.header("Content-Range")) == dataSpec.position

    private fun answerOf(call: Call): Response {
        val answer = CompletableFuture<Response>()
        call.enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                if (!answer.complete(response)) response.close()
            }

            override fun onFailure(call: Call, e: IOException) {
                answer.completeExceptionally(e)
            }
        })
        return try {
            answer.get()
        } catch (e: InterruptedException) {
            call.cancel()
            // An answer that arrived in the meantime is closed here, a later one by the callback.
            if (!answer.cancel(false)) runCatching { answer.get().close() }
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause)
        }
    }

    private fun skip(input: InputStream, count: Long) {
        val scratch = ByteArray(8 * 1024)
        var left = count
        while (left > 0L) {
            val read = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (read <= 0) {
                throw HttpDataSourceException(
                    requireNotNull(spec), PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSourceException.TYPE_OPEN,
                )
            }
            left -= read
        }
    }

    /** Creates sources that share [calls] and send [headers]. */
    class Factory(private val calls: Call.Factory, private val headers: Map<String, String>) : DataSource.Factory {
        override fun createDataSource(): DataSource = PooledHttpDataSource(calls, headers)
    }

    private companion object {
        /** The status of a range that lies outside the file. */
        const val RANGE_REFUSED = 416
    }
}
