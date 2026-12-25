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

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest

/**
 * The vocal separation model karaoke uses: UVR-MDX-NET 9482 from the Ultimate Vocal Remover project's
 * public model release (MIT licence). It is not part of the APK; the first use downloads it once into
 * `no_backup/karaoke`. The file is pinned by size and SHA-256, so only the published bytes are kept.
 */
object KaraokeModel {
    const val URL = "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR_MDXNET_9482.onnx"
    const val SIZE = 29_704_436L
    const val SHA256 = "f4f365207c56deb115bceedff3ad8fe98a751c745f9e370cecec6226b8b47184"
    private const val NAME = "UVR_MDXNET_9482.onnx"

    fun file(context: Context): File = File(File(context.noBackupFilesDir, "karaoke"), NAME)

    /** True when the model is on the device. Only a verified download gets this name. */
    fun installed(context: Context): Boolean = file(context).let { it.isFile && it.length() == SIZE }

    /** Downloads and verifies the model. Worker thread only. */
    @Synchronized
    fun download(context: Context, progress: (Long, Long) -> Unit) {
        if (!installed(context)) fetch(URL, file(context), SIZE, SHA256, progress)
    }

    /**
     * Stores the file at [address] as [target] when it has [size] bytes and the hash [sha256]. What has
     * arrived when the download is broken off, such as by the end of the song karaoke was on for, stays in
     * a file beside [target], and the next call asks for the rest.
     */
    internal fun fetch(address: String, target: File, size: Long, sha256: String, progress: (Long, Long) -> Unit) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        if (part.length() >= size) part.delete()
        val connection = open(address, part.length())
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val continued = connection.responseCode == HttpURLConnection.HTTP_PARTIAL
            var done = if (continued) part.length() else 0L
            if (continued) digest.updateWith(part)
            connection.inputStream.use { input ->
                FileOutputStream(part, continued).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var last = done
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > size) break
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        if (done - last >= 256 * 1024) {
                            last = done
                            progress(done, size)
                        }
                    }
                }
            }
            if (done < size) throw IOException("The model download ended early")
            if (done > size || digest.hex() != sha256) {
                part.delete()
                throw IOException("The downloaded model does not match the published file")
            }
            if (!part.renameTo(target)) throw IOException("The model could not be stored")
            progress(size, size)
        } finally {
            connection.disconnect()
        }
    }

    /** Asks for the file at [address] from byte [from] on, and follows its redirects. */
    private fun open(address: String, from: Long): HttpURLConnection {
        var current = address
        repeat(6) {
            val connection = (java.net.URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Spotishit")
                if (from > 0L) setRequestProperty("Range", "bytes=$from-")
            }
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_OK || (code == HttpURLConnection.HTTP_PARTIAL && from > 0L)) return connection
            val next = connection.getHeaderField("Location")
            connection.disconnect()
            if (code !in 300..399) throw IOException("The model download answered HTTP $code")
            if (next == null) throw IOException("Redirect without an address")
            current = java.net.URL(java.net.URL(current), next).toString()
            require(current.startsWith("https://")) { "The model is only fetched over HTTPS" }
        }
        throw IOException("The model download was redirected too often")
    }

    /**
     * Removes [target] when its content is not the published file, so that the next use downloads it again.
     * Called when the model cannot be opened: its length alone does not show a damaged file.
     */
    internal fun removeDamaged(target: File, sha256: String = SHA256) {
        val stored = MessageDigest.getInstance("SHA-256").apply { updateWith(target) }.hex()
        if (stored != sha256) target.delete()
    }

    private fun MessageDigest.updateWith(file: File) = file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            update(buffer, 0, n)
        }
    }

    private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }
}
