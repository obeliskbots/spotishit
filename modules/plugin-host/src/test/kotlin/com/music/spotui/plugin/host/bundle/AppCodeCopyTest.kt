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
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppCodeCopyTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val code = Random(1).nextBytes(200_000)
    private val moreCode = Random(2).nextBytes(100_000)

    /** The app installed from [apk], with an empty folder for generated code. */
    private fun installed(apk: File): Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        private val info = ApplicationInfo().apply { sourceDir = apk.path }
        override fun getApplicationInfo() = info
        override fun getCodeCacheDir(): File = folder.root.resolve("code").apply { mkdirs() }
    }

    /** An APK with two dex files, stored as the methods say, and a compressed file of another kind. */
    private fun apk(first: Int, second: Int): File = folder.newFile("base.apk").also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.add("classes.dex", first, code)
            zip.add("classes3.dex", second, moreCode)
            zip.add("assets/classes.dex.txt", ZipEntry.DEFLATED, moreCode)
        }
    }

    private fun ZipOutputStream.add(name: String, method: Int, bytes: ByteArray) {
        putNextEntry(ZipEntry(name).apply {
            this.method = method
            size = bytes.size.toLong()
            crc = CRC32().apply { update(bytes) }.value
            if (method == ZipEntry.STORED) compressedSize = size
        })
        write(bytes)
    }

    private fun filesOf(context: Context): List<ByteArray> = buildList {
        AppCodeCopy(context).forEachFile { add(FileInputStream(it.fileDescriptor).readBytes()) }
    }

    private fun Context.copies() = codeCacheDir.listFiles().orEmpty().toList()

    @Test
    fun compressedCodeIsUnpackedOnceAndReadFromTheCopies() {
        val context = installed(apk(ZipEntry.DEFLATED, ZipEntry.DEFLATED))
        repeat(2) {
            val files = filesOf(context)
            assertEquals(2, files.size)
            assertArrayEquals(code, files[0])
            assertArrayEquals(moreCode, files[1])
            assertEquals(2, context.copies().size)
            if (it == 0) context.copies().forEach { copy -> assertTrue(copy.setLastModified(1_000L)) }
        }
        context.copies().forEach { assertEquals("the copy is not written again", 1_000L, it.lastModified()) }
    }

    @Test
    fun anIncompleteCopyIsWrittenAgain() {
        val context = installed(apk(ZipEntry.DEFLATED, ZipEntry.STORED))
        filesOf(context)
        context.copies().single().writeBytes(ByteArray(10))
        assertArrayEquals(code, filesOf(context).single())
    }

    @Test
    fun codeThatTheApkStoresUncompressedNeedsNoCopy() {
        val context = installed(apk(ZipEntry.STORED, ZipEntry.DEFLATED))
        assertArrayEquals(moreCode, filesOf(context).single())
        assertEquals(1, context.copies().size)
    }
}
