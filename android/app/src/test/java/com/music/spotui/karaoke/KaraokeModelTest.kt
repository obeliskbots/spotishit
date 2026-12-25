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
package com.music.spotui.karaoke

import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Checks the download of the karaoke model and what becomes of a damaged file. */
class KaraokeModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val published = ByteArray(700_000) { (it * 31 + it / 251).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(published).joinToString("") { "%02x".format(it) }
    private val server = ServerSocket(0)
    private val asked = CopyOnWriteArrayList<String>()

    /** How many bytes of an answer are sent before the connection ends. */
    @Volatile private var sends = Int.MAX_VALUE

    /** Whether the server continues a file where a request asks for it. */
    @Volatile private var continues = true

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                client.use {
                    val input = it.getInputStream().bufferedReader()
                    val head = generateSequence { input.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
                    val range = head.firstOrNull { line -> line.startsWith("Range:") }?.substringAfter("Range: ").orEmpty()
                    asked += range
                    val from = if (continues && range.isNotEmpty()) range.removePrefix("bytes=").removeSuffix("-").toInt() else 0
                    val out = it.getOutputStream()
                    val status = if (from > 0) "206 Partial Content" else "200 OK"
                    out.write("HTTP/1.1 $status\r\nContent-Length: ${published.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(published, from, minOf(sends, published.size - from))
                    out.flush()
                }
            }
        }
    }

    @After
    fun close() = server.close()

    private fun fetch(target: File) =
        KaraokeModel.fetch("http://127.0.0.1:${server.localPort}/model", target, published.size.toLong(), hash) { _, _ -> }

    @Test
    fun aDownloadThatBrokeOffGoesOnWhereItStopped() {
        val target = File(folder.root, "karaoke/model.onnx")
        sends = 300_000
        assertThrows(IOException::class.java) { fetch(target) }
        assertFalse(target.exists())
        sends = Int.MAX_VALUE
        fetch(target)
        assertArrayEquals(published, target.readBytes())
        assertEquals(listOf("", "bytes=300000-"), asked)
        assertEquals(listOf("model.onnx"), target.parentFile!!.list()!!.toList())
    }

    @Test
    fun aServerThatStartsAgainSendsTheWholeFile() {
        val target = File(folder.root, "model.onnx")
        sends = 300_000
        assertThrows(IOException::class.java) { fetch(target) }
        sends = Int.MAX_VALUE
        continues = false
        fetch(target)
        assertArrayEquals(published, target.readBytes())
    }

    @Test
    fun otherBytesAreNotKept() {
        val target = File(folder.root, "model.onnx")
        File(folder.root, "model.onnx.part").writeBytes(ByteArray(1_000))
        assertThrows(IOException::class.java) { fetch(target) }
        assertTrue(folder.root.list()!!.isEmpty())
        fetch(target)
        assertArrayEquals(published, target.readBytes())
    }

    @Test
    fun onlyADamagedFileIsRemoved() {
        val target = File(folder.root, "model.onnx").apply { writeBytes(published) }
        KaraokeModel.removeDamaged(target, hash)
        assertTrue(target.exists())
        target.writeBytes(published.copyOf().apply { this[350_000] = (this[350_000] + 1).toByte() })
        KaraokeModel.removeDamaged(target, hash)
        assertFalse(target.exists())
    }
}
