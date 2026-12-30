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

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Lightweight socket-based HTTP/1.1 client and server primitives for local-network Spotishit
 * Mobile ↔ TV communication.
 *
 * Operates over raw TCP sockets rather than `HttpURLConnection` so private LAN transfers and
 * Media3 Range streams do not require relaxing the application's HTTPS-only network security
 * configuration for internet domains. Sensitive payloads are encrypted with AES-256-GCM at the
 * application layer and requests are authenticated with HMAC-SHA256 headers.
 */
object TvLanHttp {

    const val HEADER_PAIR_ID = "X-Spotishit-Pair-Id"
    const val HEADER_TIMESTAMP = "X-Spotishit-Ts"
    const val HEADER_AUTH = "X-Spotishit-Auth"
    const val HEADER_QUALITY = "X-Spotishit-Quality"
    const val HEADER_MIME = "X-Spotishit-Mime"

    /**
     * Joins label parts with " · ", each part possibly holding several " · " separated items,
     * and drops repeated items (a source name that its quality line repeats, for example).
     */
    fun joinLabel(parts: List<String>): String =
        parts.flatMap { it.split(" · ") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(java.util.Locale.ROOT) }
            .joinToString(" · ")

    /** Takes the place of the method in the signature of [timeHeaders]. */
    private const val TIME_ANSWER = "TIME"
    private const val MAX_HEADER_BYTES = 32 * 1024
    private const val MAX_BODY_BYTES = 24 * 1024 * 1024
    private val usedSignedTimes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    data class Request(
        val method: String,
        val pathAndQuery: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
    }

    data class Response(
        val statusCode: Int,
        val reason: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
        val isSuccessful: Boolean get() = statusCode in 200..299
    }

    /** Reads one HTTP/1.1 request from [input], or returns null on clean EOF. */
    @Throws(IOException::class)
    fun readRequest(input: InputStream, maxBodyBytes: Int = MAX_BODY_BYTES): Request? {
        val headerBlock = readHeaderBlock(input) ?: return null
        val lines = headerBlock.split("\r\n")
        if (lines.isEmpty()) return null
        val parts = lines[0].split(' ')
        if (parts.size < 2) throw IOException("Malformed request line")
        val method = parts[0].trim().uppercase(Locale.ROOT)
        val pathAndQuery = parts[1].trim()
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                line.substring(colon + 1).trim()
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        if (contentLength > maxBodyBytes) throw IOException("Request body too large ($contentLength)")
        val body = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
        val qIdx = pathAndQuery.indexOf('?')
        val path = if (qIdx >= 0) pathAndQuery.substring(0, qIdx) else pathAndQuery
        val query = if (qIdx >= 0) parseQuery(pathAndQuery.substring(qIdx + 1)) else emptyMap()
        return Request(method, pathAndQuery, path, query, headers, body)
    }

