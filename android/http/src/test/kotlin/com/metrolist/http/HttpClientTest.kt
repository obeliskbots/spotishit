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

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What requests look like to a server, and what becomes of its answers. */
class HttpClientTest {
    private class Seen(val line: String, val headers: Map<String, List<String>>, val body: ByteArray) {
        fun header(name: String): String? = headers[name]?.single()
    }

    private val seen = ArrayList<Seen>()
    private var answer: (HttpExchange) -> Unit = { it.reply(200, "{}".toByteArray()) }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            synchronized(seen) {
                seen += Seen("${exchange.requestMethod} ${exchange.requestURI}", exchange.requestHeaders.toMap(), exchange.requestBody.readBytes())
            }
            answer(exchange)
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}/v1/"

    private fun HttpExchange.reply(status: Int, body: ByteArray) {
        sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        responseBody.use { it.write(body) }
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun `a relative address is added to the base and parameters are encoded`() = runBlocking {
        HttpClient(OkHttpClient(), base).get("me/top/tracks") {
            parameter("seeds", "a,b/c")
            parameter("limit", 5)
            parameter("none", null)
        }
        assertEquals("GET /v1/me/top/tracks?seeds=a%2Cb%2Fc&limit=5", seen.single().line)
        assertEquals(0, seen.single().body.size)
    }

    @Test
    fun `a complete address is sent as it is`() = runBlocking {
        HttpClient(OkHttpClient(), "https://unused.example/").get(base + "mix/spotify:track:abc?decorate=revision,length&from=0")
        assertEquals("GET /v1/mix/spotify:track:abc?decorate=revision,length&from=0", seen.single().line)
    }

    @Test
    fun `a request replaces the default headers it names`() = runBlocking {
        val client = HttpClient(OkHttpClient(), base) {
            header("User-Agent", "browser")
            header("Accept", "application/json")
        }
        client.get("a") { header("Accept", "text/plain") }
        client.get("b")
        assertEquals(listOf("text/plain", "application/json"), seen.map { it.header("Accept") })
        assertEquals(listOf("browser", "browser"), seen.map { it.header("User-agent") })
    }

    @Test
    fun `JSON and bytes are sent with their type`() = runBlocking {
        val client = HttpClient(OkHttpClient(), base)
        client.post("json") { setJson("{\"name\":\"Señorita\"}") }
        client.put("bytes") { setBody(byteArrayOf(1, 2), "application/protobuf".toMediaType()) }
        client.post("empty")
        assertEquals(listOf("POST /v1/json", "PUT /v1/bytes", "POST /v1/empty"), seen.map { it.line })
        assertEquals("application/json; charset=UTF-8", seen[0].header("Content-type"))
        assertEquals("{\"name\":\"Señorita\"}", String(seen[0].body))
        assertEquals("application/protobuf", seen[1].header("Content-type"))
        assertArrayEquals(byteArrayOf(1, 2), seen[1].body)
        assertNull(seen[2].header("Content-type"))
    }

    @Test
    fun `an error status is an answer`() = runBlocking {
        answer = {
            it.responseHeaders.add("Retry-After", "7")
            it.reply(429, "slow down".toByteArray())
        }
        val response = HttpClient(OkHttpClient(), base).get("busy")
        assertEquals(HttpStatusCode.TooManyRequests, response.status)
        assertEquals("7", response.headers["retry-after"])
        assertEquals("slow down", response.bodyAsText())
    }

    @Test
    fun `text is read in the character set of the answer`() = runBlocking {
        answer = {
            it.responseHeaders.add("Content-Type", "text/plain; charset=ISO-8859-1")
            it.reply(200, "Beyoncé".toByteArray(Charsets.ISO_8859_1))
        }
        assertEquals("Beyoncé", HttpClient(OkHttpClient(), base).get("latin").bodyAsText())
        answer = { it.reply(200, "Beyoncé".toByteArray()) }
        assertEquals("Beyoncé", HttpClient(OkHttpClient(), base).get("utf8").bodyAsText())
        answer = { it.reply(204, ByteArray(0)) }
        assertEquals("", HttpClient(OkHttpClient(), base).get("nothing").bodyAsText())
    }

    @Test
    fun `a request without an answer throws`() {
        val offline = OkHttpClient.Builder().addInterceptor { throw IOException("Offline mode") }.build()
        val failure = assertThrows(IOException::class.java) { runBlocking { HttpClient(offline, base).get("a") } }
        assertEquals("Offline mode", failure.message)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `cancelling the coroutine cancels the call`() = runBlocking {
        val arrived = CountDownLatch(1)
        val finish = CountDownLatch(1)
        answer = { arrived.countDown(); finish.await(10, TimeUnit.SECONDS); runCatching { it.reply(200, ByteArray(0)) } }
        val client = OkHttpClient()
        val request = async(Dispatchers.IO) { HttpClient(client, base).get("slow") }
        assertTrue(arrived.await(10, TimeUnit.SECONDS))
        val call = client.dispatcher.runningCalls().single()
        request.cancelAndJoin()
        assertTrue(call.isCanceled())
        finish.countDown()
    }
}
