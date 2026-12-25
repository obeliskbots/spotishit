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

import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ProviderAttemptError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the row of a song says that could not be downloaded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DownloadFailuresTest {
    private val names = mapOf("a" to "Qobuz", "b" to "Tidal")

    private fun said(vararg codes: Pair<String, Int>, offline: Boolean = false) = DownloadFailures.reason(
        PluginHostError.AllProvidersFailed("download", codes.map { (id, code) ->
            ProviderAttemptError(id, PluginHostError.PluginReported(id, PluginError(code = code, message = "HTTP 401 at /v1")))
        }),
        offline,
    ) { names.getValue(it) }

    @Test
    fun theSourceAndWhyAreNamed() {
        assertEquals("Tidal needs you to sign in again", said("a" to ErrorCode.ERROR_NOT_FOUND, "b" to ErrorCode.ERROR_AUTH_REQUIRED))
        assertEquals("Qobuz is receiving too many requests right now", said("a" to ErrorCode.ERROR_RATE_LIMITED, "b" to ErrorCode.ERROR_NOT_FOUND))
        assertEquals("Couldn't reach Tidal", said("a" to ErrorCode.ERROR_NOT_FOUND, "b" to ErrorCode.ERROR_NETWORK))
    }

    @Test
    fun whatTheListenerCanDoComesFirst() {
        assertEquals(
            "Tidal needs you to sign in again",
            said("a" to ErrorCode.ERROR_NETWORK, "b" to ErrorCode.ERROR_AUTH_REQUIRED),
        )
    }

    @Test
    fun aSongNobodyHasSaysSo() {
        assertEquals("No download source has this track.", said("a" to ErrorCode.ERROR_NOT_FOUND, "b" to ErrorCode.ERROR_UNSUPPORTED))
    }

    @Test
    fun withoutAConnectionNoSourceIsBlamed() {
        assertEquals("You're offline", said("a" to ErrorCode.ERROR_NETWORK, offline = true))
    }

    @Test
    fun anAnswerThatTellsNothingLeavesTheUsualText() {
        assertNull(said("a" to ErrorCode.ERROR_UNKNOWN))
        assertNull(DownloadFailures.reason(PluginHostError.AllProvidersFailed("download", emptyList()), false) { it })
    }
}
