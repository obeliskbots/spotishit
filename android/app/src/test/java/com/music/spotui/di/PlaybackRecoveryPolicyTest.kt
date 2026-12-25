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

package com.music.spotui.di

import androidx.media3.common.PlaybackException
import com.metrolist.spotify.Spotify
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryPolicyTest {

    @Test
    fun poorOrOfflineNetworkNeverSkipsAndHoldsForRecovery() {
        assertFalse(
            PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = true,
                offlineOrPoorNetwork = true,
                blockedByProvider = false,
                networkOrTimeoutFailure = false,
            ),
        )
        assertTrue(
            PlaybackRecoveryPolicy.shouldHoldAndRecover(
                userPaused = false,
                isLocalFile = false,
                blockedByProvider = false,
                offlineOrPoorNetwork = true,
                networkOrTimeoutFailure = false,
            ),
        )
    }

    @Test
    fun timeoutFailureNeverSkipsEvenWhenConnectivityManagerLooksOnline() {
        assertFalse(
            PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = true,
                offlineOrPoorNetwork = false,
                blockedByProvider = false,
                networkOrTimeoutFailure = true,
            ),
        )
        assertTrue(
            PlaybackRecoveryPolicy.shouldHoldAndRecover(
                userPaused = false,
                isLocalFile = false,
                blockedByProvider = false,
                offlineOrPoorNetwork = false,
                networkOrTimeoutFailure = true,
            ),
        )
    }

    @Test
    fun genuinelyUnavailableTrackOnHealthyNetworkStillAllowsSkip() {
        assertTrue(
            PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = true,
                offlineOrPoorNetwork = false,
                blockedByProvider = false,
                networkOrTimeoutFailure = false,
            ),
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldAndRecover(
                userPaused = false,
                isLocalFile = false,
                blockedByProvider = false,
                offlineOrPoorNetwork = false,
                networkOrTimeoutFailure = false,
            ),
        )
    }

    @Test
    fun userPauseOrLocalFileDoesNotHoldForNetworkRecovery() {
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldAndRecover(
                userPaused = true,
                isLocalFile = false,
                blockedByProvider = false,
                offlineOrPoorNetwork = true,
                networkOrTimeoutFailure = true,
            ),
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldHoldAndRecover(
                userPaused = false,
                isLocalFile = true,
                blockedByProvider = false,
                offlineOrPoorNetwork = true,
                networkOrTimeoutFailure = true,
            ),
        )
    }

    @Test
    fun aRewindPastWhatAStreamKeepsIsNotAFailureOfItsProvider() {
        assertTrue(PlaybackRecoveryPolicy.isRewindPastStream(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE))
        assertFalse(PlaybackRecoveryPolicy.isRewindPastStream(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertFalse(PlaybackRecoveryPolicy.isRewindPastStream(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test
    fun detectsNetworkThrowablesAndErrorCodes() {
        assertTrue(PlaybackRecoveryPolicy.isNetworkErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(PlaybackRecoveryPolicy.isNetworkErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertTrue(PlaybackRecoveryPolicy.isNetworkErrorCode(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertFalse(PlaybackRecoveryPolicy.isNetworkErrorCode(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))

        assertTrue(PlaybackRecoveryPolicy.isNetworkThrowable(RuntimeException(SocketTimeoutException("Read timed out"))))
        assertTrue(PlaybackRecoveryPolicy.isNetworkThrowable(IOException("Unable to resolve host \"i.scdn.co\"")))
        assertTrue(PlaybackRecoveryPolicy.isNetworkThrowable(UnknownHostException("music.163.com")))
        assertFalse(PlaybackRecoveryPolicy.isNetworkThrowable(IllegalStateException("codec init error")))
    }

    @Test
    fun aSourceWithoutAStreamOrAnUnreadableByteIsASourceFailureNotANetworkDrop() {
        val refused = IOException(DeferredStreamDataSource.SourceUnavailableException("No stream available for Song"))
        assertTrue(PlaybackRecoveryPolicy.isSourceStreamFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, refused))
        assertTrue(
            PlaybackRecoveryPolicy.isSourceStreamFailure(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, null),
        )
        val cut = IOException("unexpected end of stream")
        assertFalse(PlaybackRecoveryPolicy.isSourceStreamFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, cut))
        assertTrue(PlaybackRecoveryPolicy.isNetworkThrowable(cut))
    }

    @Test
    fun detectsNetworkPluginErrors() {
        assertTrue(PlaybackRecoveryPolicy.isNetworkPluginError(PluginHostError.Timeout("p", "resolve", 8_000L)))
        assertTrue(
            PlaybackRecoveryPolicy.isNetworkPluginError(
                PluginHostError.PluginReported(
                    "p",
                    PluginError(
                        code = PluginContract.ErrorCode.ERROR_NETWORK,
                        message = "NoteBurner could not reach Spotify",
                    ),
                ),
            ),
        )
        assertFalse(
            PlaybackRecoveryPolicy.isNetworkPluginError(
                PluginHostError.PluginReported(
                    "p",
                    PluginError(
                        code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                        message = "Lossless FLAC has no stream for this song",
                    ),
                ),
            ),
        )
    }

    @Test
    fun aSourceThatReceivesTooManyRequestsDoesNotMoveTheQueueOn() {
        val busy = PluginHostError.PluginReported("p", PluginError(PluginContract.ErrorCode.ERROR_RATE_LIMITED, "HTTP 429"))
        val missing = PluginHostError.PluginReported("q", PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, "Not found"))
        assertTrue(PlaybackRecoveryPolicy.isRateLimitPluginError(busy))
        assertTrue(
            PlaybackRecoveryPolicy.isRateLimitPluginError(
                PluginHostError.PinnedUnavailable("p", "ARCOD", "ARCOD is receiving too many requests right now", causeError = busy),
            ),
        )
        assertTrue(
            PlaybackRecoveryPolicy.isRateLimitPluginError(
                PluginHostError.AllProvidersFailed("stream", listOf(ProviderAttemptError("p", busy))),
            ),
        )
        assertFalse(
            "a source that lacks the song still lets the queue move on",
            PlaybackRecoveryPolicy.isRateLimitPluginError(
                PluginHostError.AllProvidersFailed("stream", listOf(ProviderAttemptError("p", busy), ProviderAttemptError("q", missing))),
            ),
        )
        assertFalse(PlaybackRecoveryPolicy.isRateLimitPluginError(PluginHostError.AllProvidersFailed("stream", emptyList())))
    }

    @Test
    fun optionalProviderSignInAndMissingRecordingDoNotHoldPlaybackForNetworkRecovery() {
        val error = PluginHostError.AllProvidersFailed(
            "stream",
            listOf(
                ProviderAttemptError(
                    ProviderDefaults.YOUTUBE_ID,
                    PluginHostError.PluginReported(
                        ProviderDefaults.YOUTUBE_ID,
                        PluginError(PluginContract.ErrorCode.ERROR_AUTH_REQUIRED, "Connect your account to this host"),
                    ),
                ),
                ProviderAttemptError(
                    ProviderDefaults.YOUTUBE_ID,
                    PluginHostError.PluginReported(
                        ProviderDefaults.YOUTUBE_ID,
                        PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, "No acceptable YouTube match"),
                    ),
                ),
            ),
        )
        assertTrue(
            PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = true,
                offlineOrPoorNetwork = false,
                blockedByProvider = false,
                networkOrTimeoutFailure = PlaybackRecoveryPolicy.isNetworkPluginError(error),
            ),
        )
    }

    @Test
    fun definitiveFailureAfterReconnectKeepsTheSelectedTrack() {
        assertFalse(
            PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = true,
                offlineOrPoorNetwork = false,
                blockedByProvider = false,
                networkOrTimeoutFailure = false,
                recoveringSelectedTrack = true,
            ),
        )
    }

    @Test
    fun automaticRetriesBackOffAndGoOnForSomeHours() {
        val waits = generateSequence(0) { it + 1 }.map(PlaybackRecoveryPolicy::recoveryDelayMs).takeWhile { it != null }.map { it!! }.toList()
        assertEquals(listOf(2_000L, 5_000L, 12_000L, 30_000L, 60_000L, 120_000L, 300_000L), waits.take(7))
        assertTrue("the waits never get shorter", waits.zipWithNext().all { (first, second) -> second >= first })
        assertTrue("${waits.sum()} ms", waits.sum() in 2 * 3_600_000L..3 * 3_600_000L)
        assertFalse(PlaybackRecoveryPolicy.offersPlay(12_000L))
        assertTrue(PlaybackRecoveryPolicy.offersPlay(30_000L))
    }

    @Test
    fun aFailingServerIsToldFromAMissingSong() {
        for (code in listOf(408, 429, 500, 502, 503, 504)) {
            assertTrue("$code", PlaybackRecoveryPolicy.isServerFailure(IOException(Spotify.SpotifyException(code, "answer"))))
        }
        for (code in listOf(400, 401, 403, 404, 410, 416)) {
            assertFalse("$code", PlaybackRecoveryPolicy.isServerFailure(Spotify.SpotifyException(code, "answer")))
        }
        assertFalse(PlaybackRecoveryPolicy.isServerFailure(null))
    }

    @Test
    fun oneSourceWithAFailingServerKeepsTheSong() {
        fun reported(code: Int, text: String, retryAfterMs: Long = 0L) = PluginHostError.PluginReported(
            "ext", PluginError(code = code, message = text, retryAfterMs = retryAfterMs),
        )
        fun failed(vararg errors: PluginHostError) =
            PluginHostError.AllProvidersFailed("stream", errors.map { ProviderAttemptError("ext", it) })
        val missing = reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "no match")
        for (passing in listOf(
            reported(PluginContract.ErrorCode.ERROR_NETWORK, "could not reach the service"),
            reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "HTTP 503"),
            reported(PluginContract.ErrorCode.ERROR_UNKNOWN, "search answered 500"),
            reported(PluginContract.ErrorCode.ERROR_RATE_LIMITED, "busy", retryAfterMs = 60_000L),
            PluginHostError.Timeout("ext", "resolveStream", 8_000L),
        )) {
            assertTrue(passing.message, PlaybackRecoveryPolicy.isPassingPluginError(failed(missing, passing)))
        }
        assertFalse(PlaybackRecoveryPolicy.isPassingPluginError(failed(missing, missing)))
        assertFalse("a source that rests for the day", PlaybackRecoveryPolicy.isPassingPluginError(
            failed(missing, reported(PluginContract.ErrorCode.ERROR_RATE_LIMITED, "daily limit", retryAfterMs = 20 * 3_600_000L)),
        ))
    }
}
