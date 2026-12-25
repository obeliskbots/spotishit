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

import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstallProfileTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun apk(vararg entries: Pair<String, String>): File = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { target ->
            for ((name, content) in entries) {
                target.putNextEntry(ZipEntry(name))
                target.write(content.toByteArray())
                target.closeEntry()
            }
        }
    }

    private fun content(profile: ByteArray?): Map<String, String> = ZipInputStream(ByteArrayInputStream(profile)).use { source ->
        generateSequence { source.nextEntry }.associate { it.name to source.readBytes().decodeToString() }
    }

    private val whole = arrayOf(
        "assets/dexopt/baseline.prof" to "older",
        "assets/dexopt/baseline.profm" to "names",
        "assets/art-profile/baseline.prof" to "current",
    )

    @Test
    fun `each Android version gets the format it reads`() {
        val apk = apk(*whole)
        for (sdk in 28..30) assertEquals(mapOf("primary.prof" to "older", "primary.profm" to "names"), content(InstallProfile.of(apk, sdk)))
        for (sdk in 31..34) assertEquals(mapOf("primary.prof" to "current"), content(InstallProfile.of(apk, sdk)))
    }

    @Test
    fun `Android 8 takes none and Android 15 reads it from the APK`() {
        val apk = apk(*whole)
        for (sdk in listOf(26, 27, 35, 37)) assertNull(InstallProfile.of(apk, sdk))
    }

    @Test
    fun `an APK without a profile is installed alone`() {
        val apk = apk("classes.dex" to "code")
        for (sdk in 28..34) assertNull(InstallProfile.of(apk, sdk))
    }
}
