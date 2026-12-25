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
package com.music.spotui.plugin.host

/**
 * Per-operation IPC timeout budgets and binding lifecycle defaults matching
 * Section 7.2 of the Spotishit plugin architecture specification.
 */
data class HostTimeoutConfig(
    val bindConnectTimeoutMs: Long = DEFAULT_BIND_CONNECT_MS,
    val getPluginInfoTimeoutMs: Long = DEFAULT_GET_PLUGIN_INFO_MS,
    val initializeTimeoutMs: Long = DEFAULT_INITIALIZE_MS,
    val matchBackgroundTimeoutMs: Long = DEFAULT_MATCH_BACKGROUND_MS,
    val matchTappedTimeoutMs: Long = DEFAULT_MATCH_TAPPED_MS,
    val matchPinnedTimeoutMs: Long = DEFAULT_MATCH_PINNED_MS,
    val resolveStreamTimeoutMs: Long = DEFAULT_RESOLVE_STREAM_MS,
    val downloadHandshakeTimeoutMs: Long = DEFAULT_DOWNLOAD_HANDSHAKE_MS,
    val downloadWatchdogTimeoutMs: Long = DEFAULT_DOWNLOAD_WATCHDOG_MS,
    /** Time to accept a download that waits for its sources. */
    val waitingDownloadHandshakeTimeoutMs: Long = DEFAULT_WAITING_DOWNLOAD_HANDSHAKE_MS,
    val fetchLyricsTimeoutMs: Long = DEFAULT_FETCH_LYRICS_MS,
    val connectOperationTimeoutMs: Long = DEFAULT_CONNECT_OP_MS,
    val settingsOperationTimeoutMs: Long = DEFAULT_SETTINGS_OP_MS,
    val idleUnbindTimeoutMs: Long = DEFAULT_IDLE_UNBIND_MS,
    /** Time without a call after which an extension's process is asked to give back unused memory. */
    val idleRestAfterMs: Long = DEFAULT_IDLE_REST_MS,
    val reconnectInitialBackoffMs: Long = DEFAULT_RECONNECT_INITIAL_BACKOFF_MS,
    val reconnectMaxBackoffMs: Long = DEFAULT_RECONNECT_MAX_BACKOFF_MS,
    val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    /**
     * Time an interactive standard-quality request waits on an extension ordered ahead of a
     * built-in provider before the built-in provider is asked. Zero turns the budget off.
     */
    val extensionLookupBudgetMs: Long = DEFAULT_EXTENSION_LOOKUP_BUDGET_MS,
    /**
     * Stagger delay before interactive unpinned playback starts the next external extension in
     * parallel while an earlier external extension is still resolving. Zero disables hedging.
     */
    val extensionHedgeDelayMs: Long = DEFAULT_EXTENSION_HEDGE_DELAY_MS,
    /** Time an extension whose process ended during a request is left out of interactive playback. */
    val extensionDeathCooldownMs: Long = DEFAULT_EXTENSION_DEATH_COOLDOWN_MS,
    /**
     * Time an unpinned tap waits on an uncached extension when a later extension in the order
     * already holds the opening of the song. When the wait ends, the cached copy plays and the
     * earlier lookup finishes in the background. A negative value turns this off.
     */
    val instantFallbackGraceMs: Long = DEFAULT_INSTANT_FALLBACK_GRACE_MS,
    /**
     * Time an unpinned tap waits on an uncached in-process extension before the next external
     * extension in the order is asked in parallel; the first playable answer is used. Zero
     * turns this off.
     */
    val coldHedgeDelayMs: Long = DEFAULT_COLD_HEDGE_DELAY_MS,
    /**
     * When an extension took at least this long to refuse the sign-in of one account, a tap asks the
     * next source beside the extension's other account instead of after it.
     */
    val slowRefusalMs: Long = DEFAULT_SLOW_REFUSAL_MS,
    /**
     * When the last sign-in refusal of an extension took at least this long, the next tap asks the
     * source after it at the same time. Refusals of a single song usually come sooner.
     */
    val longRefusalMs: Long = DEFAULT_LONG_REFUSAL_MS,
) {
    companion object {
        const val DEFAULT_BIND_CONNECT_MS: Long = 3_000L
        const val DEFAULT_GET_PLUGIN_INFO_MS: Long = 2_000L
        const val DEFAULT_INITIALIZE_MS: Long = 2_000L
        const val DEFAULT_MATCH_BACKGROUND_MS: Long = 3_000L
        const val DEFAULT_MATCH_TAPPED_MS: Long = 3_500L
        const val DEFAULT_MATCH_PINNED_MS: Long = 6_000L
        const val DEFAULT_RESOLVE_STREAM_MS: Long = 20_000L
        const val DEFAULT_DOWNLOAD_HANDSHAKE_MS: Long = 5_000L
        const val DEFAULT_DOWNLOAD_WATCHDOG_MS: Long = 60_000L
        const val DEFAULT_WAITING_DOWNLOAD_HANDSHAKE_MS: Long = 15_000L
        const val DEFAULT_FETCH_LYRICS_MS: Long = 4_000L
        const val DEFAULT_CONNECT_OP_MS: Long = 5_000L
        const val DEFAULT_SETTINGS_OP_MS: Long = 1_500L
        const val DEFAULT_IDLE_UNBIND_MS: Long = 60_000L
        const val DEFAULT_IDLE_REST_MS: Long = 10_000L
        const val DEFAULT_RECONNECT_INITIAL_BACKOFF_MS: Long = 500L
        const val DEFAULT_RECONNECT_MAX_BACKOFF_MS: Long = 15_000L
        const val DEFAULT_MAX_RECONNECT_ATTEMPTS: Int = 3
        const val DEFAULT_EXTENSION_LOOKUP_BUDGET_MS: Long = 0L
        const val DEFAULT_EXTENSION_HEDGE_DELAY_MS: Long = 0L
        const val DEFAULT_EXTENSION_DEATH_COOLDOWN_MS: Long = 0L
        const val DEFAULT_INSTANT_FALLBACK_GRACE_MS: Long = -1L
        const val DEFAULT_COLD_HEDGE_DELAY_MS: Long = 0L
        const val DEFAULT_SLOW_REFUSAL_MS: Long = 3_000L
        const val DEFAULT_LONG_REFUSAL_MS: Long = 6_000L
    }
}
