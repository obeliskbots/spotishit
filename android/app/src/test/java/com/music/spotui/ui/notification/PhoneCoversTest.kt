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

package com.music.spotui.ui.notification

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.di.CurrentSongState
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.stream.NowArtwork
import java.io.FileNotFoundException
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** An album without a picture is not searched again and again, and a picture that is added later is found. */
@Config(sdk = [34], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class PhoneCoversTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val real = PhoneCovers.open
    private val album = "content://media/external/audio/albumart/7"
    private val asked = mutableListOf<String>()
    private var picture: ByteArray? = null
    private var trouble: Exception = FileNotFoundException("No album art found")

    @Before
    fun library() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(LocalLibraryStore.audioPermission())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        PhoneCovers.askAgain()
        PhoneCovers.open = { _, uri ->
            asked += uri
            picture ?: throw trouble
        }
    }

    @After
    fun restore() {
        PhoneCovers.open = real
        PhoneCovers.onAskAgain = null
        PhoneCovers.askAgain()
    }

    private fun read(uri: String = album) = PhoneCovers.read(context, uri)

    private fun pass(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    @Test
    fun aMissingCoverIsAskedForTwiceAndThenRemembered() {
        repeat(5) { assertNull(read()) }
        assertEquals("requests of the same moment", 1, asked.size)
        assertFalse(PhoneCovers.isMissing(album))
        pass(PhoneCovers.DOUBT_MS)
        assertNull(read())
        assertTrue(PhoneCovers.isMissing(album))
        repeat(20) {
            pass(60_000L)
            assertNull(read())
        }
        assertEquals(2, asked.size)
        assertNull(read("content://media/external/audio/albumart/8"))
        assertEquals("another album is asked for", 3, asked.size)
    }

    @Test
    fun aMissingCoverIsNotLoadedAheadEither() {
        assertTrue("nothing is known yet", NowArtwork.isWorthLoading(album))
        read()
        pass(PhoneCovers.DOUBT_MS)
        read()
        assertFalse(NowArtwork.isWorthLoading(album))
        assertTrue(NowArtwork.isWorthLoading("https://example.org/cover.jpg"))
        assertFalse(NowArtwork.isWorthLoading(""))
    }

    @Test
    fun aCoverIsThereAsSoonAsFilesChange() {
        read()
        pass(PhoneCovers.DOUBT_MS)
        read()
        picture = byteArrayOf(1, 2)
        assertNull(read())
        PhoneCovers.askAgain()
        assertArrayEquals(picture, read())
        assertFalse(PhoneCovers.isMissing(album))
    }

    @Test
    fun aLibraryThatWasOnlyStartingIsAskedAgain() {
        read()
        pass(PhoneCovers.DOUBT_MS)
        picture = byteArrayOf(3)
        assertArrayEquals(picture, read())
        picture = null
        assertNull(read())
        assertFalse("the picture was there a moment ago", PhoneCovers.isMissing(album))
    }

    @Test
    fun anotherTroubleSaysNothingAboutTheCover() {
        trouble = SecurityException("no permission")
        repeat(3) { read() }
        assertEquals(3, asked.size)
        assertFalse(PhoneCovers.isMissing(album))
    }

    /** The access to the music is often given while the app stays open. */
    @Test
    fun aCoverRefusedWithoutAccessIsThereOnceItIsGiven() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(LocalLibraryStore.audioPermission())
        repeat(3) {
            assertNull(read())
            pass(PhoneCovers.DOUBT_MS)
        }
        assertFalse(PhoneCovers.isMissing(album))
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(LocalLibraryStore.audioPermission())
        picture = byteArrayOf(4)
        assertArrayEquals(picture, read())
    }

    /** The session gave up on the cover until the next song. */
    @Test
    fun theSessionLooksAgainForTheCoverOfTheSongThatPlays() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        val state = CurrentSongState().also { it.updateSongState(album, "Song", "Singer", true, 7, 0, "Album") }
        val covers = SessionCovers(context, CoroutineScope(Dispatchers.Unconfined), state) {}
        PhoneCovers.onAskAgain = covers::lookAgainOnPhone
        repeat(2) {
            read()
            pass(PhoneCovers.DOUBT_MS)
        }
        assertTrue(PhoneCovers.isMissing(album))
        asked.clear()
        PhoneCovers.askAgain()
        val until = System.nanoTime() + 5_000_000_000L
        while (asked.isEmpty() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(album, asked.firstOrNull())
    }

    /** The details stay the same object while nothing changes, and what is known of the cover belongs to them. */
    @Test
    fun theDetailsOfASongFollowWhatIsKnownOfItsCover() {
        val memo = SessionMetadataMemo()
        fun announced() = memo.resolve(null, "Song", "Singer", "Album", album, null).artworkUri?.toString()
        assertEquals(album, announced())
        repeat(2) {
            read()
            pass(PhoneCovers.DOUBT_MS)
        }
        assertNull(announced())
        PhoneCovers.askAgain()
        assertEquals(album, announced())
    }

    @Test
    fun onlyAddressesOfTheMediaLibraryCount() {
        assertTrue(PhoneCovers.isOne(album))
        assertFalse(PhoneCovers.isMissing("https://i.scdn.co/image/a"))
    }

    @Test
    fun theSessionNamesACoverOnlyWhileTheLibraryMayHaveIt() {
        fun announced() = resolveSessionMediaMetadata(null, "Song", "Singer", "Album", album).artworkUri?.toString()
        assertEquals(album, announced())
        assertNull(read())
        assertEquals("the first answer is not certain", album, announced())
        pass(PhoneCovers.DOUBT_MS)
        assertNull(read())
        assertNull(announced())
        PhoneCovers.askAgain()
        assertEquals(album, announced())
    }
}
