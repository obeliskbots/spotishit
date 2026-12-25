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

import android.content.Context
import com.music.spotui.additions.Addition
import com.music.spotui.additions.Additions
import com.music.spotui.additions.additionKey
import com.music.spotui.additions.songRow
import com.music.spotui.tvsync.ExtensionNotes
import com.music.spotui.tvsync.SyncedBundleExtension
import com.music.spotui.tvsync.SyncedExtensions
import java.io.File
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The settings of the app in Google Drive: saving them, finding them on another install, restoring them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 34], application = android.app.Application::class)
class DriveBackupTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settings get() = context.getSharedPreferences("settings_prefs", 0)
    private val look get() = context.getSharedPreferences("spotishit_themes", 0)
    private val drive = FakeDrive()
    private val api = drive.api()

    @Before
    fun clear() {
        ReflectionHelpers.setStaticField(android.os.Build::class.java, "MANUFACTURER", "samsung")
        ReflectionHelpers.setStaticField(android.os.Build::class.java, "MODEL", "SM-S931U")
        settings.edit().clear().commit()
        look.edit().clear().commit()
        DriveRestore.clear(context)
        newInstall()
    }

    /** The app as it is after it was removed and installed again: it has another device number. */
    private fun newInstall() {
        context.getSharedPreferences("spotishit_drive", 0).edit().clear().commit()
        DriveStore.resetForTest()
    }

    private fun backups() = drive.files.values.filter { it.marks.optString("kind") == "backup" }

    @Test
    fun onePhoneKeepsOneBackup() {
        settings.edit().putBoolean("autoplay_similar", true).commit()
        assertTrue(DriveBackup.changed(context))
        DriveBackup.save(context, api)
        assertFalse(DriveBackup.changed(context))
        settings.edit().putBoolean("autoplay_similar", false).commit()
        assertTrue(DriveBackup.changed(context))
        DriveBackup.save(context, api)

        assertEquals(listOf("Spotishit/Backups/Samsung SM-S931U settings.json"), backups().map(drive::place))
        assertTrue(DriveBackup.others(context, api).isEmpty())
        assertTrue(DriveStore.now(context).savedAt > 0L)
    }

    @Test
    fun theKeysLieWhereOnlyTheAppReadsThem() {
        DriveBackup.save(context, api)
        val keys = drive.files.values.single { it.marks.optString("kind") == "keys" }
        assertTrue(keys.hidden)
        assertTrue(drive.files.values.filter { it !== keys }.none { it.hidden })
        assertFalse(backups().single().hidden)
        assertFalse("scrobbling" in String(backups().single().content))
        assertTrue("scrobbling" in String(keys.content))
    }

    @Test
    fun aNoteOfAnExtensionWaitsAndASettingDoesNot() {
        val songs = (1..40).associate { "m.song$it" to "F\t$it" }
        fun settings(more: Map<String, String>) = ExtensionNotes.without(org.json.JSONObject(more).toString())
        val signedIn = mapOf("tidal.access" to "a", "tidal.user" to "b", "hint" to "c")
        assertEquals(settings(signedIn), settings(signedIn + songs))
        assertFalse(settings(signedIn) == settings(signedIn + ("tidal.access" to "d") + songs))

        val hour = 3_600_000L
        assertTrue(KeysPart.due("old", "new", 0L))
        assertTrue(KeysPart.due("entered notes", "changed notes", 0L))
        assertFalse(KeysPart.due("entered notes", "entered more", hour - 1))
        assertTrue(KeysPart.due("entered notes", "entered more", hour))
        assertTrue(KeysPart.due("entered notes", "entered more", -1L))
        assertFalse(KeysPart.due("entered notes", "entered notes", hour))
    }

    @Test
    fun aNewInstallFindsTheBackupAndGoesOnWithIt() {
        settings.edit().putBoolean("skip_unavailable", false).commit()
        DriveBackup.save(context, api)
        newInstall()
        settings.edit().clear().commit()

        val found = DriveBackup.others(context, api).single()
        assertEquals("Samsung SM-S931U", found.model)
        DriveBackup.restore(context, api, found, goOn = true)
        assertFalse(settings.getBoolean("skip_unavailable", true))

        // Until the app started again, the phone holds less than the backup, so nothing is saved.
        assertTrue(DriveRestore.waits(context))
        assertFalse(DriveBackup.changed(context))
        val before = drive.requests.size
        DriveBackup.save(context, api, everything = true)
        assertEquals(before, drive.requests.size)

        // Then the same phone replaces its earlier backup instead of adding a second one.
        DriveRestore.clear(context)
        DriveBackup.save(context, api)
        assertEquals(1, backups().size)
    }

    @Test
    fun anotherPhoneKeepsItsOwnBackup() {
        DriveBackup.save(context, api)
        newInstall()
        ReflectionHelpers.setStaticField(android.os.Build::class.java, "MODEL", "SM-X910")
        DriveBackup.restore(context, api, DriveBackup.others(context, api).single())
        DriveRestore.clear(context)
        DriveBackup.save(context, api)
        assertEquals(setOf("Samsung SM-S931U settings.json", "Samsung SM-X910 settings.json"), backups().map { it.name }.toSet())
        assertEquals("Samsung SM-X910", DriveBackup.all(api).first().model)
    }

    private fun saved(model: String, listener: String) = DriveBackup.Found("7", model, model, "2026-12-23", listener, emptyMap())

    @Test
    fun aNewInstallIsOfferedTheBackupOfTheSamePhoneFirst() {
        val tablet = saved("Samsung SM-X910", "ada")
        val phone = saved("Samsung SM-S931U", "ada")
        assertEquals(phone, DriveBackup.suggested(listOf(tablet, phone), used = false, listener = "ada"))
        assertEquals(tablet, DriveBackup.suggested(listOf(tablet), used = false, listener = "ada"))
    }

    @Test
    fun aPhoneThatIsUsedOrOfSomebodyElseGoesOnWithWhatItHas() {
        val phone = saved("Samsung SM-S931U", "ada")
        assertNull(DriveBackup.suggested(listOf(phone), used = true, listener = "ada"))
        assertNull(DriveBackup.suggested(listOf(phone), used = false, listener = "ben"))
        assertEquals(phone, DriveBackup.suggested(listOf(phone, saved("Samsung SM-S931U", "")), used = false, listener = "ada"))
        assertNull(DriveBackup.suggested(emptyList(), used = false, listener = "ada"))
    }

    @Test
    fun onlyTheChosenPartsAreTaken() {
        settings.edit().putBoolean("skip_unavailable", false).putString("spicy_lyrics_style", "theirs").commit()
        look.edit().putString("theme", "theirs").commit()
        DriveBackup.save(context, api)
        newInstall()
        settings.edit().putBoolean("skip_unavailable", true).putString("spicy_lyrics_style", "mine").commit()
        look.edit().putString("theme", "mine").commit()

        val found = DriveBackup.others(context, api).single()
        DriveBackup.restore(context, api, found, setOf(SettingsPart))
        assertFalse(settings.getBoolean("skip_unavailable", true))
        assertEquals("mine", settings.getString("spicy_lyrics_style", ""))
        assertEquals("mine", look.getString("theme", ""))

        settings.edit().putBoolean("skip_unavailable", true).commit()
        DriveBackup.restore(context, api, found, setOf(AppearancePart))
        assertTrue(settings.getBoolean("skip_unavailable", false))
        assertEquals("theirs", settings.getString("spicy_lyrics_style", ""))
        assertEquals("theirs", look.getString("theme", ""))
    }

    @Test
    fun theBackupOfAnotherPhoneCanBeRemoved() {
        DriveBackup.save(context, api)
        newInstall()
        DriveBackup.save(context, api)
        DriveBackup.remove(api, DriveBackup.others(context, api).single())
        assertTrue(DriveBackup.others(context, api).isEmpty())
        assertEquals(1, backups().size)
        assertEquals(1, DriveBackup.all(api).size)
    }

    @Test
    fun theListeningHistoryComesBackAtTheNextStart() {
        val month = File(context.filesDir, "listening/2026-11.json")
        val current = File(context.filesDir, "listening/2026-12.json")
        month.parentFile!!.mkdirs()
        month.writeText("a month of songs")
        current.writeText("some songs")
        DriveBackup.save(context, api)

        newInstall()
        month.delete()
        // The phone already holds more of this month than the backup.
        current.writeText("some songs and one more")
        DriveBackup.restore(context, api, DriveBackup.others(context, api).single())
        assertFalse(month.exists())
        DriveRestore.finish(context)
        assertEquals("a month of songs", month.readText())
        assertEquals("some songs and one more", current.readText())
        assertFalse(DriveRestore.listening(context).exists())
    }

    @Test
    fun songsAddedToAPlaylistOfSomebodyElseComeBack() {
        val playlist = "37i9dQZF1DXcBWIGoYBM5M"
        val song = songRow("4uLU6hMCjMI75M1A2tKUQC", "", "Song", "Ada", "First", "", explicit = false, durationMs = 180_000, addedAt = 1_000L)
        Additions.add(context, playlist, listOf(Addition(song)))
        DriveBackup.save(context, api)

        newInstall()
        Additions.remove(context, playlist, setOf(song.additionKey))
        assertTrue(Additions.of(playlist).isEmpty())
        DriveBackup.restore(context, api, DriveBackup.others(context, api).single())
        assertEquals(listOf("Song"), Additions.of(playlist).map { it.song.title })
        Additions.remove(context, playlist, setOf(song.additionKey))
    }

    @Test
    fun theHistoryIsSavedAgainAfterAWhileOnly() {
        DriveBackup.save(context, api)
        val history = File(context.filesDir, "listening-history.json")
        history.writeText("another song")
        assertFalse(DriveBackup.changed(context))
        context.getSharedPreferences("spotishit_drive", 0).edit()
            .putLong("saved_at_listening", System.currentTimeMillis() - 2L * 60L * 60L * 1000L).commit()
        assertTrue(DriveBackup.changed(context))
    }

    @Test
    fun aFileOfAnEarlierVersionIsRenamedAndMoved() {
        val label = DriveLabel("Samsung SM-S931U.json", mapOf(DriveApi.KIND to "backup", "device" to DriveStore.device(context)), "root")
        api.write(label, "{}".toRequestBody())
        DriveBackup.save(context, api)
        assertEquals(listOf("Spotishit/Backups/Samsung SM-S931U settings.json"), backups().map(drive::place))
    }

    @Test
    fun extensionsThatCouldNotBeInstalledWaitForTheNextStart() {
        val missing = SyncedExtensions(bundles = listOf(SyncedBundleExtension(id = "one", kvJson = "{\"key\":\"1\"}")))
        DriveRestore.installLater(context, SyncedExtensions(bundles = missing.bundles + SyncedBundleExtension(id = "two")))
        DriveRestore.settle(context, missing)
        assertTrue(DriveRestore.waits(context))
        // One that the store does not have any more does not keep the phone from saving for good.
        DriveRestore.settle(context, missing)
        DriveRestore.settle(context, missing)
        assertFalse(DriveRestore.waits(context))

        DriveRestore.installLater(context, missing)
        DriveRestore.settle(context, SyncedExtensions())
        assertFalse(DriveRestore.waits(context))
    }

    private fun kinds() = drive.files.values.map { it.marks.optString("kind") }.filter { it in KINDS }.sorted()

    @Test
    fun aPartRemovedInDriveIsSavedAgain() {
        DriveBackup.save(context, api)
        // The listener clears up the folder; only one of the parts changes afterwards.
        drive.files.values.removeAll { it.marks.optString("kind") in KINDS }
        settings.edit().putBoolean("autoplay_similar", true).commit()
        DriveBackup.save(context, api)
        assertEquals(KINDS, kinds())
    }

    @Test
    fun aHistoryThatEndsTooEarlyIsRefusedWhereverItEnds() {
        for (month in listOf("2026-11", "2026-12")) {
            File(context.filesDir, "listening/$month.json").apply { parentFile!!.mkdirs() }.writeText("songs of $month ".repeat(20))
        }
        val whole = ListeningPart.collect(context)
        ListeningPart.restore(context, whole)
        val taken = whole.indices.filter { end -> runCatching { ListeningPart.restore(context, whole.copyOf(end)) }.isSuccess }
        assertEquals(emptyList<Int>(), taken)
    }

    @Test
    fun aPartThatCouldNotBeReadIsNotWrittenOver() {
        val month = File(context.filesDir, "listening/2026-11.json")
        month.parentFile!!.mkdirs()
        month.writeText("a month of songs ".repeat(200))
        DriveBackup.save(context, api)
        val listening = drive.files.values.single { it.marks.optString("kind") == "listening" }
        // Not all of the file can be unpacked, for example because the storage of the phone is full.
        val content = listening.content.copyOf(listening.content.size / 2)
        listening.content = content

        newInstall()
        month.delete()
        DriveBackup.restore(context, api, DriveBackup.others(context, api).single(), goOn = true)
        DriveRestore.finish(context)
        DriveRestore.clear(context)
        DriveBackup.save(context, api)
        assertTrue(content.contentEquals(listening.content))
    }

    @Test
    fun twoSavesAtOnceMakeOneBackup() {
        var other: Thread? = null
        drive.onUpload = {
            // The listener taps "Back up now" while the first backup is being sent.
            if (other == null) {
                other = Thread { DriveBackup.save(context, api, everything = true) }.apply { start(); join(1_500L) }
            }
        }
        DriveBackup.save(context, api)
        other!!.join()
        assertEquals(KINDS, kinds())
    }

    @Test
    fun aPhoneSetUpFromAnotherOneHasABackupOfItsOwn() {
        val id = android.provider.Settings.Secure.ANDROID_ID
        android.provider.Settings.Secure.putString(context.contentResolver, id, "old phone")
        DriveBackup.save(context, api)
        val first = DriveStore.device(context)
        assertEquals(first, DriveStore.device(context))
        // Android copied the data of the app to a new phone; the old one stays in use.
        android.provider.Settings.Secure.putString(context.contentResolver, id, "new phone")
        assertTrue(first != DriveStore.device(context))
        DriveBackup.save(context, api)
        assertEquals(2, DriveBackup.all(api).size)
        assertEquals(KINDS.size * 2, kinds().size)
    }

    private companion object {
        val KINDS = listOf("appearance", "backup", "extensions", "keys", "listening", "playlists")
    }
}
