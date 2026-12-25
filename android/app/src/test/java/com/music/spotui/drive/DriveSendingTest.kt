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

import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import android.os.Looper
import android.os.PersistableBundle
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.data.preferences.setWifiQuality
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.downloads.withPlaylist
import com.music.spotui.net.MeteredNetwork
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.SourceTimings
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.stream.SongSources
import com.music.spotui.update.AppNotice
import com.music.spotui.update.ConnectivitySnapshot
import com.music.spotui.update.NetworkBannerState
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkState
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/** Played songs on their way from the playback cache to Google Drive. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DriveSendingTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val drive = FakeDrive()
    private val api = drive.api()
    private val facade = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private var previous: Any? = null
    private lateinit var cache: SimpleCache

    @Before
    fun setUp() {
        cache = SimpleCache(File(context.cacheDir, "sending-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        // Work that the test before left behind may be opening the app's own cache at this moment.
        synchronized(PlaybackCache) {
            previous = facade.get(PlaybackCache)
            facade.set(PlaybackCache, cache)
        }
        context.getSharedPreferences("spotishit_drive", 0).edit().clear().commit()
        DriveStore.resetForTest()
        DriveSongs.forget(context)
        DriveStore.update(context) { it.copy(connected = true) }
        ReflectionHelpers.setField(Drive, "requests", api)
        DriveSongs.againMs = LongArray(4) { 1L }
        online(context)
        setDownloadQuality(context, StreamQuality.HIGH)
    }

    @After
    fun tearDown() {
        metered(null)
        facade.set(PlaybackCache, previous)
        cache.release()
        ReflectionHelpers.setField(CachedSongIndex, "songs", null)
        ReflectionHelpers.setField(Drive, "requests", null)
    }

    private fun id(name: String) = name.padEnd(22, 'x')

    /** The song [name] as the phone holds it in full after it was played, from a source that was slow. */
    private fun played(name: String, bytes: Int, waitedMs: Long = 5_000L, provider: String = ProviderDefaults.YOUTUBE_ID) {
        val key = PlaybackCache.extensionKey(provider, "HIGH", "spotify:track:${id(name)}", "asset")
        val hole = cache.startReadWrite(key, 0L, bytes.toLong())
        val file = cache.startFile(key, 0L, bytes.toLong())
        file.writeBytes(ByteArray(bytes))
        cache.commitFile(file, bytes.toLong())
        cache.releaseHoleSpan(hole)
        PlaybackCache.recordContentLength(context, key, bytes.toLong())
        val song = DriveCopies.song(id(name), name, "Ada", "First", "", 180_000, explicit = false)
        File(context.filesDir, "cached-songs.json").writeText(JSONArray().put(CachedSongIndex.toJson(song)).toString())
        ReflectionHelpers.setField(CachedSongIndex, "songs", null)
        DriveSongs.waited(context, id(name), provider, waitedMs)
    }

    /** The song [name] in Drive, sent by another phone of the listener. */
    private fun sentByAnotherPhone(name: String, bytes: Int = 10) = api.send(
        DriveLabel(
            "$name.m4a",
            mapOf(
                DriveApi.KIND to "song", "track" to id(name), "source" to ProviderDefaults.YOUTUBE_ID, "tier" to "HIGH",
                "rules" to rules(), "asset" to "drive-$name", "container" to "m4a", "ms" to "180000",
            ),
            "folder",
            description = "$name\nAda\nFirst",
        ),
        ByteArray(bytes).toRequestBody("audio/mp4".toMediaType()),
    )

    private fun rules() =
        PlaybackCache.nameOf(PlaybackCache.extensionKey(ProviderDefaults.YOUTUBE_ID, "HIGH", "spotify:track:${id("any")}", "a"))!!.rules

    private fun inDrive() = drive.files.values.filter { it.marks.optString("kind") == "song" }.map { it.marks.getString("track").trimEnd('x') }

    private fun send() = DriveSongs.send(context, api) { false }

    @Test
    fun aPlayedSongIsSentOnce() {
        played("new", 1_000)
        repeat(2) { send() }
        assertEquals(listOf("new"), inDrive())
        assertEquals(1, DriveStore.now(context).songs)
    }

    @Test
    fun aPhoneWithASmallerLimitLeavesTheSongsOfAnotherPhone() {
        for (n in 1..5) sentByAnotherPhone("$n", 4_000)
        // This phone may use half of what the other one filled.
        DriveStore.update(context) { it.copy(chosenRoom = 10_000L) }
        played("new", 1_000)
        send()
        assertTrue("new" in inDrive())
        // Only as much makes room as the new song takes.
        assertEquals(5, inDrive().size)
    }

    @Test
    fun aListWithoutASongForDriveSaysSo() {
        // Without an activity on screen the messages stay in the waiting list, where they can be read.
        val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")
        waiting.clear()
        val local = song("local").copy(spotifyTrackId = "", url = "content://media/external/audio/media/62")
        DriveDownloads.show(context, listOf(local), null, null, "Mine", "")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Nothing to send"), waiting.map { it.text })
        waiting.clear()
    }

    private fun song(name: String) = DriveCopies.song(id(name), name, "Ada", "First", "", 180_000, explicit = false)

    /** Puts the song [name] into Drive at the listener's wish, and returns why that did not work. */
    private fun choose(name: String, tier: String = "HIGH"): String? =
        runBlocking { DriveDownloads.put(context, song(name), tier, chosen = true) }

    @Test
    fun aSongChosenByHandIsSentFromThePhone() {
        played("song", 1_000)
        assertNull(choose("song"))
        assertEquals(listOf("song"), inDrive())
        assertTrue(DriveCopies.all(context).single().chosen)
        assertTrue(DriveDownloads.holds(context, song("song"), "HIGH"))
        // The played song is there already.
        send()
        assertEquals(1, inDrive().size)
    }

    @Test
    fun choosingASongThatIsThereSendsNothing() {
        played("song", 1_000)
        send()
        assertTrue(!DriveCopies.all(context).single().chosen)
        val uploads = drive.requests.count { it.contains("/upload/") }
        assertNull(choose("song"))
        assertEquals(uploads, drive.requests.count { it.contains("/upload/") })
        assertTrue(DriveCopies.all(context).single().chosen)
        DriveSongs.refresh(context, api)
        assertTrue("another phone sees it too", DriveCopies.all(context).single().chosen)
    }

    @Test
    fun aChosenSongGivesWayToNone() {
        played("mine", 6_000)
        assertNull(choose("mine"))
        DriveStore.update(context) { it.copy(chosenRoom = 10_000L) }
        played("new", 6_000)
        send()
        assertEquals(listOf("mine"), inDrive())
        assertEquals(DriveDownloads.LIMIT, choose("new"))
    }

    @Test
    fun aSongIsNotFetchedWhenTheChosenOnesFillTheRoom() {
        played("mine", 6_000)
        assertNull(choose("mine"))
        DriveStore.update(context) { it.copy(chosenRoom = 7_000_000L) }
        // Three minutes with 320 kbps take 7.2 MB. Without a source the other reason would be given.
        assertEquals(DriveDownloads.LIMIT, runBlocking { DriveDownloads.put(context, song("nowhere"), "320", chosen = true) })
        DriveStore.update(context) { it.copy(chosenRoom = 8_000_000L) }
        assertEquals("No download source has this track.", runBlocking { DriveDownloads.put(context, song("nowhere"), "320", chosen = true) })
    }

    @Test
    fun aFullAccountIsToldFromAReachedLimit() {
        played("song", 1_000)
        drive.refuses = "storageQuotaExceeded"
        assertEquals(DriveDownloads.FULL, choose("song"))
    }

    @Test
    fun aFullAccountIsToldAlsoWhileOtherWorkSucceeds() {
        played("song", 1_000)
        drive.refuses = "storageQuotaExceeded"
        val other = CoroutineScope(Dispatchers.Unconfined).launch {
            DriveStore.state(context).collect { if (it.problem != null) DriveStore.update(context) { now -> now.copy(problem = null) } }
        }
        assertEquals(DriveDownloads.FULL, choose("song"))
        other.cancel()
    }

    /** The question about the room of the account, which follows a refusal, hid the refusal when it failed. */
    @Test
    fun aFullAccountIsToldAlsoWhenItsRoomCannotBeRead() {
        played("song", 1_000)
        drive.refuses = "storageQuotaExceeded"
        drive.aboutFails = true
        assertEquals(DriveDownloads.FULL, choose("song"))
        assertEquals(DriveStore.Problem.FULL, DriveStore.now(context).problem)
    }

    @Test
    fun aSongThatCannotBeSentSaysWhy() {
        assertEquals("No download source has this track.", choose("nowhere"))
        played("song", 1_000)
        drive.accepted = emptySet()
        assertEquals(DriveDownloads.NOT_REACHED, choose("song"))
        assertEquals(emptyList<String>(), inDrive())
    }

    @Test
    fun aSongTakenOutIsNotSentAgain() {
        played("song", 1_000)
        choose("song")
        var gone = -1
        DriveDownloads.remove(context, listOf(song("song"))) { gone = it }
        val end = System.currentTimeMillis() + 5_000L
        while (gone < 0 && System.currentTimeMillis() < end) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(1, gone)
        assertEquals(emptyList<String>(), inDrive())
        send()
        assertEquals(emptyList<String>(), inDrive())
    }

    @Test
    fun aLowerLimitTakesTheSongsWorthLeast() {
        for (n in 1..5) sentByAnotherPhone("$n", 4_000)
        DriveSongs.refresh(context, api)
        DriveStore.update(context) { it.copy(chosenRoom = 10_000L) }
        DriveSongs.shrink(context, api)
        assertEquals(2, inDrive().size)
        assertEquals(8_000L, DriveStore.now(context).songBytes)
    }

    @Test
    fun aSongThatAnotherPhoneSentMeanwhileIsNotSentAgain() {
        DriveSongs.refresh(context, api)
        sentByAnotherPhone("song")
        played("song", 1_000)
        send()
        assertEquals(listOf("song"), inDrive())
        assertEquals("drive-song", DriveCopies.all(context).single().name.asset)
    }

    @Test
    fun aSongSentWhileTheListIsReadStaysInIt() {
        var sent = false
        val reading = drive.api {
            if (!sent) {
                sent = true
                DriveCopies.add(
                    context,
                    DriveCopy(
                        file = "just-sent",
                        name = PlaybackCache.CopyName(ProviderDefaults.YOUTUBE_ID, "HIGH", id("new"), rules(), "drive-new"),
                        song = DriveCopies.song(id("new"), "new", "Ada", "First", "", 180_000, explicit = false),
                        bytes = 10L, container = "m4a", quality = "", waitedMs = 0L, sentAt = 0L,
                    ),
                )
            }
            "token"
        }
        DriveSongs.refresh(context, reading)
        assertEquals(listOf("just-sent"), DriveCopies.all(context).map { it.file })
        assertTrue(!DriveLeftOut.contains(context, id("new")))
    }

    /** Lets the main thread work until [done], for at most ten seconds. */
    private fun await(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000L
        while (!done() && System.currentTimeMillis() < end) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun aSongStoppedBeforeItsTurnEndsToo() {
        val ended = AtomicInteger()
        repeat(200) { n ->
            DriveDownloads.save(context, song("s$n")) { ended.incrementAndGet() }
            DriveDownloads.cancel(listOf(song("s$n").url))
        }
        await { ended.get() == 200 }
        assertEquals(200, ended.get())
    }

    @Test
    fun aSongOfTheNightIsNotFetchedWhenBetterOnesFillTheRoom() {
        played("loved", 6_000)
        send()
        DriveStore.update(context) { it.copy(chosenRoom = 7_000L) }
        fun night(tier: String) = runBlocking { DriveDownloads.put(context, song("nowhere"), tier, chosen = false) }
        // Without a source the other reason would be given.
        assertEquals(DriveDownloads.LIMIT, night("320"))
        assertEquals(listOf("loved"), inDrive())
    }

    @Test
    fun aReachedLimitEndsTheWorkOfTheNight() {
        played("mine", 6_000)
        assertNull(choose("mine"))
        DriveStore.update(context) { it.copy(chosenRoom = 7_000L) }
        val songs = listOf(song("a"), song("b"))
        assertEquals(0, runBlocking { DriveTasks.send(context, songs, DriveWish("320", chosen = true), most = 10) })
        assertEquals(0, runBlocking { DriveTasks.send(context, songs, DriveWish("320", chosen = false), most = 10) })
        assertTrue("they are looked for once there is room", songs.none { DriveNotFound.contains(context, it.spotifyTrackId) })
    }

    /** Asks a source that answers every download with [code], or no source, for a song of the night and tells whether it is set aside. */
    private fun isSetAsideAfter(code: Int?): Boolean {
        val source = object : BuiltInProvider {
            override val providerId = ProviderDefaults.YOUTUBE_ID
            override val displayName = "Source"
            override val capabilities = setOf(ProviderCapability.DOWNLOAD)
            override suspend fun canDownload(track: TrackDescriptor) = true
            override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback) =
                PluginHostResult.Failure(PluginHostError.PluginReported(providerId, PluginError(code = code!!, message = "")))
        }
        val host = PluginHost(context, builtInProviders = if (code == null) emptyList() else listOf(source))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        ProviderBridge.install(PluginProviderBridge(host))
        try {
            assertEquals(0, runBlocking { DriveTasks.send(context, listOf(song("rare")), DriveWish("320", chosen = true), most = 10) })
            return DriveNotFound.contains(context, id("rare"))
        } finally {
            ProviderBridge.install(null)
            ReflectionHelpers.setField(SpotishitPlugins, "started", null)
            host.close()
            context.getSharedPreferences("spotishit_drive_not_found", 0).edit().clear().commit()
        }
    }

    @Test
    fun onlyASongThatNoSourceHasIsSetAside() {
        assertTrue(isSetAsideAfter(ErrorCode.ERROR_NOT_FOUND))
        assertFalse("its source had no connection", isSetAsideAfter(ErrorCode.ERROR_NETWORK))
        assertFalse("no source was asked", isSetAsideAfter(null))
    }

    @Test
    fun aPauseOfASourceLeavesTheNightUnfinished() {
        // Drive has nothing to do for this phone, so the night begins and ends without a song.
        runBlocking { DriveTasks.night(context) }
        assertFalse(isSetAsideAfter(ErrorCode.ERROR_NETWORK))
        assertFalse("a source without a connection is asked with the next night", DriveTasks.sourcePaused)
        assertFalse(isSetAsideAfter(ErrorCode.ERROR_RATE_LIMITED))
        assertTrue("the rest follows in the same night", DriveTasks.sourcePaused)
    }

    @Test
    fun aFullAccountIsNotSentMoreSongs() {
        played("song", 1_000)
        DriveSongs.refresh(context, api)
        drive.used = 15_000_000_000L
        drive.refuses = "storageQuotaExceeded"
        assertEquals(DriveDownloads.FULL, choose("song"))
        // Without a source the other reason would be given.
        assertEquals(DriveDownloads.FULL, choose("nowhere", "320"))
        assertEquals(1, drive.requests.count { it.contains("/upload/") })
    }

    @Test
    fun roomThatWasMadeInTheAccountIsSeen() {
        drive.used = 15_000_000_000L
        DriveSongs.refresh(context, api)
        played("song", 1_000)
        assertEquals(DriveDownloads.LIMIT, choose("song"))
        drive.used = 4_000_000_000L
        ReflectionHelpers.setField(DriveSongs, "spaceAt", 0L)
        assertNull(choose("song"))
    }

    @Test
    fun nothingIsFetchedWithoutAccessToTheAccount() {
        ReflectionHelpers.setField(Drive, "requests", drive.api { null })
        // Without a source the other reason would be given.
        assertEquals(DriveDownloads.NOT_REACHED, choose("nowhere"))
    }

    @Test
    fun disconnectingEndsTheSongsOnTheirWay() {
        played("song", 1_000)
        drive.onUpload = { Drive.disconnect(context) }
        val saved = ArrayList<Boolean>()
        DriveDownloads.save(context, song("song")) { saved += it }
        await { saved.isNotEmpty() }
        assertEquals(listOf(false), saved)
        assertEquals(emptyList<DriveCopy>(), DriveCopies.all(context))
        val uploads = drive.requests.count { it.contains("/upload/") }
        assertEquals(DriveDownloads.NOT_REACHED, choose("song"))
        send()
        assertEquals(uploads, drive.requests.count { it.contains("/upload/") })
    }

    @Test
    fun manySongsAreTakenOutWithOneLookAtTheAccount() {
        val songs = (1..5).map { sentByAnotherPhone("$it"); song("$it") }
        DriveSongs.refresh(context, api)
        fun looks() = drive.requests.count { it.endsWith("/about") }
        val before = looks()
        var gone = -1
        DriveDownloads.remove(context, songs + song("never")) { gone = it }
        await { gone >= 0 }
        assertEquals(5, gone)
        assertEquals(before + 1, looks())
    }

    /** Each song used to write the whole list again. */
    @Test
    fun theListIsWrittenOnceForManySongsThatAreTakenOut() {
        for (n in 1..45) sentByAnotherPhone("$n")
        DriveSongs.refresh(context, api)
        val list = File(context.filesDir, "drive-songs.tsv")
        val lengths = LinkedHashSet<Int>()
        DriveSongs.discard(context, drive.api { lengths += list.readLines().filter(String::isNotEmpty).size; "token" }, DriveCopies.all(context))
        assertEquals(listOf(45, 25, 5, 0), lengths.toList())
        assertEquals(0, DriveStore.now(context).songs)
        assertTrue((1..45).all { DriveLeftOut.contains(context, id("$it")) })
    }

    @Test
    fun songsThatWereTakenOutBeforeAnInterruptionAreNotListedAnyMore() {
        for (n in 1..30) sentByAnotherPhone("$n")
        DriveSongs.refresh(context, api)
        var asked = 0
        val broken = drive.api { if (++asked > 25) null else "token" }
        assertThrows(IOException::class.java) { DriveSongs.discard(context, broken, DriveCopies.all(context)) }
        assertEquals(inDrive().toSet(), DriveCopies.all(context).mapTo(HashSet()) { it.song.title })
        assertTrue(DriveCopies.all(context).size in 1..29)
    }

    @Test
    fun aPhoneWithoutRoomSaysSoInTheWordsOfTheApp() {
        val full = IOException("write failed: ENOSPC (No space left on device)", ErrnoException("write", OsConstants.ENOSPC))
        assertEquals("Not enough storage", DriveDownloads.reason(IOException("Couldn't save the file.", full), 10L, 1_000L))
        assertEquals("Not enough storage", DriveDownloads.reason(IOException("Download failed. Try again."), 1_000L, 10L))
        assertEquals("Couldn't save the file.", DriveDownloads.reason(IOException("Couldn't save the file."), 10L, 1_000L))
    }

    @Test
    fun aKeptListMakesTheSongsThatAreThereItsOwn() {
        played("song", 1_000)
        send()
        assertTrue(!DriveCopies.all(context).single().chosen)
        runBlocking { DriveTasks.send(context, listOf(song("song")), DriveWish("HIGH", chosen = true), most = 10) }
        assertTrue(DriveCopies.all(context).single().chosen)
    }

    @Test
    fun theSongsOfADownloadedListThatAreThereStay() {
        played("song", 1_000)
        send()
        DriveDownloads.chosenToo(context, listOf(song("song"), song("nowhere")))
        await { DriveCopies.all(context).single().chosen }
        assertTrue(DriveCopies.all(context).single().chosen)
        // The other song is looked for as well; the next test starts once that has ended.
        val work = ReflectionHelpers.getField<CoroutineScope>(DriveDownloads, "scope").coroutineContext.job
        await { work.children.none() }
    }

    @Test
    fun aSongThatBecomesTheListenersChoiceStaysInDriveMeanwhile() {
        played("song", 1_000)
        send()
        val songs = mutableListOf<Int>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { DriveStore.state(context).collect { songs += it.songs } }
        DriveSongs.choose(context, api, DriveCopies.all(context).single())
        watching.cancel()
        assertEquals(listOf(1), songs.distinct())
        assertTrue(DriveCopies.all(context).single().chosen)
    }

    @Test
    fun aListTakenOutMeanwhileIsNotSentOn() {
        played("song", 1_000)
        runBlocking { DriveTasks.send(context, listOf(song("song")), DriveWish("HIGH", chosen = true), most = 10) { false } }
        assertEquals(emptyList<String>(), inDrive())
    }

    @Test
    fun keptListsWaitForTheDownloadSheet() {
        val board = DriveDownloads.board
        board.batchChanged(setOf("a"), total = 1, saved = 0, failed = 0, active = true)
        try {
            assertEquals("the work is taken up again later", false, runBlocking { DriveTasks.songs(context) })
        } finally {
            board.batchChanged(setOf("a"), total = 1, saved = 1, failed = 0, active = false)
        }
        assertEquals(true, runBlocking { DriveTasks.songs(context) })
    }

    @Test
    fun aKeptListThatHoldsASongTwiceIsCounted() {
        played("song", 1_000)
        DriveLists.keep(context, KeptDownloads.PLAYLIST, "twice", "Twice", "")
        try {
            withPlaylist(context, listOf(id("song"), id("song"))) { assertTrue(runBlocking { DriveTasks.songs(context) }) }
            val list = DriveLists.find(context, KeptDownloads.PLAYLIST, "twice")!!
            assertEquals("songs there of all", 2 to 2, list.saved to list.total)
        } finally {
            DriveLists.forget(context, KeptDownloads.PLAYLIST, "twice")
        }
    }

    @Test
    fun aListIsWholeWithoutWhatDriveCannotHold() {
        val local = song("song").copy(id = 1, url = "content://local", spotifyTrackId = "")
        played("song", 1_000)
        assertTrue(!DriveDownloads.holdsAll(context, listOf(song("song"), local)))
        choose("song")
        assertTrue(DriveDownloads.holdsAll(context, listOf(song("song"), local)))
        assertTrue(!DriveDownloads.holdsAll(context, listOf(local)))
    }

    @Test
    fun aDownloadComesFromTheSourceTheListenerFixed() {
        played("song", 1_000)
        SongSources.keepDownload(context, song("song"), ProviderDefaults.QOBUZ_ID)
        try {
            // The phone holds the song from YouTube.
            assertEquals("No download source has this track.", choose("song"))
        } finally {
            SongSources.keepDownload(context, song("song"), null)
        }
        assertNull(choose("song"))
    }

    /** The phone plays such a song at once by itself, so a copy in Drive is of no use. */
    @Test
    fun aSongThatItsSourceStartedAtOnceStaysOnThePhone() {
        played("quick", 1_000, waitedMs = 400L)
        assertFalse(DriveSongs.slowOneWaits(context))
        send()
        assertEquals(emptyList<String>(), inDrive())
        assertTrue(DriveSongs.onPhone(context, song("quick")))
        assertFalse(DriveSongs.onPhone(context, song("nowhere")))
    }

    private fun heard(name: String, provider: String, waitedMs: Long) {
        DriveSongs.waited(context, id(name), provider, waitedMs)
        DriveWishes.songPlayed(context, song(name), provider)
    }

    private var wishClock = 0L

    /** Puts a wish for the song [name] into the list of songs that wait for a copy in Drive. */
    private fun wish(name: String, waitedMs: Long = 0L) {
        val song = song(name)
        val prefs = context.getSharedPreferences("spotishit_drive_wishes", 0)
        val held = prefs.all.keys
        if (held.size >= 200 && song.spotifyTrackId !in held) {
            DriveWishes.all(context).firstOrNull()?.let { DriveWishes.remove(context, it.song) }
        }
        val json = CachedSongIndex.toJson(song).put("waitedMs", waitedMs).put("playedAt", ++wishClock)
        prefs.edit().putString(song.spotifyTrackId, json.toString()).commit()
    }

    /** Every extension, also one that the app does not know, keeps its slow songs in Drive. */
    @Test
    fun songsOfEveryExtensionGoToDrive() {
        val sources = with(ProviderDefaults) {
            listOf(DIRECT_ID, NOTEBURNER_ID, SIDIFY_ID, CYAN_ID, AK1RA_ID, "com.music.spotui.plugin.stopify", "com.music.spotui.plugin.spotify", "com.example.unknown")
        }
        for (source in sources) assertTrue(source, DriveSongs.takes(source))
        assertFalse("", DriveSongs.takes(""))
        heard("song", "com.example.unknown", 9_000L)
        assertEquals("no copy from another source is wanted", emptyList<DriveWishes.Wish>(), DriveWishes.all(context))
    }

    /** A slow song of Direct is sent to Drive from the copy on the phone. */
    @Test
    fun aSongOfDirectGoesToDriveAsItIs() {
        heard("direct", ProviderDefaults.DIRECT_ID, 300L)
        heard("slow", "com.music.spotui.plugin.cyan", 9_000L)
        assertEquals("no copy from another source is wanted", emptyList<DriveWishes.Wish>(), DriveWishes.all(context))
        played("direct", 1_000, provider = ProviderDefaults.DIRECT_ID)
        send()
        assertEquals(listOf("direct"), inDrive())
    }

    @Test
    fun aSongThatIsInDriveIsNotWantedOnceMore() {
        played("song", 1_000)
        assertNull(choose("song"))
        heard("song", ProviderDefaults.DIRECT_ID, 0L)
        assertFalse(DriveWishes.any(context))
    }

    /** Runs [work] with [sources] installed as the only ones that songs are downloaded from. */
    private fun <T> with(vararg sources: BuiltInProvider, work: () -> T): T {
        val host = PluginHost(context, builtInProviders = sources.toList())
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        ProviderBridge.install(PluginProviderBridge(host))
        try {
            return work()
        } finally {
            ProviderBridge.install(null)
            ReflectionHelpers.setField(SpotishitPlugins, "started", null)
            host.close()
        }
    }

    /** A source that is asked for a song with [answer]. */
    private fun source(id: String, answer: suspend (DownloadRequest, IDownloadCallback) -> PluginHostResult<Unit>) = object : BuiltInProvider {
        override val providerId = id
        override val displayName = id
        override val capabilities = setOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback) = answer(request, callback)
    }

    private fun failure(id: String, code: Int) = PluginHostResult.Failure(PluginHostError.PluginReported(id, PluginError(code = code, message = "")))

    /** Each played song used to ask the other sources for all of them again, for as long as the pause lasted. */
    @Test
    fun songsThatWaitForAPauseOfTheirSourceAreNotAskedForMeanwhile() {
        var asked = 0
        val busy = source(ProviderDefaults.YOUTUBE_ID) { _, _ -> failure(ProviderDefaults.YOUTUBE_ID, ErrorCode.ERROR_RATE_LIMITED) }
        val other = source(ProviderDefaults.JIOSAAVN_ID) { _, _ ->
            asked++
            failure(ProviderDefaults.JIOSAAVN_ID, ErrorCode.ERROR_NETWORK)
        }
        for (name in listOf("one", "two")) wish(name)
        with(busy, other) {
            repeat(3) { runBlocking { DriveTasks.songs(context) } }
            assertEquals(2, asked)
            assertEquals("they wait for the end of the pause", 2, DriveWishes.all(context).size)
            assertFalse("a night goes on after it", runBlocking { DriveTasks.night(context) })
        }
    }

    /** Has the phone play in lossless over Wi-Fi; Robolectric's own network counts as a mobile one. */
    private fun playsLossless() {
        setWifiQuality(context, StreamQuality.LOSSLESS)
        metered(false)
    }

    private fun metered(answer: Boolean?) =
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(MeteredNetwork, "metered"), "kept", answer)

    /** A song that had to play from YouTube while Qobuz took no requests is there in lossless the next time. */
    @Test
    fun aSongWhoseLosslessSourcePausedIsFetchedOnceThatIsReady() {
        playsLossless()
        var pauses = true
        val qobuz = source(ProviderDefaults.QOBUZ_ID) { request, callback ->
            if (pauses) return@source failure(ProviderDefaults.QOBUZ_ID, ErrorCode.ERROR_NETWORK)
            FileOutputStream(request.targetFd!!.fileDescriptor).write("fLaC".toByteArray() + ByteArray(1_000))
            callback.onCompleted(request.requestId, AudioMetadata(mimeType = "audio/flac", container = "flac"))
            PluginHostResult.Success(Unit)
        }
        heard("before", ProviderDefaults.YOUTUBE_ID, 300L)
        assertFalse("no lossless source is there", DriveWishes.any(context))
        with(qobuz) {
            heard("lossless", ProviderDefaults.QOBUZ_ID, 300L)
            assertFalse(DriveWishes.any(context))
            heard("song", ProviderDefaults.YOUTUBE_ID, 300L)
            assertEquals(listOf(SlowSources.MISSED_MS), DriveWishes.all(context).map { it.waitedMs })
            assertTrue(runBlocking { DriveTasks.songs(context) })
            assertEquals("it is asked for again later", listOf("song"), DriveWishes.all(context).map { it.song.title })
            assertTrue(DriveWishes.restMs()!! > 0L)

            pauses = false
            DriveWishes.rest(context, song("song"), pauseMs = 1L)
            Thread.sleep(5)
            assertTrue(runBlocking { DriveTasks.songs(context) })
            assertFalse(DriveWishes.any(context))
            assertNull(DriveWishes.restMs())
            assertTrue(DriveCopies.all(context).single().meets(PluginContract.Quality.LOSSLESS))
            heard("song", ProviderDefaults.YOUTUBE_ID, 300L)
            assertFalse("Drive has it", DriveWishes.any(context))
        }
    }

    @Test
    fun aSongThatNoLosslessSourceHasIsNotWanted() {
        playsLossless()
        with(source(ProviderDefaults.QOBUZ_ID) { _, _ -> failure(ProviderDefaults.QOBUZ_ID, ErrorCode.ERROR_NOT_FOUND) }) {
            heard("song", ProviderDefaults.YOUTUBE_ID, 300L)
            runBlocking { DriveTasks.songs(context) }
            assertFalse(DriveWishes.any(context))
            heard("song", ProviderDefaults.YOUTUBE_ID, 300L)
            assertFalse(DriveWishes.any(context))
        }
    }

    @Test
    fun aSongWhoseSourcesKeepFailingIsLetGo() {
        wish("song")
        repeat(4) { DriveWishes.rest(context, song("song"), pauseMs = 0L) }
        assertTrue(DriveWishes.any(context))
        repeat(9) { DriveWishes.rest(context, song("song"), pauseMs = 60_000L) }
        assertTrue("a pause is no failure", DriveWishes.any(context))
        DriveWishes.rest(context, song("song"), pauseMs = 0L)
        assertFalse(DriveWishes.any(context))
        assertNull(DriveWishes.restMs())
    }

    /** The job for songs that waits at the moment, or null. */
    private fun plannedJob() = context.getSystemService(JobScheduler::class.java).getPendingJob(DriveJobs.SONGS)

    /** The time of such a song was never cleared, and the job was planned anew every three minutes for good. */
    @Test
    fun aSongThatWasLetGoMeanwhilePlansNoMoreWork() {
        wish("song")
        DriveWishes.remove(context, song("song"))
        DriveWishes.rest(context, song("song"), pauseMs = 60_000L)
        assertNull(DriveWishes.restMs())

        wish("oldest")
        DriveWishes.rest(context, song("oldest"), pauseMs = 60_000L)
        for (n in 1..200) wish("s$n")
        assertEquals(200, DriveWishes.all(context).size)
        assertFalse(DriveWishes.all(context).any { it.song.title == "oldest" })
        assertNull(DriveWishes.restMs())
        // One that is wanted already takes no other one's place.
        wish("s7")
        assertEquals(200, DriveWishes.all(context).size)
    }

    @Test
    fun aSourceThatRefusesEveryRequestWakesThePhoneLessAndLessOften() {
        wish("song")
        DriveWishes.rest(context, song("song"), pauseMs = 60_000L)
        val waits = (0..12).map { tries ->
            DriveJobs.goOnLater(context, tries)
            assertEquals(tries, plannedJob()!!.extras.getInt("tries"))
            TimeUnit.MILLISECONDS.toMinutes(plannedJob()!!.minLatencyMillis)
        }
        assertEquals(listOf(3L, 6L, 12L, 24L, 48L), waits.take(5))
        assertEquals(TimeUnit.MINUTES.toMinutes(768L), waits.last())
    }

    /** Such a song waited until the next one was played, because the work that runs had read its list already. */
    @Test
    fun aSongNotedWhileTheWorkRunsIsTakenUpAfterIt() {
        val other = source(ProviderDefaults.JIOSAAVN_ID) { _, _ ->
            wish("later")
            failure(ProviderDefaults.JIOSAAVN_ID, ErrorCode.ERROR_NOT_FOUND)
        }
        wish("first")
        with(other) {
            val job = Robolectric.setupService(DriveJob::class.java)
            val params = Shadow.newInstanceOf(JobParameters::class.java)
            ReflectionHelpers.setField(params, "jobId", DriveJobs.SONGS)
            ReflectionHelpers.setField(params, "extras", PersistableBundle())
            assertTrue(job.onStartJob(params))
            val until = System.nanoTime() + 10_000_000_000L
            while (plannedJob() == null && System.nanoTime() < until) Thread.sleep(20)
        }
        assertEquals(listOf("later"), DriveWishes.all(context).map { it.song.title })
        assertEquals(3L, TimeUnit.MILLISECONDS.toMinutes(checkNotNull(plannedJob()).minLatencyMillis))
    }

    /** Songs that wait for a pause of their source have a job of their own time. */
    @Test
    fun aPlayedSongPlansNoWorkWhileAllOthersWaitForTheirSource() {
        playsLossless()
        val qobuz = source(ProviderDefaults.QOBUZ_ID) { _, _ -> failure(ProviderDefaults.QOBUZ_ID, ErrorCode.ERROR_NOT_FOUND) }
        with(qobuz) {
            wish("song")
            DriveWishes.rest(context, song("song"), pauseMs = 60_000L)
            fun played(name: String, provider: String) {
                DriveJobs.songPlayed(context, song(name), provider, heardMs = 60_000L)
                Drive.worker.submit {}.get(5L, TimeUnit.SECONDS)
            }
            played("quick", ProviderDefaults.QOBUZ_ID)
            assertNull(plannedJob())
            played("next", ProviderDefaults.YOUTUBE_ID)
            assertNotNull(plannedJob())
        }
    }

    /** A pause of a source that cannot give the song kept it from ever being let go. */
    @Test
    fun aPauseOfASourceWithoutLosslessAudioIsNoReasonToWait() {
        playsLossless()
        val youTube = source(ProviderDefaults.YOUTUBE_ID) { _, _ -> failure(ProviderDefaults.YOUTUBE_ID, ErrorCode.ERROR_NETWORK) }
        val qobuz = source(ProviderDefaults.QOBUZ_ID) { _, _ -> failure(ProviderDefaults.QOBUZ_ID, ErrorCode.ERROR_NETWORK) }
        with(youTube, qobuz) {
            heard("song", ProviderDefaults.YOUTUBE_ID, 300L)
            PluginRoutes.host()!!.registry.recordRateLimitCooldown(ProviderDefaults.YOUTUBE_ID, 600_000L)
            val wish = DriveWish(PluginContract.Quality.LOSSLESS, chosen = false)
            assertEquals(0L, DriveSongs.sourcePauseMs(context, song("song"), wish))
            assertTrue(DriveSongs.sourcePauseMs(context, song("song"), DriveWish("320", chosen = false)) > 0L)
            assertTrue(DriveSongs.sourcePauseMs(context, song("song"), DriveWish(PluginContract.Quality.LOSSLESS, chosen = true)) > 0L)
            PluginRoutes.host()!!.registry.recordRateLimitCooldown(ProviderDefaults.QOBUZ_ID, 600_000L)
            assertTrue(DriveSongs.sourcePauseMs(context, song("song"), wish) > 0L)
        }
    }

    /** A copy of such a source is never played, so every song took room in Drive for nothing. */
    @Test
    fun aSourceThatIsSwitchedOffForPlayingGivesNoCopies() {
        playsLossless()
        var asked = 0
        val qobuz = source(ProviderDefaults.QOBUZ_ID) { _, _ ->
            asked++
            failure(ProviderDefaults.QOBUZ_ID, ErrorCode.ERROR_NETWORK)
        }
        with(qobuz) {
            heard("before", ProviderDefaults.YOUTUBE_ID, 300L)
            assertTrue(DriveWishes.any(context))
            // The switch of the source on the page Playback sources.
            val switches = context.getSharedPreferences("spotishit_tune", 0)
            for (network in listOf("wifi", "cell")) switches.edit().putBoolean("src_${network}_${ProviderDefaults.QOBUZ_ID}", false).commit()
            try {
                heard("after", ProviderDefaults.YOUTUBE_ID, 300L)
                assertEquals(listOf("before"), DriveWishes.all(context).map { it.song.title })
                runBlocking { DriveTasks.songs(context) }
                assertEquals(0, asked)
            } finally {
                switches.edit().clear().commit()
            }
        }
    }

    /** A song that played compressed at home was fetched in the quality of the mobile network on the way. */
    @Test
    fun aSongThatMissedLosslessIsFetchedInItOnAnyNetwork() {
        playsLossless()
        val asked = ArrayList<String>()
        val qobuz = source(ProviderDefaults.QOBUZ_ID) { request, _ ->
            asked += request.preferredQuality
            failure(ProviderDefaults.QOBUZ_ID, ErrorCode.ERROR_NETWORK)
        }
        with(qobuz) {
            heard("song", ProviderDefaults.YOUTUBE_ID, 300L)
            // Mobile data plays in High.
            metered(true)
            runBlocking { DriveTasks.songs(context) }
        }
        assertEquals(listOf(PluginContract.Quality.LOSSLESS), asked)
    }

    /** Such a song was fetched whole again each time it was played, and found no room each time. */
    @Test
    fun aSongThatWasTooLargeIsNotFetchedAgain() {
        var asked = 0
        val source = source(ProviderDefaults.YOUTUBE_ID) { request, callback ->
            asked++
            FileOutputStream(request.targetFd!!.fileDescriptor).write(ByteArray(9_000_000))
            callback.onCompleted(request.requestId, AudioMetadata(mimeType = "audio/mp4", container = "m4a"))
            PluginHostResult.Success(Unit)
        }
        // Three minutes with 320 kbps usually take 7.2 MB.
        DriveStore.update(context) { it.copy(chosenRoom = 8_000_000L) }
        with(source) {
            assertEquals(DriveDownloads.LIMIT, choose("song", "320"))
            assertEquals(DriveDownloads.LIMIT, choose("song", "320"))
            assertEquals(1, asked)
            DriveStore.update(context) { it.copy(chosenRoom = 10_000_000L) }
            assertNull(choose("song", "320"))
        }
        assertEquals(listOf("song"), inDrive())
    }

    /** Each played song used to be followed by a request and by a copy of a whole song, for as long as Drive was full. */
    @Test
    fun withoutRoomNoSongIsMadeReady() {
        played("mine", 6_000)
        assertNull(choose("mine"))
        DriveStore.update(context) { it.copy(chosenRoom = 7_000L) }
        DriveSongs.refresh(context, api)
        played("new", 6_000)
        val before = drive.requests.size
        send()
        assertEquals(emptyList<String>(), drive.requests.drop(before))
        assertEquals(listOf("mine"), inDrive())
    }

    @Test
    fun aPoorConnectionIsNotTakenForASlowSource() {
        played("song", 1_000, waitedMs = 400L, provider = "com.music.spotui.plugin.cyan")
        NetworkNoticeStore.publish(NetworkBannerState(state = NetworkState.LIMITED))
        try {
            DriveSongs.waited(context, id("song"), "com.music.spotui.plugin.cyan", 9_000L)
            assertFalse(DriveSongs.slowOneWaits(context))
        } finally {
            NetworkNoticeStore.publish(NetworkBannerState())
        }
        DriveSongs.waited(context, id("song"), "com.music.spotui.plugin.cyan", 9_000L)
        assertTrue(DriveSongs.slowOneWaits(context))
    }

    /** The next song is prepared while the one before it plays, which hides from the listener how slow its source is. */
    @Test
    fun aSongOfASlowSourceGoesToDriveAlsoWhenItWasPreparedAhead() {
        with(source(ProviderDefaults.YOUTUBE_ID) { _, _ -> PluginHostResult.Success(Unit) }) {
            val timings = PluginRoutes.host()!!.dispatcher.sourceTimings!!
            timings.clear()
            fun answers(ms: Long) = repeat(5) { timings.record(ProviderDefaults.YOUTUBE_ID, false, SourceTimings.Outcome.SERVED, ms) }
            played("song", 1_000, waitedMs = 300L)
            answers(400L)
            DriveSongs.songPlayed(context, song("song"), ProviderDefaults.YOUTUBE_ID)
            assertFalse(DriveSongs.slowOneWaits(context))
            repeat(2) { answers(4_000L) }
            DriveSongs.songPlayed(context, song("song"), ProviderDefaults.YOUTUBE_ID)
            assertTrue(DriveSongs.slowOneWaits(context))
            timings.clear()
        }
    }

    private fun startingSong(on: Boolean) =
        SongPlayer::class.java.getDeclaredField("awaitingStart").apply { isAccessible = true }.setBoolean(null, on)

    /** Both need the connection, and often the same source. */
    @Test
    fun aSongThatIsStartedGoesBeforeOneThatIsFetchedForDrive() {
        var asked = 0
        val slow = source(ProviderDefaults.YOUTUBE_ID) { request, callback ->
            if (++asked == 1) {
                startingSong(true)
                try {
                    awaitCancellation()
                } finally {
                    startingSong(false)
                }
            }
            FileOutputStream(request.targetFd!!.fileDescriptor).write(ByteArray(1_000))
            callback.onCompleted(request.requestId, AudioMetadata(mimeType = "audio/mp4", container = "m4a"))
            PluginHostResult.Success(Unit)
        }
        wish("direct")
        try {
            with(slow) { runBlocking { withTimeoutOrNull(10_000L) { DriveTasks.songs(context) } } }
        } finally {
            startingSong(false)
        }
        assertEquals(2, asked)
        assertEquals(listOf("direct"), inDrive())
    }

    /** Each start of a song began the search again with sources that had no file of it, whose extensions were started for that. */
    @Test
    fun aSourceWithoutTheSongIsNotAskedAgainAfterAStart() {
        val asked = ArrayList<String>()
        fun without(id: String) = source(id) { _, _ ->
            asked += id
            if (asked.size == 2) {
                startingSong(true)
                try {
                    awaitCancellation()
                } finally {
                    startingSong(false)
                }
            }
            failure(id, ErrorCode.ERROR_NOT_FOUND)
        }
        wish("rare")
        try {
            with(without(ProviderDefaults.YOUTUBE_ID), without(ProviderDefaults.JIOSAAVN_ID)) {
                runBlocking { withTimeoutOrNull(10_000L) { DriveTasks.songs(context) } }
            }
        } finally {
            startingSong(false)
        }
        assertEquals("the one that was interrupted is asked again", listOf(asked[0], asked[1], asked[1]), asked)
        assertTrue("both have said that they do not have it", DriveNotFound.contains(context, id("rare")))
    }

    /** The source of an earlier copy is asked first, and was asked once more in its place of the usual order. */
    @Test
    fun theSourceOfAnEarlierCopyIsAskedOnce() {
        val asked = ArrayList<String>()
        fun without(id: String) = source(id) { _, _ ->
            asked += id
            failure(id, ErrorCode.ERROR_NOT_FOUND)
        }
        SongSources.keepDownload(context, song("rare"), ProviderDefaults.JIOSAAVN_ID)
        with(without(ProviderDefaults.YOUTUBE_ID), without(ProviderDefaults.JIOSAAVN_ID)) {
            assertEquals("No download source has this track.", choose("rare"))
        }
        assertEquals(listOf(ProviderDefaults.JIOSAAVN_ID, ProviderDefaults.YOUTUBE_ID), asked)
    }

    @Test
    fun aSongThatAnotherPhoneFetchedMeanwhileIsNotFetchedAgain() {
        DriveSongs.refresh(context, api)
        played("song", 1_000)
        sentByAnotherPhone("song")
        runBlocking { DriveTasks.send(context, listOf(song("song")), DriveWish("HIGH", chosen = false), most = 1) }
        assertEquals(listOf("song"), inDrive())
        assertEquals("drive-song", DriveCopies.all(context).single().name.asset)
    }

    /** The row of the listener's download disappeared when the same song had just been sent by itself. */
    @Test
    fun aSongThatTheListenerAskedForMeanwhileKeepsItsRow() {
        played("song", 1_000)
        var ended = false
        val answers = CountDownLatch(1)
        drive.onUpload = {
            drive.onUpload = {}
            DriveDownloads.save(context, song("song")) { ended = true }
            // What the listener asked for goes on once this song has been sent.
            ReflectionHelpers.setField(Drive, "requests", drive.api { answers.await(5L, TimeUnit.SECONDS); "token" })
        }
        runBlocking { DriveDownloads.putByItself(context, song("song"), DriveWish("HIGH", chosen = false)) }
        assertEquals(DownloadBoard.Phase.RUNNING, DriveDownloads.board.row(song("song").url).value?.phase)
        answers.countDown()
        await { ended }
        assertEquals(DownloadBoard.Phase.DONE, DriveDownloads.board.row(song("song").url).value?.phase)
    }

    /** The listener's own request sent the song a second time while the app was sending it. */
    @Test
    fun aSongThatTheListenerAsksForWhileItIsSentIsSentOnce() {
        played("song", 1_000)
        var saved = false
        drive.onUpload = {
            drive.onUpload = {}
            DriveDownloads.save(context, song("song")) { saved = it }
            Thread.sleep(300)
        }
        send()
        await { saved }
        assertEquals(1, drive.requests.count { it.startsWith("POST /upload/") })
        assertTrue(DriveCopies.all(context).single().chosen)
    }

    @Test
    fun aSongThatTheListenerIsSendingIsLeftToThem() {
        played("song", 1_000)
        var saved = false
        val sending = CountDownLatch(1)
        val looked = CountDownLatch(1)
        drive.onUpload = {
            drive.onUpload = {}
            sending.countDown()
            looked.await(5L, TimeUnit.SECONDS)
        }
        DriveDownloads.save(context, song("song")) { saved = it }
        sending.await(5L, TimeUnit.SECONDS)
        val byItself = thread { send() }
        byItself.join(500L)
        looked.countDown()
        byItself.join()
        await { saved }
        assertEquals(1, drive.requests.count { it.startsWith("POST /upload/") })
    }

    /** The better copy arrived after the song had been taken out, and it was back. */
    @Test
    fun aSongTakenOutWhileABetterCopyIsSentDoesNotComeBack() {
        sentByAnotherPhone("song")
        DriveSongs.refresh(context, api)
        played("song", 20_000_000)
        setDownloadQuality(context, StreamQuality.LOSSLESS)
        var gone = -1
        var ended = false
        drive.onUpload = {
            DriveDownloads.remove(context, listOf(song("song"))) { gone = it }
            Thread.sleep(500)
        }
        DriveDownloads.save(context, song("song")) { ended = true }
        await { gone >= 0 && ended }
        assertEquals(emptyList<String>(), inDrive())
        assertEquals(emptyList<DriveCopy>(), DriveCopies.all(context))
    }

    /** The same for a better copy that the app sends by itself, which the removal does not stop. */
    @Test
    fun aSongTakenOutWhileABetterCopyIsSentByItselfDoesNotComeBack() {
        sentByAnotherPhone("song")
        DriveSongs.refresh(context, api)
        played("song", 20_000_000)
        var gone = -1
        drive.onUpload = {
            drive.onUpload = {}
            DriveDownloads.remove(context, listOf(song("song"))) { gone = it }
            await { gone >= 0 }
        }
        assertNull(runBlocking { DriveDownloads.putByItself(context, song("song"), DriveWish(PluginContract.Quality.LOSSLESS, chosen = false)) })
        assertEquals(1, gone)
        assertEquals(emptyList<String>(), inDrive())
        assertEquals(emptyList<DriveCopy>(), DriveCopies.all(context))
    }

    /** The upload of a song that had come from its source broke off, and the source was asked for the whole song again. */
    @Test
    fun aSongWhoseUploadBreaksOffIsSentAgain() {
        played("song", 1_000)
        var broken = 0
        drive.onUpload = { if (drive.requests.last().startsWith("PUT") && broken++ < 2) throw IOException("Broken pipe") }
        assertNull(choose("song"))
        drive.failures = 2
        played("other", 1_000)
        assertNull(choose("other"))
        assertEquals(listOf("song", "other"), inDrive())
    }

    /** Drive had the song, but its answer was lost, and the song was sent a second time. */
    @Test
    fun aSongWhoseAnswerWasLostIsInDriveOnce() {
        played("song", 1_000)
        drive.onTaken = {
            drive.onTaken = {}
            throw IOException("Connection reset")
        }
        assertNull(choose("song"))
        assertEquals(listOf("song"), inDrive())
        assertEquals(1, DriveCopies.all(context).size)
    }

    @Test
    fun aSongThatIsStoppedIsNotSentAgain() {
        played("song", 1_000)
        var ended = false
        drive.onUpload = {
            DriveDownloads.cancel(listOf(song("song").url))
            throw IOException("Broken pipe")
        }
        DriveDownloads.save(context, song("song")) { ended = true }
        await { ended }
        assertEquals(1, drive.requests.count { it.contains(" /upload/") })
    }

    /** The better copy was in Drive, but its download was called failed and the earlier copy went on playing. */
    @Test
    fun aBetterCopyCountsAlsoWhenTheEarlierOneCannotBeRemoved() {
        sentByAnotherPhone("song")
        DriveSongs.refresh(context, api)
        played("song", 20_000_000)
        drive.onTaken = { drive.failures = 1 }
        assertNull(runBlocking { DriveDownloads.put(context, song("song"), DriveWish("HIGH", chosen = true, again = true, losslessOnly = true)) })
        assertEquals(20_000_000L, DriveCopies.of(context, id("song"), "HIGH").first().bytes)
        DriveSongs.refresh(context, api)
        assertEquals(20_000_000L, DriveCopies.of(context, id("song"), "HIGH").first().bytes)
    }

    /** In flight mode a list for the phone waited for the connection, while the same list for Drive ended after half an hour. */
    @Test
    fun aSongForDriveWaitsForTheConnection() {
        played("song", 1_000)
        val snapshot = NetworkNotice::class.java.getDeclaredField("lastSnapshot").apply { isAccessible = true }
        fun connected(now: Boolean) {
            snapshot.set(null, ConnectivitySnapshot(now, now, now, false, 0, false))
            NetworkNoticeStore.publish(NetworkBannerState(offline = !now))
        }
        try {
            connected(false)
            var saved: Boolean? = null
            DriveDownloads.save(context, song("song")) { saved = it }
            await { saved != null || DriveDownloads.board.row(song("song").url).value?.work == DownloadBoard.Work.Offline }
            assertNull(saved)
            connected(true)
            await { saved != null }
            assertEquals(true, saved)
        } finally {
            snapshot.set(null, null)
            NetworkNoticeStore.publish(NetworkBannerState())
        }
    }

    /** The page of the songs in Drive shows what comes there by itself. */
    @Test
    fun aSongOnItsWayByItselfIsShown() {
        played("song", 1_000)
        val shown = ArrayList<List<String>>()
        drive.onUpload = {
            shadowOf(Looper.getMainLooper()).idle()
            shown += DriveDownloads.sending.value.map { it.title }
            assertEquals(DownloadBoard.Work.Sending, DriveDownloads.board.row(song("song").url).value?.work)
        }
        send()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(listOf("song")), shown.distinct())
        assertEquals(emptyList<String>(), DriveDownloads.sending.value.map { it.title })
        assertNull(DriveDownloads.board.row(song("song").url).value)
    }
}