    /** Writes a complete fixed-length HTTP/1.1 response. */
    @Throws(IOException::class)
    fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        reason: String = defaultReason(statusCode),
        contentType: String = "application/octet-stream",
        body: ByteArray = ByteArray(0),
        extraHeaders: Map<String, String> = emptyMap(),
        headOnly: Boolean = false,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
        if (!headOnly && body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    /** Writes [file] with HTTP byte-range support (`206 Partial Content` for a valid `Range`). */
    fun writeFileResponse(
        output: OutputStream,
        file: File,
        contentType: String,
        rangeHeader: String?,
        headOnly: Boolean,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        if (!file.isFile || file.length() <= 0L) {
            writeResponse(output, 404, "Not Found", "text/plain", "Track file missing".toByteArray(), headOnly = headOnly)
            return
        }
        writeRangedResponse(output, file.length(), contentType, rangeHeader, headOnly, extraHeaders) { start, length, sink ->
            file.inputStream().use { copyRange(it, start, length, sink) }
        }
    }

    /** Copies [length] bytes of [input] from byte [start] on to [sink], or what is there when it ends earlier. */
    fun copyRange(input: InputStream, start: Long, length: Long, sink: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var ahead = start
        while (ahead > 0L) {
            val skipped = input.skip(ahead)
            // A stream may skip nothing although more follows; reading a byte tells.
            if (skipped <= 0L && input.read() < 0) return
            ahead -= skipped.coerceAtLeast(1L)
        }
        var remaining = length
        while (remaining > 0L) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) return
            sink.write(buffer, 0, read)
            remaining -= read
        }
    }

    /**
     * Writes a resource of [total] bytes with HTTP byte-range support. [copy] writes `length`
     * bytes starting at `start` to the given stream; it is not called for HEAD requests.
     */
    fun writeRangedResponse(
        output: OutputStream,
        total: Long,
        contentType: String,
        rangeHeader: String?,
        headOnly: Boolean,
        extraHeaders: Map<String, String> = emptyMap(),
        copy: (start: Long, length: Long, sink: OutputStream) -> Unit,
    ) {
        if (total <= 0L) {
            writeResponse(output, 404, "Not Found", "text/plain", "Track file missing".toByteArray(), headOnly = headOnly)
            return
        }
        val parsedRange = parseByteRange(rangeHeader, total)
        if (rangeHeader != null && parsedRange == null) {
            writeResponse(
                output = output,
                statusCode = 416,
                reason = "Range Not Satisfiable",
                contentType = "text/plain",
                extraHeaders = mapOf("Content-Range" to "bytes */$total"),
                headOnly = headOnly,
            )
            return
        }
        val start = parsedRange?.first ?: 0L
        val end = parsedRange?.second ?: (total - 1L)
        val length = (end - start + 1L).coerceAtLeast(0L)
        val statusCode = if (parsedRange != null) 206 else 200
        val reason = if (parsedRange != null) "Partial Content" else "OK"

        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        if (parsedRange != null) {
            sb.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
        }
        sb.append("Connection: close\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
        output.flush()
        if (headOnly || length == 0L) return
        copy(start, length, output)
        output.flush()
    }

    /** Executes one fixed-body HTTP/1.1 request over a direct TCP socket. */
    @Throws(IOException::class)
    fun execute(
        host: String,
        port: Int,
        method: String,
        pathAndQuery: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
        connectTimeoutMs: Int = 2_500,
        readTimeoutMs: Int = 12_000,
    ): Response {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            val out = BufferedOutputStream(socket.getOutputStream())
            val sb = StringBuilder()
            sb.append(method.uppercase(Locale.ROOT)).append(' ').append(pathAndQuery).append(" HTTP/1.1\r\n")
            sb.append("Host: ").append(host).append(':').append(port).append("\r\n")
            sb.append("Connection: close\r\n")
            if (body.isNotEmpty() || method.equals("POST", ignoreCase = true)) {
                sb.append("Content-Length: ").append(body.size).append("\r\n")
            }
            for ((k, v) in headers) {
                sb.append(k).append(": ").append(v).append("\r\n")
            }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
            if (body.isNotEmpty()) out.write(body)
            out.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val headerBlock = readHeaderBlock(input) ?: throw IOException("Empty HTTP response")
            val lines = headerBlock.split("\r\n")
            val statusParts = lines[0].split(' ', limit = 3)
            val code = statusParts.getOrNull(1)?.toIntOrNull() ?: throw IOException("Malformed status line")
            val reason = statusParts.getOrNull(2).orEmpty()
            val respHeaders = LinkedHashMap<String, String>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                respHeaders[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                    line.substring(colon + 1).trim()
            }
            val respBody = if (method.equals("HEAD", ignoreCase = true)) {
                ByteArray(0)
            } else {
                val len = respHeaders["content-length"]?.toIntOrNull()
                if (len != null && len >= 0) {
                    if (len > MAX_BODY_BYTES) throw IOException("Response body too large ($len)")
                    readExact(input, len)
                } else {
                    readAllBounded(input, MAX_BODY_BYTES)
                }
            }
            return Response(code, reason, respHeaders, respBody)
        }
    }

    /**
     * Difference between the paired peer's clock and this device's clock, in milliseconds. Set on
     * the TV from each sync snapshot; signatures are stamped in the peer's time so that a TV with
     * a wrong clock is still accepted by the phone.
     */
    @Volatile
    var peerClockOffsetMs: Long = 0L
        private set

    /** Stores the peer clock offset in memory and in the TV sync preferences. */
    fun setPeerClockOffset(context: android.content.Context, offsetMs: Long) {
        // Offsets below a second are transfer time rather than clock difference.
        val value = if (kotlin.math.abs(offsetMs) < 1_000L) 0L else offsetMs
        peerClockOffsetMs = value
        context.getSharedPreferences("spotishit_tv_clock", android.content.Context.MODE_PRIVATE)
            .edit().putLong("peer_offset_ms", value).apply()
    }

    /** Restores the stored peer clock offset at start-up. */
    fun restorePeerClockOffset(context: android.content.Context) {
        peerClockOffsetMs = context.getSharedPreferences("spotishit_tv_clock", android.content.Context.MODE_PRIVATE)
            .getLong("peer_offset_ms", 0L)
    }

    /** Builds authenticated request headers signed with [pairKey]. */
    fun signedHeaders(
        pairId: String,
        pairKey: ByteArray,
        method: String,
        pathAndQuery: String,
        extra: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val ts = (System.currentTimeMillis() + peerClockOffsetMs) / 1000L
        val sig = TvSyncCrypto.signRequest(pairKey, method, pathAndQuery, ts)
        return buildMap {
            putAll(extra)
            put(HEADER_PAIR_ID, pairId)
            put(HEADER_TIMESTAMP, ts.toString())
            put(HEADER_AUTH, sig)
        }
    }

    /**
     * Sends a request of the TV to its paired [phone], at another [host] and [port] when the phone
     * was found there. A phone that refuses the time of the request answers with its own; the
     * request is then signed with that time and sent once more. This happens when the date of the
     * TV or of the phone was put right since the last sync.
     */
    @Throws(IOException::class)
    fun askPhone(
        phone: PairedPhone,
        pairKey: ByteArray,
        method: String,
        pathAndQuery: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        host: String = phone.phoneHost,
        port: Int = phone.phonePort,
        extra: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
    ): Response {
        fun ask() = execute(
            host, port, method, pathAndQuery, signedHeaders(phone.pairId, pairKey, method, pathAndQuery, extra),
            body, connectTimeoutMs, readTimeoutMs,
        )
        val answer = ask()
        val phoneSeconds = if (answer.statusCode == 403) signedTime(answer, pairKey, pathAndQuery) else null
        if (phoneSeconds == null) return answer
        peerClockOffsetMs = phoneSeconds * 1000L - System.currentTimeMillis()
        return ask()
    }

    /** The headers with which the phone names its time in the refusal of a request to [pathAndQuery]. */
    fun timeHeaders(pairKey: ByteArray, pathAndQuery: String): Map<String, String> {
        val seconds = System.currentTimeMillis() / 1000L
        return mapOf(
            HEADER_TIMESTAMP to seconds.toString(),
            HEADER_AUTH to TvSyncCrypto.signRequest(pairKey, TIME_ANSWER, pathAndQuery, seconds),
        )
    }

    private fun signedTime(answer: Response, pairKey: ByteArray, pathAndQuery: String): Long? {
        val seconds = answer.header(HEADER_TIMESTAMP)?.toLongOrNull() ?: return null
        val signature = answer.header(HEADER_AUTH) ?: return null
        val valid = seconds.takeIf {
            TvSyncCrypto.verifyRequest(pairKey, TIME_ANSWER, pathAndQuery, it, signature, nowSec = it)
        } ?: return null
        val key = "${pairKey.contentHashCode()}:$pathAndQuery:$valid"
        synchronized(usedSignedTimes) {
            if (usedSignedTimes.size > 256) usedSignedTimes.clear()
            if (!usedSignedTimes.add(key)) return null
        }
        return valid
    }

    /** Parses `bytes=start-end`, `bytes=start-`, or `bytes=-suffix` against [totalBytes]. */
    fun parseByteRange(rangeHeader: String?, totalBytes: Long): Pair<Long, Long>? {
        if (rangeHeader.isNullOrBlank() || totalBytes <= 0L) return null
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        return if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (totalBytes - suffix).coerceAtLeast(0L)
            start to (totalBytes - 1L)
        } else {
            val start = startPart.toLongOrNull() ?: return null
            if (start < 0L || start >= totalBytes) return null
            val end = if (endPart.isEmpty()) {
                totalBytes - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return null
                parsedEnd.coerceAtMost(totalBytes - 1L)
            }
            if (end < start) return null
            start to end
        }
    }

    internal fun readHeaderBlock(input: InputStream): String? {
        val buf = ByteArrayOutputStream(512)
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else throw IOException("Truncated HTTP headers")
            buf.write(b)
            if (buf.size() > MAX_HEADER_BYTES) throw IOException("HTTP headers exceeded limit")
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) {
                val bytes = buf.toByteArray()
                return String(bytes, 0, bytes.size - 4, StandardCharsets.ISO_8859_1)
            }
        }
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n < 0) throw IOException("Unexpected EOF after $offset/$length bytes")
            offset += n
        }
        return out
    }

    private fun readAllBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("HTTP body exceeded limit")
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }

    fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            val key = decodeUrlComponent(if (eq >= 0) pair.substring(0, eq) else pair)
            val value = if (eq >= 0) decodeUrlComponent(pair.substring(eq + 1)) else ""
            result[key] = value
        }
        return result
    }

    fun encodeUrlComponent(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun decodeUrlComponent(value: String): String =
        runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun defaultReason(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        416 -> "Range Not Satisfiable"
        429 -> "Too Many Requests"
        else -> "Error"
    }
}
