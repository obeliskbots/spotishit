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
import android.content.Context
import com.music.spotui.di.SongPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that the place in an episode is kept when the copy that plays changes: the publisher's
 * file holds advertisements the service's copy does not have, so the same place has another time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PodcastProgressTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val id = "4rOoJ6Egrf8K2IrywzwOMk"

    /** The length the catalog lists, and that of a file with five minutes of advertisements. */
    private val listed = 55 * MINUTE
    private val file = 60 * MINUTE

    @After
    fun tearDown() {
        SongPlayer.currentRequest = ""
        SongPlayer.currentSource = ""
        found().clear()
    }

    @Test
    fun aPlaceReachedInTheFileIsNotLateInTheServicesCopy() {
        PodcastProgress.save(context, id, 40 * MINUTE, file, 37 * MINUTE)

        assertEquals(37 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed))
        assertEquals(40 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed, inFile = true))
    }

    @Test
    fun aPlaceNearTheEndOfTheFileDoesNotStartTheEpisodeOver() {
        PodcastProgress.save(context, id, 58 * MINUTE, file, 53 * MINUTE)

        assertEquals(58 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed, inFile = true))
        assertEquals(53 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed))
    }

    /** Records written before this place was stored: they stay where they were, and none is lost. */
    @Test
    fun olderRecordsKeepTheirPlace() {
        val prefs = context.getSharedPreferences("spotishit_podcast_progress", Context.MODE_PRIVATE)
        prefs.edit().putString(id, "${40 * MINUTE},$file,0,1").commit()
        assertEquals(40 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed))
        assertEquals(40 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed, inFile = true))

        // Two minutes were left in the file, so two minutes are left in the copy.
        prefs.edit().putString(id, "${58 * MINUTE},$file,0,1").commit()
        assertEquals(53 * MINUTE - REWIND, PodcastProgress.resumePosition(context, id, listed))

        prefs.edit().putString(id, "${10 * MINUTE},$listed,1,1").commit()
        assertEquals(0L, PodcastProgress.resumePosition(context, id, listed))
    }

    /** The parts added to a file are known only some seconds after it started. */
    @Test
    fun whatWasAddedStaysKnownWhileTheFileIsReadAgain() {
        PodcastProgress.save(context, id, 40 * MINUTE, file, 37 * MINUTE)
        PodcastProgress.save(context, id, 40 * MINUTE + 5_000L, file, null)
        assertEquals(37 * MINUTE + 5_000L, PodcastProgress.entry(context, id)?.catalogMs)

        // Another file, or a place further back, says nothing about what was added before it.
        PodcastProgress.save(context, id, 40 * MINUTE + 10_000L, file + MINUTE, null)
        assertEquals(40 * MINUTE + 10_000L, PodcastProgress.entry(context, id)?.catalogMs)
    }

    /** A restored session keeps the position of the file it played, which the other copy may take. */
    @Test
    fun aKeptPositionIsConvertedForTheOtherCopy() {
        PodcastProgress.save(context, id, 40 * MINUTE, file, 37 * MINUTE)

        assertEquals(37 * MINUTE + 2_000L, PodcastProgress.startPosition(context, id, 40 * MINUTE + 2_000L, listed, inFile = false))
        assertEquals(40 * MINUTE + 2_000L, PodcastProgress.startPosition(context, id, 40 * MINUTE + 2_000L, listed, inFile = true))
        // The copy could not play, and the file starts where the copy would have.
        assertEquals(40 * MINUTE - REWIND, PodcastProgress.startPosition(context, id, 37 * MINUTE - REWIND, listed, inFile = true))
        // A moment chosen by the listener is used as it is.
        assertEquals(12 * MINUTE, PodcastProgress.startPosition(context, id, 12 * MINUTE, listed, inFile = false))
        assertEquals(12 * MINUTE, PodcastProgress.startPosition(context, id, 12 * MINUTE, listed, inFile = true))
        // Without one the episode goes on where the listener stopped.
        assertEquals(37 * MINUTE - REWIND, PodcastProgress.startPosition(context, id, 0L, listed, inFile = false))
    }

    @Test
    fun theCatalogPlaceIsKnownOnceTheFileWasRead() {
        SongPlayer.currentRequest = "episode:$id"
        SongPlayer.currentSource = "Podcast"
        assertNull(InsertedAds.catalogPlace(id, 40 * MINUTE))

        found()[id] = listOf(0L..MINUTE, 20 * MINUTE..22 * MINUTE, 50 * MINUTE..52 * MINUTE)
        assertEquals(37 * MINUTE, InsertedAds.catalogPlace(id, 40 * MINUTE))

        // The service's copy has no added parts.
        SongPlayer.currentSource = "Direct"
        assertEquals(40 * MINUTE, InsertedAds.catalogPlace(id, 40 * MINUTE))
    }

    @Suppress("UNCHECKED_CAST")
    private fun found(): MutableMap<String, List<LongRange>> =
        InsertedAds::class.java.getDeclaredField("found").apply { isAccessible = true }.get(null) as MutableMap<String, List<LongRange>>

    private companion object {
        const val MINUTE = 60_000L
        const val REWIND = 3_000L
    }
}
