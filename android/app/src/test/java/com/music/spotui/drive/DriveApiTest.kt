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
package com.music.spotui.drive

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Collections
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The requests to Google Drive against a service in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 34], application = android.app.Application::class)
class DriveApiTest {
    private val drive = FakeDrive()

    private fun label(name: String, folder: String = "folder") = DriveLabel(name, mapOf(DriveApi.KIND to "note"), folder)

    private fun DriveApi.write(name: String, text: String = "", folder: String = "folder", earlier: DriveFile? = null) =
        write(label(name, folder), text.toRequestBody(), earlier)

    @Test
    fun theAccountIsRead() {
        val account = drive.api().account()
        assertEquals("ada@example.com", account.email)
        assertEquals(4_000_000_000L, account.used)
        assertEquals(15_000_000_000L, account.limit)
    }

    @Test
    fun aTextIsWrittenOnceAndThenReplaced() {
        val api = drive.api()
        val first = api.write("a.json", "one")
        val second = api.write("b.json", "two", folder = "other", earlier = first)
        assertEquals(first.id, second.id)
        assertEquals("two", String(api.read(first.id)))
        // It took its new name and moved to its new folder.
        assertEquals(listOf("b.json" to "other"), drive.files.values.map { it.name to it.parent })
    }

    @Test
    fun aSongIsSentInTwoSteps() {
        val sent = drive.api().send(label("song.flac"), ByteArray(70_000).toRequestBody("audio/flac".toMediaType()))
        assertEquals(70_000L, sent.bytes)
        assertEquals("song.flac", sent.name)
    }

    @Test
    fun hiddenFilesAreListedApartAndLongListsAreReadToTheEnd() {
        val api = drive.api()
        drive.page = 2
        repeat(5) { api.write("$it") }
        api.write("hidden", folder = DriveApi.HIDDEN)
        assertEquals(listOf("0", "1", "2", "3", "4"), api.list("note").map { it.name })
        assertEquals(listOf("hidden"), api.list("note", hidden = true).map { it.name })
        assertTrue(api.list("song").isEmpty())
    }

    @Test
    fun anOldTokenIsRenewedOnce() {
        drive.accepted = setOf("fresh")
        assertEquals("Ada", drive.api { renew -> if (renew) "fresh" else "old" }.account().name)
        val refused = assertThrows(DriveException::class.java) { drive.api { "old" }.account() }
        assertEquals(DriveException.Reason.SIGNED_OUT, refused.reason)
    }

    @Test
    fun aFullAccountIsNamedAndAMissingFileCountsAsRemoved() {
        val api = drive.api()
        drive.refuses = "storageQuotaExceeded"
        val full = assertThrows(DriveException::class.java) { api.write("a") }
        assertEquals(DriveException.Reason.FULL, full.reason)
        api.delete("nothing")
    }

    @Test
    fun aPartOfAFileIsRead() {
        val api = drive.api()
        val file = api.write("a", "0123456789")
        val came = ByteArrayOutputStream()
        api.read(file.id, 3L, 4L) { piece, size -> came.write(piece, 0, size) }
        assertEquals("3456", came.toString())
    }

    @Test
    fun aFolderIsMadeOnce() {
        repeat(2) {
            val folders = DriveFolders(drive.api())
            folders.album("Ada", "First")
            folders.album("Ada", "Second")
            folders.backups
        }
        assertEquals(
            listOf("Spotishit", "Spotishit/Backups", "Spotishit/Music", "Spotishit/Music/Ada", "Spotishit/Music/Ada/First", "Spotishit/Music/Ada/Second"),
            drive.files.values.map(drive::place).sorted(),
        )
    }

    @Test
    fun partsCoverTheWholeLengthOnce() {
        for (length in longArrayOf(1L, 1_999_999L, 4_000_000L, 9_000_001L, 50_000_000L)) {
            val parts = Collections.synchronizedList(ArrayList<LongRange>())
            DriveStreams.inParts(length) { from, size, _ -> parts += from until from + size }
            val sorted = parts.sortedBy { it.first }
            assertEquals(0L, sorted.first().first)
            assertEquals(length - 1, sorted.last().last)
            sorted.zipWithNext { one, next -> assertEquals(one.last + 1, next.first) }
            assertTrue(parts.size in 1..4)
        }
    }

    @Test
    fun aFailedPartStopsTheOthers() {
        val error = assertThrows(IOException::class.java) {
            DriveStreams.inParts(20_000_000L) { from, _, stopped ->
                if (from == 0L) throw IOException("no connection")
                while (!stopped()) Thread.sleep(1L)
            }
        }
        assertEquals("no connection", error.message)
    }
}
