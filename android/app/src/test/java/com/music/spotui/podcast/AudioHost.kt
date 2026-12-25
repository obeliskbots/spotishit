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

package com.music.spotui.podcast

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A small HTTP server for tests of episode downloads. It serves [file] at every path, answers
 * range requests, and can end a transfer early or answer with an error.
 */
internal class AudioHost(@Volatile var file: ByteArray) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    /** The requests so far: the path, and the Range header or an empty text. */
    val requests = CopyOnWriteArrayList<Pair<String, String>>()

    /** Bytes sent of the body before the connection closes, or -1 for all of them; used for one answer. */
    @Volatile var cutAfter = -1

    /** The status answered instead of the file, or 0. */
    @Volatile var error = 0

    @Volatile var contentType = "audio/mpeg"

    /** Milliseconds between two pieces of 8 KB. */
    @Volatile var slow = 0L

    /** Where [redirected] paths lead, or an empty text. */
    @Volatile var redirect = ""

    val address: String get() = "http://127.0.0.1:${socket.localPort}/episode.mp3"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { client.use { answer(it) } } }
            }
        }
    }

    private fun answer(client: java.net.Socket) {
        val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
        var range = ""
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        requests += path to range
        val out = client.getOutputStream()
        fun head(text: String) = out.write((text.trimIndent().replace("\n", "\r\n") + "\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
        if (redirect.isNotEmpty() && path != redirect) {
            head("HTTP/1.1 302 Found\nLocation: http://127.0.0.1:${socket.localPort}$redirect\nContent-Length: 0")
            return
        }
        if (error != 0) {
            head("HTTP/1.1 $error Error\nContent-Length: 0")
            return
        }
        val body = file
        val from = Regex("bytes=(\\d+)-").find(range)?.groupValues?.get(1)?.toInt()
        if (from != null && from >= body.size) {
            head("HTTP/1.1 416 Range\nContent-Range: bytes */${body.size}\nContent-Length: 0")
            return
        }
        val start = from ?: 0
        if (from == null) head("HTTP/1.1 200 OK\nContent-Type: $contentType\nContent-Length: ${body.size}")
        else head("HTTP/1.1 206 Partial\nContent-Type: $contentType\nContent-Range: bytes $start-${body.size - 1}/${body.size}\nContent-Length: ${body.size - start}")
        val cut = cutAfter
        cutAfter = -1
        val end = if (cut >= 0) minOf(body.size, start + cut) else body.size
        var at = start
        while (at < end) {
            val count = minOf(8 * 1024, end - at)
            out.write(body, at, count)
            out.flush()
            at += count
            if (slow > 0L) Thread.sleep(slow)
        }
    }

    override fun close() = socket.close()

    companion object {
        /** Bytes that differ from place to place, so a wrong join is noticed. */
        fun audio(size: Int, seed: Int = 1): ByteArray = ByteArray(size).also { java.util.Random(seed.toLong()).nextBytes(it) }

        /** The bytes of [file], or none when it does not exist. */
        fun bytes(file: File): ByteArray = if (file.isFile) file.readBytes() else ByteArray(0)
    }
}
