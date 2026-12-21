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
import androidx.media3.datasource.HttpDataSource
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.PluginHostError
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Pure decision rules for playback error recovery on poor or unavailable connections.
 *
 * Keeps the selected track through network failures and supplies the delay between retry attempts.
 */
internal object PlaybackRecoveryPolicy {

    private val BACKOFF_MS = longArrayOf(2_000L, 5_000L, 12_000L)

    /** Returns true when a Media3 error code represents a network or transport stall/timeout. */
    fun isNetworkErrorCode(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        PlaybackException.ERROR_CODE_TIMEOUT -> true
        else -> false
    }

    /**
     * Returns true when an extension stream failed because of the source rather than the
     * connection: the provider gave no stream for the rest of a song that started from the cache,
     * or the stream cannot be read from the requested byte (a pipe that has moved past it, or a
     * server that refuses the range). Another source can continue the song.
     */
    fun isSourceStreamFailure(error: PlaybackException): Boolean = isSourceStreamFailure(error.errorCode, error)

    /** [isSourceStreamFailure] for a Media3 error code and the error's cause chain. */
    fun isSourceStreamFailure(errorCode: Int, error: Throwable?): Boolean =
        errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            DeferredStreamDataSource.isSourceUnavailable(error)

    /** Returns true when [error] or any cause in its chain is a network/timeout failure. */
    fun isNetworkPlaybackException(error: PlaybackException): Boolean {
        if (isNetworkErrorCode(error.errorCode)) return true
        // HTTP 4xx/5xx from a reachable server (e.g. expired URL 403/410) is not an offline drop.
        val httpCode = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode
        if (httpCode != null && httpCode in 400..499) return false
        return isNetworkThrowable(error)
    }

    /** Walks the exception chain for standard Java/Android socket and connectivity failures. */
    fun isNetworkThrowable(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is SocketTimeoutException ||
                cur is UnknownHostException ||
                cur is ConnectException ||
                cur is NoRouteToHostException ||
                cur is SocketException ||
                cur is SSLException ||
                cur is InterruptedIOException
            ) {
                return true
            }
            if (cur is IOException) {
                val msg = cur.message?.lowercase().orEmpty()
                if (msg.contains("timeout") ||
                    msg.contains("timed out") ||
                    msg.contains("unable to resolve host") ||
                    msg.contains("failed to connect") ||
                    msg.contains("network is unreachable") ||
                    msg.contains("software caused connection abort") ||
                    msg.contains("connection reset") ||
                    msg.contains("unexpected end of stream") ||
                    msg.contains("could not resolve a stream") ||
                    msg.contains("no stream available")
                ) {
                    return true
                }
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    /** Returns true when a plugin host error indicates a timeout or unreachable network. */
    fun isNetworkPluginError(error: PluginHostError): Boolean = when (error) {
        is PluginHostError.Timeout -> true
        is PluginHostError.AllProvidersFailed -> error.attempts.any { attempt ->
            isNetworkPluginError(attempt.error)
        }
        is PluginHostError.PinnedUnavailable -> error.causeError?.let(::isNetworkPluginError) == true
        is PluginHostError.PluginReported -> {
            if (error.pluginError.code == PluginContract.ErrorCode.ERROR_NETWORK) return true
            if (error.pluginError.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED) return false
            val text = "${error.pluginError.message} ${error.pluginError.userMessage.orEmpty()}".lowercase()
            text.contains("timeout") ||
                text.contains("timed out") ||
                text.contains("could not reach") ||
                text.contains("network") ||
                text.contains("offline") ||
                text.contains("connection") ||
                text.contains("unreachable") ||
                text.contains("host")
        }
        else -> false
    }

    /**
     * Returns true when a plugin host error says that the source receives too many requests: a
     * pinned source that refused for that reason, or a request where every source asked refused
     * for it. The song may play a moment later, so such a failure does not move the queue on.
     */
    fun isRateLimitPluginError(error: PluginHostError): Boolean = when (error) {
        is PluginHostError.PluginReported -> error.pluginError.code == PluginContract.ErrorCode.ERROR_RATE_LIMITED
        is PluginHostError.PinnedUnavailable -> error.causeError?.let(::isRateLimitPluginError) == true
        is PluginHostError.AllProvidersFailed ->
            error.attempts.isNotEmpty() && error.attempts.all { isRateLimitPluginError(it.error) }
        else -> false
    }

    /**
     * Whether a failed playback request may advance to the next queue track.
     *
     * Network outages, poor/limited connections, and timeouts must never skip tracks; skipping is
     * reserved for tracks genuinely unavailable on a healthy connection.
     */
    fun shouldSkipTrackAfterFailure(
        allowQueueAdvance: Boolean,
        offlineOrPoorNetwork: Boolean,
        blockedByProvider: Boolean,
        networkOrTimeoutFailure: Boolean,
        recoveringSelectedTrack: Boolean = false,
    ): Boolean = allowQueueAdvance &&
        !offlineOrPoorNetwork &&
        !blockedByProvider &&
        !networkOrTimeoutFailure &&
        !recoveringSelectedTrack

    /**
     * Whether a failed playback request should keep the current track and try again automatically.
     */
    fun shouldHoldAndRecover(
        userPaused: Boolean,
        isLocalFile: Boolean,
        blockedByProvider: Boolean,
        offlineOrPoorNetwork: Boolean,
        networkOrTimeoutFailure: Boolean,
    ): Boolean = !userPaused &&
        !isLocalFile &&
        !blockedByProvider &&
        (offlineOrPoorNetwork || networkOrTimeoutFailure)

    /** Computes the wait before the next automatic recovery attempt for [attempt] (0-indexed). */
    fun recoveryDelayMs(attempt: Int): Long? = BACKOFF_MS.getOrNull(attempt)
}
