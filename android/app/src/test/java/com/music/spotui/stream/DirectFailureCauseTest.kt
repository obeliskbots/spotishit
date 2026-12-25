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

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The reasons of a Direct attempt that say nothing about the song, told from a refusal of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectFailureCauseTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun status(reason: String, track: String = "t1") =
        "track=$track phase=Firefox fallback: $reason stage=license elapsedMs=1503"

    @Test
    fun aFailingServerIsNamed() {
        for (reason in listOf(
            "license HTTP 503", "license HTTP 500", "manifest HTTP 502", "SocketTimeoutException: timeout",
            "failed to connect to host", "Spotify authentication unavailable", "Unexpected end of stream",
        )) assertTrue(reason, DirectFailureCause.namesServers(status(reason)))
    }

    @Test
    fun aRefusalOfTheSongIsNot() {
        for (reason in listOf("license HTTP 403", "track not available", "no file in this format", "manifest HTTP 404")) {
            assertFalse(reason, DirectFailureCause.namesServers(status(reason)))
        }
        assertFalse("the numbers around the reason", DirectFailureCause.namesServers("track=t1 phase=ready stage=http 503 elapsedMs=500"))
    }

    @Test
    fun theReasonOfASongIsKeptUntilItsNextAttempt() {
        ProtectedDiagnostics.recordStatus(context, status("license HTTP 503"))
        assertTrue("it was not asked for", DirectFailureCause.mayPlayLater("song one"))
        assertTrue(DirectFailureCause.note(context, "song one", "t1"))
        assertFalse("the status is about another song", DirectFailureCause.note(context, "song two", "t2"))
        assertTrue(DirectFailureCause.mayPlayLater("song one"))
        ProtectedDiagnostics.recordStatus(context, status("license HTTP 403"))
        assertFalse(DirectFailureCause.note(context, "song one", "t1"))
        assertFalse(DirectFailureCause.mayPlayLater("song one"))
    }
}
