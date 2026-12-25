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

import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long an answer is waited for on a connection that is slow, and on one that is gone. */
class DataArrivalTest {
    private val server = ServerSocket(0)

    @After
    fun close() = server.close()

    /** Answers each request with [parts] bytes, one every 100 ms, and leaves the connection open. */
    private fun answerWith(parts: Int, of: Int) = thread(isDaemon = true) {
        try {
            while (true) {
                val call = server.accept()
                thread(isDaemon = true) {
                    val asked = call.getInputStream().bufferedReader()
                    while (!asked.readLine().isNullOrEmpty()) Unit
                    val out = call.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: $of\r\n\r\n".toByteArray())
                    repeat(parts) {
                        Thread.sleep(100)
                        out.write('a'.code)
                        out.flush()
                    }
                }
            }
        } catch (_: SocketException) {
            // The test is over.
        }
    }

    private fun ask(quietMs: Long): String? = runBlocking {
        Spotify.whileDataArrives(quietMs) { SpotifyRequests.client.get("http://127.0.0.1:${server.localPort}/").bodyAsText() }
    }

    @Test
    fun aSlowAnswerIsReadToItsEnd() {
        answerWith(parts = 15, of = 15)
        assertEquals("a".repeat(15), ask(quietMs = 600L))
    }

    @Test
    fun anAnswerThatStopsArrivingIsGivenUp() {
        answerWith(parts = 3, of = 15)
        val started = System.nanoTime()
        assertNull(ask(quietMs = 600L))
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("$waitedMs", waitedMs in 600L..5_000L)
    }
}
