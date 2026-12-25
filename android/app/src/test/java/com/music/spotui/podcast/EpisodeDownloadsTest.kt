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

package com.music.spotui.podcast

import android.app.Application
import android.app.job.JobScheduler
import android.os.Looper
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedEpisodes
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.stream.DownloadRows
import com.music.spotui.stream.DownloadRules
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Episodes downloaded through [SongPlayer.downloadSong]: saved, continued, waiting, called off and removed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 34], application = Application::class)
class EpisodeDownloadsTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val audio = AudioHost.audio(300_000)
    private val host = AudioHost(audio)
    private val folder: File get() = File(app.noBackupFilesDir, "episodes")

    private var asked = 0
    private var offline = false
    private var metered = false
    private var file: Pair<String, String>? = null
    private val defaults = listOf(EpisodeDownloads.source, EpisodeDownloads.noFile, EpisodeDownloads.offline, EpisodeDownloads.onMetered)

    private fun episode(letter: Char) = "$letter".repeat(22).let { id ->
        SongsModel(
            id = "episode:$id".hashCode() and 0x7fffffff,
            title = "Episode $letter",
            album = "A show",
            singer = "A show",
            coverUri = "",
            url = "episode:$id",
            durationMs = 3_600_000,
        )
    }

    @Before
    fun setUp() {
        EpisodeDownloads.forgetForTests()
        file = host.address to "MP3_128"
        EpisodeDownloads.source = { _, _, _ -> asked++; file }
        EpisodeDownloads.noFile = { file == null }
        EpisodeDownloads.offline = { offline }
        EpisodeDownloads.onMetered = { metered }
        KeptDownloads.setWifiOnly(app, true)
    }

    @Suppress("UNCHECKED_CAST")
    @After
    fun tearDown() {
        EpisodeDownloads.forgetForTests()
        getIndexedDownloadEntries(app).forEach { removeDownload(app, it.first.id.toString()) }
        host.close()
        EpisodeDownloads.source = defaults[0] as suspend (android.content.Context, String, Boolean) -> Pair<String, String>?
        EpisodeDownloads.noFile = defaults[1] as (String) -> Boolean
        EpisodeDownloads.offline = defaults[2] as (android.content.Context) -> Boolean
        EpisodeDownloads.onMetered = defaults[3] as (android.content.Context) -> Boolean
    }

    /** Runs the main thread until [ready] holds. */
    private fun await(what: String, ready: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000L
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return
            assertTrue("still waiting: $what", System.currentTimeMillis() < until)
            Thread.sleep(5)
        }
    }

    private fun download(song: SongsModel): Boolean {
        var result: Boolean? = null
        SongPlayer.downloadSong(song, app) { result = it }
        await("the download of ${song.title}") { result != null }
        return result!!
    }

    private fun phase(song: SongsModel) = DownloadActivity.row(song.url).value?.phase

    @Test
    fun anEpisodeIsSavedFromItsPublishersFile() {
        val song = episode('a')
        assertTrue(download(song))
        val path = savedPlaybackPath(app, song, song.url)
        assertNotNull(path)
        assertArrayEquals(audio, File(path!!).readBytes())
        assertEquals("the file name tells the format", "mp3", File(path).extension)
        assertTrue(isDownloaded(app, song))
        assertEquals(setOf(song.url), downloadedEpisodes(app))
        assertEquals(DownloadBoard.Phase.DONE, phase(song))
        val source = DownloadSources.get(app, song.url)
        assertEquals("Podcast · MP3 128 kbps", source?.label)
        assertEquals("nothing is left beside the file", listOf(File(path).name), folder.list()?.toList())
        assertFalse(EpisodeDownloads.isPending(song.url))
        assertNull(app.getSystemService(JobScheduler::class.java).getPendingJob(EpisodeDownloads.JOB_ID))
    }

    /** The list of downloads is read from the disk again, as at the next start of the app. */
    @Test
    fun aSavedEpisodeIsKnownAtTheNextStart() {
        val list = Class.forName("com.music.spotui.data.preferences.DownloadCacheKt").getDeclaredField("cachedIndex")
            .apply { isAccessible = true }
        // The list of an earlier test lies in that test's folder.
        list.set(null, null)
        val song = episode('n')
        assertTrue(download(song))
        val path = savedPlaybackPath(app, song, song.url)
        assertNotNull(path)
        list.set(null, null)
        assertEquals(path, savedPlaybackPath(app, song, song.url))
        assertTrue(isDownloaded(app, song))
        assertEquals(setOf(song.url), downloadedEpisodes(app))
        // Its page has a title, a show and a queue entry without the catalog.
        assertEquals(song.url, EpisodePages.saved(app, "n".repeat(22))?.song?.url)
        assertEquals("Episode n", EpisodePages.saved(app, "n".repeat(22))?.title)
        assertNull(EpisodePages.saved(app, "m".repeat(22)))
    }

    @Test
    fun anEpisodeWithoutAPublishersFileIsNotSaved() {
        file = null
        val song = episode('b')
        assertFalse(download(song))
        assertEquals("This episode can't be downloaded", SongPlayer.downloadFailure(song.url))
        assertEquals(DownloadBoard.Phase.FAILED, phase(song))
        assertEquals(emptyList<String>(), folder.list()?.toList().orEmpty())
        assertTrue("no other address was asked", host.requests.isEmpty())
        assertNull(savedPlaybackPath(app, song, song.url))
    }

    @Test
    fun aBrokenConnectionIsContinuedInTheSameDownload() {
        host.cutAfter = 200_000
        val song = episode('c')
        assertTrue(download(song))
        assertArrayEquals(audio, File(savedPlaybackPath(app, song, song.url)!!).readBytes())
        assertEquals(2, host.requests.size)
        assertTrue(host.requests[1].second, host.requests[1].second.startsWith("bytes="))
        assertEquals("the address was looked up once", 1, asked)
    }

    @Test
    fun aDownloadCutOffWithTheAppGoesOnAtTheNextStart() {
        val song = episode('d')
        // The app was closed after 180,000 bytes: the record and the partial file are left.
        offline = true
        assertFalse(download(song))
        assertEquals("it waits for a connection", DownloadBoard.Phase.QUEUED, phase(song))
        assertEquals(listOf(song.url), EpisodeDownloads.waiting().map { it.url })
        File(folder, "${"d".repeat(22)}.part").writeBytes(audio.copyOf(180_000))
        assertNotNull("Android starts it again", app.getSystemService(JobScheduler::class.java).getPendingJob(EpisodeDownloads.JOB_ID))
        EpisodeDownloads.forgetForTests()

        offline = false
        EpisodeDownloads.resume(app)
        await("the rest") { isDownloaded(app, song) }
        assertArrayEquals(audio, File(savedPlaybackPath(app, song, song.url)!!).readBytes())
        assertEquals("only the rest was requested", listOf("bytes=${180_000 - EpisodeTransfer.COMPARED}-"), host.requests.map { it.second })
        val entry = getIndexedDownloadEntries(app).single().first
        assertEquals("Episode d", entry.title)
        assertEquals("A show", entry.singer)
        assertEquals(3_600_000, entry.durationMs)
    }

    @Test
    fun aDownloadBegunOnWifiWaitsForWifi() {
        val song = episode('e')
        offline = true
        download(song)
        offline = false
        metered = true
        EpisodeDownloads.forgetForTests()
        EpisodeDownloads.resume(app)
        await("the record") { EpisodeDownloads.isPending(song.url) }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("no mobile data is used by itself", host.requests.isEmpty())
        // The listener asks for it again and thereby allows it.
        assertTrue(download(song))
    }

    @Test
    fun aDownloadAskedForOnMobileDataMayUseIt() {
        metered = true
        assertTrue(download(episode('f')))
    }

    @Test
    fun aDownloadCanBeCalledOff() {
        host.slow = 40L
        val song = episode('g')
        var result: Boolean? = null
        SongPlayer.downloadSong(song, app) { result = it }
        await("the first bytes") { SongPlayer.downloadProgress(song.url) > 0 }
        assertTrue(EpisodeDownloads.isPending(song.url))
        SongPlayer.cancelDownloads(listOf(song.url))
        await("the end") { result != null }
        assertEquals(false, result)
        await("the files") { folder.list().isNullOrEmpty() }
        assertNull("the row shows no failure", phase(song))
        assertNull(SongPlayer.downloadFailure(song.url))
        assertFalse(EpisodeDownloads.isPending(song.url))
        host.slow = 0L
        assertTrue("and can be asked for again", download(song))
    }

    /** The app may be closed before a called-off download had its turn; it does not come back then. */
    @Test
    fun aDownloadCalledOffWhileItWaitsForItsTurnLeavesNothing() {
        host.slow = 40L
        val first = listOf(episode('p'), episode('q'))
        first.forEach { SongPlayer.downloadSong(it, app) { } }
        await("two downloads") { first.all { SongPlayer.downloadProgress(it.url) > 0 } }
        val song = episode('r')
        SongPlayer.downloadSong(song, app) { }
        val record = "${"r".repeat(22)}.json"
        await("its record") { record in folder.list().orEmpty() }
        SongPlayer.cancelDownloads(listOf(song.url))
        assertFalse("the record is gone at once", record in folder.list().orEmpty())
        assertTrue("the others still run", first.all { EpisodeDownloads.isPending(it.url) })
        host.slow = 0L
        await("the others") { first.all { isDownloaded(app, it) } }
        assertFalse(isDownloaded(app, song))
    }

    /** Two quick taps on the button: the second one comes before the download has begun. */
    @Test
    fun aDownloadCalledOffAtOnceDoesNotBegin() {
        val song = episode('s')
        var result: Boolean? = null
        SongPlayer.downloadSong(song, app) { result = it }
        SongPlayer.cancelDownloads(listOf(song.url))
        await("the answer") { result != null }
        assertEquals(false, result)
        assertTrue(host.requests.isEmpty())
        assertFalse(EpisodeDownloads.isPending(song.url))
        assertNull("the row shows no failure", phase(song))
    }

    @Test
    fun aRemovedAddressIsLookedUpAgainOnce() {
        host.error = 404
        assertFalse(download(episode('h')))
        assertEquals(2, asked)
        assertEquals("This episode can't be downloaded", SongPlayer.downloadFailure(episode('h').url))
    }

    @Test
    fun aLongDownloadDoesNotTimeOut() {
        host.slow = 40L
        val song = episode('i')
        var result: Boolean? = null
        SongPlayer.downloadSong(song, app) { result = it }
        await("the first bytes") { SongPlayer.downloadProgress(song.url) > 0 }
        val downloads = SongPlayer.javaClass.getDeclaredField("downloads").apply { isAccessible = true }.get(SongPlayer)
        val rows = downloads.javaClass.getDeclaredField("rows").apply { isAccessible = true }.get(downloads) as DownloadRows
        assertEquals(emptyList<String>(), rows.expire(System.currentTimeMillis() + 100 * DownloadRules.PATIENT_ROW_LIMIT_MS, DownloadRules.ROW_LIMIT_MS))
        host.slow = 0L
        await("the end") { result != null }
        assertEquals(true, result)
    }

    @Test
    fun songsAndEpisodesAreNotTakenForEachOther() {
        val song = episode('j')
        assertTrue(download(song))
        val track = SongsModel(id = 7, title = song.title, album = song.album, singer = song.singer, coverUri = "", url = "https://open.spotify.com/track/$TRACK", spotifyTrackId = TRACK, durationMs = song.durationMs)
        assertFalse(isDownloaded(app, track))
        assertNull(savedPlaybackPath(app, track, track.url))
        assertFalse(isDownloaded(app, episode('k')))
    }

    private companion object {
        const val TRACK = "3n3Ppam7vgaVa1iaRUc9Lp"
    }

    @Test
    fun theFormatNamesTheFile() {
        assertEquals("mp3", EpisodeDownloads.extensionOf("MP3_128", "", "https://host.example/a"))
        assertEquals("m4a", EpisodeDownloads.extensionOf("MP3_128", "audio/mp4", "https://host.example/a.mp3"))
        assertEquals("m4a", EpisodeDownloads.extensionOf("", "application/octet-stream", "https://host.example/a.m4a?x=1"))
        assertEquals("m4a", EpisodeDownloads.extensionOf("MP4_128", "binary/octet-stream", "https://host.example/a"))
        assertEquals("mp3", EpisodeDownloads.extensionOf("", "", "https://host.example/a"))
    }
}
