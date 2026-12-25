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

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Unpacked copies of the app's compressed dex files, which all extension processes share.
 *
 * Where an isolated process may not read the compiled form of the app, Android opens the dex files
 * of the APK for it and unpacks compressed ones into memory of that process, about 18 MB each time.
 * The host hands such a process these files instead ([ExtensionSlotService.onAppCode]). Nothing is
 * written where no process needs them, as on Android 17.
 */
internal class AppCodeCopy(private val context: Context) {

    /**
     * Calls [action] with the copy of each compressed dex file, open for reading until [action]
     * returns, and writes a copy first when there is none yet. A dex file that the APK stores
     * uncompressed is left out, because every process shares it without a copy.
     */
    @Synchronized
    fun forEachFile(action: (ParcelFileDescriptor) -> Unit) = ZipFile(context.applicationInfo.sourceDir).use { apk ->
        for (entry in apk.entries()) {
            if (entry.method == ZipEntry.STORED || !DEX_FILE.matches(entry.name)) continue
            // The system empties this folder when the app is updated.
            val copy = File(context.codeCacheDir, "%08x-%s".format(entry.crc, entry.name))
            if (copy.length() != entry.size) apk.unpack(entry, copy)
            ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY).use(action)
        }
    }

    private fun ZipFile.unpack(entry: ZipEntry, target: File) {
        val partial = File(target.path + ".partial")
        try {
            getInputStream(entry).use { input -> partial.outputStream().use { input.copyTo(it, 64 * 1024) } }
            target.delete()
            if (partial.length() != entry.size || !partial.renameTo(target)) throw IOException("No copy of ${entry.name}")
        } finally {
            partial.delete()
        }
    }

    private companion object {
        val DEX_FILE = Regex("classes\\d*\\.dex")
    }
}
