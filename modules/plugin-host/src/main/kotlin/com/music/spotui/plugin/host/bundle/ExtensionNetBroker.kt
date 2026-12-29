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

import android.os.ParcelFileDescriptor
import android.util.Log
import com.music.spotui.plugin.api.v1.ExtensionNetResponse
import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.api.v1.IExtensionNet
import com.music.spotui.plugin.host.debug.ExtensionDebug
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Host-side [IExtensionNet] implementation that executes HTTPS requests for a sandboxed
 * extension after checking [SitePolicy] and [LocalNetworkAccess] on both the initial URL and every
 * redirect target.
 */
class ExtensionNetBroker(
    private val extensionId: String,
    private val allowedSites: List<String>,
    /** API 1.6: hosts the listener added for this extension ([ListenerSites]), read per request. */
    private val listenerSites: () -> List<String> = { emptyList() },
    /** Whether the extension may request a file from the given byte to its end now. */
    private val mayFetchRest: (from: Long) -> Boolean = { true },
    /** Whether the host is on the local network while extensions may not reach that ([LocalNetworkAccess.refuses]). */
    private val refusesLocal: (host: String) -> Boolean = { false },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val transport: Transport = ExtensionTransport(connectTimeoutMs, readTimeoutMs),
    private val onSiteDenied: (extensionId: String, url: String, reason: String) -> Unit = { id, url, reason ->
        runCatching { Log.w(TAG, "Refused request from $id to '$url': $reason") }
    },
) : IExtensionNet.Stub() {

    /** The manifest's sites and the hosts the listener added. */
    private fun sites(): List<String> {
        val added = runCatching { listenerSites() }.getOrDefault(emptyList())
        return if (added.isEmpty()) allowedSites else allowedSites + added
    }

    /** True when [host] may not be asked because of the local network rule. Servers the listener added always may. */
    private fun refused(url: String, host: String): Boolean {
        val added = runCatching { listenerSites() }.getOrDefault(emptyList())
        return SitePolicy.evaluate(url, added) !is SitePolicy.Decision.Allowed && refusesLocal(host)
    }

    /** Low-level single-hop HTTP execution hook, overridable for JVM unit tests. */
    fun interface Transport {
        @Throws(IOException::class)
        fun executeHop(
            method: String,
            url: String,
            headers: List<HeaderEntry>,
            bodyBytes: ByteArray?,
        ): HopResponse
    }

    data class HopResponse(
        val statusCode: Int,
        val statusMessage: String,
        val headers: List<HeaderEntry>,
        val bodyStream: InputStream?,
        val closeHandle: () -> Unit = {},
    )

    override fun request(
        method: String?,
        url: String?,
        headers: MutableList<HeaderEntry>?,
        bodyFd: ParcelFileDescriptor?,
    ): ExtensionNetResponse {
        val from = restStart(method, headers)
        if (from != null && !mayFetchRest(from)) {
            runCatching { bodyFd?.close() }
            return ExtensionNetResponse(statusCode = 0, errorMessage = "Only the opening is needed for now")
        }
        val started = System.currentTimeMillis()
        val response = try {
            performRequest(method, url, headers, bodyFd)
        } catch (error: Exception) {
            // An error must not leave the Binder stub: it would crash the host process.
            ExtensionNetResponse(statusCode = 0, errorMessage = error.message ?: error.javaClass.simpleName)
        }
        recordRequest(method, url, response, response.errorMessage, started)
        return response
    }

    /** The first byte of a GET request for the rest of a file ("Range: bytes=N-"), or null for any other request. */
    private fun restStart(method: String?, headers: List<HeaderEntry>?): Long? {
        if (!method.isNullOrBlank() && !method.trim().equals("GET", ignoreCase = true)) return null
        val range = headers?.firstOrNull { it.name.trim().equals("Range", ignoreCase = true) }?.value?.trim() ?: return null
        if (!range.startsWith("bytes=", ignoreCase = true) || !range.endsWith("-")) return null
        return range.substring("bytes=".length, range.length - 1).trim().toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * Adds the request to the extension's debug journal: method, address without query values,
     * status, final address after redirects, the announced length and the time taken. Headers
     * and bodies are not recorded.
     */
    private fun recordRequest(
        method: String?,
        url: String?,
        response: ExtensionNetResponse?,
        error: String?,
        startedMs: Long,
    ) {
        runCatching {
            val elapsed = System.currentTimeMillis() - startedMs
            val verb = method?.trim()?.uppercase(Locale.ROOT).orEmpty().ifEmpty { "GET" }
            val address = ExtensionDebug.describeUrl(url.orEmpty())
            val status = response?.statusCode ?: 0
            val message = buildString {
                append(verb).append(' ').append(address).append(" -> ")
                if (status > 0) append(status) else append("no response")
                if (!error.isNullOrBlank()) append(" (").append(error).append(')')
                val finalUrl = response?.finalUrl.orEmpty()
                if (finalUrl.isNotBlank() && finalUrl != url) {
                    append(" via ").append(ExtensionDebug.describeUrl(finalUrl))
                }
                response?.headers?.firstOrNull { it.name.equals("Content-Length", ignoreCase = true) }
                    ?.value?.toLongOrNull()?.let { append(", ").append(it).append(" bytes") }
            }
            val level = when {
                status == 0 -> ExtensionDebug.Level.ERROR
                status >= 400 -> ExtensionDebug.Level.WARN
                else -> ExtensionDebug.Level.DEBUG
            }
            ExtensionDebug.record(extensionId, ExtensionDebug.Kind.NETWORK, level, message, elapsed)
        }
    }

    private fun performRequest(
        method: String?,
        url: String?,
        headers: MutableList<HeaderEntry>?,
        bodyFd: ParcelFileDescriptor?,
    ): ExtensionNetResponse {
        val rawBody = readRequestBody(bodyFd)
        val cleanMethod = method?.trim()?.uppercase(Locale.ROOT).orEmpty().ifEmpty { "GET" }
        val initialUrl = url?.trim().orEmpty()
        var currentUrl = initialUrl
        var currentMethod = cleanMethod
        var currentHeaders: List<HeaderEntry> = headers.orEmpty()
        var currentBody = rawBody

        val initialDecision = SitePolicy.evaluate(currentUrl, sites())
        if (initialDecision is SitePolicy.Decision.Denied) {
            onSiteDenied(extensionId, currentUrl, initialDecision.reason)
            return ExtensionNetResponse(
                statusCode = 0,
                errorMessage = "Request blocked by site policy: ${initialDecision.reason}",
            )
        }
        var currentHost = (initialDecision as SitePolicy.Decision.Allowed).normalizedHost
        if (refused(currentUrl, currentHost)) {
            return ExtensionNetResponse(statusCode = 0, errorMessage = LocalNetworkAccess.REFUSED)
        }

        var openResponse: HopResponse? = null
        try {
            for (hop in 0..MAX_REDIRECTS) {
                val resp = transport.executeHop(currentMethod, currentUrl, currentHeaders, currentBody)
                openResponse = resp
                val location = resp.headers.firstOrNull {
                    it.name.equals("Location", ignoreCase = true)
                }?.value?.trim()

                if (resp.statusCode in REDIRECT_CODES && !location.isNullOrEmpty() && hop < MAX_REDIRECTS) {
                    runCatching { resp.bodyStream?.close() }
                    runCatching { resp.closeHandle() }
                    openResponse = null
                    val resolved = resolveRedirect(currentUrl, location)
                    val redirectDecision = SitePolicy.evaluate(resolved, sites())
                    if (redirectDecision is SitePolicy.Decision.Denied) {
                        onSiteDenied(extensionId, resolved, redirectDecision.reason)
                        return ExtensionNetResponse(
                            statusCode = 0,
                            errorMessage = "Redirect blocked by site policy: ${redirectDecision.reason}",
                        )
                    }
                    val nextHost = (redirectDecision as SitePolicy.Decision.Allowed).normalizedHost
                    if (refused(resolved, nextHost)) {
                        return ExtensionNetResponse(statusCode = 0, errorMessage = LocalNetworkAccess.REFUSED)
                    }
                    if (nextHost != currentHost) {
                        currentHeaders = currentHeaders.filterNot {
                            it.name.equals("Authorization", ignoreCase = true) ||
                                it.name.equals("Cookie", ignoreCase = true)
                        }
                    }
                    if (resp.statusCode == 303 ||
                        ((resp.statusCode == 301 || resp.statusCode == 302) && currentMethod == "POST")
                    ) {
                        currentMethod = "GET"
                        currentBody = null
                    }
                    currentUrl = resolved
                    currentHost = nextHost
                    continue
                }

                val bodyPipe = resp.bodyStream?.let { stream ->
                    pipeResponseStream(stream, resp.closeHandle)
                } ?: run {
                    runCatching { resp.closeHandle() }
                    null
                }

                openResponse = null
                return ExtensionNetResponse(
                    statusCode = resp.statusCode,
                    statusMessage = resp.statusMessage,
                    headers = resp.headers,
                    finalUrl = currentUrl,
                    bodyFd = bodyPipe,
                )
            }
            return ExtensionNetResponse(statusCode = 0, errorMessage = "Too many redirects")
        } catch (err: Throwable) {
            // Close the response that was open when the failure happened.
            runCatching { openResponse?.bodyStream?.close() }
            runCatching { openResponse?.closeHandle() }
            return ExtensionNetResponse(
                statusCode = 0,
                errorMessage = err.message ?: err.javaClass.simpleName,
            )
        }
    }

    private fun readRequestBody(bodyFd: ParcelFileDescriptor?): ByteArray? {
        if (bodyFd == null) return null
        return ParcelFileDescriptor.AutoCloseInputStream(bodyFd).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (total + n > MAX_REQUEST_BODY_BYTES) {
                    throw IOException("Request body exceeded $MAX_REQUEST_BODY_BYTES bytes")
                }
                out.write(buf, 0, n)
                total += n
            }
            out.toByteArray()
        }
    }

    private fun pipeResponseStream(stream: InputStream, closeHandle: () -> Unit): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        try {
            pipeExecutor.execute {
            try {
                stream.use { input ->
                    val output = ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)
                    var closeOutput = true
                    try {
                        val buf = ByteArray(16 * 1024)
                        try {
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                            }
                            output.flush()
                        } catch (err: IOException) {
                            // Reported before the pipe is closed, or the extension reads a complete body.
                            closeOutput = false
                            runCatching { writeEnd.closeWithError(err.message ?: "Stream transfer error") }
                        }
                    } finally {
                        if (closeOutput) runCatching { output.close() }
                    }
                }
            } catch (err: IOException) {
                runCatching { writeEnd.closeWithError(err.message ?: "Stream transfer error") }
            } finally {
                runCatching { closeHandle() }
            }
            }
        } catch (err: Throwable) {
            runCatching { stream.close() }
            runCatching { writeEnd.close() }
            runCatching { readEnd.close() }
            runCatching { closeHandle() }
            throw err
        }
        return readEnd
    }

    private fun resolveRedirect(baseUrl: String, location: String): String = try {
        URI(baseUrl).resolve(location).toString()
    } catch (_: Exception) {
        location
    }

    companion object {
        const val TAG = "ExtensionNet"
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        private const val DEFAULT_READ_TIMEOUT_MS = 20_000
        private const val MAX_REDIRECTS = 5
        private const val MAX_REQUEST_BODY_BYTES = 16 * 1024 * 1024
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        private val threadIdx = AtomicInteger(0)
        private val pipeExecutor: ExecutorService = Executors.newCachedThreadPool { r ->
            Thread(r, "ExtNet-pipe-${threadIdx.incrementAndGet()}").apply { isDaemon = true }
        }
    }
}
