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

package com.music.spotui.plugin.host.bundle

import com.music.spotui.plugin.api.v1.HeaderEntry
import java.net.ProtocolException
import java.util.concurrent.TimeUnit
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Sends the requests of extensions over [ExtensionConnections]. Redirects are not followed here;
 * [ExtensionNetBroker] checks the target of each one.
 *
 * A request leaves as Android's own HTTP client would send it: with the system's name for the app when
 * the extension gives no `User-Agent`, and with the content type of a form when a body has none.
 */
internal class ExtensionTransport(
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
) : ExtensionNetBroker.Transport {
    private val client by lazy {
        ExtensionConnections.client.newBuilder()
            .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()
    }

    override fun executeHop(
        method: String,
        url: String,
        headers: List<HeaderEntry>,
        bodyBytes: ByteArray?,
    ): ExtensionNetBroker.HopResponse {
        if (method !in STANDARD_METHODS && method !in WEBDAV_READ_METHODS) throw ProtocolException("Unknown method: $method")
        val request = Request.Builder().url(url).headers(sent(headers, method)).method(method, body(method, bodyBytes)).build()
        val response = client.newCall(request).execute()
        return ExtensionNetBroker.HopResponse(
            statusCode = response.code,
            statusMessage = response.message,
            headers = response.headers.map { (name, value) -> HeaderEntry(name, value) },
            bodyStream = if (method == "HEAD") null else response.body.byteStream(),
            closeHandle = response::close,
        )
    }

    private fun body(method: String, bytes: ByteArray?): RequestBody? =
        if (method in NO_BODY_METHODS) null else (bytes ?: ByteArray(0)).toRequestBody()

    private fun sent(given: List<HeaderEntry>, method: String): Headers {
        val headers = Headers.Builder()
        for (entry in given) {
            val name = entry.name.trim()
            if (name.isEmpty()) continue
            val value = entry.value.trim()
            // Letters outside ASCII are sent as UTF-8. A control character could end the header.
            require(value.none { it != '\t' && it.isISOControl() }) { "Unexpected character in the header $name" }
            headers.addUnsafeNonAscii(name, value)
        }
        if (headers["User-Agent"] == null) System.getProperty("http.agent")?.let { headers.add("User-Agent", it) }
        if (method in FORM_METHODS && headers["Content-Type"] == null) headers.add("Content-Type", "application/x-www-form-urlencoded")
        return headers.build()
    }

    private companion object {
        val NO_BODY_METHODS = setOf("GET", "HEAD")
        val FORM_METHODS = setOf("POST", "PUT", "PATCH")
        val STANDARD_METHODS = NO_BODY_METHODS + FORM_METHODS + setOf("DELETE", "OPTIONS", "TRACE")

        /** WebDAV methods that only read, for library extensions (API 1.6). */
        val WEBDAV_READ_METHODS = setOf("PROPFIND", "REPORT", "SEARCH")
    }
}
