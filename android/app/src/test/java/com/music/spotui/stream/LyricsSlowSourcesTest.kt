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

package com.music.spotui.stream

import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public lyrics sources over a slow connection: what is shown without waiting, and what is tried again. */
class LyricsSlowSourcesTest {
    private val http = LyricsProviders.http
    private val release = CountDownLatch(1)

    @After
    fun tearDown() {
        release.countDown()
        LyricsProviders.http = http
    }

    @Test
    fun lineTimingIsNotHeldBackForASourceThatDoesNotAnswer() {
        val id = track("1010101010101010101010")
        LyricsProviders.http = LyricsProviders.Http { url ->
            if ("amll" in url) return@Http LINE
            release.await(20, TimeUnit.SECONDS)
            throw IOException("slow")
        }
        val asked = System.nanoTime()
        val found = LyricsProviders.fetch(id, "Song", "Artist", "Album", LENGTH_MS)
        val waited = (System.nanoTime() - asked) / 1_000_000L
        assertEquals("Line", found?.optString("mode"))
        assertTrue("waited $waited ms", waited < 4_000L)
    }

    @Test
    fun aSourceThatAnswersLaterStillCounts() {
        val id = track("2020202020202020202020")
        LyricsProviders.http = LyricsProviders.Http { url ->
            if ("amll" in url) return@Http LINE
            release.await(20, TimeUnit.SECONDS)
            if ("lrc.red/s/" in url) JSONObject().put("id", ISRC).put("duration", LENGTH_MS / 1000).put("source", WORDS).toString() else null
        }
        assertEquals("Line", LyricsProviders.fetch(id, "Song", "Artist", "Album", LENGTH_MS)?.optString("mode"))
        assertTrue(LyricsProviders.asking(id))
        release.countDown()
        assertEquals("Syllable", LyricsProviders.later(id, 5_000L)?.optString("mode"))
        val end = System.nanoTime() + 5_000_000_000L
        while (LyricsProviders.asking(id) && System.nanoTime() < end) Thread.sleep(5)
        assertFalse(LyricsProviders.asking(id))
        assertEquals("kept after the last answer", "Syllable", LyricsProviders.later(id, 0L)?.optString("mode"))
    }

    @Test
    fun sourcesThatCouldNotBeReachedAreAskedAgain() {
        val id = track("3030303030303030303030")
        LyricsProviders.http = LyricsProviders.Http { throw IOException("no connection") }
        assertNull(LyricsProviders.fetch(id, "Song", "Artist", "Album", LENGTH_MS))
        LyricsProviders.http = LyricsProviders.Http { url -> if ("amll" in url) LINE else null }
        assertEquals("Line", LyricsProviders.fetch(id, "Song", "Artist", "Album", LENGTH_MS)?.optString("mode"))
    }

    @Test
    fun aServerThatNeedsFiveSecondsIsWaitedFor() {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    server.accept().use { client ->
                        Thread.sleep(4_800L)
                        client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nslow".toByteArray())
                    }
                }
            }
            assertEquals("slow", LyricsProviders.get("http://127.0.0.1:${server.localPort}/"))
        }
    }

    /** Gives [id] a known ISRC and length, so no lookup asks the catalogue for them. */
    private fun track(id: String): String {
        @Suppress("UNCHECKED_CAST")
        val known = LyricsProviders::class.java.getDeclaredField("IDENTITY").apply { isAccessible = true }.get(null) as MutableMap<String, Array<String?>>
        known[id] = arrayOf(ISRC, LENGTH_MS.toString())
        return id
    }

    private companion object {
        const val ISRC = "USAAA0000001"
        const val LENGTH_MS = 10_000L
        const val LINE = "<tt><body><div><p begin=\"1.25s\" end=\"3s\">First line</p></div></body></tt>"
        const val WORDS = "<tt><body><div><p begin=\"1s\" end=\"3s\"><span begin=\"1s\" end=\"1.25s\">First</span> line</p></div></body></tt>"
    }
}
