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

import com.music.spotui.update.ShownError
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], application = android.app.Application::class)
class PairByCodeTest {

    /** A router's page at the typed address is no TV; reading it as one ended the app. */
    @Test
    fun aPageAtTheTypedAddressIsNotATv() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    server.accept().use { client ->
                        client.getInputStream().read(ByteArray(4096))
                        val page = "<html>Router</html>"
                        client.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: ${page.length}\r\n\r\n$page".toByteArray(),
                        )
                        client.getOutputStream().flush()
                    }
                }
            }
            val result = runBlocking {
                PhoneCompanionServer.pairByCode(
                    RuntimeEnvironment.getApplication(), "123456",
                    manualHost = "127.0.0.1", manualPort = server.localPort,
                )
            }
            val error = result.exceptionOrNull()
            assertTrue("$error", error is ShownError)
            assertEquals("Couldn't reach 127.0.0.1", error!!.message)
        }
    }
}
