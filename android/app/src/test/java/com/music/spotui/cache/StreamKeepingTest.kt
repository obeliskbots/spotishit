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
package com.music.spotui.cache

import android.app.Application
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamKeepingTest {
    @Before
    @After
    fun reset() = StreamKeeping.resetForTest()

    /** On 2026-12-23 a log showed one song looked up and thrown away 31 times in a day. */
    @Test
    fun anExtensionThatOnlyAnswersWithPipesIsNotAskedAhead() {
        StreamKeeping.notKept("ak1ra/3", "a", pipe = true)
        StreamKeeping.notKept("ak1ra/3", "a", pipe = true)
        assertFalse("the same song would come as a pipe again", StreamKeeping.worthAsking("ak1ra/3", "a"))
        assertTrue("one song says nothing about the others", StreamKeeping.worthAsking("ak1ra/3", "b"))
        StreamKeeping.notKept("ak1ra/3", "b", pipe = true)
        assertFalse(StreamKeeping.worthAsking("ak1ra/3", "a"))
        assertFalse(StreamKeeping.worthAsking("ak1ra/3", "c"))
        assertTrue("another extension", StreamKeeping.worthAsking("arcod/1", "c"))
        assertTrue("a new version may answer in another way", StreamKeeping.worthAsking("ak1ra/4", "c"))
    }

    @Test
    fun anExtensionThatAlsoGivesFilesIsStillAsked() {
        StreamKeeping.notKept("mixed", "a", pipe = true)
        StreamKeeping.kept("mixed")
        StreamKeeping.notKept("mixed", "b", pipe = true)
        assertTrue(StreamKeeping.worthAsking("mixed", "c"))
    }

    @Test
    fun aSongThatCameAsAPlaylistIsLeftOutByItself() {
        StreamKeeping.notKept("youtube", "live", pipe = false)
        assertFalse(StreamKeeping.worthAsking("youtube", "live"))
        assertTrue(StreamKeeping.worthAsking("youtube", "song"))
    }

    /** On 2026-12-24 a source without a server was started and asked for the same song at every opening of a page. */
    @Test
    fun aSongThatASourceCouldNotServeIsLeftAloneForAWhile() {
        StreamKeeping.failed("arcod/1", "a")
        assertTrue(StreamKeeping.failedLately("arcod/1", "a"))
        assertFalse("another song", StreamKeeping.failedLately("arcod/1", "b"))
        assertFalse("a new version", StreamKeeping.failedLately("arcod/2", "a"))
        ShadowSystemClock.advanceBy(Duration.ofMillis(StreamKeeping.FAILED_REST_MS))
        assertFalse(StreamKeeping.failedLately("arcod/1", "a"))
    }
}
