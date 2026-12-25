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
package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies when repeated network failures of one provider for one track count as a miss for
 * that track in [PluginDispatcher].
 */
class NetworkTrackMissTest {

    private fun reported(code: Int, message: String) =
        PluginHostError.PluginReported("ext", PluginError(code = code, message = message))

    @Test
    fun onlyPlainNetworkFailuresAreCounted() {
        assertTrue(SourceFailures.isNetworkFailure(reported(PluginContract.ErrorCode.ERROR_NETWORK, "could not reach the service")))
        assertFalse(SourceFailures.isNetworkFailure(reported(PluginContract.ErrorCode.ERROR_NETWORK, "request timed out")))
        assertFalse(SourceFailures.isNetworkFailure(reported(PluginContract.ErrorCode.ERROR_NETWORK, "device is offline")))
        assertFalse(SourceFailures.isNetworkFailure(reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "no match")))
    }

    @Test
    fun aFailingServerSaysNothingAboutTheSongUnderAnyCode() {
        val codes = listOf(
            PluginContract.ErrorCode.ERROR_NOT_FOUND, PluginContract.ErrorCode.ERROR_UNKNOWN,
            PluginContract.ErrorCode.ERROR_AUTH_REQUIRED, PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE,
        )
        val texts = listOf("HTTP 503", "search answered 500", "status=502", "HTTP/1.1 504 Gateway Timeout", "Service Unavailable")
        for (code in codes) for (text in texts) {
            val error = reported(code, text)
            assertFalse("$code $text", SourceFailures.isTrackRefusal(error))
            assertEquals("$code $text", 0L, SourceFailures.unavailabilityFor(error, lastSuccessAtMs = 9_000_000L, nowMs = 10_000_000L))
        }
        assertTrue(SourceFailures.isNetworkFailure(reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "HTTP 503")))
    }

    @Test
    fun aNumberInATextIsNoServerFailure() {
        for (text in listOf("no match among 500 songs", "HTTP 404", "track 503 has no file", "Direct is temporarily unavailable")) {
            assertTrue(text, SourceFailures.isTrackRefusal(reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, text)))
        }
    }

    @Test
    fun aSecondFailureWhileTheProviderServesOtherTracksIsAMiss() {
        val now = 10_000_000L
        assertTrue(SourceFailures.isRepeatedNetworkFailure(now - 120_000L, now - 60_000L, now))
    }

    @Test
    fun aSecondFailureOfAServerThatServedNothingSinceIsNotAMiss() {
        val now = 10_000_000L
        assertFalse(SourceFailures.isRepeatedNetworkFailure(now - 120_000L, now - 600_000L, now))
    }

    @Test
    fun aFirstFailureIsNotAMiss() {
        val now = 10_000_000L
        assertFalse(SourceFailures.isRepeatedNetworkFailure(null, now - 60_000L, now))
    }

    @Test
    fun anOldFailureOrNoRecentSuccessIsNotAMiss() {
        val now = 100_000_000L
        assertFalse(SourceFailures.isRepeatedNetworkFailure(now - 31 * 60_000L, now - 60_000L, now))
        assertFalse(SourceFailures.isRepeatedNetworkFailure(now - 60_000L, null, now))
        assertFalse(SourceFailures.isRepeatedNetworkFailure(now - 60_000L, now - 7 * 60 * 60_000L, now))
    }
}
