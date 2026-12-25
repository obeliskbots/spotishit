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

import android.app.Application
import java.io.BufferedInputStream
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that a TV and a phone keep understanding each other when the date of one of them is put
 * right after they were paired, which a television without a clock of its own does after each start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LinkAfterClockChangeTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val key = TvSyncCrypto.randomBytes(32)
    private val years = TimeUnit.DAYS.toMillis(4 * 365)

    @After
    fun tidyUp() {
        TvLanHttp.setPeerClockOffset(app, 0L)
        PhoneCompanionServer.stop()
    }

    @Test
    fun thePhoneAnswersATvWhoseDateWasPutRight() {
        val pairKey = TvSyncCrypto.encodeBase64Url(key)
        TvSyncStore.upsertPairedTv(app, PairedTv("pair", "tv", "TV", "127.0.0.1", 1, pairKey, 0L))
        val phone = PairedPhone("pair", "phone", "Phone", "127.0.0.1", PhoneCompanionServer.ensureStarted(app), pairKey, 0L)
        fun ping(by: ByteArray = key) = TvLanHttp.askPhone(phone, by, "GET", "/v1/ping", 1_500, 5_000).statusCode
        assertEquals(200, ping())
        // The TV was four years behind when it was paired, and is right now.
        TvLanHttp.setPeerClockOffset(app, years)
        assertEquals(200, ping())
        assertEquals("the difference is known from then on", true, kotlin.math.abs(TvLanHttp.peerClockOffsetMs) < 5_000L)
        assertEquals("another device is still refused", 403, ping(by = TvSyncCrypto.randomBytes(32)))
    }

    @Test
    fun theTvAnswersThePhoneAfterItsDateWasPutRight() {
        var clock = System.currentTimeMillis() - years
        val server = ServerSocket(0)
        val television = thread {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val request = TvLanHttp.readRequest(BufferedInputStream(socket.getInputStream())) ?: return@use
                    val stamp = request.header(TvLanHttp.HEADER_TIMESTAMP)?.toLong() ?: 0L
                    val signature = request.header(TvLanHttp.HEADER_AUTH).orEmpty()
                    val known = TvSyncCrypto.verifyRequest(key, request.method, request.path, stamp, signature, clock / 1000L)
                    when {
                        request.path == "/v1/tv/time" -> TvLanHttp.writeResponse(socket.getOutputStream(), 200, body = """{"now":$clock}""".toByteArray())
                        else -> TvLanHttp.writeResponse(socket.getOutputStream(), if (known) 200 else 401, body = request.body)
                    }
                }
            }
        }
        try {
            val tv = PairedTv("pair-$clock", "tv", "TV", "127.0.0.1", server.localPort, TvSyncCrypto.encodeBase64Url(key), 0L)
            fun push() = runBlocking { TvRemoteClient.post(tv, "/v1/push-sync", 1_500, 5_000) { "songs".toByteArray() } }
            assertEquals(200, push().statusCode)
            clock = System.currentTimeMillis()
            val answer = push()
            assertEquals(200, answer.statusCode)
            assertEquals("songs", String(TvSyncCrypto.decryptAesGcm(key, answer.body)))
        } finally {
            server.close()
            television.join(2_000)
        }
    }
}
