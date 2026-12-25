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
package com.music.spotui.plugin.host.bundle

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

/**
 * Outcome of downloading, verifying, and installing a sandboxed `.sxt` bundle.
 */
sealed class BundleInstallResult {
    data class Success(val bundle: InstalledBundle) : BundleInstallResult()

    /** Nothing was installed. [plainMessage] is what a listener reads, [detail] is for the log. */
    data class Failure(val reasonCode: String, val plainMessage: String, val detail: String = plainMessage) : BundleInstallResult()
}

/**
 * Downloads a `.sxt` bundle from HTTPS (or from a local development directory when loading
 * a local development index), verifies SHA-256 and Ed25519 signature via [BundleVerifier],
 * and installs it atomically through [BundleRepository].
 */
class BundleInstaller(
    private val repository: BundleRepository,
    private val verifier: BundleVerifier = BundleVerifier(),
) {
    /**
     * Installs or updates [entry], reporting download progress (`0f..1f` or `null` when
     * indeterminate) to [onProgress].
     *
     * Local `file://` or relative paths are accepted only when [localBaseDir] is non-null
     * (indicating the entry came from a local development index file).
     */
    fun install(
        entry: CatalogEntry,
        localBaseDir: File? = null,
        publisherId: String? = entry.publisherId,
        publisherName: String? = null,
        publisherKind: String? = null,
        onProgress: (Float?) -> Unit = {},
    ): BundleInstallResult {
        if (entry.bundleUrl.isBlank()) {
            return BundleInstallResult.Failure("not_available", "This extension is not available yet.")
        }

        val extDir = repository.extensionDirFor(entry.id).apply { mkdirs() }
        val stagingFile = File(extDir, ".download-${UUID.randomUUID()}.sxt")
        try {
            onProgress(null)
            try {
                downloadBundle(entry, localBaseDir, stagingFile, onProgress)
            } catch (err: Exception) {
                return BundleInstallResult.Failure("download_failed", "Couldn't download the extension.", err.toString())
            }
            onProgress(1f)

            return when (
                val verified = verifier.verify(
                    bundleFile = stagingFile,
                    signerKeyHex = entry.signerKey,
                    expectedSha256 = entry.sha256,
                    expectedId = entry.id,
                    expectedVersion = entry.version,
                )
            ) {
                is BundleVerificationResult.Invalid -> {
                    BundleInstallResult.Failure(verified.reasonCode, verified.plainMessage, verified.detail)
                }
                is BundleVerificationResult.Valid -> {
                    val installed = repository.installVerified(
                        bundleFile = stagingFile,
                        verified = verified,
                        publisherId = publisherId,
                        publisherName = publisherName,
                        publisherKind = publisherKind,
                    )
                    BundleInstallResult.Success(installed)
                }
            }
        } catch (err: Throwable) {
            return BundleInstallResult.Failure("install_failed", "Couldn't install extension.", err.toString())
        } finally {
            if (stagingFile.exists()) {
                stagingFile.delete()
            }
        }
    }

    private fun downloadBundle(
        entry: CatalogEntry,
        localBaseDir: File?,
        dest: File,
        onProgress: (Float?) -> Unit,
    ) {
        val url = entry.bundleUrl.trim()
        if (url.startsWith("https://", ignoreCase = true)) {
            downloadFromHttps(url, entry.sizeBytes, dest, onProgress)
            return
        }
        if (localBaseDir != null) {
            val sourceFile = when {
                url.startsWith("file://", ignoreCase = true) -> File(URI(url))
                else -> File(localBaseDir, url)
            }
            if (!sourceFile.isFile) {
                throw IOException("Local extension bundle not found: ${sourceFile.name}")
            }
            copyWithProgress(sourceFile, dest, onProgress)
            return
        }
        throw IOException("Extension download URL must use HTTPS.")
    }

    private fun copyWithProgress(source: File, dest: File, onProgress: (Float?) -> Unit) {
        val total = source.length().coerceAtLeast(1L)
        var copied = 0L
        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    copied += n
                    onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
                output.flush()
            }
        }
    }

    private fun downloadFromHttps(
        url: String,
        expectedSizeBytes: Long,
        dest: File,
        onProgress: (Float?) -> Unit,
    ) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Spotishit-ExtensionHost/1.2 (Android)")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Download failed (HTTP $code)")
            }
            val contentLength = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSizeBytes
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        downloaded += n
                        if (downloaded > MAX_BUNDLE_BYTES) {
                            throw IOException("Extension bundle exceeded maximum allowed size.")
                        }
                        output.write(buf, 0, n)
                        if (contentLength > 0L) {
                            onProgress((downloaded.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_BUNDLE_BYTES = 50L * 1024L * 1024L
    }
}
