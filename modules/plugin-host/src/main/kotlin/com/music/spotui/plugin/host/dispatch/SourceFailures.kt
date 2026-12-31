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
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ServerFailures
import com.music.spotui.plugin.host.dispatch.PluginDispatcher.Companion.SESSION_PROOF_WINDOW_MS
import com.music.spotui.plugin.host.dispatch.PluginDispatcher.Companion.UNAVAILABLE_NOT_FOUND_MS
import com.music.spotui.plugin.host.dispatch.PluginDispatcher.Companion.UNAVAILABLE_REFUSED_MS
import com.music.spotui.plugin.host.registry.ProviderDefaults

/**
 * Whether the source that gave this error answered that it has no such file. One that could not
 * answer, or that takes no requests at the moment, may have it at another time, whatever code it gives.
 */
val PluginHostError.tellsNoFile: Boolean
    get() = SourceFailures.silenceOf(this) == null && when ((this as? PluginHostError.PluginReported)?.pluginError?.code) {
        PluginContract.ErrorCode.ERROR_NOT_FOUND,
        PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE,
        PluginContract.ErrorCode.ERROR_UNSUPPORTED -> true
        else -> false
    }

/** What a failure that a source reported says: something about the song, or about the source. */
internal object SourceFailures {

    /** How long a source is left out for a song that it could not play. */
    const val TRACK_MISS_COOLDOWN_MS: Long = 30 * 60_000L

    /**
     * How long to remember that a provider cannot play a track after [error], or 0 when the
     * failure says nothing about the track itself:
     *
     *  - an explicit "not found" answer counts, unless its message reports a rate limit (some
     *    extensions report a rate-limited lookup as "not found");
     *  - a sign-in refusal counts only when the provider served another track within
     *    [SESSION_PROOF_WINDOW_MS], so its session evidently works and the refusal is about
     *    this track;
     *  - network errors, timeouts, rate limits, failures of the provider's server, process
     *    deaths, binding failures and any other error never count.
     */
    fun unavailabilityFor(
        error: PluginHostError,
        lastSuccessAtMs: Long?,
        nowMs: Long,
        allowAuthRefusal: Boolean = true,
    ): Long {
        val reported = (error as? PluginHostError.PluginReported)?.pluginError ?: return 0L
        val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
        if ("rate limit" in text || "rate-limit" in text || "network" in text || "timed out" in text ||
            "429" in text || "too many" in text || ServerFailures.named(text)
        ) return 0L
        if (error.pluginId == ProviderDefaults.NOTEBURNER_ID &&
            ("noteburner doesn't have this track" in text ||
                reported.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED)
        ) return 0L
        return when (reported.code) {
            PluginContract.ErrorCode.ERROR_NOT_FOUND,
            PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE -> UNAVAILABLE_NOT_FOUND_MS
            PluginContract.ErrorCode.ERROR_AUTH_REQUIRED ->
                if (allowAuthRefusal && lastSuccessAtMs != null && nowMs - lastSuccessAtMs in 0..SESSION_PROOF_WINDOW_MS) {
                    UNAVAILABLE_REFUSED_MS
                } else {
                    0L
                }
            else -> 0L
        }
    }

    /**
     * True when [error] is an answer about the track itself: not found, quality not offered,
     * a sign-in or licence refusal, or an unclassified failure. Rate limits, network errors,
     * timeouts and failures of the server are excluded, because they say nothing about the track.
     */
    fun isTrackRefusal(error: PluginHostError.PluginReported): Boolean {
        val reported = error.pluginError
        val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
        if ("rate limit" in text || "rate-limit" in text || "network" in text || "timed out" in text ||
            "timeout" in text || "429" in text || "too many" in text || "offline" in text ||
            ServerFailures.named(text)
        ) return false
        return when (reported.code) {
            PluginContract.ErrorCode.ERROR_NOT_FOUND,
            PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE,
            PluginContract.ErrorCode.ERROR_AUTH_REQUIRED,
            PluginContract.ErrorCode.ERROR_UNKNOWN -> true
            else -> false
        }
    }

    /** Why a source gave no answer about a song. */
    enum class Silence { BUSY, FAILED }

    /**
     * Why [error] says nothing about the song, or null when the source answered: it takes no more
     * requests for now, or its server, its connection or its process failed. Some extensions report
     * a refused request as "not found", so the text counts as well.
     */
    fun silenceOf(error: PluginHostError): Silence? {
        val reported = when (error) {
            is PluginHostError.PluginReported -> error.pluginError
            is PluginHostError.Timeout, is PluginHostError.RemoteDead, is PluginHostError.BindingFailed -> return Silence.FAILED
            else -> return null
        }
        val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
        return when {
            reported.code == PluginContract.ErrorCode.ERROR_RATE_LIMITED || "rate limit" in text || "rate-limit" in text ||
                "429" in text || "too many" in text -> Silence.BUSY
            reported.code == PluginContract.ErrorCode.ERROR_NETWORK || "timed out" in text || "timeout" in text ||
                ServerFailures.named(text) -> Silence.FAILED
            else -> null
        }
    }

    /** True when [error] is a failure of the network or of its server that the provider reported for a lookup. */
    fun isNetworkFailure(error: PluginHostError.PluginReported): Boolean {
        val reported = error.pluginError
        val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
        if (reported.code == PluginContract.ErrorCode.ERROR_RATE_LIMITED) return false
        if (reported.code != PluginContract.ErrorCode.ERROR_NETWORK && !ServerFailures.named(text)) return false
        return "offline" !in text && "timed out" !in text && "timeout" !in text
    }

    /**
     * True when a provider's network failure for a track follows an earlier network failure
     * for the same track within [TRACK_MISS_COOLDOWN_MS], and the provider served some track in
     * between. Its connection evidently works, so the repeated failure is specific to the track,
     * and asking again on every tap only delays the sources after it. A provider that served
     * nothing since the first failure can have a failing server, which says nothing about the track.
     */
    fun isRepeatedNetworkFailure(previousFailureAtMs: Long?, lastSuccessAtMs: Long?, nowMs: Long): Boolean {
        if (previousFailureAtMs == null || lastSuccessAtMs == null) return false
        if (nowMs - previousFailureAtMs !in 0..TRACK_MISS_COOLDOWN_MS) return false
        return lastSuccessAtMs in previousFailureAtMs..nowMs
    }

    /**
     * The reason shown when the source a track is pinned to could not play it: the source's
     * own message when it gave one, otherwise a short sentence for its error code. Only a
     * refusal says that the source does not have the track; a rate limit, a network failure
     * or a timeout says so instead, because the source may well have the track.
     */
    fun pinnedFailureMessage(displayName: String, error: PluginHostError): String {
        error.userMessage?.takeIf { it.isNotBlank() }?.let { return it }
        return when ((error as? PluginHostError.PluginReported)?.pluginError?.code) {
            PluginContract.ErrorCode.ERROR_RATE_LIMITED -> "$displayName is receiving too many requests right now"
            PluginContract.ErrorCode.ERROR_NETWORK -> "$displayName could not be reached"
            PluginContract.ErrorCode.ERROR_HOST_REJECTED -> "$displayName returned an address it is not allowed to use"
            PluginContract.ErrorCode.ERROR_AUTH_REQUIRED -> "$displayName needs a sign-in or key"
            else -> when (error) {
                is PluginHostError.Timeout -> "$displayName did not answer in time"
                else -> "$displayName doesn't have this track"
            }
        }
    }
}
