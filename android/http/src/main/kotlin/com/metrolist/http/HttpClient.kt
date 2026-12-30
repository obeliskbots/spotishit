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

package com.metrolist.http

import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Sends requests through [client] from coroutines.
 *
 * A request that gets an answer returns it, whatever its status; only a request without an answer
 * throws (an [IOException]). The answer is read completely before it is returned, and cancelling the
 * coroutine cancels the request.
 *
 * [defaults] prepares every request before the request's own settings, which replace a header of
 * the same name. Addresses without a scheme are taken relative to [baseUrl].
 */
class HttpClient(
    private val client: OkHttpClient,
    private val baseUrl: String = "",
    private val defaults: HttpRequestBuilder.() -> Unit = {},
) {
    suspend fun get(url: String, configure: HttpRequestBuilder.() -> Unit = {}): HttpResponse = send("GET", url, configure)

    suspend fun post(url: String, configure: HttpRequestBuilder.() -> Unit = {}): HttpResponse = send("POST", url, configure)

    suspend fun put(url: String, configure: HttpRequestBuilder.() -> Unit = {}): HttpResponse = send("PUT", url, configure)

    private suspend fun send(method: String, url: String, configure: HttpRequestBuilder.() -> Unit): HttpResponse {
        val address = if (url.startsWith("http://") || url.startsWith("https://")) url else baseUrl + url
        val request = HttpRequestBuilder(address).apply(defaults).apply(configure).build(method)
        return suspendCancellableCoroutine { waiting ->
            val call = client.newCall(request)
            waiting.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (waiting.isActive) waiting.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!waiting.isActive) {
                        response.close()
                        return
                    }
                    val result = runCatching {
                        response.use { HttpResponse(HttpStatusCode(it.code), it.headers, it.body?.bytes() ?: ByteArray(0)) }
                    }
                    if (waiting.isActive) waiting.resumeWith(result)
                }
            })
        }
    }
}

/** The address, headers and body of one request. */
class HttpRequestBuilder internal constructor(address: String) {
    private val url = address.toHttpUrl().newBuilder()
    private val request = Request.Builder()
    private var body: RequestBody? = null

    /** Sets the header [name], replacing an earlier value. */
    fun header(name: String, value: String) {
        request.header(name, value)
    }

    /** Adds [value] to the query of the address; a null value adds nothing. */
    fun parameter(name: String, value: Any?) {
        if (value != null) url.addQueryParameter(name, value.toString())
    }

    /** Sends [json], a complete JSON text. */
    fun setJson(json: String) = setBody(json.toByteArray(), JSON)

    /** Sends [bytes] as [type]. */
    fun setBody(bytes: ByteArray, type: MediaType) {
        body = bytes.toRequestBody(type)
    }

    internal fun build(method: String): Request =
        request.url(url.build()).method(method, body ?: if (method == "GET") null else RequestBody.EMPTY).build()

    private companion object {
        val JSON = "application/json; charset=UTF-8".toMediaType()
    }
}

/** An answer that was read completely. */
class HttpResponse internal constructor(
    val status: HttpStatusCode,
    val headers: Headers,
    private val body: ByteArray,
) {
    fun readRawBytes(): ByteArray = body

    /** The body as text, in the character set that the answer names or UTF-8. */
    fun bodyAsText(): String =
        body.toString(headers["Content-Type"]?.toMediaTypeOrNull()?.charset() ?: Charsets.UTF_8)
}

/** The status an answer came with. */
@JvmInline
value class HttpStatusCode(val value: Int) {
    companion object {
        val Unauthorized = HttpStatusCode(401)
        val NotFound = HttpStatusCode(404)
        val PreconditionFailed = HttpStatusCode(412)
        val TooManyRequests = HttpStatusCode(429)
    }
}
