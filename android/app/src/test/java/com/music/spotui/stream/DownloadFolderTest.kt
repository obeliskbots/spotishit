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

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import com.music.spotui.BuildConfig
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.addDownload
import com.music.spotui.data.preferences.downloadedTrackIds
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.indexedDownload
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.KeptDownloadSync
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.drive.online
import com.music.spotui.lossless.SyntheticAlac
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.tvsync.PairedPhone
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.PhoneCompanionServer
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.tvsync.PhoneLanDataSource
import com.music.spotui.tvsync.TvSyncCrypto
import com.music.spotui.tvsync.TvSyncSnapshotBuilder
import com.music.spotui.tvsync.TvSyncStore
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Downloads in a folder that the listener chose, here on an SD card ([CardProvider]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadFolderTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var card: CardProvider
    private val sound = ByteArray(200_000) { (it * 31).toByte() }

    @Before
    fun insertCard() {
        card = CardProvider.insert(temporary.newFolder("card"))
    }

    @After
    fun forget() {
        card.out = false
        getIndexedDownloadEntries(context).forEach { (song, _) -> removeDownload(context, song.id.toString()) }
        DownloadFolder.choose(context, null)
    }

    private fun song(id: Int, title: String = "Song $id") =
        SongsModel(id = id, title = title, album = "Album", singer = "Ada", coverUri = "", url = "spotify:track:" + "a".repeat(20) + "%02d".format(id))

    private fun arrived(name: String = "arrived.bin") = File(temporary.root, name).apply { writeBytes(sound) }

    private fun save(song: SongsModel): String? = DownloadFolder.save(context, song, arrived(), File("x.mp3"))

    private fun onCard(song: SongsModel): String = checkNotNull(save(song))

    private fun saved(song: SongsModel) = song.id in downloadedTrackIds(context, listOf(song))

    @Test
    fun withoutAChoiceNothingChanges() {
        assertNull(DownloadFolder.chosen(context))
        assertNull(DownloadFolder.name(context))
        assertFalse(DownloadFolder.unavailable(context))
        assertFalse(DownloadFolder.takes(context, song(1), ProviderDefaults.QOBUZ_ID))
        assertNull(save(song(1)))
        assertEquals(MusicFolder.folder(context), MusicFolder.place(context))
        assertTrue(card.names.isEmpty())
    }

    @Test
    fun aSongIsSavedInTheFolderAndPlaysFromThere() {
        assertTrue(DownloadFolder.take(context, CardProvider.TREE))
        val song = song(1)
        val address = onCard(song)

        assertEquals(1, card.names.size)
        assertEquals("Song 1 - Ada [1].mp3", card.names.single())
        assertTrue(isDownloaded(context, song))
        assertTrue(saved(song))
        assertEquals(address, savedPlaybackPath(context, song, song.url))
        assertEquals(listOf(address), getDownloadedEntries(context).map { it.second })
        assertArrayEquals(card.music.listFiles()!!.single().readBytes(), context.contentResolver.openInputStream(Uri.parse(address))!!.readBytes())
        assertFalse("the file that arrived is used up", File(temporary.root, "arrived.bin").exists())
        assertEquals("SD card/Music", DownloadFolder.name(context))
        assertEquals("SD card/Music", MusicFolder.place(context))
    }

    @Test
    fun filesOfEveryExtensionUseTheFolder() {
        DownloadFolder.take(context, CardProvider.TREE)
        for (source in listOf(ProviderDefaults.QOBUZ_ID, ProviderDefaults.YOUTUBE_ID, ProviderDefaults.DIRECT_ID, ProviderDefaults.NOTEBURNER_ID, ProviderDefaults.CYAN_ID, "com.example.unknown")) {
            assertTrue(source, DownloadFolder.takes(context, song(1), source))
        }
        for (source in listOf("", null)) {
            assertFalse("$source", DownloadFolder.takes(context, song(1), source))
        }
    }

    @Test
    fun aCardThatIsOutHidesItsSongsAndForgetsNone() {
        DownloadFolder.take(context, CardProvider.TREE)
        val song = song(1)
        val address = onCard(song)

        card.out = true
        DownloadRecognition.refresh(context)
        assertFalse(isDownloaded(context, song))
        assertFalse(saved(song))
        assertNull(savedPlaybackPath(context, song, song.url))
        assertTrue(DownloadFolder.unavailable(context))
        assertEquals(address, indexedDownload(context, "1")?.second)

        card.out = false
        DownloadRecognition.refresh(context)
        assertTrue(isDownloaded(context, song))
        assertTrue(saved(song))
        assertEquals(address, savedPlaybackPath(context, song, song.url))
        assertFalse(DownloadFolder.unavailable(context))
    }

    @Test
    fun aCardPulledOutUnnoticedDoesNotStopTheSong() {
        DownloadFolder.take(context, CardProvider.TREE)
        val song = song(1)
        onCard(song)
        card.out = true
        assertNull("the song is asked from its source instead", savedPlaybackPath(context, song, song.url))
    }

    /** The TV waits a second and a half for the answer, and less than four with a second try. */
    @Test
    fun thePairedTvLearnsAtOnceThatASongIsInTheFolder() {
        assertTrue(DownloadFolder.take(context, CardProvider.TREE))
        val address = onCard(song(1))
        card.opening = { Thread.sleep(5_000) }
        val key = TvSyncCrypto.encodeBase64Url(TvSyncCrypto.randomBytes(32))
        TvSyncStore.upsertPairedTv(context, PairedTv("pair", "tv", "TV", "127.0.0.1", 1, key, 0L))
        val phone = PairedPhone("pair", "phone", "Phone", "127.0.0.1", PhoneCompanionServer.ensureStarted(context), key, 0L)
        try {
            val offered = TvSyncSnapshotBuilder.collectDownloads(context).single()
            val confirmed = PhoneDownloadCatalog.probeTrackAvailability(context, phone, offered)
            assertNotNull("the phone counts as unreachable", confirmed)
            assertEquals(DownloadFolder.find(context, address)!!.bytes, confirmed!!.contentLength)
            assertEquals(offered.mimeType, confirmed.mimeType)
            assertEquals(offered.qualityLabel, confirmed.qualityLabel)
        } finally {
            PhoneCompanionServer.stop()
            PhoneDownloadCatalog.markPhoneReachable()
            card.opening = {}
        }
    }

    /** The whole song was copied to the phone before the TV got its first byte. */
    @Test
    fun aSongInTheFolderIsSentToTheTvStraightFromThere() {
        assertTrue(DownloadFolder.take(context, CardProvider.TREE))
        onCard(song(1))
        val whole = card.music.listFiles()!!.single().readBytes()
        val key = TvSyncCrypto.encodeBase64Url(TvSyncCrypto.randomBytes(32))
        TvSyncStore.upsertPairedTv(context, PairedTv("pair", "tv", "TV", "127.0.0.1", 1, key, 0L))
        val phone = PairedPhone("pair", "phone", "Phone", "127.0.0.1", PhoneCompanionServer.ensureStarted(context), key, 0L)
        try {
            val offered = TvSyncSnapshotBuilder.collectDownloads(context).single()
            val confirmed = checkNotNull(PhoneDownloadCatalog.probeTrackAvailability(context, phone, offered))
            fun read(from: Long, length: Long): ByteArray {
                val source = PhoneLanDataSource(confirmed)
                val got = java.io.ByteArrayOutputStream()
                try {
                    source.open(DataSpec(Uri.parse("spotishit-phone://song"), from, length))
                    val buffer = ByteArray(8_192)
                    while (true) {
                        val n = source.read(buffer, 0, buffer.size)
                        if (n < 0) break
                        got.write(buffer, 0, n)
                    }
                } finally {
                    source.close()
                }
                return got.toByteArray()
            }
            assertArrayEquals(whole, read(0L, C.LENGTH_UNSET.toLong()))
            assertArrayEquals(whole.copyOfRange(150_000, whole.size), read(150_000L, C.LENGTH_UNSET.toLong()))
            assertArrayEquals(whole.copyOfRange(70_001, 170_002), read(70_001L, 100_001L))
            assertTrue("a copy was made", File(context.cacheDir, "folder-songs").list().isNullOrEmpty())
        } finally {
            PhoneCompanionServer.stop()
            PhoneDownloadCatalog.markPhoneReachable()
        }
    }

    /** Without a record of its source, an ALAC song in the folder was called AAC. */
    @Test
    fun theFormatOfAnMp4SongInTheFolderIsReadFromIt() {
        assertTrue(DownloadFolder.take(context, CardProvider.TREE))
        val lossless = song(1)
        val lossy = song(2)
        val samples = arrayOf(IntArray(9_000) { it % 500 }, IntArray(9_000) { -it % 500 })
        val alac = File(temporary.root, "alac.bin").apply { writeBytes(SyntheticAlac.fragmented(samples, 44_100, 16)) }
        val first = checkNotNull(DownloadFolder.save(context, lossless, alac, File("x.m4a")))
        val second = checkNotNull(DownloadFolder.save(context, lossy, arrived(), File("x.m4a")))
        assertEquals("ALAC" to true, DownloadSources.formatOfFile(context, first))
        assertEquals("AAC" to false, DownloadSources.formatOfFile(context, second))
        // A list that has only the names called both compressed.
        assertEquals(mapOf(first to true, second to false), DownloadFolder.candidates(context).associate { it.path to it.lossless })
    }

    @Test
    fun aKeptListWaitsForTheCard() {
        DownloadFolder.take(context, CardProvider.TREE)
        val there = song(1)
        val new = song(2)
        val songs = listOf(there, new)
        onCard(there)
        card.out = true
        DownloadRecognition.refresh(context)
        online(context)
        KeptDownloads.setWifiOnly(context, false)
        KeptDownloads.keep(context, KeptDownloads.PLAYLIST, "list", "List", "")
        KeptDownloadSync.onListShown(context, KeptDownloads.PLAYLIST, "list", songs, downloadedTrackIds(context, songs))
        await { SongPlayer.downloadFailure(new.url) != null }
        assertNotNull("a new song is asked for", SongPlayer.downloadFailure(new.url))
        assertNull("the song on the card is not", SongPlayer.downloadFailure(there.url))
    }

    @Test
    fun aSongRemovedWhileItsLosslessCopyIsFetchedStaysRemoved() {
        DownloadFolder.take(context, CardProvider.TREE)
        val kept = song(1)
        val removed = song(2)
        val songs = listOf(kept, removed).onEach { onCard(it) }
        setDownloadQuality(context, StreamQuality.LOSSLESS)
        val source = LosslessSource(songs.size)
        val host = PluginHost(context, builtInProviders = listOf(source))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        ProviderBridge.install(PluginProviderBridge(host))
        try {
            var ended = 0
            for (song in songs) SongPlayer.upgradeSong(song, context) { _, _ -> ended++ }
            await { source.asked.count == 0L }
            assertEquals(1, DownloadDeletion.delete(context, DownloadDeletion.targetsFor(context, listOf(removed))).removed)
            await { false }
            source.arrives.complete(Unit)
            await { ended == 2 }
            assertEquals(listOf("Song 1 - Ada [1].flac"), card.names)
            assertTrue(isDownloaded(context, kept))
            assertFalse(isDownloaded(context, removed))
            assertNull("its row shows no mark", com.music.spotui.downloads.DownloadActivity.row(removed.url).value)
        } finally {
            ProviderBridge.install(null)
            ReflectionHelpers.setField(SpotishitPlugins, "started", null)
            host.close()
            setDownloadQuality(context, StreamQuality.HIGH)
        }
    }

    /** A source with a lossless file of every song, which arrives once [arrives] says so. */
    private inner class LosslessSource(songs: Int) : BuiltInProvider {
        val asked = CountDownLatch(songs)
        val arrives = CompletableDeferred<Unit>()
        override val providerId = ProviderDefaults.QOBUZ_ID
        override val displayName = "Source"
        override val capabilities = setOf(ProviderCapability.DOWNLOAD)
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> {
            asked.countDown()
            arrives.await()
            FileOutputStream(request.targetFd!!.fileDescriptor).apply { write("fLaC".toByteArray() + sound) }.flush()
            callback.onCompleted(request.requestId, AudioMetadata(mimeType = "audio/flac", codec = "flac", container = "flac", bitDepth = 16, sampleRateHz = 44_100, lossless = true))
            return PluginHostResult.Success(Unit)
        }
    }

    /** Lets the app work until [done], or for a second and a half. */
    private fun await(done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_500)
        while (!done() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** With several downloads at once the folder is listed by one while another begins to write. */
    @Test
    fun aFileThatIsJustBeingMadeIsNoLeftover() {
        DownloadFolder.take(context, CardProvider.TREE)
        card.made = { DownloadFolder.refresh(context) }
        assertNotNull(save(song(1)))
        assertEquals(listOf("Song 1 - Ada [1].mp3"), card.names)
    }

    @Test
    fun aFolderThatCannotTakeTheSongKeepsIt() {
        DownloadFolder.take(context, CardProvider.TREE)
        card.full = true
        assertNull(save(song(1)))
        assertTrue("the song can go to the phone", File(temporary.root, "arrived.bin").exists())
        assertTrue("nothing is left behind: ${card.names}", card.names.isEmpty())
        card.full = false
        card.cut = true
        assertNull(save(song(2)))
        assertTrue("half a song is not kept: ${card.names}", card.names.isEmpty())
        assertTrue(getIndexedDownloadEntries(context).isEmpty())
        card.cut = false
        assertNotNull(save(song(3)))
    }

    @Test
    fun aFolderWithoutRenamingOrWritingWorksOrIsRefused() {
        card.renames = false
        DownloadFolder.take(context, CardProvider.TREE)
        onCard(song(1))
        assertEquals(1, card.names.size)
        assertTrue(card.names.single().endsWith(".mp3"))
        DownloadFolder.choose(context, null)
        card.writable = false
        assertFalse(DownloadFolder.take(context, CardProvider.TREE))
        assertNull(DownloadFolder.chosen(context))
    }

    @Test
    fun namesFitExFat() {
        DownloadFolder.take(context, CardProvider.TREE)
        onCard(song(1, "What? \"A/B\": <C> | D* \\ E"))
        onCard(song(2, "\uD83C\uDFB5".repeat(80)))
        assertEquals(2, card.names.size)
        assertTrue(card.names.all { name -> name.length < 200 && name.none { it in "\"*/:<>?\\|" } })
    }

    @Test
    fun aSongSavedAgainReplacesItsFile() {
        DownloadFolder.take(context, CardProvider.TREE)
        val song = song(1)
        onCard(song)
        PluginRoutes.beginRedownload(song.url, null)
        try {
            val again = checkNotNull(DownloadFolder.save(context, song, arrived(), File("x.flac")))
            assertEquals(1, card.names.size)
            assertTrue(card.names.single().endsWith(".flac"))
            assertEquals(again, savedPlaybackPath(context, song, song.url))
        } finally {
            PluginRoutes.endRedownload(song.url)
        }
    }

    @Test
    fun removingASongRemovesItsFile() {
        DownloadFolder.take(context, CardProvider.TREE)
        val song = song(1)
        onCard(song)
        onCard(song(2))
        removeDownload(context, "1")
        DownloadRecognition.refresh(context)
        assertFalse(isDownloaded(context, song))
        assertEquals(1, card.names.size)
        assertTrue(isDownloaded(context, song(2)))
    }

    @Test
    fun aHalfWrittenFileOfAnEndedAppIsSweptAndOtherFilesStay() {
        DownloadFolder.take(context, CardProvider.TREE)
        File(card.music, "Song - Ada [${"a".repeat(22)}].flac.part").writeText("half")
        File(card.music, "holiday.part").writeText("not ours")
        File(card.music, "cover.jpg").writeText("not ours")
        DownloadFolder.refresh(context)
        assertEquals(listOf("cover.jpg", "holiday.part"), card.names)
    }

    @Test
    fun songsFromBeforeAreFoundWhenTheAppIsNew() {
        DownloadFolder.take(context, CardProvider.TREE)
        val id = "b".repeat(22)
        File(card.music, "Old song - Ada [$id].flac").writeBytes(sound)
        DownloadRecognition.refresh(context)
        val song = SongsModel(id = 9, title = "Old song", album = "", singer = "Ada", coverUri = "", url = "spotify:track:$id")
        assertTrue(isDownloaded(context, song))
    }

    @Test
    fun downloadsMoveToTheCardAndBack() {
        val moves = song(1)
        val stays = song(2)
        val phone = File(context.filesDir, "downloads").apply { mkdirs() }
        for (song in listOf(moves, stays)) {
            val file = File(phone, "${song.id}.mp3").apply { writeBytes(sound) }
            addDownload(context, song, file.path)
        }
        com.music.spotui.downloads.DownloadSources.record(
            context, moves.url, ProviderDefaults.QOBUZ_ID,
            com.music.spotui.plugin.api.v1.AudioMetadata(mimeType = "audio/mpeg", codec = "mp3", container = "mp3"),
        )
        DownloadFolder.take(context, CardProvider.TREE)

        card.full = true
        assertEquals(DownloadFolder.Moved.FAILED, DownloadFolder.move(context, moves, File(phone, "1.mp3").path))
        assertTrue("a move that failed leaves the song", File(phone, "1.mp3").exists())
        assertTrue(isDownloaded(context, moves))

        card.full = false
        assertEquals(DownloadFolder.Moved.YES, DownloadFolder.move(context, moves, File(phone, "1.mp3").path))
        assertEquals(DownloadFolder.Moved.STAYS, DownloadFolder.move(context, stays, File(phone, "2.mp3").path))
        assertFalse(File(phone, "1.mp3").exists())
        assertTrue("a song that belongs to the app stays with it", File(phone, "2.mp3").exists())
        assertArrayEquals(sound, card.music.listFiles()!!.single().readBytes())
        val there = checkNotNull(indexedDownload(context, "1")).second
        assertTrue(DownloadFolder.isDocument(there))
        assertEquals(DownloadFolder.Moved.THERE, DownloadFolder.move(context, moves, there))

        DownloadFolder.choose(context, null)
        assertTrue("a song saved in the folder before stays there", isDownloaded(context, moves))
    }

    @Test
    fun aTelevisionGetsTheSongAsAFile() {
        DownloadFolder.take(context, CardProvider.TREE)
        val addresses = (1..3).map { onCard(song(it)) }
        val files = addresses.map { checkNotNull(DownloadFolder.asFile(context, it)) }
        assertArrayEquals(card.music.listFiles()!!.first { "Song 3" in it.name }.readBytes(), files.last().readBytes())
        assertEquals("two copies stay in the cache", 2, files.last().parentFile!!.list()!!.size)
        card.out = true
        DownloadFolder.refresh(context)
        assertNull(DownloadFolder.asFile(context, addresses.first()))
    }

    /** A television has no page for picking a folder, so it shows no choice with a single answer. */
    @Test
    fun thePlaceIsAChoiceOnPhonesOnly() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val content = LinearLayout(activity)
        MusicFolder.page(activity, object : SoundSettings.Host {
            override fun open(title: String?, parent: String?, build: Runnable) = build.run()
            override fun content() = content
        }, "Data and storage")
        val offered = listOf("Phone", "Choose folder").filter { name ->
            val found = ArrayList<View>()
            content.findViewsWithText(found, name, View.FIND_VIEWS_WITH_TEXT)
            found.any { (it as? TextView)?.text?.toString() == name }
        }
        assertEquals(if (BuildConfig.IS_TV) emptyList() else listOf("Phone", "Choose folder"), offered)
    }
}
