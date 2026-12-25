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
package com.music.spotui.net

import android.app.Application
import com.bumptech.glide.Priority
import com.bumptech.glide.load.HttpException
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the image loader gets from its downloads, and how the server is asked for them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureDownloadsTest {
    /** The requests of each connection, in the order the connections were opened. */
    private val connections = CopyOnWriteArrayList<MutableList<String>>()
    private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use(::answer) } }
            }
        }
    }

    /** Answers the requests of one connection until the other side closes it. */
    private fun answer(socket: Socket) {
        val requests = CopyOnWriteArrayList<String>().also { connections += it }
        val input = socket.getInputStream().bufferedReader()
        while (true) {
            val request = generateSequence { input.readLine()?.ifEmpty { null } }.joinToString("\n")
            if (request.isEmpty()) break
            requests += request
            val status = if ("/missing" in request) "404 Not Found" else "200 OK"
            socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${PICTURE.size}\r\n\r\n".toByteArray() + PICTURE)
        }
    }

    private val pictures = PictureDownloads()

    private fun download(path: String): DataFetcher<InputStream> {
        val headers = LazyHeaders.Builder().addHeader("X-Name", "cover").build()
        val address = GlideUrl("http://127.0.0.1:${server.localPort}$path", headers)
        return pictures.buildLoadData(address, 64, 64, Options()).fetcher
    }

    /** The bytes that [this] download brings, or the error it ends with. */
    private fun DataFetcher<InputStream>.result(): Result<ByteArray> {
        var result: Result<ByteArray>? = null
        loadData(Priority.NORMAL, object : DataFetcher.DataCallback<InputStream> {
            override fun onDataReady(data: InputStream?) {
                result = Result.success(data!!.readBytes())
            }

            override fun onLoadFailed(e: Exception) {
                result = Result.failure(e)
            }
        })
        cleanup()
        return result!!
    }

    @After
    fun stop() = server.close()

    @Test
    fun picturesOfOneServerArriveOverOneConnection() {
        repeat(3) { assertArrayEquals(PICTURE, download("/cover$it").result().getOrThrow()) }
        assertEquals(1, connections.size)
        assertEquals(3, connections.single().count { "X-Name: cover" in it })
    }

    @Test
    fun aPictureThatIsNotThereNamesTheStatus() {
        val error = download("/missing").result().exceptionOrNull()
        assertEquals(404, (error as HttpException).statusCode)
    }

    @Test
    fun aCancelledDownloadIsNotSent() {
        val error = download("/cover").apply { cancel() }.result().exceptionOrNull()
        assertTrue("$error", error is IOException)
        assertTrue(connections.isEmpty())
    }

    @Test
    fun anAddressThatCannotBeReadFails() {
        val fetcher = pictures.buildLoadData(GlideUrl("no address"), 64, 64, Options()).fetcher
        assertTrue(fetcher.result().isFailure)
    }

    private companion object {
        val PICTURE = ByteArray(5_000) { it.toByte() }
    }
}
