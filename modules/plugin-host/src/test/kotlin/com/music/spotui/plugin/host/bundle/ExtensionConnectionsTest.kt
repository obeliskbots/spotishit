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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The requests of extensions share their connections, and leave as Android's own client sends them. */
class ExtensionConnectionsTest {
    private val transport = ExtensionTransport(connectTimeoutMs = 5_000, readTimeoutMs = 5_000)
    private val servers = ArrayList<Server>()

    @After
    fun reset() {
        ExtensionConnections.onRequestEnded = {}
        ExtensionConnections.closeIdle()
        servers.forEach(Server::close)
    }

    /** A server that keeps its connections, counts them and notes each request. */
    private inner class Server : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/file"
        val connections = AtomicInteger()
        val requests = CopyOnWriteArrayList<List<String>>()

        init {
            servers += this
            thread(isDaemon = true) {
                runCatching { while (true) socket.accept().also { connections.incrementAndGet() }.let { thread(isDaemon = true) { answer(it) } } }
            }
        }

        private fun answer(client: Socket) = runCatching {
            val input = client.getInputStream().bufferedReader(Charsets.UTF_8)
            while (true) {
                val head = generateSequence { input.readLine() }.takeWhile(String::isNotEmpty).toList().ifEmpty { return@runCatching }
                val length = head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                val body = String(CharArray(length) { input.read().toChar() })
                requests += head + body
                val content = if (head.first().startsWith("HEAD")) "" else "gone"
                client.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 4\r\n\r\n$content".toByteArray())
            }
        }

        override fun close() = socket.close()
    }

    private fun ask(url: String, method: String = "GET", headers: List<HeaderEntry> = emptyList(), body: ByteArray? = null): String {
        val answer = transport.executeHop(method, url, headers, body)
        assertEquals(404, answer.statusCode)
        return answer.bodyStream?.use { it.readBytes().decodeToString() }.orEmpty().also { answer.closeHandle() }
    }

    @Test
    fun theNextSongFindsTheConnectionsOfTheLastOne() {
        val ofOneSong = List(8) { Server() }
        repeat(3) { ofOneSong.forEach { assertEquals("gone", ask(it.url)) } }
        assertEquals(List(8) { 1 }, ofOneSong.map { it.connections.get() })

        ExtensionConnections.closeIdle()
        ask(ofOneSong[0].url)
        assertEquals("closed while nobody uses the app", 2, ofOneSong[0].connections.get())
    }

    @Test
    fun theEndOfEachRequestIsReported() {
        val ended = AtomicInteger()
        ExtensionConnections.onRequestEnded = { ended.incrementAndGet() }
        val server = Server()
        val answer = transport.executeHop("GET", server.url, emptyList(), null)
        assertEquals("its answer was not read yet", 0, ended.get())
        answer.bodyStream!!.use { it.readBytes() }
        answer.closeHandle()
        assertEquals(1, ended.get())
    }

    @Test
    fun aRequestLeavesAsTheExtensionWroteIt() {
        val server = Server()
        ask(server.url, "POST", listOf(HeaderEntry("X-Title", "Für Elise"), HeaderEntry("X-Two", "a"), HeaderEntry("X-Two", "b")), "a=1".toByteArray())
        ask(server.url, "POST", listOf(HeaderEntry("Content-Type", "text/plain"), HeaderEntry("User-Agent", "Own/1")), "text".toByteArray())
        ask(server.url, "HEAD")
        ask(server.url, "PROPFIND", listOf(HeaderEntry("Depth", "1")))

        val (form, text, head, folder) = server.requests
        assertEquals("POST /file HTTP/1.1", form.first())
        assertTrue(form.toString(), form.containsAll(listOf("X-Title: Für Elise", "X-Two: a", "X-Two: b", "Content-Type: application/x-www-form-urlencoded", "a=1")))
        assertTrue(text.toString(), text.containsAll(listOf("Content-Type: text/plain", "User-Agent: Own/1", "text")))
        assertEquals("HEAD /file HTTP/1.1", head.first())
        assertTrue(folder.toString(), "Depth: 1" in folder && folder.none { it.startsWith("Content-Type") })
    }

    @Test
    fun nothingButAHeaderFitsIntoAHeader() {
        val server = Server()
        assertThrows(IllegalArgumentException::class.java) { ask(server.url, headers = listOf(HeaderEntry("X-One", "a\r\nHost: other"))) }
        assertThrows(java.net.ProtocolException::class.java) { ask(server.url, "MKCOL") }
        assertEquals(0, server.connections.get())
    }
}
