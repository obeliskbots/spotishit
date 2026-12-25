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

package com.metrolist.spotify

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** Notes when data arrives from the service, which tells a slow connection from one that is gone. */
internal object DataArrival {
    @Volatile
    private var lastAt = System.nanoTime()

    val interceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        lastAt = System.nanoTime()
        val body = response.body
        val noted = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long =
                super.read(sink, byteCount).also { if (it > 0) lastAt = System.nanoTime() }
        }
        response.newBuilder().body(noted.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }

    /**
     * The result of [work], or null when no data arrived for [quietMs] and it was given up. Requests
     * that run at the same time share the connection, so the data of any of them counts.
     */
    suspend fun <T> whileArriving(quietMs: Long, work: suspend () -> T): T? = coroutineScope {
        val result = async { work() }
        var since = System.nanoTime()
        while (true) {
            val leftMs = quietMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since)
            if (withTimeoutOrNull(leftMs) { result.join() } != null) return@coroutineScope result.await()
            if (lastAt - since <= 0) break
            since = lastAt
        }
        result.cancel()
        null
    }
}
