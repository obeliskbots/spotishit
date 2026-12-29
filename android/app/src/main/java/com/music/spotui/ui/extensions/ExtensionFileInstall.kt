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
package com.music.spotui.ui.extensions

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.orpheon.OrpheonManifest
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile

/** What a file on the phone holds, as far as installing an extension goes. */
internal enum class ExtensionFileKind {
    /** A Spotishit extension bundle (`.sxt`), installed through the install sheet. */
    Bundle,

    /** An Orpheon package (`.zip` with `manifest.json` and its script). */
    Orpheon,

    /** An Android package; APK extensions are installed by the system like apps. */
    Apk,

    /** Anything else. */
    Unknown,
}

/**
 * Reads extension files the listener chooses on the phone: copies them into the app's cache,
 * tells a Spotishit bundle from an Orpheon package, and installs them.
 */
internal object ExtensionFiles {

    /** The largest extension file that is read; larger files are refused before they are copied. */
    const val MAX_BYTES = 50L * 1024L * 1024L

    private const val STAGING_DIR = "external-install"

    // Staged files older than this are left over from a run that ended before the install sheet
    // closed, and are removed the next time a file is staged.
    private const val STALE_MS = 60L * 60L * 1000L

    /** The file name the provider reports for [uri], or the last part of its path. */
    fun displayName(context: Context, uri: Uri): String? {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    /**
     * Copies the file at [uri] into the app's cache and returns the copy. Throws [IOException] with
     * a readable message when the file cannot be opened or is larger than [maxBytes].
     */
    fun stage(context: Context, uri: Uri, maxBytes: Long = MAX_BYTES): File {
        val stagingDir = File(context.cacheDir, STAGING_DIR).apply { mkdirs() }
        val now = System.currentTimeMillis()
        stagingDir.listFiles()?.forEach { if (now - it.lastModified() > STALE_MS) it.delete() }
        val dest = File(stagingDir, "bundle-${UUID.randomUUID()}.sxt")
        // The app that sent the file may not have given access to it. What Android reports then is no text for the listener.
        val input = runCatching {
            if (uri.scheme.equals("file", ignoreCase = true)) FileInputStream(File(uri.path!!)) else context.contentResolver.openInputStream(uri)
        }.getOrNull() ?: throw IOException("Couldn't read that file")
        try {
            input.use { src ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw IOException("That file is too large")
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: IOException) {
            dest.delete()
            throw e
        }
        return dest
    }

    /**
     * Decides what [file] holds. The name settles `.sxt` and `.apk`; otherwise the archive is
     * opened: a signature or `extension.json` marks a bundle, Android's manifest with code marks an
     * APK, and a `manifest.json` that reads as an Orpheon manifest marks an Orpheon package (it may
     * sit in one top folder, as in a repository archive).
     */
    fun kindOf(file: File, displayName: String?): ExtensionFileKind {
        val name = displayName.orEmpty().lowercase()
        if (name.endsWith(".sxt")) return ExtensionFileKind.Bundle
        if (name.endsWith(".apk")) return ExtensionFileKind.Apk
        return runCatching {
            ZipFile(file).use { zip ->
                val names = zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
                when {
                    "signature" in names || "extension.json" in names -> ExtensionFileKind.Bundle
                    "AndroidManifest.xml" in names && names.any { it.endsWith(".dex") } -> ExtensionFileKind.Apk
                    else -> {
                        val manifest = names
                            .filter { it == "manifest.json" || it.endsWith("/manifest.json") }
                            .minByOrNull { it.count { ch -> ch == '/' } }
                        when {
                            manifest == null -> ExtensionFileKind.Unknown
                            readsAsOrpheon(zip, manifest) -> ExtensionFileKind.Orpheon
                            manifest == "manifest.json" -> ExtensionFileKind.Bundle
                            else -> ExtensionFileKind.Unknown
                        }
                    }
                }
            }
        }.getOrDefault(ExtensionFileKind.Unknown)
    }

    private fun readsAsOrpheon(zip: ZipFile, entryName: String): Boolean {
        val entry = zip.getEntry(entryName) ?: return false
        if (entry.size > 256 * 1024) return false
        val text = zip.getInputStream(entry).use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > 256 * 1024) return false
                out.write(buffer, 0, read)
            }
            out.toByteArray().toString(Charsets.UTF_8)
        }
        return OrpheonManifest.parse(text) != null
    }
}

/**
 * Installs the extension file at [uri], chosen by the listener in the system file picker. A
 * Spotishit bundle opens the install sheet, which shows the publisher, the features and the checks
 * before anything is installed, exactly as when the file is opened from a file manager. An Orpheon
 * package is installed as an address install would be, and a notice reports the result.
 */
internal suspend fun installExtensionFile(context: Context, uri: Uri, store: ExtensionStore) {
    val name = withContext(Dispatchers.IO) { ExtensionFiles.displayName(context, uri) }
    val staged = withContext(Dispatchers.IO) { runCatching { ExtensionFiles.stage(context, uri) } }
    val file = staged.getOrElse { error ->
        AppNotice.error(error.message?.takeIf { it.isNotBlank() } ?: Lang.t("Couldn't read that file"))
        return
    }
    when (withContext(Dispatchers.IO) { ExtensionFiles.kindOf(file, name) }) {
        ExtensionFileKind.Bundle -> store.openExternalBundleFile(file, displayName = name, deleteFileOnDismiss = true)
        ExtensionFileKind.Orpheon -> {
            val result = withContext(Dispatchers.IO) {
                try {
                    OrpheonRuntime.install(file, source = "file:${name ?: file.name}")
                } finally {
                    file.delete()
                }
            }
            result.fold(
                onSuccess = { AppNotice.success(Lang.format("{} installed", it.manifest.name)) },
                onFailure = { AppNotice.error(it.message ?: Lang.t("Couldn't install it")) },
            )
        }
        ExtensionFileKind.Apk -> {
            file.delete()
            AppNotice.warning(
                Lang.t("Open the APK in your files app"),
            )
        }
        ExtensionFileKind.Unknown -> {
            file.delete()
            AppNotice.error(Lang.t("Not an extension file"))
        }
    }
}
