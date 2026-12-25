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
package com.music.spotui.orpheon

import android.app.Application
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that installing a package replaces the earlier version only once the new one is complete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonPackageStoreTest {

    private lateinit var app: Application
    private lateinit var store: OrpheonPackageStore

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        store = OrpheonPackageStore(app)
    }

    @After
    fun tearDown() = store.remove(ID)

    @Test
    fun aFailedUpdateKeepsTheInstalledVersion() {
        assertTrue(store.installZip(archive("1.0.0", "main.js" to "// one")).isSuccess)

        // The second entry needs a folder where the first one is a file, so writing it fails in
        // the middle of the installation, as it does when the storage runs full.
        val broken = archive("2.0.0", "main.js" to "// two", "assets" to "x", "assets/icon.png" to "y")
        assertFalse(store.installZip(broken).isSuccess)

        val installed = store.packageFor(ID)
        assertEquals("1.0.0", installed?.manifest?.version)
        assertEquals("// one", File(installed!!.directory, "main.js").readText())
        assertEquals(listOf(ID), store.packages().map { it.manifest.id })
    }

    @Test
    fun anUpdateReplacesEveryFileOfTheEarlierVersion() {
        assertTrue(store.installZip(archive("1.0.0", "main.js" to "// one", "old.js" to "// old")).isSuccess)
        assertTrue(store.installZip(archive("2.0.0", "main.js" to "// two")).isSuccess)

        val installed = store.packageFor(ID)!!
        assertEquals("2.0.0", installed.manifest.version)
        assertEquals("// two", File(installed.directory, "main.js").readText())
        assertFalse(File(installed.directory, "old.js").exists())
        assertEquals(listOf(ID), store.packages().map { it.manifest.id })
    }

    private fun archive(version: String, vararg files: Pair<String, String>): File {
        val zip = File(app.cacheDir, "package-$version.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            val manifest = """{"id":"$ID","name":"Store test","version":"$version","main":"main.js","actions":[{"name":"storage"}]}"""
            for ((path, text) in listOf("manifest.json" to manifest) + files) {
                out.putNextEntry(ZipEntry(path))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return zip
    }

    private companion object {
        const val ID = "test.store"
    }
}
