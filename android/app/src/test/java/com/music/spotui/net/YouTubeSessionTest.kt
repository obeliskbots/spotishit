/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.net

import com.metrolist.innertube.InnerTubeStatusException
import com.metrolist.innertube.YouTube
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Which visitor id the built-in YouTube reader goes on with when the player service refuses one. */
class YouTubeSessionTest {
    private val asked = ArrayList<String?>()
    private val given = ArrayDeque(listOf("second", "third", "fourth"))
    private val fetch = YouTubeSession.newVisitorId

    @Before
    fun setUp() {
        YouTube.visitorData = "first"
        YouTubeSession.newVisitorId = { given.removeFirstOrNull() }
    }

    @After
    fun tearDown() {
        YouTube.visitorData = null
        YouTubeSession.newVisitorId = fetch
    }

    /** A lookup for which the player service refuses the ids in [refused]. */
    private fun lookup(vararg refused: String, code: Int = 400) = runBlocking {
        YouTubeSession.withAcceptedVisitor {
            asked += YouTube.visitorData
            if (YouTube.visitorData in refused) Result.failure(InnerTubeStatusException(code, "")) else Result.success("song")
        }
    }

    @Test
    fun aRefusedIdIsReplacedAndTheNewOneKept() {
        assertEquals("song", lookup("first", "second").getOrNull())
        assertEquals("song", lookup("first", "second").getOrNull())
        assertEquals(listOf("first", "second", "third", "third"), asked)
    }

    @Test
    fun anotherErrorKeepsTheId() {
        assertTrue(lookup("first", code = 500).isFailure)
        assertEquals(listOf<String?>("first"), asked)
    }

    @Test
    fun theLookupEndsWhenEveryIdIsRefused() {
        assertTrue(lookup("first", "second", "third", "fourth").isFailure)
        assertEquals(listOf("first", "second", "third"), asked)
    }

    @Test
    fun theLookupEndsWhenNoNewIdArrives() {
        given.clear()
        assertTrue(lookup("first").isFailure)
        assertEquals(listOf<String?>("first"), asked)
    }
}
