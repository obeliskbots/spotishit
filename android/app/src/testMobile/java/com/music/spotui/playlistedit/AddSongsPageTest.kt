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

package com.music.spotui.playlistedit

import android.app.Application
import android.content.Context
import android.provider.Settings
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.additions.PhoneMusic
import com.music.spotui.playlistedit.AddSongsWindow.Companion.LISTS
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The Add to this playlist page: its chips, the extensions behind one of them, and the note about songs outside Spotify. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class AddSongsPageTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val page = AddSongsWindow(context)
    private val others = listOf("Songs", "From your Liked Songs", "Most played", "Recently played")
    private val tiles = listOf("YouTube Music", "WebDAV", "JioSaavn", PhoneMusic.NAME)

    private val windows = listOf(
        PhoneWindow(411, 830), PhoneWindow(360, 640, 1.3f, buttons = 48), PhoneWindow(320, 568, 1.5f, buttons = 48),
        PhoneWindow(320, 568, 1.5f, rightToLeft = true), PhoneWindow(1280, 800),
    )

    private fun ShownPage.names() = controls().map { it.name }

    @After
    fun reset() {
        RuntimeEnvironment.setFontScale(1f)
        PlaylistEdit.closeAdd()
    }

    @Test
    fun extensionsOpenOutOfTheirChipAndFoldAgain() = page.open {
        assertEquals("Extensions stands after Songs", listOf("Songs", "Extensions"), controls().filter { it.name in others + "Extensions" }.sortedBy { it.whole.left }.map { it.name }.take(2))
        assertTrue(names().none { it in tiles })
        for (fold in listOf({ press("Clear filters") }, { page.back(this) })) {
            press("Extensions")
            assertTrue(names().containsAll(tiles + "Clear filters"))
            assertTrue(names().none { it in others })
            fold()
            assertTrue(names().containsAll(others))
            assertTrue(names().none { it in tiles || it == "Clear filters" })
            assertTrue("the suggestions are back", "Harbour Lights" in texts())
        }
        assertNotNull(PlaylistEdit.adding)
        page.back(this)
        assertNull("from the chips Back closes the page", PlaylistEdit.adding)
    }

    /** The page opens with the first songs of a long playlist; the others are marked once they are read. */
    @Test
    fun songsFurtherDownInThePlaylistAreMarkedOnceTheyAreRead() {
        val read = CompletableDeferred<List<String>>()
        page.open(target = page.playlist.copy(rest = { read.await() })) {
            assertTrue("Harbour Lights" in texts())
            assertFalse(texts().any { "In this playlist" in it })
            read.complete(listOf("%022d".format(0)))
            assertTrue("the row says so", until { texts().any { "In this playlist" in it } })
        }
    }

    @Test
    fun theTilesGrowOutOfTheChip() = page.open {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        startPress("Extensions")
        repeat(9) { pass(16) }
        val moving = controls().associateBy { it.name }
        settle()
        val open = controls().associateBy { it.name }
        assertTrue(others.all { it in moving })
        assertTrue(moving.getValue("WebDAV").whole.left < open.getValue("WebDAV").whole.left)
        assertTrue(open.getValue("Extensions").whole.left < moving.getValue("Extensions").whole.left)
        assertTrue("the first tile begins below its chip", open.getValue("YouTube Music").whole.left < open.getValue("Extensions").whole.right)
    }

    @Test
    @Config(sdk = [28])
    fun versionsWithoutBlurDrawTheSameChips() = page.open {
        press("Extensions")
        assertTrue(names().containsAll(tiles + "Clear filters"))
        assertEquals(page.view.width, picture().width)
    }

    @Test
    fun withoutAnimationsTheTilesAreThereAtOnce() {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        page.open {
            startPress("Extensions")
            pass(32)
            val found = controls().associateBy { it.name }
            assertTrue(others.none { it in found })
            assertEquals(16f, found.getValue("Clear filters").whole.left)
            for (name in tiles + "Clear filters") assertEquals(name, found.getValue("Extensions").whole.height, found.getValue(name).whole.height)
        }
    }

    @Test
    fun aListOpensInPlaceAndStaysOpenWhileThePageIs() = page.open {
        press("Extensions")
        assertTrue("an extension without lists says that it can be searched", shows("Search YouTube Music"))
        press("WebDAV")
        assertTrue("${texts()}", shows(*LISTS.toTypedArray(), "13 songs"))
        press("Long drives")
        assertTrue(shows("Harbour Lights") && "Morning" !in texts())
        scroll(200f)
        val scrolled = texts()
        press("JioSaavn")
        assertFalse("Paper Boats" in texts())
        press("WebDAV")
        assertEquals("the list is where it was left", scrolled, texts())
        page.back(this)
        assertTrue("Back leads to the lists", "Morning" in texts())
        assertTrue("Clear filters" in names())
        press("Favourites")
        assertTrue(shows("Harbour Lights"))
        scroll(-50f)
        press("Favourites")
        assertTrue("so does the name of the list", "Morning" in texts())
        assertEquals("every list was read once", listOf("server/", "server/Long drives", "server/Favourites"), page.asked)
    }

    @Test
    fun typingSearchesTheChosenExtensionAlone() = page.open {
        press("Extensions")
        press("WebDAV")
        page.asked.clear()
        type("snow")
        assertTrue("${texts()}", until { names().count { it.startsWith("Add ") } == 2 })
        assertEquals(listOf("server:snow"), page.asked)
        press("YouTube Music")
        assertTrue(shows("Glass Garden"))
        assertEquals(listOf("server:snow", "youtube:snow"), page.asked)
        press("Clear filters")
        assertTrue("the engines to search stand in their place", names().containsAll(listOf("Spotify", "YouTube Music", "WebDAV")))
        assertFalse(PhoneMusic.NAME in names())
    }

    @Test
    fun musicOfThisPhoneAsksForThePermissionFirst() = page.open {
        press("Extensions")
        press(PhoneMusic.NAME)
        assertTrue("Allow access to music files" in texts())
    }

    @Test
    fun likedSongsTakeSongsOfEveryEngine() {
        PlaylistEdit.openAddToLiked(emptyList())
        page.open(target = PlaylistEdit.adding!!) {
            val chips = controls().filter { it.name in others + "Extensions" }.sortedBy { it.whole.left }.map { it.name }
            assertEquals("all but its own songs", listOf("Songs", "Extensions", "Most played", "Recently played"), chips)
            press("Extensions")
            assertTrue(names().containsAll(tiles))
            press("WebDAV")
            press("Morning")
            press("Add Paper Boats to playlist")
            assertTrue("it is liked on this phone", until { LikedAdditions.join(context, emptyList()).any { it.title == "Paper Boats" } })
        }
    }

    @Test
    fun theChipOfAMusicServiceShowsItsMarkAndMusic() = page.open {
        press("Extensions")
        assertTrue("${texts()}", "Music" in texts())
        assertFalse("the mark says YouTube", "YouTube Music" in texts())
    }

    @Test
    fun theMostPlayedSongsAreAskedForOnceTheirChipIsChosen() = page.open {
        assertFalse("Check your connection and try again." in texts())
        press("Most played")
        assertTrue("without a connection the list says so", shows("Check your connection and try again."))
        press("Songs")
        assertTrue(shows("Harbour Lights"))
    }

    @Test
    fun theFirstSongOutsideSpotifyShowsTheNoteOnce() = page.open {
        press("Add Harbour Lights to playlist")
        assertTrue("a song of Spotify needs none", OutsideSongNote.due(context, AddCandidate("a", "", "", "", 0, false, address = "a")))
        press("Extensions")
        press("WebDAV")
        press("Morning")
        press("Add Paper Boats to playlist")
        assertFalse(OutsideSongNote.due(context, AddCandidate("a", "", "", "", 0, false, address = "a")))
        val note = ShownPage(page.view).apply { settle() }
        assertTrue("${note.texts()}", note.texts().containsAll(listOf("Only in Spotishit", "Got it")))
        note.press("Got it")
        settle()
        press("Add Night Train to playlist")
        assertTrue(names().count { it == "Added" } >= 2)
        assertFalse("Only in Spotishit" in ShownPage(page.view).texts())
    }

    @Test
    fun theNoteFitsAndLeadsToDriveUntilItIsConnected() {
        val address = "server:${AddSongsWindow.SERVER}/1"
        val song = AddCandidate(address, "Harbour Lights", "Ada Winter", "", 180_000, false, "", address)
        for (window in windows) for (connected in listOf(false, true, null)) {
            var opened = 0
            window.open({ OutsideSongBody(song, connected, onDrive = { opened++ }, onDone = {}) }) {
                val drive = "Works best with Drive"
                assertEquals("$window", emptyList<String>(), window.copy(status = 0).faults(controls(), listOfNotNull("Got it", drive.takeIf { connected == false })))
                assertEquals(connected != null, drive in texts())
                assertEquals("$window", emptyList<String>(), shortened() + broken())
                if (connected == false) press(drive)
            }
            assertEquals(if (connected == false) 1 else 0, opened)
        }
    }

    @Test
    fun everythingFitsInEveryWindow() {
        for (window in windows) page.open(window) {
            press("Extensions")
            val found = controls().filter { it.name in tiles + "Clear filters" && !it.cut }
            assertEquals("$window", emptyList<String>(), window.copy(status = 0).faults(found, listOf("Clear filters")))
            press("WebDAV")
            assertTrue("$window", shows(LISTS[0]))
            assertEquals("$window", emptyList<String>(), shortened().filter { it in LISTS + tiles })
            val rows = controls().filter { it.name.startsWith("Morning") }
            assertTrue("$window: the first list begins below the tiles", rows.single().whole.top >= found.maxOf { it.whole.bottom })
            val sides = listOf("Clear filters", "Extensions", "WebDAV").map { name -> controls().first { it.name == name }.whole.left }
            assertEquals("$window", if (window.rightToLeft) sides.sortedDescending() else sides.sorted(), sides)
        }
    }
}
