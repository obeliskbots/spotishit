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
package com.music.spotui.update

import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The list of the code that a start and playback use, as Android's installer takes it next to an APK
 * (a ".dm" file). With it that code is compiled while the app is installed. Without it a new version
 * runs uncompiled, which is slower and takes more of the battery, until the phone was idle on a
 * charger for a while.
 *
 * Android 15 and later find the list in the APK by themselves, and Android 8 does not take one.
 */
internal object InstallProfile {
    /** For Android 12 and later. */
    private const val CURRENT = "assets/art-profile/baseline.prof"

    /** For Android 9 to 11, with the names of the classes in a file of its own. */
    private const val OLDER = "assets/dexopt/baseline.prof"
    private const val OLDER_NAMES = "assets/dexopt/baseline.profm"

    /** The content of the ".dm" file for [apk] on Android's API level [sdk], or null when there is none to hand over. */
    fun of(apk: File, sdk: Int = Build.VERSION.SDK_INT): ByteArray? {
        if (sdk < Build.VERSION_CODES.P || sdk >= Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        val older = sdk < Build.VERSION_CODES.S
        return ZipFile(apk).use { source ->
            fun read(name: String): ByteArray? = source.getEntry(name)?.let { entry -> source.getInputStream(entry).use { it.readBytes() } }
            val profile = read(if (older) OLDER else CURRENT) ?: return null
            val names = if (older) read(OLDER_NAMES) else null
            val content = ByteArrayOutputStream()
            ZipOutputStream(content).use { target ->
                target.store("primary.prof", profile)
                if (names != null) target.store("primary.profm", names)
            }
            content.toByteArray()
        }
    }

    /** Adds [data] as it is; the profile is compressed in itself. */
    private fun ZipOutputStream.store(name: String, data: ByteArray) {
        putNextEntry(
            ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = data.size.toLong()
                crc = CRC32().apply { update(data) }.value
            },
        )
        write(data)
        closeEntry()
    }
}
