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

import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.LyricsQuery
import com.music.spotui.plugin.api.v1.LyricsResult
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.PrefetchHint
import com.music.spotui.plugin.api.v1.RadioSection
import com.music.spotui.plugin.api.v1.RadioStation
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.binding.SESSION_NOT_RUNNING
import com.music.spotui.plugin.host.bundle.SitePolicy
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates capability-ordered dispatch across external plugins and [BuiltInProvider] hooks,
 * enforcing timeout budgets, fallback chains, pinned-track semantics, rate-limit cooldowns,
 * download watchdogs, and device condition gating.
 */
class PluginDispatcher(
    private val registry: ProviderRegistry,
    private val bindingManager: PluginBindingManager,
    private val trustStore: PluginTrustStore,
    private val catalog: PluginCatalog,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig = HostTimeoutConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val metadataResolver: (suspend (TrackDescriptor) -> TrackDescriptor?)? = null,
    private val prefetchRangeBytes: Long = 0L,
    private val statusProvider: (String) -> PluginStatus? = { bindingManager.getLatestStatus(it) },
    private val hasStoredAuthProvider: ((String) -> Boolean)? = null,
    private val prefetchScheduler: ExtensionPrefetchScheduler = ExtensionPrefetchScheduler(),
    private val missCacheFile: File? = null,
    /**
     * File that keeps confirmed per-track unavailability across restarts. Defaults to
     * `plugin-track-unavailable.txt` next to [missCacheFile].
     */
    private val unavailableFile: File? = missCacheFile?.let { File(it.parentFile, "plugin-track-unavailable.txt") },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    /** API 1.6: hosts the listener added for an extension, see [com.music.spotui.plugin.host.bundle.ListenerSites]. */
    private val listenerSites: (String) -> List<String> = { emptyList() },
    /** Records how long each source takes to answer a playback lookup; null records nothing. */
    val sourceTimings: SourceTimings? = null,
) {
    private val prefetchEpoch = AtomicLong(0L)

    /**
     * When true, a download gives each extension more time: [PATIENT_DOWNLOAD_HANDSHAKE_MS] to
     * accept the request and [PATIENT_DOWNLOAD_WATCHDOG_MS] without progress before the next
     * source is asked. Set from the listener's "Wait for slow extensions" download setting.
     * Playback is not affected.
     */
    @Volatile
    var patientDownloads: Boolean = false

    private val downloadHandshakeMs: Long
        get() = if (patientDownloads) {
            maxOf(timeoutConfig.downloadHandshakeTimeoutMs, PATIENT_DOWNLOAD_HANDSHAKE_MS)
        } else {
            timeoutConfig.downloadHandshakeTimeoutMs
        }

    private val downloadWatchdogMs: Long
        get() = if (patientDownloads) {
            maxOf(timeoutConfig.downloadWatchdogTimeoutMs, PATIENT_DOWNLOAD_WATCHDOG_MS)
        } else {
            timeoutConfig.downloadWatchdogTimeoutMs
        }

    /**
     * Prefetch hints already delivered, keyed by the hint's source context and [trackMissKey]. An
     * extension keeps what it prepared, or its answer that it does not carry the track, so the
     * same track in the same context at the same or a later batch position is not delivered again
     * within [PREFETCH_HINT_REPEAT_MS]. Without this, a song on track repeat sent the same
     * next-row hint at every loop and started the extension's process each time. A track that
     * moves forward in its batch (the queue advanced) or appears in another context is delivered,
     * because extensions read only some contexts and only the first tracks of a batch.
     */
    private val deliveredHints = java.util.concurrent.ConcurrentHashMap<String, DeliveredHint>()

    /** When a hint track was delivered, whether that hint was urgent, and its batch position. */
    private class DeliveredHint(val atMs: Long, val urgent: Boolean, val position: Int)
    private val extensionDeathUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val trackMissUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Confirmed "this provider cannot play this track" records, keyed like [trackMissKey], with
     * the time until which an unpinned interactive request skips the provider for the track.
     * Only answers about the track itself are recorded (see [unavailabilityFor]); network
     * errors, timeouts, rate limits and process failures never are.
     */
    private val unavailableUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Tracks for which the host found that a provider served different audio (see
     * [reportWrongTrack]), keyed by provider and track for every tier, with the time the verdict ends. A later
     * successful lookup does not clear these entries, because a lookup that returns the wrong
     * recording also succeeds.
     */
    private val wrongTrackUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Last time each provider served any track, used to tell a track refusal from a session problem. */
    private val lastSuccessMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Time of the last network failure of each provider for each track, keyed like
     * [trackMissKey]. A provider that keeps reporting a network failure for one track while it
     * serves other tracks is skipped for that track for a while (see [isRepeatedNetworkFailure]).
     */
    private val networkFailureAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Network failures each provider reported in a row, for any track, since its last served
     * track. [SERVER_FAILURE_STREAK] of them hold its background requests back; see
     * [backgroundHoldRemainingMs].
     */
    private val serverFailureStreaks = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** End of each provider's background hold, in [monotonicMs] time. */
    private val backgroundHoldUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Background holds started for each provider since its last served track. */
    private val backgroundHolds = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val unavailablePersistDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private val missPersistDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private val missPersistExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "plugin-miss-save").apply { isDaemon = true }
    }
    private val suspendedNotifiedPackages = mutableSetOf<String>()

    init {
        loadPersistedTrackMisses()
        loadUnavailable()
    }

    /**
     * Called when a provider reports a rate limit, with its id and requested wait. A non-null
     * result replaces the host-wide cooldown for the provider (0 records none), for example
     * after the application moved the provider to another account.
     */
    @Volatile
    var rateLimitRedirect: ((providerId: String, retryAfterMs: Long) -> Long?)? = null

    /**
     * Optional replacement for [HostTimeoutConfig.extensionHedgeDelayMs], read once per playback
     * request. The application returns 0 on a weak connection, where a second extension asked in
     * parallel would share the little bandwidth there is with the first. Null keeps the default.
     */
    @Volatile
    var hedgeDelayOverride: (() -> Long?)? = null

    /**
     * Called on a tap when a provider reports a sign-in or licence refusal. The application may
     * move the provider to another of its accounts that is not in `tried` (it adds the account
     * that was refused) and return true, in which case the same song is asked again. Returning
     * false keeps the refusal.
     */
    @Volatile
    var accountRefusalRedirect: ((providerId: String, tried: MutableSet<String>) -> Boolean)? = null

    /**
     * When it returns true, a tap asks the sources strictly one after another in the configured
     * order: no later source is asked in parallel after the hedge delay, and a copy that a later
     * source already holds on the device does not start ahead of an earlier source. Background
     * work (prefetch, the next song) asks one source at a time either way.
     */
    @Volatile
    var strictOrder: () -> Boolean = { false }

    /**
     * Least time between two background requests (prefetch, the predictive cache, standby) to the
     * same extension, in milliseconds; 0, the default, leaves them unpaced. While the extension has
     * reported a rate limit within the last hour the spacing is four times as long. Songs prepared
     * in the background for a whole screen otherwise reach a source as a burst, and a source that
     * answers a burst with a rate limit then also refuses the listener's next tap. Taps are never
     * delayed; each tap holds the next background request to that extension back by one spacing.
     */
    @Volatile
    var backgroundSpacingMs: Long = 0L

    /** When each extension may next be asked by background work, on [monotonicMs]. */
    private val backgroundTurns = HashMap<String, Long>()

    /**
     * Optional host-installed predicate queried before sending `CAP_PREFETCH` hints to an
     * external plugin. Return false to suppress prefetch for a provider (for instance when a
     * Spotify-backed plugin should yield while Direct is playing or rate-limited).
     */
    @Volatile
    var prefetchAllowedForPlugin: (DiscoveredPlugin, String) -> Boolean = { _, _ -> true }

    /**
     * Whether a prefetch offer may start the extensions that follow the first eligible one in the
     * offer. True, the default, binds every extension of the offer. When false, only the first
     * eligible extension may be started for an offer; the ones after it receive the hint only while
     * they are already bound, so speculative work never starts more than one extension process.
     */
    @Volatile
    var prefetchStartsFallbacks: Boolean = true

    /**
     * Most lookups one tap keeps in progress at once when it asks several extensions in parallel
     * (consecutive external extensions, or the lossless sources of a lossless tier). 0, the
     * default, sets no limit. With a limit, the next extension joins at its stagger time only while
     * fewer lookups than the limit are running. When a running lookup fails, the next extension
     * joins as soon as its stagger time has passed, and at once when no lookup is left running, as
     * without a limit. Each extension asked in parallel can mean another extension process.
     */
    @Volatile
    var maxParallelLookups: Int = 0

    private val _events = MutableSharedFlow<DispatcherEvent>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Stream of user-actionable events (auth prompts, account suspensions). */
    val events: SharedFlow<DispatcherEvent> = _events.asSharedFlow()

    /**
     * Resolves a playable match and stream for [track] across ordered providers.
     *
     * Candidates come from [ProviderRegistry.getOrderedProviders] for the track's quality tier, so
     * the user's order for that tier applies. A premium request (Atmos or Hi-Res) that no
     * candidate serves is then tried once more at Lossless. Each provider and tier pair is tried
     * at most once across both passes. [excludedProviderIds] removes providers that already
     * failed for this request, so a caller can continue the chain after a failure reported
     * outside the dispatcher, such as by a built-in provider that started playback itself.
     *
     * When [pinnedProviderId] is non-null (or `track.pinned` is true with a target provider),
     * network/quality auto-skip heuristics are suppressed and fallback to other providers is
     * disabled: any failure returns [PluginHostError.PinnedUnavailable].
     * Interactive standard-quality playback gives extensions ahead of Direct a shared lookup
     * budget. If Direct declines, the pending extension lookup resumes in the original order.
     *
     * A background request with [upNext] prepares the song that plays next; it is not held back by
     * the spacing of background requests ([backgroundSpacingMs]), like a tap.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun resolvePlayback(
        track: TrackDescriptor,
        interactiveTap: Boolean = true,
        pinnedProviderId: String? = null,
        excludedProviderIds: Set<String> = emptySet(),
        enrichIdentity: Boolean = true,
        isCurrent: () -> Boolean = { true },
        cachedStream: (String, TrackDescriptor) -> StreamResult? = { _, _ -> null },
        allowColdExternalStart: Boolean = true,
        upNext: Boolean = false,
        claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>? =
            { provider, request -> provider.claimPlayback(request) },
    ): PluginHostResult<ResolvedPlayback> {
        val started = System.currentTimeMillis()
        val result = resolvePlaybackInner(
            track, interactiveTap, pinnedProviderId, excludedProviderIds, enrichIdentity, isCurrent,
            cachedStream, allowColdExternalStart, upNext, claimBuiltIn,
        )
        recordPlaybackDecision(track, interactiveTap, upNext, pinnedProviderId, result, System.currentTimeMillis() - started)
        return result
    }

    private val playbackSourceAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Monotonic time in milliseconds (`System.nanoTime` based) at which [providerId] last
     * supplied a stream for playback itself (a tap, or the song that plays next), or null if it
     * has not. Streams for the playback cache and source checks do not count: an extension that
     * only fills the cache is not the source of what is playing.
     */
    fun lastPlaybackSourceAtMs(providerId: String): Long? = playbackSourceAtMs[providerId]

    /**
     * Writes one playback event per source involved in a playback decision to the extension
     * debug journal: the source that played, and every source that could not play or was passed
     * over, with the reason the dispatcher recorded.
     */
    private fun recordPlaybackDecision(
        track: TrackDescriptor,
        interactiveTap: Boolean,
        upNext: Boolean,
        pinnedProviderId: String?,
        result: PluginHostResult<ResolvedPlayback>,
        elapsedMs: Long,
    ) {
        if (result is PluginHostResult.Success && !result.value.claimed && !result.value.fromPlaybackCache &&
            (interactiveTap || upNext)
        ) {
            playbackSourceAtMs[result.value.providerId] = System.nanoTime() / 1_000_000L
        }
        runCatching {
            val label = buildString {
                append('"').append(track.title.ifBlank { track.spotishitTrackId }).append('"')
                if (track.artists.isNotEmpty()) append(" by ").append(track.artists.joinToString(", "))
                append(if (interactiveTap) " (tap" else " (background")
                if (pinnedProviderId != null) append(", pinned to ").append(pinnedProviderId)
                append(", ").append(track.preferredQuality).append(')')
            }
            val attempts = when (result) {
                is PluginHostResult.Success -> result.value.attempts
                is PluginHostResult.Failure -> (result.error as? PluginHostError.AllProvidersFailed)?.attempts.orEmpty()
            }
            for (attempt in attempts) {
                val reason = when (val error = attempt.error) {
                    is PluginHostError.PluginReported -> error.pluginError.message.ifBlank { error.message }
                    else -> error.message
                }
                val skipped = reason.startsWith("Skipped") || reason.startsWith("Deferred")
                ExtensionDebug.record(
                    attempt.providerId,
                    ExtensionDebug.Kind.PLAYBACK,
                    if (skipped) ExtensionDebug.Level.INFO else ExtensionDebug.Level.WARN,
                    (if (skipped) ExtensionDebug.SKIPPED + " " else "Could not play ") + "$label: $reason",
                )
            }
            when (result) {
                is PluginHostResult.Success -> {
                    val value = result.value
                    val how = when {
                        value.claimed -> "claimed by the built-in source"
                        value.fromPlaybackCache -> "from the playback cache"
                        else -> "tier ${value.streamTier ?: track.preferredQuality}"
                    }
                    ExtensionDebug.record(
                        value.providerId,
                        ExtensionDebug.Kind.PLAYBACK,
                        ExtensionDebug.Level.INFO,
                        "${ExtensionDebug.PLAYED} $label, $how, after ${attempts.size} other attempt(s)",
                        elapsedMs,
                    )
                }
                is PluginHostResult.Failure -> {
                    val pinned = result.error as? PluginHostError.PinnedUnavailable
                    if (pinned != null) {
                        ExtensionDebug.record(
                            pinned.pluginId,
                            ExtensionDebug.Kind.PLAYBACK,
                            ExtensionDebug.Level.WARN,
                            "Could not play $label: ${pinned.userMessage}",
                            elapsedMs,
                        )
                    }
                }
            }
        }
    }

    private suspend fun resolvePlaybackInner(
        track: TrackDescriptor,
        interactiveTap: Boolean,
        pinnedProviderId: String?,
        excludedProviderIds: Set<String>,
        enrichIdentity: Boolean,
        isCurrent: () -> Boolean,
        cachedStream: (String, TrackDescriptor) -> StreamResult?,
        allowColdExternalStart: Boolean,
        upNext: Boolean,
        claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>?,
    ): PluginHostResult<ResolvedPlayback> {
        val conditions = deviceConditionsProvider.current()
        val isPinned = pinnedProviderId != null || track.pinned
        val identity = if (enrichIdentity) completeIdentity(track) else track
        val enrichedTrack = conditions.applyHintsTo(identity).copy(pinned = isPinned)
        val requestedTier = enrichedTrack.preferredQuality
        val passTiers = if (requestedTier in PREMIUM_TIERS) {
            listOf(requestedTier, PluginContract.Quality.LOSSLESS)
        } else {
            listOf(requestedTier)
        }

        val matchTimeoutMs = when {
            isPinned -> timeoutConfig.matchPinnedTimeoutMs
            interactiveTap -> timeoutConfig.matchTappedTimeoutMs
            else -> timeoutConfig.matchBackgroundTimeoutMs
        }

        // A tap that follows the order exactly also asks sources that wait out a rate limit, in
        // their place: the wait may have been started by background work, and a source that is
        // still refusing answers at once, so the next one is asked right after.
        val strictTap = interactiveTap && pinnedProviderId == null && runCatching { strictOrder() }.getOrDefault(false)
        // Background work (prefetch, cache warming) at a lossless tier is shared among the lossless
        // sources instead of always going to the first one; see [spreadAcrossLosslessSources]. The
        // standby for the next song and the listener's exact order keep the order as it is.
        val spreadBackground = !interactiveTap && !upNext && !isPinned && backgroundSpacingMs > 0L &&
            !runCatching { strictOrder() }.getOrDefault(false)

        val attempts = mutableListOf<ProviderAttemptError>()
        val attempted = mutableSetOf<Pair<String, String>>()
        val failedClaimBuiltIns = mutableSetOf<String>()
        for (tier in passTiers) {
            val passTrack = if (tier == requestedTier) enrichedTrack else enrichedTrack.copy(preferredQuality = tier)
            val ordered = registry.getOrderedProviders(
                capability = ProviderCapability.STREAM,
                qualityTier = tier,
                networkType = conditions.networkType,
                pinnedProviderId = pinnedProviderId,
                excludedProviderIds = excludedProviderIds,
                includeCoolingDown = strictTap,
            )
            val candidates = if (spreadBackground && ProviderDefaults.isLosslessTier(tier)) {
                spreadAcrossLosslessSources(ordered)
            } else {
                ordered
            }
            val pass = PlaybackPass(
                passTrack = passTrack,
                tier = tier,
                requestedTier = requestedTier,
                candidates = candidates,
                matchTimeoutMs = matchTimeoutMs,
                interactiveTap = interactiveTap,
                isPinned = isPinned,
                pinnedProviderId = pinnedProviderId,
                allowColdExternalStart = allowColdExternalStart,
                upNext = upNext,
                attempts = attempts,
                attempted = attempted,
                failedClaimBuiltIns = failedClaimBuiltIns,
                isCurrent = isCurrent,
                cachedStream = cachedStream,
                claimBuiltIn = claimBuiltIn,
            )
            for (index in candidates.indices) {
                if (!isCurrent()) throw CancellationException("Playback selection changed")
                val step = pass.consider(index)
                if (step is PassStep.Done) return step.result
            }
        }

        if (pinnedProviderId != null && attempts.isEmpty()) {
            val displayName = catalog.findById(pinnedProviderId)?.displayName
                ?: registry.listBuiltInProviders().firstOrNull { it.providerId == pinnedProviderId }?.displayName
                ?: pinnedProviderId
            // The caller rules the pinned source out after its stream failed during playback (for
            // example a server error); that is not an answer about whether it has the track.
            val message = if (pinnedProviderId in excludedProviderIds) {
                "$displayName could not play this track"
            } else {
                "$displayName doesn't have this track"
            }
            return PluginHostResult.Failure(
                PluginHostError.PinnedUnavailable(
                    pluginId = pinnedProviderId,
                    pluginDisplayName = displayName,
                    userMessage = message,
                ),
            )
        }

        return PluginHostResult.Failure(
            PluginHostError.AllProvidersFailed("stream", attempts),
        )
    }

    /** What [PlaybackPass.consider] decided for one candidate. */
    private sealed interface PassStep {
        /** Move on to the next candidate in the configured order. */
        object Next : PassStep

        /** Stop and return [result] from [resolvePlayback]. */
        class Done(val result: PluginHostResult<ResolvedPlayback>) : PassStep
    }

    /** Result of a budgeted extension lookup in [PlaybackPass]. */
    private sealed interface BudgetOutcome {
        /** A waiting built-in provider claimed playback after the budget ran out. */
        class Claimed(val playback: ResolvedPlayback) : BudgetOutcome

        /** The extension answered, within the budget or after the built-ins declined. */
        class Answered(val result: PluginHostResult<ResolvedPlayback>) : BudgetOutcome
    }

    /**
     * One quality-tier pass of [resolvePlayback] over the ordered candidates.
     *
     * The pass is split into several methods so that each stays small enough for the Android
     * runtime to compile; a single method of the previous size was always interpreted, on every
     * tap. The lists of attempts, attempted pairs and failed built-ins are shared between passes,
     * and the order and timing rules are the same as before the split.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private inner class PlaybackPass(
        private val passTrack: TrackDescriptor,
        private val tier: String,
        private val requestedTier: String,
        private val candidates: List<ProviderCandidate>,
        private val matchTimeoutMs: Long,
        private val interactiveTap: Boolean,
        private val isPinned: Boolean,
        private val pinnedProviderId: String?,
        private val allowColdExternalStart: Boolean,
        private val upNext: Boolean,
        private val attempts: MutableList<ProviderAttemptError>,
        private val attempted: MutableSet<Pair<String, String>>,
        private val failedClaimBuiltIns: MutableSet<String>,
        private val isCurrent: () -> Boolean,
        private val cachedStream: (String, TrackDescriptor) -> StreamResult?,
        private val claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>?,
    ) {
        private var sharedExtensionBudgetStartMs = -1L

        /** True when this tap follows the order exactly (see [strictOrder]). */
        private val strict = interactiveTap && runCatching { strictOrder() }.getOrDefault(false)
        private val budgetMs = if (strict) 0L else timeoutConfig.extensionLookupBudgetMs
        private val hedgeMs = if (strict) {
            0L
        } else {
            runCatching { hedgeDelayOverride?.invoke() }.getOrNull() ?: timeoutConfig.extensionHedgeDelayMs
        }

        /**
         * True when this tap asks the lossless sources of a lossless tier together ([losslessRun]):
         * an unpinned tap that does not follow the order exactly, on a connection that allows
         * parallel requests ([hedgeMs] above zero).
         */
        private val spreadsLossless = interactiveTap && !isPinned && !strict && hedgeMs > 0L &&
            ProviderDefaults.isLosslessTier(tier)

        private fun done(value: ResolvedPlayback): PassStep =
            PassStep.Done(PluginHostResult.Success(value.copy(attempts = attempts.toList())))

        private fun recordFailure(candidate: ProviderCandidate, error: PluginHostError) {
            attempts += ProviderAttemptError(candidate.id, error)
        }

        suspend fun consider(index: Int): PassStep {
            val candidate = candidates[index]
            if (candidate is ProviderCandidate.BuiltIn && candidate.id in failedClaimBuiltIns) return PassStep.Next
            if (candidate.id to tier in attempted) return PassStep.Next
            skipBeforeLookup(candidate)?.let { return it }
            // Background requests to one extension are spaced out (see [backgroundSpacingMs]); a
            // tap, or the song that plays next, is asked at once and moves the next background
            // request back. A refusal reported while a background request waited applies to it.
            if (isExtensionCandidate(candidate) && cachedStream(candidate.id, passTrack) == null) {
                if (interactiveTap || upNext) {
                    noteForegroundRequest(candidate.id)
                } else {
                    heldBack(candidate)?.let { return it }
                    awaitBackgroundTurn(candidate.id)
                    // A hold or rate limit may have started while this request waited its turn.
                    heldBack(candidate)?.let { return it }
                    skipBeforeLookup(candidate)?.let { return it }
                }
            }
            val candidateIsExtension = isExtensionCandidate(candidate)
            val candidateHasInstantCache = candidateIsExtension && (
                cachedStream(candidate.id, passTrack) != null ||
                    (candidate is ProviderCandidate.BuiltIn && candidate.provider.hasCachedStream(passTrack))
                )
            val waitingBuiltIns = if (candidateIsExtension && !candidateHasInstantCache &&
                interactiveTap && !isPinned && tier in STANDARD_TIERS && budgetMs > 0L
            ) {
                candidates.drop(index + 1).filterIsInstance<ProviderCandidate.BuiltIn>().filter {
                    !isExtensionCandidate(it) &&
                        it.id !in failedClaimBuiltIns && (it.id to tier) !in attempted
                }
            } else {
                emptyList()
            }
            // On standard quality (Data Saver / High), an uncached built-in extension (such as
            // an Orpheon provider that reports hasCachedStream == false) never stalls an
            // interactive tap ahead of Direct: it starts urgent background prefetch to cache
            // the track for subsequent plays and yields immediately in 0 ms. Cached streams
            // still win in strict order, and Lossless/Hi-Res/Atmos or pinned tracks always wait.
            if (candidate is ProviderCandidate.BuiltIn && candidateIsExtension &&
                !candidateHasInstantCache && waitingBuiltIns.isNotEmpty()
            ) {
                attempted.add(candidate.id to tier)
                CoroutineScope(ioDispatcher + SupervisorJob()).launch {
                    runCatching { candidate.provider.prefetchHints(listOf(passTrack), urgent = true) }
                }
                attempts += ProviderAttemptError(
                    candidate.id,
                    PluginHostError.PluginReported(
                        candidate.id,
                        PluginError(
                            code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                            message = "Deferred uncached ${candidate.displayName} lookup to background prefetch",
                        ),
                    ),
                )
                return PassStep.Next
            }
            if (spreadsLossless && candidateIsExtension && registry.returnsLossless(candidate)) {
                val run = losslessRun(index)
                if (run.size >= 2 && run.first().id == candidate.id) {
                    return hedgedRun(run, emptyList(), staggerMs = minOf(hedgeMs, LOSSLESS_STAGGER_MS))
                }
            }
            if (interactiveTap && !isPinned && !strict && candidateIsExtension && !candidateHasInstantCache) {
                instantStart(index, candidate)?.let { return it }
            }
            val externalRun = if (candidate is ProviderCandidate.External && interactiveTap && !isPinned && hedgeMs > 0L) {
                candidates.drop(index)
                    .takeWhile { it is ProviderCandidate.External }
                    .filterIsInstance<ProviderCandidate.External>()
                    .filter {
                        (it.id to tier) !in attempted &&
                            deathCooldownRemainingMs(it.id) <= 0L &&
                            unavailableRemainingMs(it.id, passTrack, tier) <= 0L &&
                            (trackMissCooldownRemainingMs(it.id, passTrack, tier) <= 0L ||
                                cachedStream(it.id, passTrack) != null)
                    }
            } else {
                emptyList()
            }
            if (externalRun.size >= 2) return hedgedRun(externalRun, waitingBuiltIns)
            return resolveInOrder(candidate, waitingBuiltIns)
        }

        /**
         * Ends the background request for [candidate] while its server is held back after
         * repeated failures ([backgroundHoldRemainingMs]), or returns null when it may be asked.
         */
        private fun heldBack(candidate: ProviderCandidate): PassStep? {
            val heldMs = backgroundHoldRemainingMs(candidate.id)
            if (heldMs <= 0L) return null
            attempted.add(candidate.id to tier)
            attempts += ProviderAttemptError(
                candidate.id,
                PluginHostError.PluginReported(
                    candidate.id,
                    PluginError(
                        code = PluginContract.ErrorCode.ERROR_NETWORK,
                        message = "${candidate.displayName} failed several requests in a row; " +
                            "background requests wait ${(heldMs + 999L) / 1000L} s",
                        retryable = true,
                    ),
                ),
            )
            return PassStep.Next
        }

        /**
         * The sources a tap at a lossless tier asks together, starting at [index]: every extension
         * in the order that returns lossless audio and may be asked for this song now, whether it
         * runs as a separate process or inside the app. [hedgedRun] starts them one after another
         * a short time apart, at once when one fails, and plays the first answer.
         */
        private fun losslessRun(index: Int): List<ProviderCandidate> =
            candidates.drop(index).filter { c ->
                isExtensionCandidate(c) && registry.returnsLossless(c) &&
                    (c.id to tier) !in attempted && c.id !in failedClaimBuiltIns &&
                    (c !is ProviderCandidate.External || (
                        deathCooldownRemainingMs(c.id) <= 0L &&
                            unavailableRemainingMs(c.id, passTrack, tier) <= 0L &&
                            !isWrongTrack(c.id, passTrack) &&
                            (trackMissCooldownRemainingMs(c.id, passTrack, tier) <= 0L ||
                                cachedStream(c.id, passTrack) != null)
                        ))
            }

        /** Skips that apply before any lookup starts, or null when [candidate] is asked. */
        private fun skipBeforeLookup(candidate: ProviderCandidate): PassStep? {
            val cachedStreamHit = if (isExtensionCandidate(candidate)) {
                cachedStream(candidate.id, passTrack)
            } else {
                null
            }
            if (!allowColdExternalStart && cachedStreamHit == null && candidate is ProviderCandidate.External &&
                !bindingManager.isBound(candidate.id)
            ) {
                // Leave this source for actual playback so standby cannot jump ahead in the order.
                return PassStep.Done(PluginHostResult.Failure(PluginHostError.AllProvidersFailed("stream", attempts)))
            }
            // A provider that reported a rate limit is not asked by background work (prefetch,
            // standby, cache warming) until the wait it asked for has passed, also when the
            // request names it as the pinned source. Interactive requests for a pinned track
            // still reach it, so the provider itself can answer with its remaining wait.
            if (cachedStreamHit == null && !interactiveTap && isExtensionCandidate(candidate)) {
                val waitMs = registry.rateLimitRemainingMs(candidate.id)
                if (waitMs > 0L) {
                    attempted.add(candidate.id to tier)
                    attempts += ProviderAttemptError(
                        candidate.id,
                        PluginHostError.PluginReported(
                            candidate.id,
                            PluginError(
                                code = PluginContract.ErrorCode.ERROR_RATE_LIMITED,
                                message = "Skipped ${candidate.displayName}: rate limited for another ${(waitMs + 999L) / 1000L} s",
                                retryAfterMs = waitMs,
                            ),
                        ),
                    )
                    return PassStep.Next
                }
            }
            if (cachedStreamHit == null && candidate is ProviderCandidate.External && interactiveTap && !isPinned &&
                deathCooldownRemainingMs(candidate.id) > 0L
            ) {
                // The extension's process ended during a recent request. Interactive playback
                // goes to the next provider instead of waiting for another bind and failure.
                attempted.add(candidate.id to tier)
                attempts += ProviderAttemptError(
                    candidate.id,
                    PluginHostError.BindingFailed(
                        candidate.id,
                        "Skipped ${candidate.id}: its process ended during a recent request",
                    ),
                )
                return PassStep.Next
            }
            // Providers are asked in the order the user configured. A provider that recently
            // confirmed it cannot play this exact track (not a network, timeout or rate-limit
            // failure) is skipped on unpinned interactive requests until the record expires,
            // unless the host already holds a cached copy. A wrong-recording verdict also
            // invalidates cached audio for the unpinned track.
            // The same applies for [DEFAULT_TRACK_MISS_COOLDOWN_MS] after any recent failure of
            // this provider for this track, including failures seen by background cache work,
            // so a tap does not wait for an answer that was just given.
            if (candidate is ProviderCandidate.External && !isPinned &&
                (isWrongTrack(candidate.id, passTrack) ||
                    (interactiveTap && cachedStreamHit == null &&
                        (unavailableRemainingMs(candidate.id, passTrack, tier) > 0L ||
                            trackMissCooldownRemainingMs(candidate.id, passTrack, tier) > 0L)))
            ) {
                attempted.add(candidate.id to tier)
                attempts += ProviderAttemptError(
                    candidate.id,
                    PluginHostError.PluginReported(
                        candidate.id,
                        PluginError(
                            code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                            message = "Skipped ${candidate.displayName}: it recently could not play this track",
                        ),
                    ),
                )
                return PassStep.Next
            }
            return null
        }

        private suspend fun resolveOnce(target: ProviderCandidate): PluginHostResult<ResolvedPlayback> {
            var cacheHit = false
            val startedNs = System.nanoTime()
            val result = try {
                resolveWithCandidate(
                    target, passTrack, matchTimeoutMs, tier == requestedTier,
                    if (tier in STANDARD_TIERS) null else attempted, isCurrent,
                    { id, request -> cachedStream(id, request)?.also { cacheHit = true } },
                    claimBuiltIn,
                    foreground = interactiveTap,
                )
            } catch (cancelled: CancellationException) {
                // A lookup stopped because another source answered first still shows how long
                // this one had taken; one stopped because the listener chose another song does not.
                if (isCurrent()) noteTiming(target, SourceTimings.Outcome.OVERTAKEN, startedNs)
                throw cancelled
            }
            when (result) {
                is PluginHostResult.Success -> {
                    val value = result.value
                    if (!cacheHit && !value.claimed && !value.fromPlaybackCache) {
                        noteTiming(target, SourceTimings.Outcome.SERVED, startedNs)
                    }
                }
                is PluginHostResult.Failure -> {
                    val reported = result.error as? PluginHostError.PluginReported
                    val missing = reported?.pluginError?.code == PluginContract.ErrorCode.ERROR_NOT_FOUND
                    noteTiming(target, if (missing) SourceTimings.Outcome.MISSING else SourceTimings.Outcome.FAILED, startedNs)
                }
            }
            return result
        }

        private fun noteTiming(target: ProviderCandidate, outcome: SourceTimings.Outcome, startedNs: Long) {
            val timings = sourceTimings ?: return
            val ms = (System.nanoTime() - startedNs) / 1_000_000L
            runCatching { timings.record(target.id, ProviderDefaults.isLosslessTier(tier), outcome, ms) }
        }

        private suspend fun resolveWithRetry(target: ProviderCandidate): PluginHostResult<ResolvedPlayback> {
            var result = resolveOnce(target)
            if (target is ProviderCandidate.External &&
                (result as? PluginHostResult.Failure)?.error is PluginHostError.RemoteDead && isCurrent()
            ) result = resolveOnce(target)
            if (isPinned && interactiveTap) result = retryWhileBusy(target, result)
            if (target !is ProviderCandidate.External || !interactiveTap) return result
            // A provider that works through one of several accounts can be refused for one account
            // and served for another. On a tap, the application may move it to an account that has
            // not been asked for this song yet, and the song is asked again there.
            val redirect = accountRefusalRedirect ?: return result
            val tried = HashSet<String>()
            repeat(MAX_ACCOUNT_RETRIES) {
                val error = ((result as? PluginHostResult.Failure)?.error as? PluginHostError.PluginReported)
                    ?: return result
                if (error.pluginError.code != PluginContract.ErrorCode.ERROR_AUTH_REQUIRED || !isCurrent()) {
                    return result
                }
                val moved = runCatching { redirect(target.id, tried) }.getOrDefault(false)
                if (!moved) return result
                runCatching {
                    android.util.Log.i(TAG, "${target.id} was refused on one account; asking another account")
                }
                result = resolveOnce(target)
            }
            return result
        }

        /**
         * On a tap of a song pinned to [target], waits and asks again while the source answers
         * that it receives too many requests, for up to [PINNED_BUSY_WAIT_MS] in all. The listener
         * chose this source for the song, so a short wait that ends in playback serves them better
         * than a failure. The source's own wait is used when it names one that fits in the time
         * left; otherwise the waits of [PINNED_BUSY_STEPS_MS] are used in turn.
         */
        private suspend fun retryWhileBusy(
            target: ProviderCandidate,
            first: PluginHostResult<ResolvedPlayback>,
        ): PluginHostResult<ResolvedPlayback> {
            var result = first
            val startedMs = monotonicMs()
            var attempt = 0
            while (true) {
                val reported = ((result as? PluginHostResult.Failure)?.error as? PluginHostError.PluginReported)
                    ?.pluginError ?: return result
                if (reported.code != PluginContract.ErrorCode.ERROR_RATE_LIMITED || !isCurrent()) return result
                val leftMs = PINNED_BUSY_WAIT_MS - (monotonicMs() - startedMs)
                val waitMs = reported.retryAfterMs.takeIf { it > 0L }
                    ?: PINNED_BUSY_STEPS_MS[attempt.coerceAtMost(PINNED_BUSY_STEPS_MS.size - 1)]
                if (waitMs > leftMs) return result
                runCatching {
                    android.util.Log.i(TAG, "${target.id} is receiving too many requests; asking again in ${waitMs}ms")
                }
                delay(waitMs)
                if (!isCurrent()) return result
                attempt++
                result = resolveOnce(target)
            }
        }

        /**
         * Instant start for unpinned taps. When this extension has nothing cached for the song, a
         * later extension that already holds the opening of the song plays it once a short grace
         * period passes. For a song no extension has cached yet, the next external extension is
         * asked in parallel after the cold hedge delay. The first playable answer is used either
         * way, and the earlier lookup keeps running in the background so that provider can serve
         * the song from its own cache next time. Returns null when no alternate applies.
         */
        private suspend fun instantStart(index: Int, candidate: ProviderCandidate): PassStep? {
            val graceMs = timeoutConfig.instantFallbackGraceMs
            val coldMs = timeoutConfig.coldHedgeDelayMs
            val laterExtensions = candidates.drop(index + 1)
                .takeWhile { isExtensionCandidate(it) }
                .filter {
                    (it.id to tier) !in attempted && it.id !in failedClaimBuiltIns &&
                        (it !is ProviderCandidate.External || (
                            deathCooldownRemainingMs(it.id) <= 0L &&
                                unavailableRemainingMs(it.id, passTrack, tier) <= 0L &&
                                !isWrongTrack(it.id, passTrack)
                            ))
                }
            val cachedAlternate = if (graceMs >= 0L) {
                laterExtensions.firstOrNull { later ->
                    cachedStream(later.id, passTrack) != null ||
                        (later is ProviderCandidate.BuiltIn && later.provider.hasCachedStream(passTrack))
                }
            } else {
                null
            }
            val coldAlternate = if (cachedAlternate == null && coldMs > 0L &&
                candidate is ProviderCandidate.BuiltIn
            ) {
                laterExtensions.firstOrNull {
                    it is ProviderCandidate.External &&
                        trackMissCooldownRemainingMs(it.id, passTrack, tier) <= 0L &&
                        (allowColdExternalStart || bindingManager.isBound(it.id))
                }
            } else {
                null
            }
            val alternate = cachedAlternate ?: coldAlternate ?: return null
            val race = raceForInstantStart(
                primary = candidate,
                alternate = alternate,
                graceMs = if (cachedAlternate != null) graceMs else coldMs,
                track = passTrack,
                tier = tier,
                interactiveTap = interactiveTap,
                resolve = { target -> resolveWithRetry(target) },
            )
            race.loserFailure?.let { (loser, failure) ->
                attempted.add(loser.id to tier)
                if (loser is ProviderCandidate.External) {
                    noteExtensionOutcome(loser.id, passTrack, tier, failure, interactiveTap)
                } else {
                    failedClaimBuiltIns += loser.id
                }
                recordFailure(loser, failure.error)
                handleProviderFailureSideEffects(loser, failure.error, passTrack.spotishitTrackId)
            }
            val winner = race.winner
            attempted.add(winner.id to tier)
            if (winner is ProviderCandidate.External) {
                noteExtensionOutcome(winner.id, passTrack, tier, race.result, interactiveTap)
            }
            when (val res = race.result) {
                is PluginHostResult.Success -> {
                    if (winner !== candidate) {
                        runCatching {
                            android.util.Log.i(
                                TAG,
                                "Instant start: ${winner.id} answered first " +
                                    "(${if (cachedAlternate != null) "cached" else "cold hedge"}); " +
                                    "${candidate.id} finishes its lookup in the background",
                            )
                        }
                    }
                    return done(res.value)
                }
                is PluginHostResult.Failure -> {
                    if (winner is ProviderCandidate.BuiltIn) failedClaimBuiltIns += winner.id
                    recordFailure(winner, res.error)
                    handleProviderFailureSideEffects(winner, res.error, passTrack.spotishitTrackId)
                }
            }
            return PassStep.Next
        }

        /**
         * Asks the built-in providers waiting behind uncached extensions, in order, and returns
         * the first claim. Throws [CancellationException] when the selection changes.
         */
        private suspend fun claimWaitingBuiltIns(waitingBuiltIns: List<ProviderCandidate.BuiltIn>): ResolvedPlayback? {
            for (builtIn in waitingBuiltIns) {
                if (!isCurrent()) throw CancellationException("Playback selection changed")
                val claim = resolveWithRetry(builtIn)
                attempted.add(builtIn.id to tier)
                when (claim) {
                    is PluginHostResult.Success -> return claim.value
                    is PluginHostResult.Failure -> {
                        failedClaimBuiltIns += builtIn.id
                        recordFailure(builtIn, claim.error)
                        handleProviderFailureSideEffects(builtIn, claim.error, passTrack.spotishitTrackId)
                    }
                }
            }
            return null
        }

        /**
         * Runs two or more extensions: consecutive external extensions, or the lossless sources of
         * a lossless tier ([losslessRun]). A cached one is served first; otherwise the
         * highest-priority extension starts first so fast primary providers win in order, and
         * later extensions join [staggerMs] apart, or at once when every running one has failed.
         * The first playable result is used and slower responses are discarded cleanly.
         */
        private suspend fun hedgedRun(
            externalRun: List<ProviderCandidate>,
            waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
            staggerMs: Long = hedgeMs,
        ): PassStep {
            // Instant cache fast-path: if any extension in this run already has a verified
            // stream cached (either in the host media cache or in the provider's own
            // prefetched cache), serve the highest-priority cached one immediately rather
            // than stalling behind an uncached earlier extension.
            val cachedFirst = externalRun.firstOrNull { ext ->
                cachedStream(ext.id, passTrack) != null ||
                    (ext is ProviderCandidate.BuiltIn && ext.provider.hasCachedStream(passTrack))
            }
            if (cachedFirst != null) {
                val fastRes = resolveWithRetry(cachedFirst)
                attempted.add(cachedFirst.id to tier)
                if (cachedFirst is ProviderCandidate.External) {
                    noteExtensionOutcome(cachedFirst.id, passTrack, tier, fastRes, interactiveTap)
                }
                if (fastRes is PluginHostResult.Success) return done(fastRes.value)
                if (fastRes is PluginHostResult.Failure) {
                    if (cachedFirst is ProviderCandidate.BuiltIn) failedClaimBuiltIns += cachedFirst.id
                    recordFailure(cachedFirst, fastRes.error)
                    handleProviderFailureSideEffects(cachedFirst, fastRes.error, passTrack.spotishitTrackId)
                }
            }
            val remainingRun = externalRun.filter { (it.id to tier) !in attempted }
            if (remainingRun.isEmpty()) return PassStep.Next
            val callerContext = currentCoroutineContext().minusKey(Job)
            val hedgeScope = CoroutineScope(callerContext + SupervisorJob())
            val inFlight = linkedMapOf<ProviderCandidate, Deferred<PluginHostResult<ResolvedPlayback>>>()
            var nextExternalIdx = 0
            val runStartMs = monotonicMs()
            var builtInsTried = false
            // With [maxParallelLookups] set, the stagger only adds an extension while fewer
            // lookups than the limit run; a failure still starts the next one at once.
            val parallelLimit = maxParallelLookups
            fun roomForHedge(): Boolean = parallelLimit <= 0 || inFlight.size < parallelLimit

            fun launchNextExternal(): Boolean {
                if (nextExternalIdx >= remainingRun.size) return false
                val ext = remainingRun[nextExternalIdx++]
                noteForegroundRequest(ext.id)
                inFlight[ext] = hedgeScope.async { resolveWithRetry(ext) }
                return true
            }

            fun discardAllInFlight() {
                for ((ext, deferred) in inFlight) {
                    // An extension that is still working in the background is not a miss: the
                    // budget only decides when a built-in provider may start. A tap on the same
                    // track later must be allowed to ask it again.
                    discardWhenDone(
                        deferred,
                        if (ext is ProviderCandidate.External) ext.id else null,
                        passTrack,
                        tier,
                        interactiveTap,
                    )
                }
                inFlight.clear()
            }

            launchNextExternal()
            try {
                while (inFlight.isNotEmpty() || nextExternalIdx < remainingRun.size) {
                    if (!isCurrent()) throw CancellationException("Playback selection changed")
                    if (inFlight.isEmpty()) {
                        launchNextExternal()
                        continue
                    }
                    val elapsed = monotonicMs() - runStartMs
                    val waitForNextHedgeMs = if (nextExternalIdx < remainingRun.size && roomForHedge()) {
                        (nextExternalIdx * staggerMs - elapsed).coerceAtLeast(0L)
                    } else {
                        Long.MAX_VALUE
                    }
                    val waitForBuiltInMs = if (!builtInsTried && waitingBuiltIns.isNotEmpty() && budgetMs > 0L) {
                        (budgetMs - elapsed).coerceAtLeast(0L)
                    } else {
                        Long.MAX_VALUE
                    }
                    val nextTimeoutMs = minOf(waitForNextHedgeMs, waitForBuiltInMs)

                    val completed: Pair<ProviderCandidate, PluginHostResult<ResolvedPlayback>>? =
                        select {
                            for ((ext, deferred) in inFlight) {
                                deferred.onAwait { res -> ext to res }
                            }
                            if (nextTimeoutMs < Long.MAX_VALUE) {
                                onTimeout(nextTimeoutMs) { null }
                            }
                        }

                    if (completed != null) {
                        val (ext, res) = completed
                        inFlight.remove(ext)
                        attempted.add(ext.id to tier)
                        if (ext is ProviderCandidate.External) {
                            noteExtensionOutcome(ext.id, passTrack, tier, res, interactiveTap)
                        }
                        when (res) {
                            is PluginHostResult.Success -> {
                                discardAllInFlight()
                                return done(res.value)
                            }
                            is PluginHostResult.Failure -> {
                                if (ext is ProviderCandidate.BuiltIn) failedClaimBuiltIns += ext.id
                                recordFailure(ext, res.error)
                                handleProviderFailureSideEffects(ext, res.error, passTrack.spotishitTrackId)
                                // If nothing else is running yet, start the next extension immediately.
                                if (inFlight.isEmpty()) {
                                    launchNextExternal()
                                }
                            }
                        }
                    } else {
                        val afterElapsed = monotonicMs() - runStartMs
                        if (nextExternalIdx < remainingRun.size && afterElapsed >= nextExternalIdx * staggerMs &&
                            roomForHedge()
                        ) {
                            launchNextExternal()
                        }
                        if (!builtInsTried && waitingBuiltIns.isNotEmpty() && budgetMs > 0L && afterElapsed >= budgetMs) {
                            builtInsTried = true
                            runCatching {
                                android.util.Log.i(
                                    TAG,
                                    "Extension lookup budget reached after ${budgetMs}ms; trying built-in playback",
                                )
                            }
                            val claimed = claimWaitingBuiltIns(waitingBuiltIns)
                            if (claimed != null) {
                                discardAllInFlight()
                                return done(claimed)
                            }
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                discardAllInFlight()
                throw cancel
            }
            return PassStep.Next
        }

        /**
         * Asks [candidate] on its own. When built-in providers wait behind it on standard quality,
         * all uncached extensions ahead of Direct share one lookup budget: once it runs out, Direct
         * claims playback immediately while the late extension lookup finishes in the background.
         */
        private suspend fun resolveInOrder(
            candidate: ProviderCandidate,
            waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
        ): PassStep {
            val outcome = if (waitingBuiltIns.isEmpty()) {
                resolveWithRetry(candidate)
            } else {
                when (val budgeted = resolveWithinBudget(candidate, waitingBuiltIns)) {
                    is BudgetOutcome.Claimed -> return done(budgeted.playback)
                    is BudgetOutcome.Answered -> budgeted.result
                }
            }
            attempted.add(candidate.id to tier)
            if (candidate is ProviderCandidate.External &&
                (outcome !is PluginHostResult.Success || outcome.value.providerId == candidate.id)
            ) {
                noteExtensionOutcome(candidate.id, passTrack, tier, outcome, interactiveTap)
            }
            when (outcome) {
                is PluginHostResult.Success -> return done(outcome.value)
                is PluginHostResult.Failure -> {
                    if (candidate is ProviderCandidate.BuiltIn) {
                        failedClaimBuiltIns += candidate.id
                    }
                    recordFailure(candidate, outcome.error)
                    handleProviderFailureSideEffects(candidate, outcome.error, passTrack.spotishitTrackId)
                    if (isPinned && pinnedProviderId != null) {
                        val userMsg = pinnedFailureMessage(candidate.displayName, outcome.error)
                        return PassStep.Done(
                            PluginHostResult.Failure(
                                PluginHostError.PinnedUnavailable(
                                    pluginId = candidate.id,
                                    pluginDisplayName = candidate.displayName,
                                    userMessage = userMsg,
                                    causeError = outcome.error,
                                ),
                            ),
                        )
                    }
                }
            }
            return PassStep.Next
        }

        private suspend fun resolveWithinBudget(
            candidate: ProviderCandidate,
            waitingBuiltIns: List<ProviderCandidate.BuiltIn>,
        ): BudgetOutcome {
            val nowBudgetMs = monotonicMs()
            if (sharedExtensionBudgetStartMs < 0L) {
                sharedExtensionBudgetStartMs = nowBudgetMs
            }
            val remainingBudgetMs = (budgetMs - (nowBudgetMs - sharedExtensionBudgetStartMs)).coerceAtLeast(0L)
            val callerContext = currentCoroutineContext().minusKey(Job)
            val pending = CoroutineScope(callerContext + SupervisorJob()).async { resolveWithRetry(candidate) }
            val pluginId = if (candidate is ProviderCandidate.External) candidate.id else null
            try {
                val early = if (remainingBudgetMs <= 0L) null else withTimeoutOrNull(remainingBudgetMs) { pending.await() }
                if (early != null) return BudgetOutcome.Answered(early)
                runCatching {
                    android.util.Log.i(
                        TAG,
                        "Extension lookup budget reached at ${candidate.id} after ${budgetMs}ms; trying built-in playback",
                    )
                }
                val claimed = claimWaitingBuiltIns(waitingBuiltIns)
                if (claimed != null) {
                    // The extension is still working in the background, so this is not a miss for
                    // the track; only a real refusal is recorded.
                    discardWhenDone(pending, pluginId, passTrack, tier)
                    return BudgetOutcome.Claimed(claimed)
                }
                return BudgetOutcome.Answered(pending.await())
            } catch (cancel: CancellationException) {
                discardWhenDone(pending, pluginId, passTrack, tier)
                throw cancel
            }
        }
    }

    /**
     * Dispatches speculative prefetch hints to enabled `CAP_PREFETCH` plugins when device
     * conditions permit. Returns the assigned monotonic epoch, or `null` if skipped by
     * Battery Saver, Data Saver, offline state, or metered network policy.
     */
    suspend fun dispatchPrefetch(
        tracks: List<TrackDescriptor>,
        urgent: Boolean,
        sourceContext: String = "queue",
        enrichIdentity: Boolean = true,
    ): Long? {
        if (tracks.isEmpty()) return null
        val conditions = deviceConditionsProvider.current()
        if (!conditions.canDispatchPrefetch(urgent)) {
            return null
        }

        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.STREAM,
            qualityTier = tracks.first().preferredQuality,
            networkType = conditions.networkType,
        )
        val builtInPrefetchTargets = candidates
            .filterIsInstance<ProviderCandidate.BuiltIn>()
            .filter { it.id != ProviderDefaults.DIRECT_ID }
            .take(2)
        val plan = prefetchScheduler.plan(
            tracks = tracks,
            orderedCandidates = candidates,
            urgent = urgent,
            unmetered = conditions.isConnected && !conditions.isMetered,
        )
        if (plan == null && builtInPrefetchTargets.isEmpty()) return null

        val epoch = prefetchEpoch.incrementAndGet()
        val builtInRawTracks = tracks.filter { it.spotishitTrackId.isNotBlank() }
            .distinctBy { it.spotishitTrackId }
            .take(10)
        val builtInEnrichedTracks = if (builtInPrefetchTargets.isNotEmpty()) {
            builtInRawTracks.map {
                conditions.applyHintsTo(if (enrichIdentity) completeIdentity(it) else it)
            }
        } else {
            emptyList()
        }
        val rawTracks = plan?.tracks ?: builtInRawTracks
        val enrichedTracks = if (rawTracks === builtInRawTracks && builtInEnrichedTracks.isNotEmpty()) {
            builtInEnrichedTracks
        } else {
            rawTracks.map {
                conditions.applyHintsTo(if (enrichIdentity) completeIdentity(it) else it)
            }
        }
        val hint = PrefetchHint(
            tracks = enrichedTracks,
            epoch = epoch,
            urgent = urgent,
            sourceContext = sourceContext,
            extras = conditions.writeHostConfigExtras(Bundle()).apply {
                if (prefetchRangeBytes > 0) putLong(PluginContract.ExtraKeys.PREFETCH_RANGE_BYTES, prefetchRangeBytes)
            },
        )

        coroutineScope {
            for (builtIn in builtInPrefetchTargets) {
                val builtInTracks = builtInEnrichedTracks.filterNot { isKnownUnavailable(builtIn.id, it) }
                if (builtInTracks.isEmpty()) continue
                launch {
                    runCatching { builtIn.provider.prefetchHints(builtInTracks, urgent) }
                }
            }
            if (plan != null) {
                for ((position, external) in plan.providers.withIndex()) {
                    if (!urgent && !prefetchScheduler.isCurrent(plan)) {
                        break
                    }
                    // A fallback extension that is not running is left alone when the host asks
                    // for it ([prefetchStartsFallbacks]); a tap that needs it starts it. One that is
                    // running gets the hint, but the hint does not count as use, so it does not keep
                    // the extension's process alive past its idle window.
                    val fallbackOnly = position > 0 && !prefetchStartsFallbacks
                    if (fallbackOnly && !bindingManager.isBound(external.id)) {
                        continue
                    }
                    if (!prefetchAllowedForPlugin(external.plugin, sourceContext)) {
                        continue
                    }
                    val providerHint = hintFor(external.id, hint) ?: continue
                    launch {
                        if (!urgent && !prefetchScheduler.isCurrent(plan)) return@launch
                        val delivered = bindingManager.execute(
                            plugin = external.plugin,
                            operationName = "prefetchHints",
                            timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
                            onlyIfBound = fallbackOnly,
                            extendsIdle = !fallbackOnly,
                        ) { session ->
                            val media = session.mediaSource
                            if (media != null) {
                                if (session.discovered.apiVersion >= 2 && session.pluginInfo.apiVersion >= 2) {
                                    media.prefetchWithConditions(providerHint, providerHint.extras)
                                } else {
                                    media.prefetchHints(providerHint)
                                }
                            }
                            PluginHostResult.Success(Unit)
                        }
                        if (delivered is PluginHostResult.Success) noteHintDelivered(external.id, hint, providerHint)
                    }
                }
            }
        }
        return epoch
    }

    /**
     * Narrows [hint] to the tracks worth sending to [pluginId], or returns null when none remain.
     * A track is left out when the provider has refused it ([isKnownUnavailable]), or when the
     * same track was already delivered to the provider within [PREFETCH_HINT_REPEAT_MS] in the
     * same source context, at the same or an earlier batch position and with at least the same
     * urgency. A hint that fails to reach the extension is not recorded, so it is offered again.
     */
    private fun hintFor(pluginId: String, hint: PrefetchHint): PrefetchHint? {
        val now = clockMs()
        val kept = hint.tracks.filterIndexed { position, track ->
            if (isKnownUnavailable(pluginId, track)) return@filterIndexed false
            val earlier = deliveredHints[deliveredKey(pluginId, hint, track)]
            val repeated = earlier != null &&
                now - earlier.atMs in 0 until PREFETCH_HINT_REPEAT_MS &&
                position >= earlier.position &&
                (earlier.urgent || !hint.urgent)
            !repeated
        }
        if (kept.isEmpty()) return null
        return if (kept.size == hint.tracks.size) hint else hint.copy(tracks = kept)
    }

    /**
     * Records that [delivered], the part of [hint] that [hintFor] kept, reached [pluginId]. Each
     * track is recorded with its position in [hint].
     */
    private fun noteHintDelivered(pluginId: String, hint: PrefetchHint, delivered: PrefetchHint) {
        val now = clockMs()
        if (deliveredHints.size > MAX_DELIVERED_HINTS) {
            deliveredHints.entries.removeIf { now - it.value.atMs >= PREFETCH_HINT_REPEAT_MS }
        }
        for (track in delivered.tracks) {
            val position = hint.tracks.indexOfFirst { it === track }.takeIf { it >= 0 } ?: continue
            deliveredHints[deliveredKey(pluginId, hint, track)] = DeliveredHint(now, hint.urgent, position)
        }
    }

    private fun deliveredKey(pluginId: String, hint: PrefetchHint, track: TrackDescriptor): String =
        hint.sourceContext + "|" + trackMissKey(pluginId, track, track.preferredQuality)

    /**
     * Pre-binds up to [maxProviders] enabled external stream extensions for [qualityTier] so the
     * first interactive playback or preload does not wait for process startup and initialization.
     */
    suspend fun warmUpStreamProviders(
        qualityTier: String? = null,
        maxProviders: Int = 2,
        warmFallbacks: Boolean = true,
    ) {
        val conditions = deviceConditionsProvider.current()
        val ordered = registry.getOrderedProviders(
            capability = ProviderCapability.STREAM,
            qualityTier = qualityTier,
            networkType = conditions.networkType,
        )
        val candidates = (if (warmFallbacks) ordered else ordered.takeWhile { it is ProviderCandidate.External })
            .filterIsInstance<ProviderCandidate.External>()
            .filter { candidate ->
                deathCooldownRemainingMs(candidate.id) <= 0L &&
                    checkRequiredSignIn(candidate, TrackDescriptor("")) == null
            }
            .take(maxProviders.coerceAtLeast(1))
        if (candidates.isEmpty()) return
        coroutineScope {
            for (candidate in candidates) {
                launch {
                    // A warm-up is not a call a listener waits for; a tap that joins its bind
                    // raises the bind to foreground.
                    runCatching { bindingManager.acquireSession(candidate.plugin, foreground = false) }
                }
            }
        }
    }

    /**
     * Cancels any active prefetch generation across currently bound `CAP_PREFETCH` plugins.
     */
    suspend fun cancelPrefetch(epoch: Long) {
        for (plugin in catalog.plugins.value) {
            if (!bindingManager.isBound(plugin.pluginId)) continue
            bindingManager.execute(
                plugin = plugin,
                operationName = "cancelPrefetch",
                timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
            ) { session ->
                session.mediaSource?.cancelPrefetch(epoch)
                PluginHostResult.Success(Unit)
            }
        }
    }

    /**
     * Downloads [track] into a temporary file inside [stagingDir] using ordered `DOWNLOAD`
     * providers (or [preferredProviderId] if specified), enforcing the 5 s IPC handshake and
     * resetting the download watchdog (60 s by default) on every `onProgress` callback.
     *
     * Downloads follow the same identity rules as playback. Providers in [excludedProviderIds] are
     * not asked (the caller leaves out, for example, catalog sources for a track the catalog cannot
     * play), and an external provider that served different audio for the track ([isWrongTrack])
     * is skipped unless it is [preferredProviderId]. When [verify] is given, it checks each
     * finished transfer before it is returned; a non-null error discards the file and the next
     * provider is asked. Committed downloads (saved by a built-in provider itself) are not checked.
     *
     * With [rank] the request is a best-quality search: every accepted file is judged by [rank]
     * and the providers after it are asked too, keeping the best file and deleting the others,
     * until a file is the best any source can deliver ([DownloadRank.best]) or the providers that
     * return lossless audio have all been asked. Providers that do not return lossless audio are
     * asked only while no file has been accepted.
     */
    suspend fun startDownload(
        track: TrackDescriptor,
        stagingDir: File,
        preferredQuality: String = track.preferredQuality,
        preferredProviderId: String? = null,
        onProgress: (DownloadProgress) -> Unit = {},
        excludedProviderIds: Set<String> = emptySet(),
        verify: (suspend (DownloadOutcome) -> PluginHostError?)? = null,
        rank: (suspend (DownloadOutcome) -> DownloadRank?)? = null,
    ): PluginHostResult<DownloadOutcome> {
        val conditions = deviceConditionsProvider.current()
        val enrichedTrack = conditions.applyHintsTo(completeIdentity(track))
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.DOWNLOAD,
            qualityTier = preferredQuality,
            networkType = conditions.networkType,
            pinnedProviderId = preferredProviderId,
        )
        if (candidates.isEmpty()) {
            return PluginHostResult.Failure(
                PluginHostError.AllProvidersFailed("download", emptyList()),
            )
        }

        withContext(ioDispatcher) {
            if (!stagingDir.exists()) {
                stagingDir.mkdirs()
            }
        }

        val attempts = mutableListOf<ProviderAttemptError>()
        var best: DownloadOutcome? = null
        var bestScore = Long.MIN_VALUE
        fun discard(outcome: DownloadOutcome?) {
            outcome?.stagingFile?.delete()
        }
        for (candidate in candidates) {
            if (candidate.id in excludedProviderIds) {
                logDownloadStep(candidate.id, enrichedTrack, "left out for this track")
                continue
            }
            if (best != null && !registry.returnsLossless(candidate)) {
                logDownloadStep(candidate.id, enrichedTrack, "not asked: a lossless source already sent a file")
                break
            }
            if (candidate is ProviderCandidate.External && candidate.id != preferredProviderId &&
                isWrongTrack(candidate.id, enrichedTrack)
            ) {
                logDownloadStep(candidate.id, enrichedTrack, "skipped: it served different audio for this track")
                continue
            }
            val requestId = UUID.randomUUID().toString()
            val stagingFile = File(stagingDir, "dl-$requestId.part")
            val result = executeDownloadWithCandidate(
                candidate = candidate,
                requestId = requestId,
                track = enrichedTrack,
                preferredQuality = preferredQuality,
                stagingFile = stagingFile,
                onProgress = onProgress,
            )
            when (result) {
                is PluginHostResult.Success -> {
                    val rejected = if (verify != null && !result.value.committed) verify(result.value) else null
                    if (rejected == null) {
                        if (rank == null || result.value.committed) {
                            discard(best)
                            return result
                        }
                        val judged = runCatching { rank(result.value) }.getOrNull()
                        val score = judged?.score ?: (Long.MIN_VALUE + 1)
                        if (best == null || score > bestScore) {
                            discard(best)
                            best = result.value
                            bestScore = score
                            logDownloadStep(candidate.id, enrichedTrack, "best file so far (score $score)")
                            if (judged?.best == true) {
                                logDownloadStep(candidate.id, enrichedTrack, "the highest quality; the search stops here")
                                return result
                            }
                        } else {
                            discard(result.value)
                            stagingFile.delete()
                            logDownloadStep(candidate.id, enrichedTrack, "kept the earlier file (score $score is not higher)")
                        }
                        continue
                    }
                    stagingFile.delete()
                    result.value.stagingFile?.delete()
                    attempts += ProviderAttemptError(candidate.id, rejected)
                    logDownloadStep(candidate.id, enrichedTrack, "file rejected: $rejected")
                }
                is PluginHostResult.Failure -> {
                    stagingFile.delete()
                    attempts += ProviderAttemptError(candidate.id, result.error)
                    logDownloadStep(candidate.id, enrichedTrack, "failed: ${result.error}")
                    handleProviderFailureSideEffects(candidate, result.error, enrichedTrack.spotishitTrackId)
                    if (result.error is PluginHostError.Cancelled) {
                        discard(best)
                        return result
                    }
                }
            }
        }
        best?.let { return PluginHostResult.Success(it) }
        return PluginHostResult.Failure(PluginHostError.AllProvidersFailed("download", attempts))
    }

    /** Logs why a download provider did not deliver [track], so the order can be followed later. */
    private fun logDownloadStep(providerId: String, track: TrackDescriptor, step: String) {
        runCatching { android.util.Log.i(TAG, "download $providerId for '${track.title}': $step") }
    }

    /**
     * Fetches lyrics for [query] across ordered `LYRICS` providers with a 4,000 ms budget each.
     * Materializes [LyricsResult.contentFd] into UTF-8 text when inline `content` is null.
     */
    suspend fun fetchLyrics(query: LyricsQuery): PluginHostResult<ResolvedLyrics> =
        fetchLyrics(query, startStopped = true, omitted = null)

    /**
     * [fetchLyrics] with a start policy. With [startStopped] false an extension is asked only while
     * its process is already running: the running session is held for the length of the call (see
     * [PluginBindingManager.holdLeaseIfBound]), and an extension that is not running is added to
     * [omitted] instead of being started. Built-in providers are always asked. The track identity
     * is completed only when a candidate is actually asked. When [usable] is given, an answer it
     * rejects (for example content the caller cannot read) counts as not found and the next
     * provider is asked.
     */
    suspend fun fetchLyrics(
        query: LyricsQuery,
        startStopped: Boolean,
        omitted: MutableList<String>?,
        usable: ((ResolvedLyrics) -> Boolean)? = null,
    ): PluginHostResult<ResolvedLyrics> {
        val conditions = deviceConditionsProvider.current()
        var completed: LyricsQuery? = null
        suspend fun enrichedQuery(): LyricsQuery = completed
            ?: query.copy(track = conditions.applyHintsTo(completeIdentity(query.track))).also { completed = it }
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.LYRICS,
            networkType = conditions.networkType,
        )
        if (candidates.isEmpty()) {
            return PluginHostResult.Failure(PluginHostError.AllProvidersFailed("lyrics", emptyList()))
        }

        val attempts = mutableListOf<ProviderAttemptError>()
        for (candidate in candidates) {
            val hold = if (candidate is ProviderCandidate.External && !startStopped) {
                bindingManager.holdLeaseIfBound(candidate.id) ?: run {
                    omitted?.add(candidate.id)
                    null
                } ?: continue
            } else {
                null
            }
            val res = try {
                val asked = enrichedQuery()
                when (candidate) {
                    is ProviderCandidate.BuiltIn -> candidate.provider.fetchLyrics(asked)
                    // A held session is used as it is: if it was unbound while the track identity
                    // was completed, the call fails instead of binding the extension again.
                    is ProviderCandidate.External -> bindingManager.execute(
                        plugin = candidate.plugin,
                        operationName = "fetchLyrics",
                        timeoutMs = timeoutConfig.fetchLyricsTimeoutMs,
                        onlyIfBound = hold != null,
                    ) { session ->
                        val lyrics = session.lyricsProvider
                            ?: return@execute PluginHostResult.Failure(
                                PluginHostError.CapabilityDenied(
                                    candidate.id,
                                    PluginContract.Capability.CAP_LYRICS,
                                ),
                            )
                        val response = lyrics.fetchLyrics(asked)
                        if (response == null) {
                            PluginHostResult.Failure(
                                PluginHostError.BindingFailed(candidate.id, "fetchLyrics returned null"),
                            )
                        } else if (!response.found) {
                            // A negative answer is turned into a failure here, so a descriptor it
                            // carries reaches no other code and is closed now.
                            response.contentFd?.let { runCatching { it.close() } }
                            val err = response.error ?: PluginError(
                                code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                                message = "Lyrics not found",
                            )
                            PluginHostResult.Failure(PluginHostError.PluginReported(candidate.id, err))
                        } else {
                            PluginHostResult.Success(response)
                        }
                    }
                }
            } finally {
                hold?.close()
            }

            when (res) {
                is PluginHostResult.Success -> {
                    val lyricsResult = res.value
                    if (!lyricsResult.found) {
                        attempts += ProviderAttemptError(
                            candidate.id,
                            PluginHostError.PluginReported(
                                candidate.id,
                                lyricsResult.error ?: PluginError(
                                    code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                                    message = "Lyrics not found",
                                ),
                            ),
                        )
                        continue
                    }
                    val resolved = ResolvedLyrics(
                        providerId = candidate.id,
                        result = lyricsResult,
                        resolvedContent = readLyricsContent(lyricsResult),
                    )
                    if (usable != null && !usable(resolved)) {
                        attempts += ProviderAttemptError(
                            candidate.id,
                            PluginHostError.PluginReported(
                                candidate.id,
                                PluginError(
                                    code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                                    message = "Lyrics could not be read",
                                ),
                            ),
                        )
                        continue
                    }
                    return PluginHostResult.Success(resolved)
                }
                is PluginHostResult.Failure -> {
                    if (hold != null && (res.error as? PluginHostError.BindingFailed)?.message == SESSION_NOT_RUNNING) {
                        omitted?.add(candidate.id)
                        continue
                    }
                    attempts += ProviderAttemptError(candidate.id, res.error)
                    handleProviderFailureSideEffects(candidate, res.error)
                }
            }
        }
        return PluginHostResult.Failure(PluginHostError.AllProvidersFailed("lyrics", attempts))
    }

    /** Queries remote Connect devices from all enabled `CONNECT` providers. */
    suspend fun getRemoteDevices(): List<ProviderRemoteDevice> {
        val candidates = registry.getOrderedProviders(capability = ProviderCapability.CONNECT)
        val out = mutableListOf<ProviderRemoteDevice>()
        for (candidate in candidates) {
            val res = when (candidate) {
                is ProviderCandidate.BuiltIn -> candidate.provider.getRemoteDevices()
                is ProviderCandidate.External -> bindingManager.execute(
                    plugin = candidate.plugin,
                    operationName = "getRemoteDevices",
                    timeoutMs = timeoutConfig.connectOperationTimeoutMs,
                ) { session ->
                    val connect = session.connectPlugin
                        ?: return@execute PluginHostResult.Failure(
                            PluginHostError.CapabilityDenied(
                                candidate.id,
                                PluginContract.Capability.CAP_CONNECT_DEVICES,
                            ),
                        )
                    PluginHostResult.Success(connect.remoteDevices.orEmpty())
                }
            }
            if (res is PluginHostResult.Success) {
                res.value.forEach { out += ProviderRemoteDevice(candidate.id, it) }
            }
        }
        return out
    }

    /** Transfers playback to [deviceId] on [providerId]. */
    suspend fun transferToRemote(
        providerId: String,
        deviceId: String,
        spotifyTrackId: String,
        positionMs: Long,
    ): PluginHostResult<PluginError> {
        val candidate = registry.findCandidate(providerId)
            ?: return PluginHostResult.Failure(PluginHostError.Disabled(providerId))
        return when (candidate) {
            is ProviderCandidate.BuiltIn -> PluginHostResult.Success(
                candidate.provider.transferToRemote(deviceId, spotifyTrackId, positionMs),
            )
            is ProviderCandidate.External -> bindingManager.execute(
                plugin = candidate.plugin,
                operationName = "transferToRemote",
                timeoutMs = timeoutConfig.connectOperationTimeoutMs,
            ) { session ->
                val connect = session.connectPlugin
                    ?: return@execute PluginHostResult.Failure(
                        PluginHostError.CapabilityDenied(
                            providerId,
                            PluginContract.Capability.CAP_CONNECT_DEVICES,
                        ),
                    )
                val err = connect.transferToRemote(deviceId, spotifyTrackId, positionMs)
                    ?: PluginError.ok()
                if (err.isSuccess) {
                    PluginHostResult.Success(err)
                } else {
                    PluginHostResult.Failure(PluginHostError.PluginReported(providerId, err))
                }
            }
        }
    }

    /**
     * The radio start page of [pluginId] (API 1.5). [request] carries the hints in
     * PluginContract.Radio. Needs the "radio" capability.
     */
    suspend fun radioHome(pluginId: String, request: Bundle): PluginHostResult<List<RadioSection>> =
        withRadio(pluginId, "getRadioHome") { radio -> radio.getRadioHome(request).orEmpty() }

    /** Stations of [pluginId] whose name matches [query], filtered by the hints in [request]. */
    suspend fun searchRadio(pluginId: String, query: String, request: Bundle): PluginHostResult<List<RadioStation>> =
        withRadio(pluginId, "searchStations") { radio -> radio.searchStations(query, request).orEmpty() }

    /**
     * The station [stationId] of [pluginId] with a current stream address. The address must be an
     * HTTPS URL without user information; anything else is refused, as is an empty address.
     */
    suspend fun resolveRadioStation(pluginId: String, stationId: String): PluginHostResult<RadioStation> {
        val result = withRadio(pluginId, "resolveStation") { radio -> radio.resolveStation(stationId) }
        if (result !is PluginHostResult.Success) return result
        val station = result.value
            ?: return PluginHostResult.Failure(PluginHostError.InvalidStreamResult(pluginId, "no station"))
        if (!isPlayableRadioUrl(station.streamUrl)) {
            return PluginHostResult.Failure(PluginHostError.InvalidStreamResult(pluginId, "station address is not HTTPS"))
        }
        return PluginHostResult.Success(station)
    }

    private suspend fun <T> withRadio(
        pluginId: String,
        operation: String,
        call: (com.music.spotui.plugin.api.v1.IRadioProvider) -> T,
    ): PluginHostResult<T> {
        val plugin = catalog.findById(pluginId)
            ?: return PluginHostResult.Failure(PluginHostError.Disabled(pluginId))
        return bindingManager.execute(
            plugin = plugin,
            operationName = operation,
            timeoutMs = RADIO_TIMEOUT_MS,
        ) { session ->
            val radio = session.radioProvider
                ?: return@execute PluginHostResult.Failure(
                    PluginHostError.CapabilityDenied(pluginId, PluginContract.Capability.CAP_RADIO),
                )
            PluginHostResult.Success(call(radio))
        }
    }

    /** The top level of [pluginId]'s music library (API 1.6), for example its servers or folders. */
    suspend fun libraryRoot(pluginId: String, request: Bundle): PluginHostResult<List<com.music.spotui.plugin.api.v1.LibraryItem>> =
        withLibrary(pluginId, "getLibraryRoot") { library -> library.getLibraryRoot(request).orEmpty() }

    /** The entries inside [parentId] of [pluginId]'s music library. */
    suspend fun libraryChildren(
        pluginId: String,
        parentId: String,
        request: Bundle,
    ): PluginHostResult<List<com.music.spotui.plugin.api.v1.LibraryItem>> =
        withLibrary(pluginId, "listChildren") { library -> library.listChildren(parentId, request).orEmpty() }

    /** Entries of [pluginId]'s music library that match [query]. */
    suspend fun searchLibrary(
        pluginId: String,
        query: String,
        request: Bundle,
    ): PluginHostResult<List<com.music.spotui.plugin.api.v1.LibraryItem>> =
        withLibrary(pluginId, "searchLibrary") { library -> library.searchLibrary(query, request).orEmpty() }

    /**
     * A stream for the library track [trackId] of [pluginId]. The address must be an HTTPS URL
     * without user information whose host is one of the extension's sites or a server the
     * listener added for it; anything else is refused.
     */
    suspend fun resolveLibraryTrack(pluginId: String, trackId: String, request: Bundle): PluginHostResult<StreamResult> {
        val result = withLibrary(pluginId, "resolveLibraryTrack") { library -> library.resolveLibraryTrack(trackId, request) }
        if (result !is PluginHostResult.Success) return result
        val stream = result.value
            ?: return PluginHostResult.Failure(PluginHostError.InvalidStreamResult(pluginId, "no stream"))
        if (stream.status != PluginContract.StreamStatus.OK) {
            return PluginHostResult.Failure(
                PluginHostError.InvalidStreamResult(pluginId, stream.error?.message ?: "the track cannot be played"),
            )
        }
        val plugin = catalog.findById(pluginId)
        val sites = plugin?.allowedSites.orEmpty() +
            (if (plugin?.listenerSites == true) runCatching { listenerSites(pluginId) }.getOrDefault(emptyList()) else emptyList())
        if (SitePolicy.evaluate(stream.streamUrl, sites) !is SitePolicy.Decision.Allowed) {
            return PluginHostResult.Failure(
                PluginHostError.InvalidStreamResult(pluginId, "the stream address is not on an allowed HTTPS server"),
            )
        }
        return PluginHostResult.Success(stream)
    }

    /** The picture [artworkId] of [pluginId]'s music library as a readable descriptor, or null. */
    suspend fun libraryArtwork(pluginId: String, artworkId: String): PluginHostResult<ParcelFileDescriptor?> =
        withLibrary(pluginId, "openArtwork") { library -> library.openArtwork(artworkId) }

    private suspend fun <T> withLibrary(
        pluginId: String,
        operation: String,
        call: (com.music.spotui.plugin.api.v1.IMusicLibraryProvider) -> T,
    ): PluginHostResult<T> {
        val plugin = catalog.findById(pluginId)
            ?: return PluginHostResult.Failure(PluginHostError.Disabled(pluginId))
        return bindingManager.execute(
            plugin = plugin,
            operationName = operation,
            timeoutMs = LIBRARY_TIMEOUT_MS,
        ) { session ->
            val library = session.libraryProvider
                ?: return@execute PluginHostResult.Failure(
                    PluginHostError.CapabilityDenied(pluginId, PluginContract.Capability.CAP_LIBRARY),
                )
            PluginHostResult.Success(call(library))
        }
    }

    /** Fetches declarative [SettingItem] schema from [pluginId] using the 1,500 ms budget. */
    suspend fun getSettingsSchema(pluginId: String): PluginHostResult<List<SettingItem>> {
        val plugin = catalog.findById(pluginId)
            ?: return PluginHostResult.Failure(PluginHostError.Disabled(pluginId))
        return bindingManager.execute(
            plugin = plugin,
            operationName = "getSettingsSchema",
            timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
        ) { session ->
            val settings = session.settingsProvider
                ?: return@execute PluginHostResult.Failure(
                    PluginHostError.CapabilityDenied(
                        pluginId,
                        PluginContract.Capability.CAP_SETTINGS_SCHEMA,
                    ),
                )
            PluginHostResult.Success(settings.settingsSchema.orEmpty())
        }
    }

    /** Updates a boolean declarative setting on [pluginId] using the 1,500 ms budget. */
    suspend fun updateSettingBool(
        pluginId: String,
        key: String,
        value: Boolean,
    ): PluginHostResult<PluginError> = executeSettingsUpdate(pluginId, "updateSettingBool") {
        it.updateSettingBool(key, value)
    }

    /** Updates a string declarative setting on [pluginId] using the 1,500 ms budget. */
    suspend fun updateSettingString(
        pluginId: String,
        key: String,
        value: String?,
    ): PluginHostResult<PluginError> = executeSettingsUpdate(pluginId, "updateSettingString") {
        it.updateSettingString(key, value)
    }

    /** Updates an integer declarative setting on [pluginId] using the 1,500 ms budget. */
    suspend fun updateSettingInt(
        pluginId: String,
        key: String,
        value: Int,
    ): PluginHostResult<PluginError> = executeSettingsUpdate(pluginId, "updateSettingInt") {
        it.updateSettingInt(key, value)
    }

    /** Invokes a declarative action row on [pluginId] using the 1,500 ms budget. */
    suspend fun invokeSettingAction(
        pluginId: String,
        key: String,
    ): PluginHostResult<PluginError> = executeSettingsUpdate(pluginId, "invokeSettingAction") {
        it.invokeSettingAction(key)
    }

    private suspend fun executeSettingsUpdate(
        pluginId: String,
        opName: String,
        call: (com.music.spotui.plugin.api.v1.IPluginSettingsProvider) -> PluginError?,
    ): PluginHostResult<PluginError> {
        val plugin = catalog.findById(pluginId)
            ?: return PluginHostResult.Failure(PluginHostError.Disabled(pluginId))
        return bindingManager.execute(
            plugin = plugin,
            operationName = opName,
            timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
        ) { session ->
            val settings = session.settingsProvider
                ?: return@execute PluginHostResult.Failure(
                    PluginHostError.CapabilityDenied(
                        pluginId,
                        PluginContract.Capability.CAP_SETTINGS_SCHEMA,
                    ),
                )
            val err = call(settings) ?: PluginError.ok()
            if (err.isSuccess) {
                PluginHostResult.Success(err)
            } else {
                PluginHostResult.Failure(PluginHostError.PluginReported(pluginId, err))
            }
        }
    }

    /**
     * Re-resolves a stream after an expired or rejected URL, preserving source and user pin policy.
     */
    suspend fun refreshPlayback(track: TrackDescriptor, providerId: String): PluginHostResult<ResolvedPlayback> {
        val candidate = registry.findCandidate(providerId)
            ?: return PluginHostResult.Failure(PluginHostError.InvalidStreamResult(providerId, "Provider unavailable"))
        if (candidate is ProviderCandidate.External &&
            candidate.approvedCapabilities and PluginContract.Capability.CAP_MEDIA_STREAM == 0
        ) return PluginHostResult.Failure(PluginHostError.CapabilityDenied(providerId, PluginContract.Capability.CAP_MEDIA_STREAM))

        val refreshed = deviceConditionsProvider.current().applyHintsTo(completeIdentity(track)).let {
            it.copy(extras = Bundle(it.extras).apply {
                putBoolean(PluginContract.ExtraKeys.FORCE_STREAM_REFRESH, true)
            })
        }
        return resolveWithCandidate(candidate, refreshed, timeoutConfig.matchTappedTimeoutMs, true)
    }

    private suspend fun completeIdentity(track: TrackDescriptor): TrackDescriptor {
        if (!track.isrc.isNullOrBlank() && track.durationMs > 0) return track
        val resolver = metadataResolver ?: return track
        val resolved = withContext(ioDispatcher) { resolver(track) } ?: return track
        return track.copy(
            isrc = track.isrc?.takeIf { it.isNotBlank() } ?: resolved.isrc,
            durationMs = track.durationMs.takeIf { it > 0 } ?: resolved.durationMs.coerceAtLeast(0),
        )
    }

    /**
     * Closes the descriptors of a playback result that arrives after another provider already
     * served the request, so a late extension stream does not hold its pipe or file open.
     * Also records or clears the per-track miss cooldown once the late external lookup finishes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun discardWhenDone(
        pending: Deferred<PluginHostResult<ResolvedPlayback>>,
        pluginId: String? = null,
        track: TrackDescriptor? = null,
        tier: String? = null,
        interactiveTap: Boolean = true,
    ) {
        pending.invokeOnCompletion { error ->
            if (error != null) return@invokeOnCompletion
            val completed = runCatching { pending.getCompleted() }.getOrNull() ?: return@invokeOnCompletion
            if (pluginId != null && track != null && tier != null) {
                noteExtensionOutcome(pluginId, track, tier, completed, interactiveTap)
            }
            val late = completed as? PluginHostResult.Success ?: return@invokeOnCompletion
            runCatching { late.value.streamResult?.streamFd?.close() }
            runCatching { late.value.streamResult?.introPrefixFd?.close() }
        }
    }

    /** Result of [raceForInstantStart]: the answer to use and, when the other side failed first, that failure. */
    private class InstantRace(
        val winner: ProviderCandidate,
        val result: PluginHostResult<ResolvedPlayback>,
        val loserFailure: Pair<ProviderCandidate, PluginHostResult.Failure>?,
    )

    /**
     * Asks [primary] and, when it has not answered within [graceMs], also [alternate]. Returns the
     * first playable answer, preferring [primary] when both finish together. The slower lookup is
     * left to finish in the background; a late stream it opens is closed. When the first answer
     * is a failure, the other lookup is awaited and that failure is returned as [InstantRace.loserFailure].
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun raceForInstantStart(
        primary: ProviderCandidate,
        alternate: ProviderCandidate,
        graceMs: Long,
        track: TrackDescriptor,
        tier: String,
        interactiveTap: Boolean,
        resolve: suspend (ProviderCandidate) -> PluginHostResult<ResolvedPlayback>,
    ): InstantRace {
        fun externalId(candidate: ProviderCandidate) = (candidate as? ProviderCandidate.External)?.id
        val callerContext = currentCoroutineContext().minusKey(Job)
        val scope = CoroutineScope(callerContext + SupervisorJob())
        val first = scope.async { resolve(primary) }
        val early = try {
            if (graceMs > 0L) withTimeoutOrNull(graceMs) { first.await() } else null
        } catch (cancel: CancellationException) {
            discardWhenDone(first, externalId(primary), track, tier, interactiveTap)
            throw cancel
        }
        if (early != null) return InstantRace(primary, early, null)
        if (first.isCompleted) return InstantRace(primary, first.getCompleted(), null)
        val second = scope.async { resolve(alternate) }
        try {
            val (doneCandidate, doneResult) = select<Pair<ProviderCandidate, PluginHostResult<ResolvedPlayback>>> {
                first.onAwait { primary to it }
                second.onAwait { alternate to it }
            }
            val primaryDone = doneCandidate === primary
            val other = if (primaryDone) second else first
            val otherCandidate = if (primaryDone) alternate else primary
            if (doneResult is PluginHostResult.Success) {
                discardWhenDone(other, externalId(otherCandidate), track, tier, interactiveTap)
                return InstantRace(doneCandidate, doneResult, null)
            }
            val otherResult = other.await()
            return InstantRace(otherCandidate, otherResult, doneCandidate to (doneResult as PluginHostResult.Failure))
        } catch (cancel: CancellationException) {
            discardWhenDone(first, externalId(primary), track, tier, interactiveTap)
            discardWhenDone(second, externalId(alternate), track, tier, interactiveTap)
            throw cancel
        }
    }

    /** Remaining interactive cooldown for [pluginId] after its process ended, or 0. */
    private fun deathCooldownRemainingMs(pluginId: String): Long {
        val until = extensionDeathUntilMs[pluginId] ?: return 0L
        val remaining = until - monotonicMs()
        if (remaining <= 0L) extensionDeathUntilMs.remove(pluginId, until)
        return remaining.coerceAtLeast(0L)
    }

    /** Remaining interactive miss cooldown for ([pluginId], [track], [tier]), or 0. */
    private fun trackMissCooldownRemainingMs(pluginId: String, track: TrackDescriptor, tier: String): Long {
        val key = trackMissKey(pluginId, track, tier)
        val until = trackMissUntilMs[key] ?: return 0L
        val remaining = until - System.currentTimeMillis()
        if (remaining <= 0L) trackMissUntilMs.remove(key, until)
        return remaining.coerceAtLeast(0L)
    }

    private fun noteTrackMiss(pluginId: String, track: TrackDescriptor, tier: String, durationMs: Long) {
        if (durationMs <= 0L) return
        val now = System.currentTimeMillis()
        if (trackMissUntilMs.size >= MAX_TRACK_MISS_ENTRIES) {
            val it = trackMissUntilMs.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value <= now) it.remove()
            }
            if (trackMissUntilMs.size >= MAX_TRACK_MISS_ENTRIES) {
                trackMissUntilMs.clear()
            }
        }
        val key = trackMissKey(pluginId, track, tier)
        val candidateUntil = now + durationMs
        val prev = trackMissUntilMs[key]
        val merged = trackMissUntilMs.merge(key, candidateUntil) { existing, updated -> maxOf(existing, updated) }
        if (prev == null || (merged != null && merged > prev)) {
            schedulePersistTrackMisses()
        }
    }

    private fun clearTrackMiss(pluginId: String, track: TrackDescriptor, tier: String) {
        if (trackMissUntilMs.remove(trackMissKey(pluginId, track, tier)) != null) {
            schedulePersistTrackMisses()
        }
    }

    /** Reports a recorded refusal for this track and quality so prefetch can try the next source. */
    /**
     * Milliseconds left in the rate-limit wait that [pluginId] last asked for, or 0. Background
     * schedulers check this before they offer work to the provider.
     */
    fun rateLimitRemainingMs(pluginId: String): Long = registry.rateLimitRemainingMs(pluginId)

    /**
     * True when [pluginId] confirmed it cannot play [track] (the long record) or failed it in the
     * last [DEFAULT_TRACK_MISS_COOLDOWN_MS] for a reason other than a network problem, timeout
     * or rate limit. Background work uses this to move to the next source instead of asking the
     * same provider again.
     */
    fun isKnownUnavailable(pluginId: String, track: TrackDescriptor): Boolean =
        unavailableRemainingMs(pluginId, track, track.preferredQuality) > 0L ||
            trackMissCooldownRemainingMs(pluginId, track, track.preferredQuality) > 0L

    /** Remaining time [pluginId] is skipped for [track] at [tier] after a confirmed refusal, or 0. */
    private fun unavailableRemainingMs(pluginId: String, track: TrackDescriptor, tier: String): Long {
        val key = trackMissKey(pluginId, track, tier)
        val wrongKey = wrongTrackKey(pluginId, track)
        val wrongUntil = wrongTrackUntilMs[wrongKey]
        if (wrongUntil != null) {
            val wrongRemaining = wrongUntil - clockMs()
            if (wrongRemaining > 0L) return wrongRemaining
            wrongTrackUntilMs.remove(wrongKey, wrongUntil)
        }
        val until = unavailableUntilMs[key] ?: return 0L
        val remaining = until - clockMs()
        if (remaining <= 0L) {
            unavailableUntilMs.remove(key, until)
            return 0L
        }
        return remaining
    }

    private fun loadUnavailable() {
        val file = unavailableFile ?: return
        runCatching {
            if (!file.isFile) return
            val now = clockMs()
            for (line in file.readLines(StandardCharsets.UTF_8)) {
                val parts = line.split('\t')
                if (parts.size == 3 && parts[0] == "S") {
                    parts[2].toLongOrNull()?.let { lastSuccessMs[parts[1]] = it }
                    continue
                }
                if (parts.size >= 3 && parts[0] == "W") {
                    val wrongUntil = parts[1].toLongOrNull() ?: continue
                    if (wrongUntil <= now) continue
                    val wrongKey = parts.drop(2).joinToString("\t")
                    if (wrongKey.isNotBlank()) wrongTrackUntilMs[wrongKey] = minOf(wrongUntil, now + WRONG_TRACK_MS)
                    continue
                }
                if (parts.size < 2) continue
                val until = parts[0].toLongOrNull() ?: continue
                if (until <= now) continue
                val storedKey = line.substring(line.indexOf('\t') + 1)
                val key = storedKey.removePrefix("confirmed\t")
                // Older NoteBurner versions reported temporary licensing misses as missing tracks.
                if (storedKey == key && key.startsWith("${ProviderDefaults.NOTEBURNER_ID}|")) continue
                if (key.isNotBlank()) unavailableUntilMs[key] = minOf(until, now + MAX_UNAVAILABLE_MS)
            }
        }
    }

    private fun scheduleSaveUnavailable() {
        val file = unavailableFile ?: return
        if (!unavailablePersistDirty.compareAndSet(false, true)) return
        runCatching {
            missPersistExecutor.execute {
                unavailablePersistDirty.set(false)
                runCatching {
                    val now = clockMs()
                    val sb = StringBuilder()
                    for ((id, at) in lastSuccessMs) sb.append("S\t").append(id).append('\t').append(at).append('\n')
                    for ((key, until) in wrongTrackUntilMs) {
                        if (until > now) sb.append("W\t").append(until).append('\t').append(key).append('\n')
                    }
                    var count = 0
                    for ((key, until) in unavailableUntilMs) {
                        if (until <= now || count >= MAX_UNAVAILABLE_ENTRIES) continue
                        sb.append(until).append('\t')
                        if (key.startsWith("${ProviderDefaults.NOTEBURNER_ID}|")) sb.append("confirmed\t")
                        sb.append(key).append('\n')
                        count++
                    }
                    val parent = file.parentFile
                    if (parent != null && !parent.isDirectory) parent.mkdirs()
                    val tmp = File(parent, file.name + ".tmp")
                    tmp.writeText(sb.toString(), StandardCharsets.UTF_8)
                    if (!tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                        tmp.delete()
                    }
                }
            }
        }
    }

    /**
     * Records that [pluginId] served audio that is not [track]: the host compared the decoded
     * stream with the track's catalog length and they differ. Unpinned playback and background
     * caching skip the provider for this track for [WRONG_TRACK_MS]; a pin still asks it.
     */
    fun reportWrongTrack(pluginId: String, track: TrackDescriptor) {
        wrongTrackUntilMs[wrongTrackKey(pluginId, track)] = clockMs() + WRONG_TRACK_MS
        scheduleSaveUnavailable()
        runCatching {
            android.util.Log.i(TAG, "$pluginId served different audio for ${canonicalTrackKey(track)}; skipping it for this track")
        }
    }

    /** True while [pluginId] is skipped for [track] because it served different audio. */
    fun isWrongTrack(pluginId: String, track: TrackDescriptor): Boolean {
        val until = wrongTrackUntilMs[wrongTrackKey(pluginId, track)] ?: return false
        return until > clockMs()
    }

    /** Key of a wrong-audio verdict; it covers every quality tier of the track. */
    private fun wrongTrackKey(pluginId: String, track: TrackDescriptor): String =
        "$pluginId|${canonicalTrackKey(track)}"

    /** Clears recorded per-track miss cooldowns for [pluginId], or all providers when null. */
    fun clearTrackMissCooldowns(pluginId: String? = null) {
        if (pluginId == null) {
            if (unavailableUntilMs.isNotEmpty() || wrongTrackUntilMs.isNotEmpty()) {
                unavailableUntilMs.clear()
                wrongTrackUntilMs.clear()
                scheduleSaveUnavailable()
            }
        } else {
            val removedMisses = unavailableUntilMs.keys.removeIf { it.startsWith("$pluginId|") }
            val removedWrong = wrongTrackUntilMs.keys.removeIf { it.startsWith("$pluginId|") }
            if (removedMisses || removedWrong) scheduleSaveUnavailable()
        }
        var changed = false
        if (pluginId == null) {
            changed = trackMissUntilMs.isNotEmpty()
            trackMissUntilMs.clear()
        } else {
            val prefix = "$pluginId|"
            val it = trackMissUntilMs.keys.iterator()
            while (it.hasNext()) {
                if (it.next().startsWith(prefix)) {
                    it.remove()
                    changed = true
                }
            }
        }
        if (changed) schedulePersistTrackMisses()
    }

    private fun loadPersistedTrackMisses() {
        val file = missCacheFile ?: return
        runCatching {
            if (!file.isFile) return
            val now = System.currentTimeMillis()
            val maxUntil = now + DEFAULT_TRACK_MISS_COOLDOWN_MS
            for (line in file.readLines(StandardCharsets.UTF_8)) {
                val sep = line.indexOf('\t')
                if (sep <= 0 || sep >= line.lastIndex) continue
                val until = line.substring(0, sep).toLongOrNull() ?: continue
                if (until <= now + 5_000L) continue
                val key = line.substring(sep + 1)
                if (key.isNotBlank()) {
                    trackMissUntilMs[key] = minOf(until, maxUntil)
                }
            }
        }
    }

    private fun schedulePersistTrackMisses() {
        val file = missCacheFile ?: return
        if (!missPersistDirty.compareAndSet(false, true)) return
        runCatching {
            missPersistExecutor.execute {
                missPersistDirty.set(false)
                savePersistedTrackMisses(file)
            }
        }
    }

    private fun savePersistedTrackMisses(file: File) {
        runCatching {
            val now = System.currentTimeMillis()
            val sb = StringBuilder()
            var count = 0
            for ((key, until) in trackMissUntilMs) {
                if (count >= MAX_TRACK_MISS_ENTRIES) break
                if (until > now + 5_000L) {
                    sb.append(until).append('\t').append(key).append('\n')
                    count++
                }
            }
            val parent = file.parentFile
            if (parent != null && !parent.isDirectory) parent.mkdirs()
            val tmp = File(parent, file.name + ".tmp")
            tmp.writeText(sb.toString(), StandardCharsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun trackMissKey(pluginId: String, track: TrackDescriptor, tier: String): String {
        val canonicalTrack = canonicalTrackKey(track)
        return "$pluginId|$canonicalTrack|${tier.lowercase()}"
    }

    private fun canonicalTrackKey(track: TrackDescriptor): String {
        val spotifyId = track.spotifyTrackId?.trim().orEmpty()
        if (spotifyId.isNotEmpty()) return "spotify:track:$spotifyId"
        val raw = track.spotishitTrackId.substringBefore('|')
        return raw.ifBlank { track.spotishitTrackId }
    }

    /** Starts or clears death and per-track miss cooldowns for [pluginId] from a finished playback attempt. */
    private fun noteExtensionOutcome(
        pluginId: String,
        track: TrackDescriptor,
        tier: String,
        outcome: PluginHostResult<ResolvedPlayback>,
        interactiveTap: Boolean = true,
    ) {
        if (outcome is PluginHostResult.Success) {
            if (outcome.value.fromPlaybackCache) return
            extensionDeathUntilMs.remove(pluginId)
            serverFailureStreaks.remove(pluginId)
            backgroundHoldUntilMs.remove(pluginId)
            backgroundHolds.remove(pluginId)
            clearTrackMiss(pluginId, track, tier)
            networkFailureAtMs.remove(trackMissKey(pluginId, track, tier))
            val now = clockMs()
            val previousSuccess = lastSuccessMs.put(pluginId, now)
            val cleared = unavailableUntilMs.remove(trackMissKey(pluginId, track, tier)) != null
            if (cleared || previousSuccess == null || now - previousSuccess > 10 * 60_000L) scheduleSaveUnavailable()
            return
        }
        val error = (outcome as? PluginHostResult.Failure)?.error ?: return
        val unavailableForMs = unavailabilityFor(
            error = error,
            lastSuccessAtMs = lastSuccessMs[pluginId],
            nowMs = clockMs(),
            allowAuthRefusal = interactiveTap,
        )
        if (unavailableForMs > 0L) {
            unavailableUntilMs[trackMissKey(pluginId, track, tier)] = clockMs() + unavailableForMs
            scheduleSaveUnavailable()
            runCatching {
                android.util.Log.i(
                    TAG,
                    "$pluginId cannot play ${canonicalTrackKey(track)}; skipping it for this track for ${unavailableForMs / 3_600_000L} h",
                )
            }
        }
        if (error is PluginHostError.PluginReported && isTrackRefusal(error)) {
            noteTrackMiss(pluginId, track, tier, DEFAULT_TRACK_MISS_COOLDOWN_MS)
            return
        }
        if (error is PluginHostError.PluginReported && isNetworkFailure(error)) {
            noteServerFailure(pluginId)
            val key = trackMissKey(pluginId, track, tier)
            val now = clockMs()
            if (networkFailureAtMs.size >= MAX_TRACK_MISS_ENTRIES) {
                networkFailureAtMs.entries.removeIf { now - it.value > DEFAULT_TRACK_MISS_COOLDOWN_MS }
                if (networkFailureAtMs.size >= MAX_TRACK_MISS_ENTRIES) networkFailureAtMs.clear()
            }
            val previous = networkFailureAtMs.put(key, now)
            if (isRepeatedNetworkFailure(previous, lastSuccessMs[pluginId], now)) {
                noteTrackMiss(pluginId, track, tier, NETWORK_TRACK_MISS_COOLDOWN_MS)
                runCatching {
                    android.util.Log.i(
                        TAG,
                        "$pluginId reported a network failure for ${canonicalTrackKey(track)} again while it serves other tracks; " +
                            "taps skip it for this track for ${NETWORK_TRACK_MISS_COOLDOWN_MS / 60_000L} min",
                    )
                }
            }
            return
        }
        if (error !is PluginHostError.RemoteDead) return
        val cooldownMs = timeoutConfig.extensionDeathCooldownMs
        if (cooldownMs <= 0L) return
        extensionDeathUntilMs[pluginId] = monotonicMs() + cooldownMs
        runCatching {
            android.util.Log.w(
                TAG,
                "Extension $pluginId ended during playback; interactive playback skips it for ${cooldownMs}ms",
            )
        }
    }

    /**
     * Counts a network failure that [pluginId] reported. After [SERVER_FAILURE_STREAK] in a row
     * without a served track, its server is evidently failing, so background requests (cache
     * warming) leave it alone for [SERVER_FAILURE_HOLD_MS], doubling with each further streak up
     * to [MAX_SERVER_FAILURE_HOLD_MS]. Taps still ask it, and a served track ends the hold.
     */
    private fun noteServerFailure(pluginId: String) {
        val streak = serverFailureStreaks.merge(pluginId, 1, Int::plus) ?: 1
        if (streak < SERVER_FAILURE_STREAK) return
        serverFailureStreaks.remove(pluginId)
        val holds = backgroundHolds.merge(pluginId, 1, Int::plus) ?: 1
        val holdMs = (SERVER_FAILURE_HOLD_MS shl (holds - 1).coerceIn(0, 8)).coerceAtMost(MAX_SERVER_FAILURE_HOLD_MS)
        backgroundHoldUntilMs[pluginId] = monotonicMs() + holdMs
        runCatching {
            android.util.Log.i(
                TAG,
                "$pluginId reported $streak network failures in a row; background requests wait ${holdMs / 1000L} s",
            )
        }
    }

    /**
     * Milliseconds left before background requests may ask [pluginId] again after its server
     * failed several requests in a row (see [noteServerFailure]), or 0. Taps are not held back.
     */
    fun backgroundHoldRemainingMs(pluginId: String): Long {
        val until = backgroundHoldUntilMs[pluginId] ?: return 0L
        return (until - monotonicMs()).coerceAtLeast(0L)
    }

    /**
     * Orders the lossless sources of [ordered] for one background request by how soon each may
     * be asked again ([backgroundSpacingMs]), keeping the listener's order among sources that are
     * equally free and leaving every other source in its place. Prefetch and cache warming then
     * go to whichever lossless source is free, so the work is shared among them and no single
     * source receives every request.
     */
    private fun spreadAcrossLosslessSources(ordered: List<ProviderCandidate>): List<ProviderCandidate> {
        val slots = ordered.indices.filter { isExtensionCandidate(ordered[it]) && registry.returnsLossless(ordered[it]) }
        if (slots.size < 2) return ordered
        val now = monotonicMs()
        val byFreeTurn = slots.map { ordered[it] }.withIndex()
            .sortedWith(compareBy<IndexedValue<ProviderCandidate>>({ backgroundWaitMs(it.value.id, now) }, { it.index }))
            .map { it.value }
        val out = ordered.toMutableList()
        slots.forEachIndexed { i, slot -> out[slot] = byFreeTurn[i] }
        return out
    }

    /** How long background work must still wait before it may ask [providerId], at [now]. */
    private fun backgroundWaitMs(providerId: String, now: Long): Long {
        val turn = synchronized(backgroundTurns) { backgroundTurns[providerId] } ?: 0L
        val hold = backgroundHoldUntilMs[providerId] ?: 0L
        return (maxOf(turn, hold) - now).coerceAtLeast(0L)
    }

    /** The spacing of background requests to [providerId] (see [backgroundSpacingMs]). */
    private fun backgroundSpacingFor(providerId: String): Long {
        val spacing = backgroundSpacingMs
        if (spacing <= 0L) return 0L
        return if (registry.reportedRateLimitWithin(providerId, RATE_LIMITED_SPACING_WINDOW_MS)) spacing * 4 else spacing
    }

    /**
     * Waits until background work may ask [providerId] again and takes that turn. Waiting callers
     * reserve nothing, so a caller that is cancelled while it waits does not push the others back.
     */
    private suspend fun awaitBackgroundTurn(providerId: String) {
        val spacing = backgroundSpacingFor(providerId)
        if (spacing <= 0L) return
        while (true) {
            val waitMs = synchronized(backgroundTurns) {
                val now = monotonicMs()
                val next = backgroundTurns[providerId]
                if (next == null || now >= next) {
                    backgroundTurns[providerId] = now + spacing
                    0L
                } else {
                    next - now
                }
            }
            if (waitMs <= 0L) return
            delay(waitMs)
        }
    }

    /** Holds the next background request to [providerId] back by one spacing after a tap asked it. */
    private fun noteForegroundRequest(providerId: String) {
        val spacing = backgroundSpacingFor(providerId)
        if (spacing <= 0L) return
        synchronized(backgroundTurns) {
            val after = monotonicMs() + spacing
            backgroundTurns[providerId] = maxOf(backgroundTurns[providerId] ?: after, after)
        }
    }

    /**
     * True for external plugins and in-process extension providers (such as Orpheon JS extensions)
     * that participate in extension hedging, playback-cache reuse, and lookup budgets ahead of
     * built-in Direct playback.
     */
    private fun isExtensionCandidate(candidate: ProviderCandidate): Boolean =
        candidate is ProviderCandidate.External ||
            (candidate is ProviderCandidate.BuiltIn && candidate.id != ProviderDefaults.DIRECT_ID)

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    /** Checks complete local streams in provider order without asking providers to resolve audio. */
    suspend fun resolveCachedPlayback(
        track: TrackDescriptor,
        pinnedProviderId: String?,
        excludedProviderIds: Set<String>,
        cachedStream: (String, TrackDescriptor) -> StreamResult?,
    ): ResolvedPlayback? {
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.STREAM,
            qualityTier = track.preferredQuality,
            pinnedProviderId = pinnedProviderId,
            excludedProviderIds = excludedProviderIds,
        )
        for (candidate in candidates) {
            if (!isExtensionCandidate(candidate) || (pinnedProviderId == null && isWrongTrack(candidate.id, track))) continue
            val stream = cachedStream(candidate.id, track) ?: continue
            return ResolvedPlayback(
                providerId = candidate.id,
                providerDisplayName = candidate.displayName,
                isBuiltIn = candidate is ProviderCandidate.BuiltIn,
                matchResult = null,
                streamResult = stream,
                streamTier = track.preferredQuality,
                fromPlaybackCache = true,
            )
        }
        return null
    }

    private suspend fun resolveWithCandidate(
        candidate: ProviderCandidate,
        track: TrackDescriptor,
        matchTimeoutMs: Long,
        allowQualityDowngradeRetry: Boolean,
        attempted: MutableSet<Pair<String, String>>? = null,
        isCurrent: () -> Boolean = { true },
        cachedStream: (String, TrackDescriptor) -> StreamResult? = { _, _ -> null },
        claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>? =
            { provider, request -> provider.claimPlayback(request) },
        // A listener waits for this start (a tap or the continuation of a playing stream); its
        // calls may use the threads that speculative calls leave free.
        foreground: Boolean = true,
    ): PluginHostResult<ResolvedPlayback> {
        if (!isCurrent()) throw CancellationException("Playback selection changed")
        if (isExtensionCandidate(candidate)) {
            cachedStream(candidate.id, track)?.let { stream ->
                return PluginHostResult.Success(
                    ResolvedPlayback(
                        providerId = candidate.id,
                        providerDisplayName = candidate.displayName,
                        isBuiltIn = candidate is ProviderCandidate.BuiltIn,
                        matchResult = null,
                        streamResult = stream,
                        streamTier = track.preferredQuality,
                    ),
                )
            }
        }
        if (candidate is ProviderCandidate.External) {
            checkRequiredSignIn(candidate, track)?.let { return it }
            if (!isCurrent()) throw CancellationException("Playback selection changed")
        }
        if (candidate is ProviderCandidate.BuiltIn) {
            when (val claim = claimBuiltIn(candidate.provider, track)) {
                null -> Unit
                is PluginHostResult.Success -> return PluginHostResult.Success(
                    ResolvedPlayback(
                        providerId = candidate.id,
                        providerDisplayName = candidate.displayName,
                        isBuiltIn = true,
                        matchResult = null,
                        streamResult = null,
                        claimed = true,
                    ),
                )
                is PluginHostResult.Failure -> return claim
            }
        }
        val matchResult: MatchResult? = when (candidate) {
            is ProviderCandidate.BuiltIn -> {
                if (ProviderCapability.MATCH in candidate.provider.capabilities) {
                    when (val m = candidate.provider.matchTrack(track)) {
                        is PluginHostResult.Success -> m.value
                        is PluginHostResult.Failure -> return m
                    }
                } else {
                    null
                }
            }
            is ProviderCandidate.External -> {
                if ((candidate.approvedCapabilities and PluginContract.Capability.CAP_MEDIA_MATCH) != 0) {
                    val m = bindingManager.execute(
                        plugin = candidate.plugin,
                        operationName = "matchTrack",
                        timeoutMs = matchTimeoutMs,
                        foreground = foreground,
                    ) { session ->
                        val media = session.mediaSource
                            ?: return@execute PluginHostResult.Failure(
                                PluginHostError.CapabilityDenied(
                                    candidate.id,
                                    PluginContract.Capability.CAP_MEDIA_MATCH,
                                ),
                            )
                        val result = media.matchTrack(track)
                        if (result == null) {
                            PluginHostResult.Failure(
                                PluginHostError.BindingFailed(candidate.id, "matchTrack returned null"),
                            )
                        } else if (!result.matched) {
                            val err = result.error ?: PluginError(
                                code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                                message = "No match found",
                            )
                            PluginHostResult.Failure(PluginHostError.PluginReported(candidate.id, err))
                        } else {
                            PluginHostResult.Success(result)
                        }
                    }
                    when (m) {
                        is PluginHostResult.Success -> m.value
                        is PluginHostResult.Failure -> return m
                    }
                } else {
                    null
                }
            }
        }

        if (!isCurrent()) throw CancellationException("Playback selection changed")
        val streamRes: PluginHostResult<StreamResult> = when (candidate) {
            is ProviderCandidate.BuiltIn -> candidate.provider.resolveStream(track, matchResult)
            is ProviderCandidate.External -> bindingManager.execute(
                plugin = candidate.plugin,
                operationName = "resolveStream",
                timeoutMs = timeoutConfig.resolveStreamTimeoutMs,
                foreground = foreground,
            ) { session ->
                val media = session.mediaSource
                    ?: return@execute PluginHostResult.Failure(
                        PluginHostError.CapabilityDenied(
                            candidate.id,
                            PluginContract.Capability.CAP_MEDIA_STREAM,
                        ),
                    )
                val stream = media.resolveStream(track, matchResult)
                if (stream == null) {
                    PluginHostResult.Failure(
                        PluginHostError.InvalidStreamResult(candidate.id, "resolveStream returned null"),
                    )
                } else if (stream.status != PluginContract.StreamStatus.OK) {
                    runCatching { stream.streamFd?.close() }
                    runCatching { stream.introPrefixFd?.close() }
                    val defaultCode = when (stream.status) {
                        PluginContract.StreamStatus.NOT_FOUND -> PluginContract.ErrorCode.ERROR_NOT_FOUND
                        PluginContract.StreamStatus.AUTH_REQUIRED -> PluginContract.ErrorCode.ERROR_AUTH_REQUIRED
                        else -> PluginContract.ErrorCode.ERROR_UNKNOWN
                    }
                    val err = stream.error ?: PluginError(
                        code = defaultCode,
                        message = "Stream status=${stream.status}",
                    )
                    if (allowQualityDowngradeRetry &&
                        stream.fallbackToLossless &&
                        isDowngradableQuality(track.preferredQuality)
                    ) {
                        PluginHostResult.Failure(
                            PluginHostError.PluginReported(
                                candidate.id,
                                err.copy(code = PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE),
                            ),
                        )
                    } else {
                        PluginHostResult.Failure(PluginHostError.PluginReported(candidate.id, err))
                    }
                } else {
                    if (candidate.plugin.isSandboxedBundle &&
                        stream.transportType == PluginContract.TransportType.URL
                    ) {
                        val decision = SitePolicy.evaluate(stream.streamUrl, candidate.plugin.allowedSites)
                        if (decision is SitePolicy.Decision.Denied) {
                            runCatching { stream.streamFd?.close() }
                            runCatching { stream.introPrefixFd?.close() }
                            runCatching {
                                android.util.Log.w(
                                    "ExtensionNet",
                                    "Refused stream URL from ${candidate.id}: ${decision.reason}",
                                )
                            }
                            return@execute PluginHostResult.Failure(
                                PluginHostError.InvalidStreamResult(
                                    candidate.id,
                                    "Stream URL blocked by site policy: ${decision.reason}",
                                ),
                            )
                        }
                    }
                    PluginHostResult.Success(stream)
                }
            }
        }

        return when (streamRes) {
            is PluginHostResult.Success -> PluginHostResult.Success(
                ResolvedPlayback(
                    providerId = candidate.id,
                    providerDisplayName = candidate.displayName,
                    isBuiltIn = candidate is ProviderCandidate.BuiltIn,
                    matchResult = matchResult,
                    streamResult = streamRes.value,
                    streamTier = track.preferredQuality,
                ),
            )
            is PluginHostResult.Failure -> {
                val reported = streamRes.error as? PluginHostError.PluginReported
                if (allowQualityDowngradeRetry &&
                    reported?.pluginError?.code == PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE &&
                    isDowngradableQuality(track.preferredQuality)
                ) {
                    val downgraded = track.copy(preferredQuality = PluginContract.Quality.LOSSLESS)
                    attempted?.add(candidate.id to PluginContract.Quality.LOSSLESS)
                    resolveWithCandidate(
                        candidate = candidate,
                        track = downgraded,
                        matchTimeoutMs = matchTimeoutMs,
                        allowQualityDowngradeRetry = false,
                        attempted = attempted,
                        isCurrent = isCurrent,
                        cachedStream = cachedStream,
                        claimBuiltIn = claimBuiltIn,
                        foreground = foreground,
                    )
                } else {
                    streamRes
                }
            }
        }
    }

    private suspend fun executeDownloadWithCandidate(
        candidate: ProviderCandidate,
        requestId: String,
        track: TrackDescriptor,
        preferredQuality: String,
        stagingFile: File,
        onProgress: (DownloadProgress) -> Unit,
    ): PluginHostResult<DownloadOutcome> {
        if (candidate is ProviderCandidate.External) {
            checkRequiredSignIn(candidate, track)?.let { return it }
        }
        if (candidate is ProviderCandidate.BuiltIn) {
            when (val claimed = candidate.provider.downloadClaimed(track)) {
                null -> Unit
                is PluginHostResult.Success -> return if (claimed.value) {
                    PluginHostResult.Success(
                        DownloadOutcome(requestId, candidate.id, null, AudioMetadata(), committed = true),
                    )
                } else {
                    PluginHostResult.Failure(
                        PluginHostError.PluginReported(
                            candidate.id,
                            PluginError(
                                code = PluginContract.ErrorCode.ERROR_UNKNOWN,
                                message = "${candidate.displayName} did not commit the download",
                            ),
                        ),
                    )
                }
                is PluginHostResult.Failure -> return claimed
            }
        }
        var hostFd: ParcelFileDescriptor? = null
        // Set once the start request is being sent, so a failure or cancellation after that point
        // also asks the extension to stop the job.
        val startSent = java.util.concurrent.atomic.AtomicBoolean(false)
        // Set when this attempt ends without the download; later callbacks are then ignored.
        val abandoned = java.util.concurrent.atomic.AtomicBoolean(false)
        // The extension writes the file after startDownload has returned and reports progress
        // through callbacks, which are not calls into it. The lease keeps its session (and so the
        // download) from being closed as idle until the download has finished, failed or stopped.
        val downloadLease = (candidate as? ProviderCandidate.External)?.let { bindingManager.holdLease(it.id) }
        try {
            val canDl = when (candidate) {
                is ProviderCandidate.BuiltIn -> candidate.provider.canDownload(track)
                is ProviderCandidate.External -> {
                    val check = bindingManager.execute(
                        plugin = candidate.plugin,
                        operationName = "canDownload",
                        timeoutMs = downloadHandshakeMs,
                    ) { session ->
                        val dl = session.downloadProvider
                            ?: return@execute PluginHostResult.Failure(
                                PluginHostError.CapabilityDenied(
                                    candidate.id,
                                    PluginContract.Capability.CAP_DOWNLOAD,
                                ),
                            )
                        PluginHostResult.Success(dl.canDownload(track))
                    }
                    when (check) {
                        is PluginHostResult.Success -> check.value
                        is PluginHostResult.Failure -> return check
                    }
                }
            }

            if (!canDl) {
                return PluginHostResult.Failure(
                    PluginHostError.PluginReported(
                        candidate.id,
                        PluginError(
                            code = PluginContract.ErrorCode.ERROR_NOT_FOUND,
                            message = "Track cannot be downloaded by ${candidate.id}",
                        ),
                    ),
                )
            }

            hostFd = withContext(ioDispatcher) {
                ParcelFileDescriptor.open(
                    stagingFile,
                    ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_TRUNCATE,
                )
            }

            val completion = CompletableDeferred<PluginHostResult<AudioMetadata>>()
            val lastActivityMs = AtomicLong(System.currentTimeMillis())

            val callback = object : IDownloadCallback.Stub() {
                override fun onProgress(id: String?, bytesWritten: Long, totalBytes: Long) {
                    if (abandoned.get()) return
                    if (id == null || id == requestId) {
                        lastActivityMs.set(System.currentTimeMillis())
                        onProgress(DownloadProgress(requestId, candidate.id, bytesWritten, totalBytes))
                    }
                }

                override fun onCompleted(id: String?, metadata: AudioMetadata?) {
                    if (abandoned.get()) return
                    if (id == null || id == requestId) {
                        completion.complete(PluginHostResult.Success(metadata ?: AudioMetadata()))
                    }
                }

                override fun onFailed(id: String?, error: PluginError?) {
                    if (abandoned.get()) return
                    if (id == null || id == requestId) {
                        val err = error ?: PluginError(
                            code = PluginContract.ErrorCode.ERROR_UNKNOWN,
                            message = "Download failed",
                        )
                        completion.complete(
                            PluginHostResult.Failure(PluginHostError.PluginReported(candidate.id, err)),
                        )
                    }
                }
            }

            val request = DownloadRequest(
                requestId = requestId,
                track = track,
                targetFd = hostFd,
                preferredQuality = preferredQuality,
            )

            val handshake = when (candidate) {
                is ProviderCandidate.BuiltIn -> {
                    startSent.set(true)
                    candidate.provider.startDownload(request, callback)
                }
                is ProviderCandidate.External -> bindingManager.execute(
                    plugin = candidate.plugin,
                    operationName = "startDownload",
                    timeoutMs = downloadHandshakeMs,
                ) { session ->
                    val dl = session.downloadProvider
                        ?: return@execute PluginHostResult.Failure(
                            PluginHostError.CapabilityDenied(
                                candidate.id,
                                PluginContract.Capability.CAP_DOWNLOAD,
                            ),
                        )
                    startSent.set(true)
                    dl.startDownload(request, callback)
                    // The host may have stopped waiting while the extension accepted the request;
                    // the job is then stopped here, on the same session, after it has been
                    // accepted, so a cancellation sent earlier by the host cannot arrive first.
                    if (abandoned.get()) runCatching { dl.cancelDownload(requestId) }
                    PluginHostResult.Success(Unit)
                }
            }

            if (handshake is PluginHostResult.Failure) {
                // A start that was never sent needs no cancellation. One that was sent may have
                // been accepted, so the job is asked to stop by its request id.
                abandoned.set(true)
                if (startSent.get()) withContext(NonCancellable) { cancelRemoteDownloadQuietly(candidate, requestId) }
                return handshake
            }

            val watchdogMs = downloadWatchdogMs.coerceAtLeast(1L)
            while (!completion.isCompleted) {
                val elapsedSinceProgress = System.currentTimeMillis() - lastActivityMs.get()
                val remainingMs = (watchdogMs - elapsedSinceProgress).coerceAtLeast(1L)
                val finished = withTimeoutOrNull(remainingMs) {
                    completion.await()
                }
                if (finished != null) {
                    return when (finished) {
                        is PluginHostResult.Success -> PluginHostResult.Success(
                            DownloadOutcome(requestId, candidate.id, stagingFile, finished.value),
                        )
                        is PluginHostResult.Failure -> finished
                    }
                }
                if (System.currentTimeMillis() - lastActivityMs.get() >= watchdogMs) {
                    cancelRemoteDownload(candidate, requestId)
                    return PluginHostResult.Failure(
                        PluginHostError.Timeout(candidate.id, "downloadWatchdog", watchdogMs),
                    )
                }
            }

            return when (val finalOutcome = completion.await()) {
                is PluginHostResult.Success -> PluginHostResult.Success(
                    DownloadOutcome(requestId, candidate.id, stagingFile, finalOutcome.value),
                )
                is PluginHostResult.Failure -> finalOutcome
            }
        } catch (cancel: CancellationException) {
            // The cancellation is sent outside the cancelled coroutine, which could not make the
            // call itself.
            abandoned.set(true)
            if (startSent.get()) withContext(NonCancellable) { cancelRemoteDownloadQuietly(candidate, requestId) }
            throw cancel
        } finally {
            // Callbacks that arrive after this point belong to an abandoned attempt and are ignored.
            abandoned.set(true)
            try {
                hostFd?.close()
            } catch (_: IOException) {
            }
            downloadLease?.close()
        }
    }

    private suspend fun cancelRemoteDownload(candidate: ProviderCandidate, requestId: String) {
        when (candidate) {
            is ProviderCandidate.BuiltIn -> candidate.provider.cancelDownload(requestId)
            is ProviderCandidate.External -> bindingManager.execute(
                plugin = candidate.plugin,
                operationName = "cancelDownload",
                timeoutMs = timeoutConfig.settingsOperationTimeoutMs,
            ) { session ->
                session.downloadProvider?.cancelDownload(requestId)
                PluginHostResult.Success(Unit)
            }
        }
    }

    private suspend fun cancelRemoteDownloadQuietly(candidate: ProviderCandidate, requestId: String) {
        try {
            withTimeoutOrNull(timeoutConfig.settingsOperationTimeoutMs) {
                cancelRemoteDownload(candidate, requestId)
            }
        } catch (_: Throwable) {
        }
    }

    private fun checkRequiredSignIn(
        candidate: ProviderCandidate.External,
        track: TrackDescriptor,
    ): PluginHostResult.Failure? {
        if (candidate.plugin.signInRequirement != PluginContract.SignIn.REQUIRED) return null
        val status = statusProvider(candidate.id)
        val signedOut = when {
            status != null -> !status.authenticated
            candidate.plugin.isSandboxedBundle -> hasStoredAuthProvider?.invoke(candidate.id) == false
            else -> false
        }
        if (!signedOut) return null
        // A sign-in page that only hosts a verification widget is a browser check, not an account.
        val capture = candidate.plugin.signInCapture?.trim()
        val browserCheck = capture.equals("turnstile", ignoreCase = true) ||
            capture.equals("bridge", ignoreCase = true)
        return PluginHostResult.Failure(
            PluginHostError.PluginReported(
                candidate.id,
                PluginError(
                    code = PluginContract.ErrorCode.ERROR_AUTH_REQUIRED,
                    message = if (browserCheck) {
                        "${candidate.displayName} is waiting for its browser check"
                    } else {
                        "${candidate.displayName} requires sign-in"
                    },
                    userMessage = if (browserCheck) {
                        "${candidate.displayName} needs a quick browser check"
                    } else {
                        "Sign in to ${candidate.displayName} to play this song"
                    },
                ),
            ),
        )
    }

    /**
     * True when [pluginId] served a track within [SESSION_PROOF_WINDOW_MS]. Its account session
     * then evidently works, so a sign-in refusal for one track concerns that track only.
     */
    fun servedRecently(pluginId: String): Boolean {
        val at = lastSuccessMs[pluginId] ?: return false
        return clockMs() - at in 0..SESSION_PROOF_WINDOW_MS
    }

    private suspend fun handleProviderFailureSideEffects(
        candidate: ProviderCandidate,
        error: PluginHostError,
        trackKey: String? = null,
    ) {
        val pluginError = (error as? PluginHostError.PluginReported)?.pluginError ?: return
        when (pluginError.code) {
            PluginContract.ErrorCode.ERROR_RATE_LIMITED -> {
                // The application may move the provider to another account and shorten the
                // host-wide wait; without that, the provider waits as long as it asked.
                val override = runCatching { rateLimitRedirect?.invoke(candidate.id, pluginError.retryAfterMs) }.getOrNull()
                if (override == null) {
                    registry.recordRateLimitCooldown(candidate.id, pluginError.retryAfterMs)
                } else if (override > 0L) {
                    registry.recordRateLimitCooldown(candidate.id, override)
                }
            }
            PluginContract.ErrorCode.ERROR_AUTH_REQUIRED -> {
                val external = candidate as? ProviderCandidate.External
                _events.tryEmit(
                    DispatcherEvent.AuthRequired(
                        pluginId = candidate.id,
                        displayName = candidate.displayName,
                        authActivityAction = external?.plugin?.authActivityAction,
                        error = pluginError,
                    ),
                )
                _events.tryEmit(
                    DispatcherEvent.SignInNeeded(
                        pluginId = candidate.id,
                        displayName = candidate.displayName,
                        trackKey = trackKey,
                    ),
                )
            }
            PluginContract.ErrorCode.ERROR_ACCOUNT_SUSPENDED -> {
                val external = candidate as? ProviderCandidate.External ?: return
                trustStore.setEnabled(external.plugin.packageName, false)
                bindingManager.unbind(external.plugin.pluginId)
                val firstNotification = synchronized(suspendedNotifiedPackages) {
                    suspendedNotifiedPackages.add(external.plugin.packageName)
                }
                if (firstNotification) {
                    _events.tryEmit(
                        DispatcherEvent.AccountSuspended(
                            pluginId = candidate.id,
                            displayName = candidate.displayName,
                            error = pluginError,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun readLyricsContent(result: LyricsResult): String? {
        if (result.content != null) {
            try {
                result.contentFd?.close()
            } catch (_: IOException) {
            }
            return result.content
        }
        val fd = result.contentFd ?: return null
        return withContext(ioDispatcher) {
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < MAX_LYRICS_FD_BYTES) {
                    val read = input.read(buf, 0, minOf(buf.size, MAX_LYRICS_FD_BYTES - total))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toString(StandardCharsets.UTF_8.name())
            }
        }
    }

    private fun isDowngradableQuality(quality: String): Boolean {
        val q = quality.lowercase()
        return q == PluginContract.Quality.ATMOS || q == PluginContract.Quality.HIRES
    }

    companion object {
        /** Time an extension has to accept a download while [patientDownloads] is on. */
        const val PATIENT_DOWNLOAD_HANDSHAKE_MS: Long = 30_000L

        /** Time a download may go without progress while [patientDownloads] is on. */
        const val PATIENT_DOWNLOAD_WATCHDOG_MS: Long = 180_000L


        /** Tiers that fall back to Lossless when no candidate serves them. */
        private val PREMIUM_TIERS: Set<String> = setOf(PluginContract.Quality.ATMOS, PluginContract.Quality.HIRES)
        private val STANDARD_TIERS = setOf(PluginContract.Quality.DATA_SAVER, PluginContract.Quality.HIGH)
        private const val TAG = "PluginDispatcher"

        private const val MAX_LYRICS_FD_BYTES: Int = 4 * 1024 * 1024

        /** Budget for one radio directory call; directories answer over the network. */
        private const val RADIO_TIMEOUT_MS: Long = 12_000L

        /** Home servers can be slow to list a large folder, so library calls get 20 s. */
        private const val LIBRARY_TIMEOUT_MS: Long = 20_000L

        /** True for an HTTPS address with a host and no user information. */
        @JvmStatic
        fun isPlayableRadioUrl(url: String?): Boolean {
            val value = url?.trim().orEmpty()
            if (value.isEmpty()) return false
            val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
            return uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null
        }
        private const val DEFAULT_TRACK_MISS_COOLDOWN_MS: Long = 30 * 60_000L

        /** How long a delivered prefetch hint is not delivered again to the same provider. */
        internal const val PREFETCH_HINT_REPEAT_MS: Long = 30 * 60_000L
        private const val MAX_DELIVERED_HINTS = 512

        /** How long a provider is skipped for a track after repeated network failures for it. */
        internal const val NETWORK_TRACK_MISS_COOLDOWN_MS: Long = 15 * 60_000L

        /** Other accounts a tap may ask after a provider is refused on one account. */
        private const val MAX_ACCOUNT_RETRIES = 3

        /** A rate limit reported within this time makes background requests four times sparser. */
        private const val RATE_LIMITED_SPACING_WINDOW_MS = 60L * 60L * 1000L

        /** Network failures in a row, without a served track, that start a background hold. */
        internal const val SERVER_FAILURE_STREAK = 3

        /** First background hold after [SERVER_FAILURE_STREAK] failures; it doubles with each further streak. */
        internal const val SERVER_FAILURE_HOLD_MS = 30_000L

        /** Longest background hold after repeated network failures. */
        internal const val MAX_SERVER_FAILURE_HOLD_MS = 10L * 60_000L

        /** Longest wait between the lossless sources a tap asks together ([losslessRun]). */
        internal const val LOSSLESS_STAGGER_MS = 1_000L

        /** Longest time a tap of a pinned song waits for a source that receives too many requests. */
        internal const val PINNED_BUSY_WAIT_MS = 12_000L

        /** Waits between the attempts of [PINNED_BUSY_WAIT_MS] when the source names none. */
        internal val PINNED_BUSY_STEPS_MS = longArrayOf(1_500L, 2_500L, 4_000L)
        private const val MAX_TRACK_MISS_ENTRIES: Int = 512

        /** How long an explicit "not found" answer keeps a provider skipped for a track. */
        const val UNAVAILABLE_NOT_FOUND_MS: Long = 3L * 24L * 60L * 60_000L

        /**
         * How long a sign-in refusal for one track keeps a provider skipped for it, when the
         * provider served another track recently (so its session is known to work).
         */
        const val UNAVAILABLE_REFUSED_MS: Long = 24L * 60L * 60_000L

        /** How long a provider stays skipped for a track after it served different audio for it. */
        const val WRONG_TRACK_MS: Long = 7L * 24L * 60L * 60_000L

        /** A success within this window shows that a provider's session works. */
        const val SESSION_PROOF_WINDOW_MS: Long = 6L * 60L * 60_000L

        private const val MAX_UNAVAILABLE_MS: Long = UNAVAILABLE_NOT_FOUND_MS
        private const val MAX_UNAVAILABLE_ENTRIES: Int = 4096

        /**
         * How long to remember that a provider cannot play a track after [error], or 0 when the
         * failure says nothing about the track itself:
         *
         *  - an explicit "not found" answer counts, unless its message reports a rate limit (some
         *    extensions report a rate-limited lookup as "not found");
         *  - a sign-in refusal counts only when the provider served another track within
         *    [SESSION_PROOF_WINDOW_MS], so its session evidently works and the refusal is about
         *    this track;
         *  - network errors, timeouts, rate limits, process deaths, binding failures and any
         *    other error never count.
         */
        /**
         * True when [error] is an answer about the track itself: not found, quality not offered,
         * a sign-in or licence refusal, or an unclassified failure. Rate limits, network errors
         * and timeouts are excluded, because they say nothing about the track.
         */
        /** True when [error] is a network failure that the provider reported for a lookup. */
        internal fun isNetworkFailure(error: PluginHostError.PluginReported): Boolean {
            val reported = error.pluginError
            if (reported.code != PluginContract.ErrorCode.ERROR_NETWORK) return false
            val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
            return "offline" !in text && "timed out" !in text && "timeout" !in text
        }

        /**
         * True when a provider's network failure for a track follows an earlier network failure
         * for the same track within [DEFAULT_TRACK_MISS_COOLDOWN_MS], while the provider served
         * some track within [SESSION_PROOF_WINDOW_MS]. Its connection evidently works, so the
         * repeated failure is specific to the track, and asking again on every tap only delays
         * the sources after it.
         */
        internal fun isRepeatedNetworkFailure(previousFailureAtMs: Long?, lastSuccessAtMs: Long?, nowMs: Long): Boolean {
            if (previousFailureAtMs == null || lastSuccessAtMs == null) return false
            if (nowMs - previousFailureAtMs !in 0..DEFAULT_TRACK_MISS_COOLDOWN_MS) return false
            return nowMs - lastSuccessAtMs in 0..SESSION_PROOF_WINDOW_MS
        }

        /**
         * The reason shown when the source a track is pinned to could not play it: the source's
         * own message when it gave one, otherwise a short sentence for its error code. Only a
         * refusal says that the source does not have the track; a rate limit, a network failure
         * or a timeout says so instead, because the source may well have the track.
         */
        internal fun pinnedFailureMessage(displayName: String, error: PluginHostError): String {
            error.userMessage?.takeIf { it.isNotBlank() }?.let { return it }
            return when ((error as? PluginHostError.PluginReported)?.pluginError?.code) {
                PluginContract.ErrorCode.ERROR_RATE_LIMITED -> "$displayName is receiving too many requests right now"
                PluginContract.ErrorCode.ERROR_NETWORK -> "$displayName could not be reached"
                PluginContract.ErrorCode.ERROR_HOST_REJECTED -> "$displayName returned an address it is not allowed to use"
                else -> when (error) {
                    is PluginHostError.Timeout -> "$displayName did not answer in time"
                    else -> "$displayName doesn't have this track"
                }
            }
        }

        internal fun isTrackRefusal(error: PluginHostError.PluginReported): Boolean {
            val reported = error.pluginError
            val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
            if ("rate limit" in text || "rate-limit" in text || "network" in text || "timed out" in text ||
                "timeout" in text || "429" in text || "too many" in text || "offline" in text
            ) return false
            return when (reported.code) {
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE,
                PluginContract.ErrorCode.ERROR_AUTH_REQUIRED,
                PluginContract.ErrorCode.ERROR_UNKNOWN -> true
                else -> false
            }
        }

        internal fun unavailabilityFor(
            error: PluginHostError,
            lastSuccessAtMs: Long?,
            nowMs: Long,
            allowAuthRefusal: Boolean = true,
        ): Long {
            val reported = (error as? PluginHostError.PluginReported)?.pluginError ?: return 0L
            val text = listOfNotNull(reported.message, reported.userMessage).joinToString(" ").lowercase()
            if ("rate limit" in text || "rate-limit" in text || "network" in text || "timed out" in text ||
                "429" in text || "too many" in text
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
    }
}
