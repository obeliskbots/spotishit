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

package com.music.spotui.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes files through a sibling temporary file, syncs the data to storage, and moves the
 * completed file into place so an interrupted write leaves the previous file intact.
 */
object AtomicFiles {

    /** The most that is read at once, the size Java uses for its own buffers. */
    private const val PIECE = 8 * 1024

    /**
     * Reads the whole [file]; a missing one ends in a [java.nio.file.NoSuchFileException]. The file
     * is read in small pieces, unlike in [Files.readAllBytes]: Android copies what a file channel
     * reads through a buffer as large as the read, and keeps that buffer for the thread's lifetime.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun readBytes(file: File): ByteArray = Files.newInputStream(file.toPath()).use(::readAll)

    /**
     * Reads [stream] to its end in small pieces. A file says how much it holds, so its content goes
     * straight into an array of that size and is not collected in a growing buffer and copied again.
     */
    internal fun readAll(stream: InputStream): ByteArray {
        val bytes = ByteArray(stream.available().coerceIn(0, 8 * 1024 * 1024))
        var filled = 0
        while (filled < bytes.size) {
            val read = stream.read(bytes, filled, minOf(PIECE, bytes.size - filled))
            if (read < 0) return bytes.copyOf(filled)
            if (read == 0) {
                val one = stream.read()
                if (one < 0) return bytes.copyOf(filled)
                bytes[filled++] = one.toByte()
            } else filled += read
        }
        val more = stream.read()
        if (more < 0) return bytes
        val out = java.io.ByteArrayOutputStream(bytes.size + PIECE)
        out.write(bytes)
        out.write(more)
        val block = ByteArray(PIECE)
        while (true) {
            val count = stream.read(block)
            if (count < 0) break
            if (count > 0) out.write(block, 0, count)
            else {
                val one = stream.read()
                if (one < 0) break
                out.write(one)
            }
        }
        return out.toByteArray()
    }

    /** Writes [bytes] to [target] atomically, removing the temporary copy if any step fails. */
    @JvmStatic
    fun writeBytes(target: File, bytes: ByteArray) = write(target) { it.write(bytes) }

    /** As [writeBytes], with what [content] writes to the buffered stream. The content need not be in memory as a whole. */
    fun write(target: File, content: (OutputStream) -> Unit) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File.createTempFile(".atomic-", ".tmp", target.absoluteFile.parentFile)
        try {
            FileOutputStream(tmp).use { out ->
                val buffered = out.buffered()
                content(buffered)
                buffered.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (unsupported: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (error: Throwable) {
            tmp.delete()
            throw error
        }
    }

    /** Writes [text] encoded with [charset] to [target] atomically. */
    @JvmStatic
    @JvmOverloads
    fun writeText(target: File, text: String, charset: Charset = Charsets.UTF_8) {
        writeBytes(target, text.toByteArray(charset))
    }
}
