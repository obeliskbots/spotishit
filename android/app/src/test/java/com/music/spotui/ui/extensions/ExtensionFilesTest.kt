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

import android.app.Application
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Files chosen with "Install from a file" are told apart and copied before they are installed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtensionFilesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val orpheonManifest = """{"id":"com.example.lyrics","name":"Lyrics","main":"main.js","actions":[{"name":"lyrics.provide"}]}"""

    private fun zip(name: String, vararg entries: Pair<String, String>): File {
        val file = temp.newFile(name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((path, text) in entries) {
                out.putNextEntry(ZipEntry(path))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun theNameSettlesBundlesAndApks() {
        val any = temp.newFile("plain.bin").apply { writeText("not an archive") }
        assertEquals(ExtensionFileKind.Bundle, ExtensionFiles.kindOf(any, "Tidal.sxt"))
        assertEquals(ExtensionFileKind.Apk, ExtensionFiles.kindOf(any, "extension.APK"))
    }

    @Test
    fun anOrpheonPackageIsFoundAtTheTopOrInOneFolder() {
        val top = zip("a.zip", "manifest.json" to orpheonManifest, "main.js" to "//")
        assertEquals(ExtensionFileKind.Orpheon, ExtensionFiles.kindOf(top, "lyrics.zip"))
        val nested = zip("b.zip", "lyrics-main/manifest.json" to orpheonManifest, "lyrics-main/main.js" to "//")
        assertEquals(ExtensionFileKind.Orpheon, ExtensionFiles.kindOf(nested, null))
    }

    @Test
    fun aSignedBundleIsABundleWhateverItsName() {
        val bundle = zip("c.zip", "extension.json" to "{}", "signature" to "sig", "main.dex" to "")
        assertEquals(ExtensionFileKind.Bundle, ExtensionFiles.kindOf(bundle, "download.zip"))
        val older = zip("d.zip", "manifest.json" to """{"id":"Not Orpheon"}""")
        assertEquals(ExtensionFileKind.Bundle, ExtensionFiles.kindOf(older, null))
    }

    @Test
    fun apksAndOtherFilesAreRecognised() {
        val apk = zip("e.bin", "AndroidManifest.xml" to "", "classes.dex" to "")
        assertEquals(ExtensionFileKind.Apk, ExtensionFiles.kindOf(apk, "download"))
        val text = temp.newFile("notes.txt").apply { writeText("hello") }
        assertEquals(ExtensionFileKind.Unknown, ExtensionFiles.kindOf(text, "notes.txt"))
        val photos = zip("f.zip", "photo.jpg" to "")
        assertEquals(ExtensionFileKind.Unknown, ExtensionFiles.kindOf(photos, "photos.zip"))
    }

    /** Android's own text for a refused file names classes and permissions. */
    @Test
    fun aFileThatMayNotBeReadGetsAShortSentence() {
        val context = RuntimeEnvironment.getApplication()
        val refused = Uri.parse("content://com.example.files/1")
        shadowOf(context.contentResolver).registerInputStreamSupplier(refused) {
            throw SecurityException("Permission Denial: reading com.example.files requires that you obtain access")
        }
        for (uri in listOf(refused, Uri.fromFile(File(temp.root, "gone.sxt")))) {
            val failure = runCatching { ExtensionFiles.stage(context, uri) }.exceptionOrNull()
            assertTrue("$failure", failure is IOException)
            assertEquals("Couldn't read that file", failure?.message)
        }
    }

    @Test
    fun stagingCopiesTheFileAndRefusesOneThatIsTooLarge() {
        val context = RuntimeEnvironment.getApplication()
        val source = temp.newFile("x.sxt").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val copy = ExtensionFiles.stage(context, Uri.fromFile(source))
        assertTrue(copy.readBytes().contentEquals(source.readBytes()))
        copy.delete()

        val before = File(context.cacheDir, "external-install").listFiles().orEmpty().size
        try {
            ExtensionFiles.stage(context, Uri.fromFile(source), maxBytes = 1024)
            fail("a file over the limit was copied")
        } catch (e: IOException) {
            assertEquals("That file is too large", e.message)
        }
        val after = File(context.cacheDir, "external-install").listFiles().orEmpty().size
        assertEquals(before, after)
        assertFalse(after > before)
    }
}
