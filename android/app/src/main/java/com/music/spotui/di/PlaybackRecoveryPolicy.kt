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
import com.metrolist.spotify.Spotify
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ServerFailures
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Pure decision rules for playback error recovery on poor or unavailable connections and while
 * servers fail.
 *
 * Keeps the selected track through network failures and supplies the delay between retry attempts.
 */
internal object PlaybackRecoveryPolicy {

    /** The growing waits before the first retries; [LONG_WAIT_MS] follows them [LONG_WAITS] times. */
    private val BACKOFF_MS = longArrayOf(2_000L, 5_000L, 12_000L, 30_000L, 60_000L, 120_000L)
    private const val LONG_WAIT_MS = 300_000L

    /** Two hours of long waits. After them the song waits for the listener or for another connection. */
    private const val LONG_WAITS = 24

    /** The retries, spread over about 50 seconds, after which a song that only an extension has can be left. */
    const val RETRIES_BEFORE_LEAVING = 4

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

    /**
     * True for a stream that was asked for a position it does not hold: a seek back past the part
     * an extension's pipe keeps. The provider can still play the song with a new stream.
     */
    fun isRewindPastStream(errorCode: Int): Boolean =
        errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE

    /**
     * True when the server refused to go on with a stream it had served before. Addresses end after
     * some hours, and many are only good on the network they were issued on; a new one from the same
     * source continues the song.
     */
    fun isRefusedAddress(error: Throwable): Boolean = generateSequence(error) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()?.responseCode in REFUSALS

    private val REFUSALS = setOf(401, 403, 404, 410)

    /**
     * True when a server answered with a fault of its own, was asked too often or gave only a part
     * of its answer. That says nothing about the song: it plays once the server works again.
     */
    fun isServerFailure(error: Throwable?): Boolean = generateSequence(error) { it.cause }.take(12).any {
        when (it) {
            is HttpDataSource.InvalidResponseCodeException -> ServerFailures.isStatus(it.responseCode)
            is Spotify.SpotifyException -> ServerFailures.isStatus(it.statusCode)
            is IOException -> ServerFailures.named(it.message.orEmpty())
            else -> false
        }
    }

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
            // An explicit quota deadline is more specific than HTTP 429 in the message.
            if (error.pluginError.code == PluginContract.ErrorCode.ERROR_RATE_LIMITED &&
                error.pluginError.retryAfterMs > SHORT_LIMIT_MS) return false
            if (error.pluginError.code == PluginContract.ErrorCode.ERROR_NETWORK) return true
            val text = "${error.pluginError.message} ${error.pluginError.userMessage.orEmpty()}".lowercase()
            if (ServerFailures.named(text)) return true
            if (error.pluginError.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED) return false
            text.contains("timeout") ||
                text.contains("timed out") ||
                text.contains("could not reach") ||
                text.contains("network") ||
                text.contains("offline") ||
                text.contains("connection") ||
                text.contains("unreachable") ||
                text.contains("host")
        }
        // The reason a library extension gives, as its exception or with a song that has no stream.
        is PluginHostError.BindingFailed, is PluginHostError.InvalidStreamResult -> ServerFailures.named(error.message)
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
     * True when at least one source failed for a reason that says nothing about the song: its
     * network or server, or a limit on its requests that ends soon. A source that has to rest for
     * long does not hold the queue up when no other one has the song.
     */
    fun isPassingPluginError(error: PluginHostError): Boolean = when (error) {
        is PluginHostError.AllProvidersFailed -> error.attempts.any { isPassingPluginError(it.error) }
        is PluginHostError.PinnedUnavailable -> error.causeError?.let(::isPassingPluginError) == true
        is PluginHostError.PluginReported ->
            if (error.pluginError.code == PluginContract.ErrorCode.ERROR_RATE_LIMITED) {
                error.pluginError.retryAfterMs <= SHORT_LIMIT_MS
            } else {
                isNetworkPluginError(error)
            }
        else -> isNetworkPluginError(error)
    }

    /** A definitive miss plus long quota waits is different from an all-provider outage. */
    fun missingWithLongQuota(error: PluginHostError): Boolean {
        if (error !is PluginHostError.AllProvidersFailed) return false
        var missing = false
        var longWait = false
        for (leaf in leafErrors(error)) {
            if (leaf !is PluginHostError.PluginReported) return false
            when (leaf.pluginError.code) {
                PluginContract.ErrorCode.ERROR_NOT_FOUND -> {
                    if (isNetworkPluginError(leaf)) return false
                    missing = true
                }
                PluginContract.ErrorCode.ERROR_RATE_LIMITED -> {
                    if (leaf.pluginError.retryAfterMs <= SHORT_LIMIT_MS) return false
                    longWait = true
                }
                else -> return false
            }
        }
        return missing && longWait
    }

    private const val SHORT_LIMIT_MS = 10L * 60_000L

    /**
     * True when the sources gave no answer about the song because they want a sign-in or a key: at
     * least one refused for that reason, and every other one only takes no requests for now. The
     * next song would meet the same refusal, so the queue stays and the listener is told why.
     */
    fun isSignInOnlyError(error: PluginHostError): Boolean =
        leafErrors(error).let { leaves ->
            leaves.any(::isSignInRefusal) && leaves.all { isSignInRefusal(it) || isRateLimitPluginError(it) }
        }

    /** The text of the first sign-in refusal in [error], or null when it gave none. */
    fun signInMessage(error: PluginHostError): String? =
        leafErrors(error).firstOrNull(::isSignInRefusal)?.userMessage?.takeIf { it.isNotBlank() }

    private fun isSignInRefusal(error: PluginHostError): Boolean =
        error is PluginHostError.PluginReported &&
            error.pluginError.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED

    private fun leafErrors(error: PluginHostError): List<PluginHostError> = when (error) {
        is PluginHostError.AllProvidersFailed -> error.attempts.flatMap { leafErrors(it.error) }
        is PluginHostError.PinnedUnavailable -> error.causeError?.let(::leafErrors) ?: listOf(error)
        else -> listOf(error)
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
    fun recoveryDelayMs(attempt: Int): Long? =
        BACKOFF_MS.getOrNull(attempt) ?: LONG_WAIT_MS.takeIf { attempt < BACKOFF_MS.size + LONG_WAITS }

    /** Whether a wait of [delayMs] is long enough to offer Play as the way to retry at once. */
    fun offersPlay(delayMs: Long): Boolean = delayMs > BACKOFF_MS[2]
}
