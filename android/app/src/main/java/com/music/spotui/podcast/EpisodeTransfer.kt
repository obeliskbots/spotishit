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

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Saves the audio file of one episode to [part] and continues where an earlier attempt stopped.
 *
 * Podcast hosts may put other advertisements into the file each time it is requested, so a file
 * that is continued has to be the one that was begun: the last bytes on the phone are requested
 * again and compared, and the file is started anew when they differ. The space the file needs is
 * checked before anything is written. All calls block and belong on a background thread, except
 * [cancel].
 */
internal class EpisodeTransfer(
    private val client: OkHttpClient,
    private val part: File,
    private val userAgent: String,
    private val freeBytes: () -> Long = { part.absoluteFile.parentFile?.usableSpace ?: 0L },
) {
    /** How one attempt ended. */
    enum class End {
        /** The whole file is in [part]. */
        DONE,

        /** The connection failed or ended early; what arrived is kept for the next attempt. */
        BROKEN,

        /** The bytes on the phone belong to another version of the file; they were removed. */
        RESTART,

        /** The address does not answer with an audio file any more. */
        GONE,

        /** The phone has no room for the file; what was saved of it is removed. */
        FULL,
    }

    /** The address the file came from after redirects, which most likely serves the same version again. */
    @Volatile
    var servedFrom: String = ""
        private set

    /** The content type the host named, or an empty text. */
    @Volatile
    var contentType: String = ""
        private set

    @Volatile
    private var call: Call? = null

    @Volatile
    private var stopped = false

    /** Ends a running attempt and refuses later ones. */
    fun cancel() {
        stopped = true
        call?.cancel()
    }

    /** One attempt to bring [part] to the full file at [address]; [progress] receives bytes saved and the total. */
    fun attempt(address: String, progress: (Long, Long) -> Unit): End {
        if (stopped) return End.BROKEN
        val have = if (part.isFile) part.length() else 0L
        val from = (have - COMPARED).coerceAtLeast(0L)
        val request = runCatching {
            Request.Builder().url(address)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .apply { if (have > 0L) header("Range", "bytes=$from-") }
                .build()
        }.getOrNull() ?: return End.GONE
        return try {
            val running = client.newCall(request)
            call = running
            if (stopped) return End.BROKEN
            running.execute().use { response -> receive(response, have, from, progress) }
        } catch (_: NoRoom) {
            part.delete()
            End.FULL
        } catch (_: IOException) {
            End.BROKEN
        } finally {
            call = null
        }
    }

    private fun receive(response: Response, have: Long, from: Long, progress: (Long, Long) -> Unit): End {
        if (response.code == 416) {
            part.delete()
            return End.RESTART
        }
        if (response.code == 408 || response.code == 429 || response.code >= 500) return End.BROKEN
        if (!response.isSuccessful) return End.GONE
        val type = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
        // An error page or a sign-in page of a network is not the episode.
        if (type.startsWith("text/") || type.endsWith("json") || type.endsWith("xml")) return End.GONE
        contentType = type
        val input = response.body.byteStream()
        if (response.code != 206) {
            servedFrom = response.request.url.toString()
            return write(input, 0L, response.body.contentLength(), progress)
        }
        val range = RANGE.find(response.header("Content-Range").orEmpty())
        val start = range?.groupValues?.get(1)?.toLongOrNull()
        val total = range?.groupValues?.get(2)?.toLongOrNull() ?: -1L
        if (start != from || (total in 0 until have) || !sameBytes(input, from, have)) {
            part.delete()
            return End.RESTART
        }
        servedFrom = response.request.url.toString()
        return write(input, have, total, progress)
    }

    /** Whether the bytes of [input] equal those of [part] from [from] to [until]. */
    private fun sameBytes(input: InputStream, from: Long, until: Long): Boolean {
        val size = (until - from).toInt()
        val served = ByteArray(size)
        var read = 0
        while (read < size) {
            val count = input.read(served, read, size - read)
            if (count < 0) return false
            read += count
        }
        val saved = ByteArray(size)
        RandomAccessFile(part, "r").use {
            it.seek(from)
            it.readFully(saved)
        }
        return served.contentEquals(saved)
    }

    /** Writes [input] into [part] from [at] on; [total] is the length of the whole file, or below 0. */
    private fun write(input: InputStream, at: Long, total: Long, progress: (Long, Long) -> Unit): End {
        if (total > 0L && freeBytes() < total - at + RESERVE) throw NoRoom()
        var written = at
        progress(written, total)
        RandomAccessFile(part, "rw").use { out ->
            out.setLength(at)
            out.seek(at)
            val buffer = ByteArray(BUFFER)
            while (true) {
                if (stopped) return End.BROKEN
                val count = input.read(buffer)
                if (count < 0) break
                try {
                    out.write(buffer, 0, count)
                } catch (_: IOException) {
                    throw NoRoom()
                }
                written += count
                progress(written, total)
            }
        }
        return if (written > 0L && (total <= 0L || written >= total)) End.DONE else End.BROKEN
    }

    /** The file system did not take the bytes. */
    private class NoRoom : IOException()

    companion object {
        /** How many of the last saved bytes are compared before a file is continued. */
        const val COMPARED = 64L * 1024L

        /** Free space left untouched, so the phone keeps working while a long file is saved. */
        const val RESERVE = 32L * 1024L * 1024L

        private const val BUFFER = 64 * 1024
        private val RANGE = Regex("""bytes\s+(\d+)-\d+/(\d+|\*)""")
    }
}
