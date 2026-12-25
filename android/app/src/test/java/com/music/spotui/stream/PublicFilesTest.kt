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

package com.music.spotui.stream

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.Looper
import androidx.activity.ComponentActivity
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Saving into the public folders on Android 8 and 9, where the app writes the files itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28], application = Application::class)
class PublicFilesTest {

    /** The media library as those versions have it: a row for each file it has read, which outlives the file. */
    class Library : ContentProvider() {
        val rows = LinkedHashMap<Long, String>()

        fun read(path: String): Uri {
            val id = rows.entries.firstOrNull { it.value == path }?.key ?: (rows.size + 1L).also { rows[it] = path }
            return ContentUris.withAppendedId(TABLE, id)
        }

        override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?): Cursor {
            val asked = columns ?: arrayOf("_id", "_data", "_size")
            val found = uri.lastPathSegment?.toLongOrNull()?.let { id -> rows.filterKeys { it == id } } ?: rows.filterValues { it == values?.first() }
            return MatrixCursor(asked).apply {
                found.forEach { (id, path) ->
                    addRow(asked.map { if (it == "_id") id else if (it == "_size") File(path).length() else path })
                }
            }
        }

        override fun delete(uri: Uri, where: String?, values: Array<String>?): Int =
            if (rows.remove(ContentUris.parseId(uri)) != null) 1 else 0

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw AssertionError("The library creates no files here")
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?): Int = 0
    }

    private val app = RuntimeEnvironment.getApplication()
    private lateinit var library: Library
    private val scanner = PublicFiles.scanner
    private val folder get() = File(Environment.getExternalStorageDirectory(), "Music/Spotishit")

    @Before
    fun setUp() {
        library = Robolectric.setupContentProvider(Library::class.java, "media")
        PublicFiles.scanner = { _, path, done -> done(library.read(path)) }
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    @After
    fun tearDown() {
        PublicFiles.scanner = scanner
        folder.deleteRecursively()
    }

    private fun save(name: String, text: String) = PublicFiles.create(app, "Music/Spotishit", name) { it.write(text.toByteArray()) }

    @Test
    fun aFileIsWrittenIntoTheMusicFolderAndRegistered() {
        val row = save("Song [1].mp3", "sound")
        val file = File(folder, "Song [1].mp3")
        assertEquals("sound", file.readText())
        assertEquals("the row belongs to the file", row, MusicFolder.registeredUri(app, file))
        assertEquals("nothing unfinished stays", listOf(file.name), folder.list()!!.toList())
    }

    @Test
    fun aFileOfTheSameNameIsKept() {
        save("Song [1].mp3", "first")
        save("Song [1].mp3", "second")
        assertEquals("first", File(folder, "Song [1].mp3").readText())
        assertEquals("second", File(folder, "Song [1] (1).mp3").readText())
    }

    @Test
    fun aFileCutOffLeavesNothing() {
        assertThrows(IOException::class.java) {
            PublicFiles.create(app, "Music/Spotishit", "Song.mp3") {
                it.write(1)
                throw IOException("The phone is full")
            }
        }
        assertEquals(emptyList<String>(), folder.list()!!.toList())
        assertTrue(library.rows.isEmpty())
    }

    @Test
    fun removingASongRemovesItsFileToo() {
        val row = save("Song.mp3", "sound")
        assertEquals(1, PublicFiles.delete(app, row))
        assertFalse(File(folder, "Song.mp3").exists())
        assertTrue(library.rows.isEmpty())
    }

    @Test
    fun withoutThePermissionNothingIsWritten() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        assertFalse(PublicFiles.allowed(app, ask = true))
        assertThrows(IOException::class.java) { save("Song.mp3", "sound") }
        assertFalse(File(folder, "Song.mp3").exists())
    }

    @Test
    fun aRequestEndsWhenItsWindowIsMadeAnew() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        Foreground.note(first.get())
        assertFalse(PublicFiles.allowed(app, ask = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the request is on screen", PublicFiles.asking)

        first.pause().stop().destroy()
        assertFalse("no save waits for an answer that cannot come", PublicFiles.asking)

        val next = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        Foreground.note(next.get())
        assertFalse(PublicFiles.allowed(app, ask = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the next save can ask again", PublicFiles.asking)
        next.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun newerVersionsAskForNothing() {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        assertFalse(PublicFiles.direct)
        assertTrue(PublicFiles.allowed(app, ask = true))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private companion object {
        val TABLE: Uri = Uri.parse("content://media/external/audio/media")
    }
}
