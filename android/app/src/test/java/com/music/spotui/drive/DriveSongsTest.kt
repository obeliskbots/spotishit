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
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.registry.ProviderDefaults
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Which songs Google Drive holds, as the phone keeps their list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 34], application = android.app.Application::class)
class DriveSongsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val drive = FakeDrive()
    private val api = drive.api()
    private val track = "4uLU6hMCjMI75M1A2tKUQC"

    @Before
    fun clear() {
        context.getSharedPreferences("spotishit_drive", 0).edit().clear().commit()
        DriveStore.resetForTest()
        DriveSongs.forget(context)
        DriveStore.update(context) { it.copy(connected = true) }
    }

    private fun copy(id: String, bytes: Long = 10L, rules: String = "", chosen: Boolean = false) = DriveCopy(
        file = "file-$id",
        name = PlaybackCache.CopyName(ProviderDefaults.YOUTUBE_ID, "HIGH", id, rules, "asset"),
        song = DriveCopies.song(id, "Song\tone", "Ada, Grace", "First", "https://i.scdn.co/image/x", 180_000, explicit = true),
        bytes = bytes, container = "m4a", quality = "128 kbps", waitedMs = 0L, sentAt = 1_000L, chosen = chosen,
    )

    @Test
    fun aSongWithoutACopyIsKnownWithoutReadingTheList() {
        DriveCopies.add(context, copy(track))
        assertFalse(DriveCopies.hasNone(context, track))
        assertTrue(DriveCopies.hasNone(context, "0000000000000000000000"))

        ReflectionHelpers.setField(DriveCopies, "copies", null)
        assertFalse("nothing is known before the list was read", DriveCopies.hasNone(context, "0000000000000000000000"))

        DriveStore.update(context) { it.copy(connected = false) }
        assertTrue(DriveCopies.hasNone(context, track))
    }

    /** A song in Drive as another phone of the listener sent it. */
    private fun put(rules: String = currentRules(), bytes: Int = 10) = api.send(
        DriveLabel(
            "02 Song.m4a",
            mapOf(
                DriveApi.KIND to "song", "track" to track, "source" to ProviderDefaults.YOUTUBE_ID, "tier" to "HIGH",
                "rules" to rules, "asset" to "drive-abc", "container" to "m4a", "quality" to "128 kbps", "ms" to "180000",
            ),
            "folder",
            description = "Song\nAda, Grace\nFirst\n2020 · 128 kbps · YouTube\nhttps://open.spotify.com/track/$track",
        ),
        ByteArray(bytes).toRequestBody("audio/mp4".toMediaType()),
    )

    private fun currentRules(): String {
        val key = PlaybackCache.extensionKey(ProviderDefaults.YOUTUBE_ID, "HIGH", "spotify:track:$track", "abc")
        return PlaybackCache.nameOf(key)!!.rules
    }

    private fun find(provider: String = ProviderDefaults.YOUTUBE_ID, tier: String = "HIGH") =
        DriveStreams.find(context, track, provider, tier)

    @Test
    fun aSongOfAnotherPhoneIsFoundWithItsDetails() {
        put()
        DriveSongs.refresh(context, api)
        val found = find()!!
        val key = PlaybackCache.extensionKey(ProviderDefaults.YOUTUBE_ID, "HIGH", "spotify:track:$track", "drive-abc")
        assertEquals(key, found.name.key)
        assertTrue(DriveSongs.owns(key))
        assertSame(found, DriveCopies.under(context, key))
        assertEquals(listOf("Song", "Ada, Grace", "First"), with(found.song) { listOf(title, singer, album) })
        assertNull(find(tier = "LOSSLESS"))
        assertNull(find(provider = ProviderDefaults.QOBUZ_ID))
        assertEquals(1, DriveStore.now(context).songs)
    }

    @Test
    fun aCopyUnderEarlierRulesStaysButIsNotPlayed() {
        put("match-v0:")
        DriveSongs.refresh(context, api)
        assertNull(find())
        assertEquals(1, drive.files.size)
        assertEquals(1, DriveCopies.all(context).size)
    }

    @Test
    fun removingTheSongsLeavesTheBackup() {
        put()
        api.write(DriveLabel("phone.json", mapOf(DriveApi.KIND to "backup"), "folder"), "{}".toRequestBody())
        DriveSongs.refresh(context, api)
        DriveSongs.discard(context, api, DriveCopies.all(context))
        assertEquals(listOf("phone.json"), drive.files.values.map { it.name })
        assertEquals(0, DriveStore.now(context).songs)
        assertTrue(DriveLeftOut.contains(context, track))
    }

    @Test
    fun aSongRemovedInDriveIsNotSentAgain() {
        val sent = put()
        DriveSongs.refresh(context, api)
        assertFalse(DriveLeftOut.contains(context, track))
        drive.files.remove(sent.id)
        DriveSongs.refresh(context, api)
        assertNull(find())
        assertTrue(DriveLeftOut.contains(context, track))
    }

    @Test
    fun nothingIsFoundWithoutAConnection() {
        put()
        DriveSongs.refresh(context, api)
        assertNotNull(find())
        DriveStore.update(context) { it.copy(connected = false) }
        assertNull(find())
    }

    @Test
    fun aCopyIsJudgedByTheQualityItWasAskedFor() {
        fun meets(tier: String, container: String, kbps: Long) = DriveCopy(
            file = "f", name = PlaybackCache.CopyName(ProviderDefaults.YOUTUBE_ID, tier, track, "", "a"),
            song = DriveCopies.song(track, "", "", "", "", 200_000, explicit = false),
            bytes = kbps * 200_000L / 8L, container = container, quality = "", waitedMs = 0L, sentAt = 0L,
        ).meets(tier)
        val lossless = PluginContract.Quality.LOSSLESS
        assertTrue(meets(lossless, "flac", 800L))
        assertTrue(meets(lossless, "m4a", 900L))
        assertFalse(meets(lossless, "m4a", 256L))
        assertTrue(meets("320", "mp3", 320L))
        assertTrue(meets("320", "m4a", 256L))
        assertFalse(meets("320", "opus", 130L))
    }

    @Test
    fun aLosslessFileServesLosslessWhateverWasAskedFor() {
        fun held(tier: String, container: String) = DriveCopies.add(
            context,
            DriveCopy(
                file = "$tier-$container", name = PlaybackCache.CopyName(ProviderDefaults.YOUTUBE_ID, tier, track, "", "a-$tier"),
                song = DriveCopies.song(track, "", "", "", "", 200_000, explicit = false),
                bytes = 8_000_000L, container = container, quality = "", waitedMs = 0L, sentAt = 0L,
            ),
        )
        fun files(tier: String) = DriveCopies.of(context, track, tier).map(DriveCopy::file)
        val lossless = PluginContract.Quality.LOSSLESS
        held("320", "flac")
        held("160", "mp3")
        assertEquals(listOf("320-flac"), files(lossless))
        assertEquals(listOf("160-mp3"), files("160"))
        held(lossless, "flac")
        assertEquals(listOf("$lossless-flac", "320-flac"), files(lossless))
        assertEquals(listOf("320-flac"), files("320"))
    }

    @Test
    fun theFormatLeavesOutTheWordsOfTheSource() {
        assertEquals("FLAC 24-bit · 48 kHz", DriveCopy.formatOf("flac", "Lossless FLAC · NetEase Hi-Res · FLAC · 24-bit · 48kHz", 1_700L).format)
        assertEquals("FLAC 16-bit", DriveCopy.formatOf("flac", "FLAC 16-bit/44.1 kHz", 900L).format)
        assertEquals("FLAC", DriveCopy.formatOf("flac", "", 900L).format)
        assertEquals("ALAC 16-bit", DriveCopy.formatOf("m4a", "ALAC 16-bit", 900L).format)
        assertEquals("MP3 320 kbps", DriveCopy.formatOf("mp3", "320 kbps", 326L).format)
        assertEquals("Opus 131 kbps", DriveCopy.formatOf("opus", "", 131L).format)
    }

    @Test
    fun songsUseTwelveGigabytesOrWhatIsFree() {
        fun room(state: DriveStore.State) = state.room / DriveStore.GB
        assertEquals(12L, room(DriveStore.State(limit = 100 * DriveStore.GB, used = 5 * DriveStore.GB)))
        assertEquals(12L, room(DriveStore.State()))
        // Fifteen gigabytes with five in use, and one that always stays free.
        assertEquals(9L, room(DriveStore.State(limit = 15 * DriveStore.GB, used = 5 * DriveStore.GB)))
        // What the songs use themselves is no reason to let them have less.
        assertEquals(12L, room(DriveStore.State(limit = 15 * DriveStore.GB, used = 13 * DriveStore.GB, songBytes = 12 * DriveStore.GB)))
        assertEquals(80L, room(DriveStore.State(chosenRoom = 80 * DriveStore.GB, limit = 200 * DriveStore.GB)))
        assertEquals(0L, room(DriveStore.State(limit = 15 * DriveStore.GB, used = 15 * DriveStore.GB)))
    }

    @Test
    fun aDownloadIsPutTogetherFromItsParts() {
        val sent = put(bytes = 9_000_001)
        val content = ByteArray(9_000_001) { (it * 31 / 7).toByte() }
        drive.files.getValue(sent.id).content = content
        DriveSongs.refresh(context, api)
        ReflectionHelpers.setField(Drive, "requests", api)
        online(context)
        try {
            var came = 0L
            val saved = DriveStreams.download(context, track, "HIGH", context.cacheDir, { false }) { bytes, _ -> came = maxOf(came, bytes) }!!
            assertArrayEquals(content, saved.stagingFile!!.readBytes())
            assertEquals(content.size.toLong(), came)
            assertNull(DriveStreams.download(context, track, "HIGH", context.cacheDir, { true }) { _, _ -> })
        } finally {
            ReflectionHelpers.setField(Drive, "requests", null)
        }
    }

    @Test
    fun aLineOfTheListIsReadAsItWasWritten() {
        val copy = copy(track, bytes = 123L, rules = "match-v3:")
        val read = DriveCopies.parse(DriveCopies.line(copy))!!
        assertEquals(DriveCopies.line(copy), DriveCopies.line(read))
        assertEquals(copy.name.key, read.name.key)
        assertEquals("Song one", read.song.title)
        assertNull(DriveCopies.parse("a line of something else"))
    }

    @Test
    fun aLineOfAnEarlierVersionIsOfASongThatNobodyChose() {
        val line = DriveCopies.line(copy(track, chosen = true))
        assertTrue(DriveCopies.parse(line)!!.chosen)
        assertFalse(DriveCopies.parse(line.substringBeforeLast('\t'))!!.chosen)
    }

    @Test
    fun aChosenCopyStaysWhenTheRulesOfItsSourceChange() {
        assertFalse(copy(track, rules = "match-v0:").usable)
        assertTrue(copy(track, rules = "match-v0:", chosen = true).usable)
    }

    private fun copy(name: String, tier: String, kbps: Long, chosen: Boolean = false, rules: String = "") = DriveCopy(
        file = name, name = PlaybackCache.CopyName(ProviderDefaults.YOUTUBE_ID, tier, track, rules, name),
        song = DriveCopies.song(track, "", "", "", "", 200_000, explicit = false),
        bytes = kbps * 200_000L / 8L, container = "m4a", quality = "", waitedMs = 0L, sentAt = 0L, chosen = chosen,
    )

    /** A song put into Drive came from YouTube, and then played from there although NoteBurner had it lossless. */
    @Test
    fun aCopyThatShouldHaveBeenLosslessLetsTheSourcesGoFirst() {
        val lossless = PluginContract.Quality.LOSSLESS
        val instead = copy("instead", lossless, 130L, chosen = true)
        assertFalse(instead.playsFirst(lossless))
        assertTrue("at another quality it is what the listener chose", instead.playsFirst("320"))
        assertTrue(copy("whole", lossless, 900L, chosen = true).playsFirst(lossless))
        assertTrue("compressed on purpose", copy("small", "128", 130L, chosen = true).playsFirst(lossless))
        assertFalse("nobody chose it", copy("other", "128", 130L).playsFirst("320"))
    }

    /** "DANCA DO VERAO" was set to one source, which took no requests, and its copy from another one stayed unused. */
    @Test
    fun aCopyStepsInForASourceThatDoesNotPlay() {
        online(context)
        val lossless = PluginContract.Quality.LOSSLESS
        val wanted = TrackDescriptor(spotishitTrackId = track, title = "", spotifyTrackId = track, preferredQuality = lossless)
        fun instead(chosenOnly: Boolean = false) = DrivePlayback.instead(context, wanted, chosenOnly)?.streamResult?.audio?.contentLengthBytes
        assertNull(instead())

        val small = copy("small", lossless, 130L, rules = currentRules())
        DriveCopies.add(context, small)
        assertEquals("any copy is better than silence", small.bytes, instead())
        assertNull("nobody put it there", instead(chosenOnly = true))

        val mine = copy("mine", lossless, 256L, chosen = true, rules = currentRules())
        DriveCopies.add(context, mine)
        assertEquals(mine.bytes, instead(chosenOnly = true))
        assertEquals(mine.bytes, instead())

        DriveStreams.gaveUp(context, mine.name.key)
        assertEquals("a copy that did not play is left alone", small.bytes, instead())
        DriveStreams.askAgain()
        assertEquals(mine.bytes, instead())
    }

    @Test
    fun theBestCopyPlaysFirst() {
        fun first(tier: String, metered: Boolean, vararg copies: DriveCopy, onPhone: String = "") =
            DrivePlayback.ordered(copies.toList(), tier, metered) { it.file == onPhone }.map(DriveCopy::file)
        val small = copy("small", "128", 130L)
        val large = copy("large", "320", 320L)
        val whole = copy("whole", PluginContract.Quality.LOSSLESS, 900L)
        assertEquals(listOf("large", "whole", "small"), first("320", false, small, whole, large))
        assertEquals(listOf("whole", "large", "small"), first(PluginContract.Quality.LOSSLESS, false, small, large, whole))
        // The listener's own choice comes before others that are as good.
        assertEquals(listOf("mine", "large"), first("320", false, large, copy("mine", "160", 256L, chosen = true)))
        // A metered network takes no more than about twice what was asked for.
        assertEquals(listOf("small"), first("128", true, whole, small, large))
        assertEquals(listOf("whole"), first(PluginContract.Quality.LOSSLESS, true, whole))
        // One that lies on the phone takes nothing from it.
        assertEquals(listOf("whole"), first("128", true, whole, large, onPhone = "whole"))
    }

    @Test
    fun songsPlayedLessMakeRoom() {
        val worth = mapOf("a" to 1.0, "b" to 5.0, "c" to 3.0)
        val held = worth.keys.map { copy(it) }
        fun leaving(tooMuch: Long, value: Double) =
            DriveSongs.leaving(held, tooMuch, value) { worth.getValue(it.name.trackId) }?.map { it.name.trackId }
        assertEquals(emptyList<String>(), leaving(0L, 0.0))
        assertEquals(listOf("a"), leaving(10L, 4.0))
        assertEquals(listOf("a", "c"), leaving(11L, 4.0))
        assertNull(leaving(21L, 4.0))
    }

    @Test
    fun fileNamesHoldNothingADiskRefuses() {
        assertEquals("AC-DC", DriveSongFile.clean("AC/DC", "Song"))
        assertEquals("What Live", DriveSongFile.clean(" What? \"Live\". ", "Song"))
        assertEquals("Song", DriveSongFile.clean("??", "Song"))
        assertEquals("07 Title", DriveSongFile.numbered("Title", 7, 1))
        assertEquals("2-07 Title", DriveSongFile.numbered("Title", 7, 2))
        assertEquals("Title", DriveSongFile.numbered("Title", null, null))
    }
}
