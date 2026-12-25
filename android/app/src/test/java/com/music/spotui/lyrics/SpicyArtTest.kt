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

package com.music.spotui.lyrics

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Checks how covers are read from disk, from the network and from song files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpicyArtTest {
    private val app = RuntimeEnvironment.getApplication()
    private val cover = ByteArrayOutputStream().also { output ->
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)
    }.toByteArray()
    private val downloads = AtomicInteger()
    private val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    private val address = "http://127.0.0.1:${server.localPort}/cover"

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use {
                        val request = it.getInputStream().bufferedReader()
                        while (request.readLine().isNotEmpty()) Unit
                        downloads.incrementAndGet()
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${cover.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        it.getOutputStream().write(cover)
                    }
                }
            }
        }
    }

    private val stored: File by lazy { fileOf(address) }

    /** The file that the cover of [address] is stored in. */
    private fun fileOf(address: String): File {
        val name = SpicyArt::class.java.getDeclaredMethod("fileName", String::class.java).apply { isAccessible = true }
        return File(File(app.cacheDir, "spicy-art-v2").apply { mkdirs() }, name.invoke(null, address) as String)
    }

    /** Loads the cover on this thread, as the worker does after a request. */
    private fun load(address: String = this.address): SpicyArt.Entry? {
        SpicyArt::class.java.getDeclaredMethod("load", String::class.java).apply { isAccessible = true }.invoke(null, address)
        return SpicyArt.cached(address)
    }

    @Before
    fun setUp() {
        SpicyArt.attach(app)
        SpicyArt.trim()
    }

    @After
    fun tearDown() {
        server.close()
        SpicyArt.trim()
    }

    @Test
    fun aStoredCoverIsNotDownloadedAgain() {
        stored.writeBytes(cover)
        assertArrayEquals(cover, load()?.bytes())
        assertEquals(0, downloads.get())
    }

    @Test
    fun aDamagedFileIsReplaced() {
        listOf(ByteArray(0), "not a picture".toByteArray()).forEach { damaged ->
            SpicyArt.trim()
            stored.writeBytes(damaged)
            assertNotNull("The cover loads although the stored file is damaged", load())
            assertArrayEquals(load()?.bytes(), stored.readBytes())
        }
        assertEquals(2, downloads.get())
    }

    /** A song file has its cover from Android, at an address that is not a web address. */
    @Test
    fun theCoverOfASongFileIsReadAndNotStored() {
        val address = "content://media/external/audio/albumart/7"
        shadowOf(app.contentResolver).registerInputStreamSupplier(Uri.parse(address)) { ByteArrayInputStream(cover) }
        assertNotNull("The lyrics have no cover", load(address))
        assertFalse("The cover is stored a second time", fileOf(address).exists())
    }
}
