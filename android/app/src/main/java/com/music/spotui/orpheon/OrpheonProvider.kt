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
package com.music.spotui.orpheon

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.data.AtomicFiles
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
import com.music.spotui.plugin.host.media.HostIntroCache
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.stream.PluginRoutes
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * A playback and download provider backed by one installed Orpheon extension.
 *
 * The extension's `audio-source` hook answers with an HTTP address (and optional headers) that
 * Spotishit verifies against the Spotify track's duration and ISRC via [OrpheonTrackVerifier]
 * before streaming. Upcoming and visible tracks are speculatively resolved with `ahead = true`
 * and their verified audio intros are warmed in [HostIntroCache] for instant playback start.
 */
class OrpheonProvider(
    context: Context,
    val pkg: OrpheonPackage,
    private val engine: OrpheonEngine,
    private val introCache: HostIntroCache? = null,
    /**
     * Extra script instances for background lookups. When present, background lookups run on
     * them and the primary [engine] is left to taps, so a tapped song never waits behind, or
     * cancels, a lookup for another song.
     */
    private val lookupEngines: List<OrpheonEngine> = emptyList(),
) : BuiltInProvider {

    private data class CachedStream(
        val result: StreamResult,
        val expiresAtMs: Long,
    )

    private class PrefetchTask(
        private val urgent: Boolean,
        private val seq: Long,
        private val block: () -> Unit,
    ) : Runnable, Comparable<PrefetchTask> {
        override fun run() = block()
        override fun compareTo(other: PrefetchTask): Int {
            val byUrgency = (if (urgent) 0 else 1).compareTo(if (other.urgent) 0 else 1)
            return if (byUrgency != 0) byUrgency else seq.compareTo(other.seq)
        }
    }

    private val appContext = context.applicationContext
    private val downloads = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "orpheon-download-${pkg.manifest.id}").apply { isDaemon = true }
    }
    private val prefetchSeq = AtomicLong(0L)
    private val visibleGeneration = AtomicLong(0L)
    @Volatile
    private var activeVisibleKeys: Set<String> = emptySet()
    private val idleLookups = java.util.concurrent.LinkedBlockingQueue<OrpheonEngine>(lookupEngines)
    /** Lookup engines currently running low-priority work (predictions and library passes). */
    private val lowPriorityHolders = ConcurrentHashMap.newKeySet<OrpheonEngine>()
    /** Urgent background requests waiting for a lookup engine. */
    private val urgentWaiting = AtomicInteger(0)
    private val prefetchWorkers = when {
        lookupEngines.isNotEmpty() -> lookupEngines.size
        com.music.spotui.cache.BackgroundBudget.lowEndDevice(appContext) -> 1
        else -> 2
    }
    // Two prefetch workers overlap Rhino JS lookup for track N+1 with HTTP intro probing for track N;
    // low-RAM / few-core phones run one worker at a time and exit threads when idle.
    private val prefetchExecutor = ThreadPoolExecutor(
        prefetchWorkers,
        prefetchWorkers,
        30L,
        TimeUnit.SECONDS,
        PriorityBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "orpheon-prefetch-${pkg.manifest.id}").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val persistedCacheFile = File(appContext.cacheDir, "orpheon-verified-${pkg.manifest.id}.json")
    private val persistDirty = AtomicBoolean(false)
    private val persistExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "orpheon-cache-save-${pkg.manifest.id}").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val activeInteractive = AtomicInteger(0)
    private val activeDownloads = ConcurrentHashMap<String, okhttp3.Call>()
    private val prefetchInFlight = ConcurrentHashMap.newKeySet<String>()
    private val inFlightInteractive = ConcurrentHashMap<String, CompletableFuture<PluginHostResult<StreamResult>>>()
    private val inFlightPrefetch = ConcurrentHashMap<String, CompletableFuture<PluginHostResult<StreamResult>>>()
    /** Tracks whose last lookup failed for a transient reason (network, timeout, script error). */
    private val recentMisses = ConcurrentHashMap<String, Long>()
    /**
     * Tracks whose background lookup ran out of time. Only background lookups wait before asking
     * again; a tap still asks the extension, because a slow background answer says nothing about
     * whether the extension carries the song.
     */
    private val backgroundTimeouts = ConcurrentHashMap<String, Long>()
    /**
     * Tracks this extension answered for and does not carry, or whose stream did not match the
     * Spotify track. These answers describe the catalog, not the extension's health, so they are
     * remembered for [CATALOG_MISS_TTL_MS] and never count toward the circuit breaker.
     */
    private val catalogMisses = ConcurrentHashMap<String, Long>()
    /**
     * Tracks for which the script found nothing after one of its servers did not answer. The
     * empty answer may only mean that server was slow, so it is remembered for
     * [UNCERTAIN_MISS_TTL_MS] only, kept in memory, and never counts toward the circuit breaker.
     * A song pinned to this extension is always asked again.
     */
    private val uncertainMisses = ConcurrentHashMap<String, Long>()
    private val verifiedCache: MutableMap<String, CachedStream> = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedStream>(MAX_CACHED_STREAMS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedStream>?): Boolean =
                size > MAX_CACHED_STREAMS
        },
    )
    private val downloadClient = OrpheonEngine.sharedHttpClient.newBuilder().followRedirects(true).build()
    @Volatile
    private var statusCheckedAt = 0L
    @Volatile
    private var statusLive = true
    @Volatile
    private var statusDetail: String? = null
    @Volatile
    private var authBlockedUntilMs = 0L
    @Volatile
    private var authBlockedMessage: String? = null
    private val consecutiveMisses = AtomicInteger(0)
    private val circuitTrips = AtomicInteger(0)
    @Volatile
    private var circuitOpenUntilMs = 0L
    private val circuitLock = Any()
    private val recoveryProbeInFlight = AtomicBoolean(false)

    override val providerId: String = "orpheon.${pkg.manifest.id}"

    override val displayName: String = pkg.manifest.name

    override val capabilities: Set<ProviderCapability> = buildSet {
        if (pkg.manifest.hasAction("audio.source")) add(ProviderCapability.STREAM)
        if (pkg.manifest.hasAction("download.source")) add(ProviderCapability.DOWNLOAD)
    }

    /** Extensions are asked before built-in Direct until the user moves them. */
    override val defaultPriority: Int = 120

    init {
        loadPersistedCache()
    }

    /** True when the extension's script could not be loaded. */
    fun loadError(): String? = engine.loadError()

    /** Clears any cached auth-required, circuit-breaker, and miss cooldowns after settings or sign-in changes. */
    fun clearAuthCooldown() {
        authBlockedUntilMs = 0L
        authBlockedMessage = null
        synchronized(circuitLock) {
            consecutiveMisses.set(0)
            circuitTrips.set(0)
            circuitOpenUntilMs = 0L
        }
        recoveryProbeInFlight.set(false)
        recentMisses.clear()
        backgroundTimeouts.clear()
        catalogMisses.clear()
        uncertainMisses.clear()
        schedulePersistCache()
    }

    /** True when this extension recently answered that it does not carry [track]. */
    fun isCatalogMiss(track: TrackDescriptor): Boolean {
        val missedAt = catalogMisses[streamCacheKey(track)] ?: return false
        return System.currentTimeMillis() - missedAt < CATALOG_MISS_TTL_MS
    }

    /** True while the circuit breaker or a sign-in cooldown keeps background lookups paused. */
    fun isPaused(): Boolean {
        val now = System.currentTimeMillis()
        return now < authBlockedUntilMs || now < circuitOpenUntilMs
    }

    /** The cache key the host uses for this extension's stream of [track] (`MEDIA_CACHE_KEY`). */
    fun assetKey(track: TrackDescriptor): String = streamCacheKey(track)

    /** The verified stream cached for [track], when one is still valid. */
    fun cachedStream(track: TrackDescriptor): StreamResult? {
        val cached = verifiedCache[streamCacheKey(track)] ?: return null
        return cached.result.takeIf { System.currentTimeMillis() < cached.expiresAtMs }
    }

    /**
     * Resolves and verifies a stream for [track] at background priority for the host's
     * predictive cache, or returns null when the extension has no verified stream for it. A
     * verified stream that is still valid is returned without calling the extension. The same
     * miss, sign-in and circuit-breaker rules as background prefetch apply, and an interactive
     * request always runs first.
     */
    suspend fun warmStream(track: TrackDescriptor, lowPriority: Boolean = false): StreamResult? = withContext(Dispatchers.IO) {
        if (ProviderCapability.STREAM !in capabilities) return@withContext null
        val key = streamCacheKey(track)
        cachedStream(track)?.let { return@withContext it }
        val now = System.currentTimeMillis()
        if (now < authBlockedUntilMs || now < circuitOpenUntilMs) return@withContext null
        if (isCatalogMiss(track)) return@withContext null
        recentMisses[key]?.let { if (now - it < TRANSIENT_MISS_COOLDOWN_MS) return@withContext null }
        backgroundTimeouts[key]?.let { if (now - it < BACKGROUND_TIMEOUT_RETRY_MS) return@withContext null }
        if (!engine.ensureLoadedBlocking() || !engine.hasHook("audio-source")) return@withContext null
        inFlightInteractive[key]?.let { existing ->
            val joined = runCatching { existing.get(prefetchTimeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
            return@withContext (joined as? PluginHostResult.Success)?.value
        }
        inFlightPrefetch[key]?.let { existing ->
            val joined = runCatching { existing.get(prefetchTimeoutMs + 2_000L, TimeUnit.MILLISECONDS) }.getOrNull()
            return@withContext (joined as? PluginHostResult.Success)?.value
        }
        // When background lookups share the primary engine, they yield to an interactive lookup so
        // background work never delays a tap. Lookup engines run beside it instead.
        if (lookupEngines.isEmpty()) {
            var waited = 0
            while (activeInteractive.get() > 0 && waited < 40) {
                Thread.sleep(150)
                waited++
            }
        }
        val future = CompletableFuture<PluginHostResult<StreamResult>>()
        if (inFlightPrefetch.putIfAbsent(key, future) != null) return@withContext null
        try {
            // The caller (the predictive cache) downloads the intro into the playback cache
            // itself, so only the short verification probe is fetched here.
            var cancelled = false
            val outcome = onLookupEngine(prefetchTimeoutMs, lowPriority) { runner ->
                resolveAndVerify(
                    track = ensureIdentity(track),
                    cacheKey = key,
                    ahead = true,
                    timeoutMs = prefetchTimeoutMs,
                    probeBytes = OrpheonTrackVerifier.DEFAULT_PROBE_BYTES,
                    runner = runner,
                ).also { cancelled = runner.wasPrefetchCancelled() }
            } ?: run {
                future.complete(failure(PluginContract.ErrorCode.ERROR_NETWORK, "No lookup slot was free"))
                return@withContext null
            }
            future.complete(outcome)
            when (outcome) {
                is PluginHostResult.Success -> {
                    recordCircuitSuccess()
                    outcome.value
                }
                is PluginHostResult.Failure -> {
                    if (!cancelled) recordFailure(key, outcome, "unpinned lookups", background = true)
                    null
                }
            }
        } catch (error: Throwable) {
            future.complete(failure(PluginContract.ErrorCode.ERROR_NETWORK, error.message ?: "Prefetch failed"))
            null
        } finally {
            inFlightPrefetch.remove(key, future)
        }
    }

    /**
     * Records a failed lookup. A catalog answer (the song is not available or did not match) is
     * remembered per track; a transient failure is remembered briefly and counts toward the
     * circuit breaker, which pauses the extension only while its own service is failing.
     */
    private fun recordFailure(
        key: String,
        result: PluginHostResult.Failure,
        contextLabel: String,
        background: Boolean = false,
    ) {
        val pluginError = (result.error as? PluginHostError.PluginReported)?.pluginError
        val code = pluginError?.code
        val now = System.currentTimeMillis()
        if (pluginError?.message == uncertainMissMessage()) {
            uncertainMisses[key] = now
            return
        }
        when (code) {
            PluginContract.ErrorCode.ERROR_NOT_FOUND -> {
                catalogMisses[key] = now
                schedulePersistCache()
            }
            PluginContract.ErrorCode.ERROR_NETWORK, PluginContract.ErrorCode.ERROR_UNKNOWN -> {
                // A background lookup that ran out of time says more about the device and the
                // distance to the extension's servers than about the extension or the song. It
                // only delays the next background lookup for that song: a tap still asks, and the
                // extension is not paused.
                if (background && pluginError?.message == timeoutMessage()) {
                    backgroundTimeouts[key] = now
                    return
                }
                recentMisses[key] = now
                schedulePersistCache()
                recordCircuitMiss(now, contextLabel)
            }
            else -> Unit
        }
    }

    private fun recordCircuitSuccess() {
        val hadCircuitState = synchronized(circuitLock) {
            val changed = consecutiveMisses.get() > 0 || circuitTrips.get() > 0 || circuitOpenUntilMs > 0L
            consecutiveMisses.set(0)
            circuitTrips.set(0)
            circuitOpenUntilMs = 0L
            changed
        }
        if (hadCircuitState) schedulePersistCache()
    }

    /**
     * Lets the next request reach the extension's servers although they failed a moment ago,
     * because the song that waits for them is tried again. Another failure pauses it as before.
     */
    fun retryNow() {
        recentMisses.clear()
        uncertainMisses.clear()
        synchronized(circuitLock) { circuitOpenUntilMs = 0L }
    }

    private fun recordCircuitMiss(nowMs: Long, contextLabel: String) {
        val trippedCooldownMs = synchronized(circuitLock) {
            val misses = consecutiveMisses.incrementAndGet()
            if (misses >= CIRCUIT_BREAKER_THRESHOLD && nowMs >= circuitOpenUntilMs) {
                val trip = circuitTrips.incrementAndGet()
                val cooldownMs = circuitCooldownForTrip(trip)
                circuitOpenUntilMs = nowMs + cooldownMs
                cooldownMs
            } else {
                0L
            }
        }
        if (trippedCooldownMs > 0L) {
            schedulePersistCache()
            Log.i(
                TAG,
                "${pkg.manifest.id}: pausing $contextLabel for ${trippedCooldownMs / 1000}s after ${consecutiveMisses.get()} consecutive misses (backoff #${circuitTrips.get()})",
            )
        }
    }

    override fun hasCachedStream(track: TrackDescriptor): Boolean {
        val cached = verifiedCache[streamCacheKey(track)] ?: return false
        return System.currentTimeMillis() < cached.expiresAtMs
    }

    override suspend fun resolveStream(
        track: TrackDescriptor,
        previousMatch: MatchResult?,
    ): PluginHostResult<StreamResult> = withContext(Dispatchers.IO) {
        engine.ensureLoadedBlocking()
        if (!engine.hasHook("audio-source")) {
            return@withContext failure(
                PluginContract.ErrorCode.ERROR_UNSUPPORTED,
                missingHookMessage("audio-source"),
            )
        }
        val cacheKey = streamCacheKey(track)
        val now = System.currentTimeMillis()
        verifiedCache[cacheKey]?.takeIf { now < it.expiresAtMs }?.let { cached ->
            Log.i(
                TAG,
                "${pkg.manifest.id}: cache hit for '${track.title}' (${cached.result.audio?.qualityLabel ?: cached.result.audio?.codec ?: "unknown"})",
            )
            return@withContext PluginHostResult.Success(cached.result)
        }
        // If this extension recently reported auth-required and the song is not pinned, fail fast
        // instead of burning network/JS time on every track until the user completes sign-in.
        if (!track.pinned && now < authBlockedUntilMs) {
            return@withContext failure(
                PluginContract.ErrorCode.ERROR_AUTH_REQUIRED,
                authBlockedMessage ?: "Sign in to $displayName in its settings",
            )
        }
        // If this extension already checked this track recently (during prefetch or an earlier
        // play) and had no stream for it, skip immediately on unpinned playback so lower-priority
        // cached providers can start instantaneously instead of repeating dead lookups.
        if (!track.pinned) {
            val catalogMissAt = catalogMisses[cacheKey]
            if (catalogMissAt != null && now - catalogMissAt < CATALOG_MISS_TTL_MS) {
                return@withContext failure(
                    PluginContract.ErrorCode.ERROR_NOT_FOUND,
                    "$displayName has no stream for this song",
                )
            }
            val missedAt = recentMisses[cacheKey]
            if (missedAt != null && now - missedAt < TRANSIENT_MISS_COOLDOWN_MS) {
                return@withContext failure(
                    PluginContract.ErrorCode.ERROR_NETWORK,
                    "$displayName could not be reached for this song a moment ago",
                )
            }
            val uncertainAt = uncertainMisses[cacheKey]
            if (uncertainAt != null && now - uncertainAt < UNCERTAIN_MISS_TTL_MS) {
                return@withContext failure(
                    PluginContract.ErrorCode.ERROR_NETWORK,
                    "$displayName could not reach one of its servers for this song a moment ago",
                )
            }
            // While the circuit breaker is open after repeated network or script failures, an
            // unpinned tap goes straight to the next provider. Once the cooldown ends the next
            // tap is allowed through as a trial, and one success closes the breaker again.
            if (shouldSkipInteractiveForCircuit(
                    pinned = track.pinned,
                    nowMs = now,
                    circuitOpenUntilMs = circuitOpenUntilMs,
                    consecutiveMisses = consecutiveMisses.get(),
                )
            ) {
                // Its servers failed for other songs, which says nothing about this one.
                return@withContext failure(
                    PluginContract.ErrorCode.ERROR_NETWORK,
                    "$displayName could not reach its server",
                )
            }
        }
        // Only reject on a cached status check; never stall an interactive tap waiting 5 s on status().
        if (statusCheckedAt > 0L && now - statusCheckedAt < STATUS_CACHE_MS && !statusLive) {
            return@withContext failure(
                PluginContract.ErrorCode.ERROR_NETWORK,
                statusDetail ?: "$displayName is not available",
            )
        }
        val interactiveTimeoutMs = if (track.pinned) AUDIO_TIMEOUT_MS else INTERACTIVE_UNPINNED_TIMEOUT_MS
        // Join another interactive call for the exact same track, or a prefetch that is already
        // actively executing this track inside Rhino. Never wait on a queued prefetch sitting
        // behind a different track — preempt it and run at interactive priority immediately.
        inFlightInteractive[cacheKey]?.let { existing ->
            val joined = runCatching { existing.get(interactiveTimeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
            if (joined != null) return@withContext joined
        }
        if (engine.isPrefetchRunningKey(cacheKey) || lookupEngines.any { it.isPrefetchRunningKey(cacheKey) }) {
            inFlightPrefetch[cacheKey]?.let { existingPrefetch ->
                val joined = runCatching { existingPrefetch.get(interactiveTimeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
                if (joined != null) return@withContext joined
            }
        }
        val future = CompletableFuture<PluginHostResult<StreamResult>>()
        val previous = inFlightInteractive.putIfAbsent(cacheKey, future)
        if (previous != null) {
            val joined = runCatching { previous.get(interactiveTimeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
            if (joined != null) return@withContext joined
        }
        activeInteractive.incrementAndGet()
        try {
            val startedAt = System.currentTimeMillis()
            val enriched = ensureIdentity(track)
            var result = resolveAndVerify(
                track = enriched,
                cacheKey = cacheKey,
                ahead = false,
                timeoutMs = interactiveTimeoutMs,
                probeBytes = OrpheonTrackVerifier.DEFAULT_PROBE_BYTES,
            )
            // The listener chose this extension for the song, so an answer spoiled by a server
            // that did not respond is asked once more while the time limit allows it.
            val leftMs = interactiveTimeoutMs - (System.currentTimeMillis() - startedAt)
            if (track.pinned && isWorthAskingAgain(result) && leftMs >= PINNED_RETRY_MIN_MS) {
                Log.i(TAG, "${pkg.manifest.id}: asking again for pinned '${track.title}' after a server did not answer")
                result = resolveAndVerify(
                    track = enriched,
                    cacheKey = cacheKey,
                    ahead = false,
                    timeoutMs = leftMs,
                    probeBytes = OrpheonTrackVerifier.DEFAULT_PROBE_BYTES,
                )
            }
            if (result is PluginHostResult.Success) {
                recordCircuitSuccess()
                catalogMisses.remove(cacheKey)
                recentMisses.remove(cacheKey)
                uncertainMisses.remove(cacheKey)
            } else if (result is PluginHostResult.Failure) {
                recordFailure(cacheKey, result, "unpinned taps")
            }
            future.complete(result)
            result
        } catch (error: Throwable) {
            val failed = failure(
                PluginContract.ErrorCode.ERROR_NETWORK,
                error.message ?: "$displayName failed to resolve stream",
            )
            future.complete(failed)
            failed
        } finally {
            inFlightInteractive.remove(cacheKey, future)
            activeInteractive.decrementAndGet()
        }
    }

    override suspend fun prefetchHints(tracks: List<TrackDescriptor>, urgent: Boolean) {
        if (ProviderCapability.STREAM !in capabilities) return
        val now = System.currentTimeMillis()
        if (now < authBlockedUntilMs || now < circuitOpenUntilMs) return
        val budget = BackgroundBudget.conditions(appContext)
        // Screen offers are speculative: they wait while the screen is off or the device saves
        // energy or data. Queue offers (urgent) always run.
        if (!urgent && !BackgroundBudget.allows(budget, BackgroundBudget.Work.VISIBLE)) return
        // On a metered network only the verification probe is read; the intro is left to the
        // predictive cache, which sizes it for the network.
        val probeBytes = if (!budget.unmetered) {
            OrpheonTrackVerifier.DEFAULT_PROBE_BYTES
        } else {
            OrpheonTrackVerifier.PREFETCH_PROBE_BYTES
        }
        val recoveryProbeMode = consecutiveMisses.get() >= CIRCUIT_BREAKER_THRESHOLD
        if (recoveryProbeMode && !recoveryProbeInFlight.compareAndSet(false, true)) return
        val candidates = tracks.take(
            if (recoveryProbeMode) 1 else if (urgent) 4 else BackgroundBudget.visibleRows(budget, 12),
        )
        if (candidates.isEmpty()) {
            if (recoveryProbeMode) recoveryProbeInFlight.set(false)
            return
        }
        val batchGen = if (urgent || recoveryProbeMode) {
            -1L
        } else {
            activeVisibleKeys = candidates.mapTo(HashSet(candidates.size)) { streamCacheKey(it) }
            visibleGeneration.incrementAndGet()
        }
        var submittedAny = false
        for (rawTrack in candidates) {
            val key = streamCacheKey(rawTrack)
            val cached = verifiedCache[key]
            // Skip tracks whose cached URL is still well clear of expiry; proactively refresh
            // entries entering the final refresh window so instant hits never lapse.
            if (cached != null && now < cached.expiresAtMs - REFRESH_BEFORE_EXPIRY_MS) continue
            val missedAt = recentMisses[key]
            if (!recoveryProbeMode && missedAt != null && now - missedAt < TRANSIENT_MISS_COOLDOWN_MS) continue
            val timedOutAt = backgroundTimeouts[key]
            if (!recoveryProbeMode && timedOutAt != null && now - timedOutAt < BACKGROUND_TIMEOUT_RETRY_MS) continue
            val catalogMissAt = catalogMisses[key]
            if (catalogMissAt != null && now - catalogMissAt < CATALOG_MISS_TTL_MS) continue
            val uncertainAt = uncertainMisses[key]
            if (!recoveryProbeMode && uncertainAt != null && now - uncertainAt < UNCERTAIN_MISS_TTL_MS) continue
            if (!prefetchInFlight.add(key)) continue
            submittedAny = true
            runCatching {
                prefetchExecutor.execute(
                    PrefetchTask(urgent && !recoveryProbeMode, prefetchSeq.incrementAndGet()) {
                        try {
                            if (!urgent && !recoveryProbeMode && visibleGeneration.get() != batchGen && key !in activeVisibleKeys) return@PrefetchTask
                            // Yield while an interactive playback tap is resolving so prefetch
                            // never contends for the single-threaded Rhino engine. Lookup engines
                            // run beside the tap's engine and do not wait.
                            if (lookupEngines.isEmpty()) {
                                var waited = 0
                                while (activeInteractive.get() > 0 && waited < 20) {
                                    Thread.sleep(150)
                                    waited++
                                }
                            }
                            if (!urgent && !recoveryProbeMode && visibleGeneration.get() != batchGen && key !in activeVisibleKeys) return@PrefetchTask
                            val currentMs = System.currentTimeMillis()
                            if (currentMs < authBlockedUntilMs || currentMs < circuitOpenUntilMs) return@PrefetchTask
                            if (!engine.ensureLoadedBlocking()) return@PrefetchTask
                            if (!engine.hasHook("audio-source")) return@PrefetchTask
                            val existing = verifiedCache[key]
                            if (existing != null && System.currentTimeMillis() < existing.expiresAtMs - REFRESH_BEFORE_EXPIRY_MS) return@PrefetchTask
                            if (inFlightInteractive.containsKey(key)) return@PrefetchTask
                            val future = CompletableFuture<PluginHostResult<StreamResult>>()
                            if (inFlightPrefetch.putIfAbsent(key, future) != null) return@PrefetchTask
                            try {
                                val enriched = ensureIdentity(rawTrack)
                                var cancelled = false
                                val outcome = onLookupEngine(prefetchTimeoutMs) { runner ->
                                    if (!urgent && !recoveryProbeMode && visibleGeneration.get() != batchGen && key !in activeVisibleKeys) {
                                        return@onLookupEngine null
                                    }
                                    resolveAndVerify(
                                        track = enriched,
                                        cacheKey = key,
                                        ahead = true,
                                        timeoutMs = prefetchTimeoutMs,
                                        probeBytes = probeBytes,
                                        runner = runner,
                                    ).also { cancelled = runner.wasPrefetchCancelled() }
                                }
                                if (outcome == null) {
                                    future.complete(failure(PluginContract.ErrorCode.ERROR_NETWORK, "Lookup skipped"))
                                    return@PrefetchTask
                                }
                                future.complete(outcome)
                                if (outcome is PluginHostResult.Success) {
                                    recordCircuitSuccess()
                                    Log.i(
                                        TAG,
                                        "${pkg.manifest.id}: prefetched '${enriched.title}' (${outcome.value.audio?.qualityLabel ?: outcome.value.audio?.codec ?: "unknown"})",
                                    )
                                } else if (!cancelled && outcome is PluginHostResult.Failure) {
                                    recordFailure(key, outcome, "unpinned lookups", background = true)
                                }
                            } catch (error: Throwable) {
                                future.complete(
                                    failure(
                                        PluginContract.ErrorCode.ERROR_NETWORK,
                                        error.message ?: "Prefetch failed",
                                    ),
                                )
                            } finally {
                                inFlightPrefetch.remove(key, future)
                            }
                        } finally {
                            prefetchInFlight.remove(key)
                            if (recoveryProbeMode) recoveryProbeInFlight.set(false)
                        }
                    },
                )
            }.onFailure {
                prefetchInFlight.remove(key)
                if (recoveryProbeMode) recoveryProbeInFlight.set(false)
            }
        }
        if (recoveryProbeMode && !submittedAny) {
            recoveryProbeInFlight.set(false)
        }
    }

    private fun timeoutMessage(): String = "$displayName did not answer in time"

    /**
     * Time a background lookup may take. Phones with little memory or few cores run the
     * extension's script and TLS handshakes several times slower, so they get more time.
     */
    private val prefetchTimeoutMs: Long by lazy {
        if (BackgroundBudget.lowEndDevice(appContext)) LOW_END_PREFETCH_TIMEOUT_MS else PREFETCH_TIMEOUT_MS
    }

    /**
     * Asks the script for [track] and checks its answer. When the answer is another recording, the
     * script is asked again within [timeoutMs]: a script with several servers leaves out the one
     * it just answered with when the same song is asked for again as a tap. When that brings no
     * answer in time, the song may still be on another server, so it does not count as missing.
     */
    private fun resolveAndVerify(
        track: TrackDescriptor,
        cacheKey: String,
        ahead: Boolean,
        timeoutMs: Long,
        probeBytes: Int,
        runner: OrpheonEngine = engine,
    ): PluginHostResult<StreamResult> {
        val startedAt = System.currentTimeMillis()
        var result = askAndVerify(track, cacheKey, ahead, timeoutMs, probeBytes, runner)
        repeat(MAX_RECORDING_ASKS - 1) {
            if (!isOtherRecording(result)) return result
            val leftMs = timeoutMs - (System.currentTimeMillis() - startedAt)
            if (leftMs >= RECORDING_RETRY_MIN_MS) {
                result = askAndVerify(track, cacheKey, ahead, leftMs, probeBytes, runner, again = true)
            }
            if (leftMs < RECORDING_RETRY_MIN_MS || reportedError(result)?.code == PluginContract.ErrorCode.ERROR_NETWORK) {
                return failure(PluginContract.ErrorCode.ERROR_NETWORK, uncertainMissMessage())
            }
        }
        return result
    }

    private fun askAndVerify(
        track: TrackDescriptor,
        cacheKey: String,
        ahead: Boolean,
        timeoutMs: Long,
        probeBytes: Int,
        runner: OrpheonEngine,
        again: Boolean = false,
    ): PluginHostResult<StreamResult> {
        val input = OrpheonTracks.map(track, OrpheonTracks.quality(track.preferredQuality), ahead = ahead && !again)
        val calledAt = System.currentTimeMillis()
        val answer = runner.callHook(
            "audio-source",
            input,
            timeoutMs,
            priority = if (ahead) OrpheonEngine.PRIORITY_PREFETCH else OrpheonEngine.PRIORITY_INTERACTIVE,
            trackKey = cacheKey,
        ) ?: return if (runner.lastCallFailure() == OrpheonEngine.CALL_OK) {
            noStream(runner, null)
        } else {
            failure(PluginContract.ErrorCode.ERROR_NETWORK, timeoutMessage())
        }
        val outcome = (answer["outcome"] as? String)?.lowercase()
        when (outcome) {
            "not-found" -> return noStream(runner, answer["detail"] as? String)
            "auth-required" -> {
                val msg = (answer["detail"] as? String) ?: "Sign in to $displayName in its settings"
                authBlockedUntilMs = System.currentTimeMillis() + AUTH_COOLDOWN_MS
                authBlockedMessage = msg
                return failure(PluginContract.ErrorCode.ERROR_AUTH_REQUIRED, msg)
            }
            "rate-limited" -> return failure(
                PluginContract.ErrorCode.ERROR_RATE_LIMITED,
                (answer["detail"] as? String) ?: "$displayName is rate limited",
            )
            "network" -> return failure(
                PluginContract.ErrorCode.ERROR_NETWORK,
                (answer["detail"] as? String) ?: "$displayName could not reach its server",
            )
        }
        notedMismatch(runner, track, input, calledAt)?.let { return otherRecording(track, it) }
        val url = (answer["url"] as? String)?.takeIf { it.isNotBlank() }
        if (url == null) {
            if (answer["manifest"] != null) return dashResult(track, answer)
            return noStream(runner, null)
        }
        if (LocalNetworkAccess.refuses(appContext, runCatching { java.net.URI(url).host }.getOrNull().orEmpty())) {
            return failure(PluginContract.ErrorCode.ERROR_NETWORK, LocalNetworkAccess.REFUSED)
        }
        val headers = headerMap(answer["headers"])
        val reportedAudio = audioMetadata(answer, (answer["codec"] as? String)?.lowercase())
        // A song pinned to this extension takes what it offers; otherwise a lossy answer at a
        // lossless tier leaves the song to a lossless source later in the order. An answer that
        // already states a lossy format is not downloaded for the check below.
        val losslessOnly = !track.pinned && OrpheonTracks.wantsLossless(track.preferredQuality)
        if (losslessOnly && reportedAudio.codec in LOSSY_CODECS) return noLosslessStream(track, reportedAudio)
        val reportedDurationMs = (answer["durationMs"] as? Number)?.toLong() ?: 0L
        val verified = OrpheonTrackVerifier.verify(
            url = url,
            headers = headers,
            track = track,
            reported = reportedAudio,
            reportedDurationMs = reportedDurationMs,
            probeBytes = probeBytes,
        )
        val verifiedResult = when (verified) {
            is OrpheonTrackVerifier.Result.Verified -> verified
            is OrpheonTrackVerifier.Result.Rejected -> {
                if (verified.otherRecording) return otherRecording(track, verified.reason)
                Log.w(TAG, "${pkg.manifest.id}: rejected '${track.title}': ${verified.reason}")
                return if (isTransientRejection(verified.reason)) {
                    failure(
                        PluginContract.ErrorCode.ERROR_NETWORK,
                        "$displayName stream could not be checked (${verified.reason})",
                    )
                } else {
                    failure(
                        PluginContract.ErrorCode.ERROR_NOT_FOUND,
                        "$displayName stream did not match this Spotify track (${verified.reason})",
                    )
                }
            }
        }
        if (losslessOnly && !verifiedResult.audio.lossless) return noLosslessStream(track, verifiedResult.audio)
        if (verifiedResult.prefixBytes.size >= 1024) {
            introCache?.put(cacheKey, verifiedResult.prefixBytes, providerId)
        }
        val expiresInMs = ((answer["expiresInMs"] as? Number)?.toLong() ?: DEFAULT_CACHE_TTL_MS)
            .coerceIn(MIN_VERIFIED_TTL_MS, MAX_VERIFIED_TTL_MS)
        val expiresAt = System.currentTimeMillis() + expiresInMs
        val extras = Bundle().apply {
            putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, cacheKey)
        }
        val streamResult = StreamResult(
            transportType = PluginContract.TransportType.URL,
            streamUrl = url,
            headers = headers.map { (name, value) -> HeaderEntry(name, value) },
            expiresAtEpochMs = expiresAt,
            audio = verifiedResult.audio,
            nowPlayingLabel = displayName,
            extras = extras,
        )
        verifiedCache[cacheKey] = CachedStream(streamResult, expiresAt - 10_000L)
        schedulePersistCache()
        if (!ahead) {
            Log.i(
                TAG,
                "${pkg.manifest.id}: verified '${track.title}' (${verifiedResult.audio.qualityLabel ?: verifiedResult.audio.codec ?: "unknown"}, ${verifiedResult.prefixBytes.size}B intro)",
            )
        }
        return PluginHostResult.Success(streamResult)
    }

    /**
     * Accepts a lossless DASH answer (`{ manifest }`): the manifest must be of the documented form
     * and state the song's length. It is played from its segments, so it gets no intro cache, no
     * single-file cache key and no reuse past the extension's own expiry.
     */
    private fun dashResult(track: TrackDescriptor, answer: Map<String, Any?>): PluginHostResult<StreamResult> {
        val manifest = OrpheonDash.parse(answer["manifest"] as? String) ?: return failure(
            PluginContract.ErrorCode.ERROR_UNSUPPORTED,
            "$displayName offered a DASH manifest that this build cannot read",
        )
        val statedMs = manifest.durationMs.takeIf { it > 0L } ?: (answer["durationMs"] as? Number)?.toLong() ?: 0L
        if (track.durationMs > 0L && statedMs > 0L && kotlin.math.abs(statedMs - track.durationMs) > DASH_DURATION_TOLERANCE_MS) {
            return failure(
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "$displayName stream did not match this Spotify track (length $statedMs ms, expected ${track.durationMs} ms)",
            )
        }
        val reported = audioMetadata(answer, (answer["codec"] as? String)?.lowercase() ?: if (manifest.flac) "flac" else null)
        val audio = reported.copy(
            mimeType = OrpheonDash.MIME_TYPE,
            container = "dash",
            lossless = manifest.flac || reported.lossless,
        )
        if (!track.pinned && OrpheonTracks.wantsLossless(track.preferredQuality) && !audio.lossless) {
            return failure(
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "$displayName has no lossless stream for this song",
            )
        }
        val expiresInMs = ((answer["expiresInMs"] as? Number)?.toLong() ?: DEFAULT_CACHE_TTL_MS)
            .coerceIn(1_000L, MAX_VERIFIED_TTL_MS)
        val streamResult = StreamResult(
            transportType = PluginContract.TransportType.URL,
            streamUrl = manifest.dataUri,
            headers = headerMap(answer["headers"]).map { (name, value) -> HeaderEntry(name, value) },
            expiresAtEpochMs = System.currentTimeMillis() + expiresInMs,
            audio = audio,
            nowPlayingLabel = displayName,
        )
        Log.i(
            TAG,
            "${pkg.manifest.id}: DASH answer for '${track.title}' (${audio.qualityLabel ?: audio.codec ?: "unknown"}, " +
                "${manifest.durationMs} ms, ${manifest.xml.length} chars)",
        )
        return PluginHostResult.Success(streamResult)
    }

    private fun loadPersistedCache() {
        runCatching {
            if (!persistedCacheFile.isFile) return
            val raw = persistedCacheFile.readText()
            if (raw.isBlank()) return
            val root = JSONObject(raw)
            val now = System.currentTimeMillis()
            val entries = root.optJSONArray("entries").takeIf { root.optInt("streamRules", 1) >= STREAM_RULES_VERSION }
            var loaded = 0
            if (entries != null) {
                for (i in 0 until entries.length()) {
                    val obj = entries.optJSONObject(i) ?: continue
                    val key = obj.optString("key")
                    val url = obj.optString("url")
                    val expiresAt = obj.optLong("expiresAtMs", 0L)
                    // One that ends later than any lasts was noted while the device had a wrong date.
                    if (key.isBlank() || url.isBlank() || expiresAt - now !in 15_001L..MAX_VERIFIED_TTL_MS) continue
                    val headersArr = obj.optJSONArray("headers")
                    val headers = buildList {
                        if (headersArr != null) {
                            for (h in 0 until headersArr.length()) {
                                val pair = headersArr.optJSONObject(h) ?: continue
                                val n = pair.optString("n")
                                if (n.isNotBlank()) add(HeaderEntry(n, pair.optString("v")))
                            }
                        }
                    }
                    val audioObj = obj.optJSONObject("audio")
                    val audio = if (audioObj != null) {
                        AudioMetadata(
                            mimeType = audioObj.optString("mimeType").ifBlank { "audio/flac" },
                            container = audioObj.optString("container").ifBlank { null },
                            codec = audioObj.optString("codec").ifBlank { null },
                            bitrateKbps = audioObj.optInt("bitrateKbps", 0),
                            bitDepth = audioObj.optInt("bitDepth", 0),
                            sampleRateHz = audioObj.optInt("sampleRateHz", 0),
                            channels = audioObj.optInt("channels", 2),
                            qualityLabel = audioObj.optString("qualityLabel").ifBlank { null },
                            lossless = audioObj.optBoolean("lossless", false),
                            contentLengthBytes = audioObj.optLong("contentLengthBytes", -1L),
                        )
                    } else {
                        null
                    }
                    val extras = Bundle().apply {
                        putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, key)
                    }
                    val streamResult = StreamResult(
                        transportType = PluginContract.TransportType.URL,
                        streamUrl = url,
                        headers = headers,
                        expiresAtEpochMs = expiresAt + 10_000L,
                        audio = audio,
                        nowPlayingLabel = displayName,
                        extras = extras,
                    )
                    verifiedCache[key] = CachedStream(streamResult, expiresAt)
                    loaded++
                }
            }
            val misses = root.optJSONArray("misses")
            // Catalog misses saved before [MISS_RULES_VERSION] may come from lookups in which a
            // server did not answer, which could not be told apart then, so they are dropped once.
            val currentMissRules = root.optInt("missRules", 1) >= MISS_RULES_VERSION
            var loadedMisses = 0
            if (misses != null) {
                for (i in 0 until misses.length()) {
                    val obj = misses.optJSONObject(i) ?: continue
                    val key = obj.optString("key")
                    val missedAt = obj.optLong("at", 0L)
                    if (key.isBlank() || missedAt <= 0L || missedAt > now) continue
                    if (obj.optString("kind") == MISS_KIND_CATALOG) {
                        if (currentMissRules && now - missedAt < CATALOG_MISS_TTL_MS) {
                            catalogMisses[key] = missedAt
                            loadedMisses++
                        }
                    } else if (now - missedAt < TRANSIENT_MISS_COOLDOWN_MS) {
                        recentMisses[key] = missedAt
                        loadedMisses++
                    }
                }
            }
            val circuitObj = root.optJSONObject("circuit")
            var restoredTripped = false
            if (circuitObj != null) {
                val savedMisses = circuitObj.optInt("misses", 0).coerceAtLeast(0)
                val savedTrips = circuitObj.optInt("trips", 0).coerceAtLeast(0)
                val savedOpenUntil = circuitObj.optLong("openUntilMs", 0L)
                val maxOpenUntil = now + CIRCUIT_BREAKER_STEPS_MS.last()
                // Only a breaker that is still inside its cooldown is restored. An expired one
                // starts closed, so a restart always gives the extension a fresh trial.
                val currentRules = circuitObj.optInt("rules", 1) >= CIRCUIT_RULES_VERSION
                if (currentRules && savedMisses >= CIRCUIT_BREAKER_THRESHOLD && savedOpenUntil > now) {
                    synchronized(circuitLock) {
                        consecutiveMisses.set(savedMisses)
                        circuitTrips.set(savedTrips.coerceAtLeast(1))
                        circuitOpenUntilMs = savedOpenUntil.coerceIn(0L, maxOpenUntil)
                    }
                    restoredTripped = true
                }
            }
            if (loaded > 0 || loadedMisses > 0 || restoredTripped) {
                Log.i(
                    TAG,
                    "${pkg.manifest.id}: restored $loaded verified stream(s), $loadedMisses recent miss(es), circuitTripped=$restoredTripped from disk",
                )
            }
        }
    }

    private fun schedulePersistCache() {
        if (!persistDirty.compareAndSet(false, true)) return
        runCatching {
            persistExecutor.execute {
                persistDirty.set(false)
                savePersistedCache()
            }
        }
    }

    private fun savePersistedCache() {
        runCatching {
            val now = System.currentTimeMillis()
            val snapshot = synchronized(verifiedCache) { verifiedCache.entries.toList() }
            val arr = JSONArray()
            for ((key, cached) in snapshot) {
                if (cached.expiresAtMs <= now + 15_000L) continue
                val url = cached.result.streamUrl?.takeIf { it.isNotBlank() } ?: continue
                val obj = JSONObject()
                obj.put("key", key)
                obj.put("url", url)
                obj.put("expiresAtMs", cached.expiresAtMs)
                if (cached.result.headers.isNotEmpty()) {
                    val hArr = JSONArray()
                    for (entry in cached.result.headers) {
                        hArr.put(JSONObject().put("n", entry.name).put("v", entry.value))
                    }
                    obj.put("headers", hArr)
                }
                cached.result.audio?.let { a ->
                    val aObj = JSONObject()
                    a.mimeType?.let { aObj.put("mimeType", it) }
                    a.container?.let { aObj.put("container", it) }
                    a.codec?.let { aObj.put("codec", it) }
                    aObj.put("bitrateKbps", a.bitrateKbps)
                    aObj.put("bitDepth", a.bitDepth)
                    aObj.put("sampleRateHz", a.sampleRateHz)
                    aObj.put("channels", a.channels)
                    a.qualityLabel?.let { aObj.put("qualityLabel", it) }
                    aObj.put("lossless", a.lossless)
                    aObj.put("contentLengthBytes", a.contentLengthBytes)
                    obj.put("audio", aObj)
                }
                arr.put(obj)
            }
            val missesArr = JSONArray()
            var savedMissCount = 0
            for ((key, missedAt) in recentMisses) {
                if (savedMissCount >= MAX_SAVED_MISSES) break
                if (now - missedAt < TRANSIENT_MISS_COOLDOWN_MS) {
                    missesArr.put(JSONObject().put("key", key).put("at", missedAt))
                    savedMissCount++
                }
            }
            val catalogSnapshot = catalogMisses.entries.map { it.key to it.value }.sortedByDescending { it.second }
            for ((key, missedAt) in catalogSnapshot) {
                if (savedMissCount >= MAX_SAVED_MISSES) break
                if (now - missedAt < CATALOG_MISS_TTL_MS) {
                    missesArr.put(JSONObject().put("key", key).put("at", missedAt).put("kind", MISS_KIND_CATALOG))
                    savedMissCount++
                }
            }
            val root = JSONObject()
                .put("entries", arr)
                .put("streamRules", STREAM_RULES_VERSION)
                .put("misses", missesArr)
                .put("missRules", MISS_RULES_VERSION)
            val savedCircuitMisses: Int
            val savedCircuitTrips: Int
            val savedCircuitOpenUntil: Long
            synchronized(circuitLock) {
                savedCircuitMisses = consecutiveMisses.get()
                savedCircuitTrips = circuitTrips.get()
                savedCircuitOpenUntil = circuitOpenUntilMs
            }
            if (savedCircuitMisses >= CIRCUIT_BREAKER_THRESHOLD) {
                root.put(
                    "circuit",
                    JSONObject()
                        .put("misses", savedCircuitMisses)
                        .put("trips", savedCircuitTrips)
                        .put("openUntilMs", savedCircuitOpenUntil)
                        .put("rules", CIRCUIT_RULES_VERSION),
                )
            }
            AtomicFiles.writeText(persistedCacheFile, root.toString())
        }
    }

    private fun ensureIdentity(track: TrackDescriptor): TrackDescriptor {
        if (!track.isrc.isNullOrBlank() && track.durationMs > 0L) return track
        return runCatching { PluginRoutes.resolveIdentity(track) }.getOrNull() ?: track
    }

    private fun streamCacheKey(track: TrackDescriptor): String {
        val trackId = track.spotifyTrackId?.takeIf { it.isNotBlank() } ?: track.spotishitTrackId
        val quality = OrpheonTracks.quality(track.preferredQuality)
        return "${pkg.manifest.id}|$trackId|$quality"
    }

    override suspend fun canDownload(track: TrackDescriptor): Boolean {
        engine.ensureLoadedBlocking()
        return engine.hasHook("download-source")
    }

    /**
     * Runs [block] on an idle lookup engine, or on the primary engine when this provider has none.
     * Returns null when no lookup engine became free within [waitMs], when background lookups have
     * used their share of the extension's requests for this minute, or when [block] returns null.
     *
     * [lowPriority] work (predictions and library passes) gives way: it does not start while more
     * urgent work waits, and urgent work stops a running low-priority lookup to take its engine.
     */
    private fun <T> onLookupEngine(waitMs: Long, lowPriority: Boolean = false, block: (OrpheonEngine) -> T?): T? {
        if (lookupEngines.isEmpty()) return block(engine)
        val lookup = if (lowPriority) {
            if (urgentWaiting.get() > 0) return null
            idleLookups.poll(waitMs, TimeUnit.MILLISECONDS) ?: return null
        } else {
            urgentWaiting.incrementAndGet()
            try {
                idleLookups.poll() ?: run {
                    lowPriorityHolders.firstOrNull()?.preemptPrefetch()
                    idleLookups.poll(waitMs, TimeUnit.MILLISECONDS)
                }
            } finally {
                urgentWaiting.decrementAndGet()
            }
        } ?: return null
        try {
            if (lowPriority && urgentWaiting.get() > 0) return null
            if (!lookup.lookupBudgetAvailable()) return null
            if (!lookup.ensureLoadedBlocking(LOOKUP_LOAD_TIMEOUT_MS) || !lookup.hasHook("audio-source")) return null
            if (lowPriority) lowPriorityHolders.add(lookup)
            return block(lookup)
        } finally {
            lowPriorityHolders.remove(lookup)
            idleLookups.offer(lookup)
        }
    }

    /**
     * Loads the script and warms its status hook on a background thread before the first play.
     * The background lookup instances are not loaded here: each loads its own copy of the script
     * the first time a background lookup needs it ([onLookupEngine]), so a session without
     * background lookups never holds the second script instance.
     */
    fun warm() {
        if (engine.ensureLoadedBlocking()) {
            runCatching { status() }
        }
    }

    /** Shuts down background prefetch threads and lookup engines when the extension is unregistered. */
    fun shutdown() {
        prefetchExecutor.shutdownNow()
        persistExecutor.shutdownNow()
        for (lookup in lookupEngines) runCatching { lookup.close() }
        verifiedCache.clear()
    }

    override suspend fun startDownload(
        request: DownloadRequest,
        callback: IDownloadCallback,
    ): PluginHostResult<Unit> {
        engine.ensureLoadedBlocking()
        if (!engine.hasHook("download-source")) {
            return failure(
                PluginContract.ErrorCode.ERROR_UNSUPPORTED,
                missingHookMessage("download-source"),
            )
        }
        val enriched = ensureIdentity(request.track)
        val input = OrpheonTracks.map(enriched, OrpheonTracks.quality(request.preferredQuality))
        val calledAt = System.currentTimeMillis()
        val answer = withContext(Dispatchers.IO) {
            engine.callHook(
                "download-source",
                input,
                DOWNLOAD_TIMEOUT_MS,
            )
        } ?: return failure(
            PluginContract.ErrorCode.ERROR_NOT_FOUND,
            "$displayName has no file for this song",
        )
        val file = pickFile(answer) ?: return failure(
            PluginContract.ErrorCode.ERROR_NOT_FOUND,
            "$displayName has no file for this song",
        )
        val url = (file["url"] as? String)?.takeIf { it.isNotBlank() } ?: return failure(
            PluginContract.ErrorCode.ERROR_UNSUPPORTED,
            "$displayName offered a DASH FLAC download, which this build does not join",
        )
        notedMismatch(engine, enriched, input, calledAt)?.let { return otherRecording(enriched, it) }
        val target = request.targetFd ?: return failure(
            PluginContract.ErrorCode.ERROR_UNKNOWN,
            "The host did not open a download target",
        )
        val format = (file["format"] as? String)?.lowercase()
        val metadata = audioMetadata(file, format)
        // A playlist of segments cannot be saved as one file here, so the next source is asked.
        if (com.music.spotui.plugin.host.media.PluginStreamBridge.isHlsStream(url, metadata.mimeType)) {
            return failure(
                PluginContract.ErrorCode.ERROR_UNSUPPORTED,
                "$displayName offered an HLS stream, which this build does not save as a file",
            )
        }
        val headers = headerMap(file["headers"])
        val verified = withContext(Dispatchers.IO) {
            OrpheonTrackVerifier.verify(url, headers, enriched, metadata)
        }
        val verifiedMeta = when (verified) {
            is OrpheonTrackVerifier.Result.Verified -> verified.audio
            is OrpheonTrackVerifier.Result.Rejected -> return failure(
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "$displayName file did not match this Spotify track (${verified.reason})",
            )
        }
        if (OrpheonTracks.wantsLossless(request.preferredQuality) && !verifiedMeta.lossless) {
            return failure(
                PluginContract.ErrorCode.ERROR_NOT_FOUND,
                "$displayName has no lossless file for this song",
            )
        }
        downloads.execute {
            transfer(request.requestId, url, headers, target, verifiedMeta, callback)
        }
        return PluginHostResult.Success(Unit)
    }

    override suspend fun cancelDownload(requestId: String) {
        activeDownloads.remove(requestId)?.cancel()
    }

    /** Streams [url] into the host's target descriptor and reports progress to [callback]. */
    private fun transfer(
        requestId: String,
        url: String,
        headers: Map<String, String>,
        target: android.os.ParcelFileDescriptor,
        metadata: AudioMetadata,
        callback: IDownloadCallback,
    ) {
        try {
            val builder = Request.Builder().url(url).header("User-Agent", "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME}")
            for ((name, value) in headers) runCatching { builder.header(name, value) }
            val call = downloadClient.newCall(builder.build())
            activeDownloads[requestId] = call
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    callback.onFailed(
                        requestId,
                        PluginError(
                            code = PluginContract.ErrorCode.ERROR_NETWORK,
                            message = "HTTP ${response.code}",
                            userMessage = "$displayName could not download this song (HTTP ${response.code})",
                        ),
                    )
                    return
                }
                val body = response.body
                val total = body?.contentLength() ?: -1L
                var written = 0L
                var lastReport = 0L
                FileOutputStream(target.fileDescriptor).use { output ->
                    val input = body?.byteStream()
                    if (input != null) {
                        input.use {
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = it.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                written += read
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 250L) {
                                    lastReport = now
                                    runCatching { callback.onProgress(requestId, written, total) }
                                }
                            }
                        }
                    }
                    output.flush()
                }
                runCatching { callback.onProgress(requestId, written, total) }
                runCatching { callback.onCompleted(requestId, metadata) }
                Log.i(TAG, "${pkg.manifest.id}: downloaded '$url' ($written bytes)")
            }
        } catch (error: Throwable) {
            Log.w(TAG, "${pkg.manifest.id}: download failed: ${error.message}")
            runCatching {
                callback.onFailed(
                    requestId,
                    PluginError(
                        code = PluginContract.ErrorCode.ERROR_NETWORK,
                        message = error.message ?: "Download failed",
                        userMessage = "$displayName could not download this song",
                    ),
                )
            }
        } finally {
            activeDownloads.remove(requestId)
        }
    }

    /** Asks the extension's status hook, cached for five minutes as the API describes. */
    private fun status(): Pair<Boolean, String?> {
        if (!engine.hasHook("status")) return true to null
        val now = System.currentTimeMillis()
        if (now - statusCheckedAt < STATUS_CACHE_MS) return statusLive to statusDetail
        val answer = engine.callHook("status", emptyMap(), STATUS_TIMEOUT_MS)
        statusCheckedAt = now
        statusLive = answer?.get("live") as? Boolean ?: true
        statusDetail = answer?.get("detail") as? String
        return statusLive to statusDetail
    }

    /**
     * Explains why [hook] cannot be called: the script did not register it, or the engine never
     * loaded the script, in which case the load error is the useful part.
     */
    private fun missingHookMessage(hook: String): String =
        engine.loadError()?.let { "$displayName could not start: $it" } ?: "$displayName has no $hook hook"

    /**
     * The answer for a script that found no stream. When one of the script's requests went
     * unanswered or met a failing server during the call, the result is reported as a network failure with
     * [uncertainMissMessage], because the song may only have been out of reach; otherwise it is a
     * catalog miss with the script's [detail].
     */
    private fun noStream(runner: OrpheonEngine, detail: String?): PluginHostResult.Failure =
        if (runner.lastCallNetworkFailures() > 0) {
            failure(PluginContract.ErrorCode.ERROR_NETWORK, uncertainMissMessage())
        } else {
            failure(PluginContract.ErrorCode.ERROR_NOT_FOUND, detail ?: "$displayName has no stream for this song")
        }

    /**
     * Why the recording the script noted for its answer to [input] is not [track], or null. A song
     * pinned to this extension is played as the listener chose.
     */
    private fun notedMismatch(runner: OrpheonEngine, track: TrackDescriptor, input: Map<String, Any?>, calledAtMs: Long): String? {
        val uri = input["uri"] as? String ?: return null
        if (track.pinned) return null
        return OrpheonMatchNote.mismatch(track, runner.storedEntry(OrpheonMatchNote.STORAGE_KEY, uri), calledAtMs)
    }

    private fun noLosslessStream(track: TrackDescriptor, answered: AudioMetadata): PluginHostResult.Failure {
        Log.i(
            TAG,
            "${pkg.manifest.id}: '${track.title}' answered with ${answered.codec ?: "a lossy format"} " +
                "for a lossless request; the next source is asked",
        )
        return failure(PluginContract.ErrorCode.ERROR_NOT_FOUND, "$displayName has no lossless stream for this song")
    }

    private fun otherRecording(track: TrackDescriptor, reason: String): PluginHostResult.Failure {
        Log.w(TAG, "${pkg.manifest.id}: not used for '${track.title}', $reason")
        return failure(PluginContract.ErrorCode.ERROR_NOT_FOUND, "${otherRecordingMessage()} ($reason)")
    }

    private fun otherRecordingMessage(): String = "$displayName has another recording of this song"

    /** True when [result] failed because the script answered with another recording. */
    private fun isOtherRecording(result: PluginHostResult<StreamResult>): Boolean =
        reportedError(result)?.message.orEmpty().startsWith(otherRecordingMessage())

    private fun reportedError(result: PluginHostResult<StreamResult>): PluginError? =
        ((result as? PluginHostResult.Failure)?.error as? PluginHostError.PluginReported)?.pluginError

    private fun uncertainMissMessage(): String = "$displayName could not reach one of its servers for this song"

    /** True when [result] failed only because a server did not answer, so a second try may succeed. */
    private fun isWorthAskingAgain(result: PluginHostResult<StreamResult>): Boolean {
        val message = reportedError(result)?.message ?: return false
        return message == uncertainMissMessage() || message.startsWith("$displayName stream could not be checked")
    }

    private fun failure(code: Int, message: String): PluginHostResult.Failure =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = code, message = message, userMessage = message),
            ),
        )

    private fun headerMap(value: Any?): Map<String, String> {
        val map = value as? Map<*, *> ?: return emptyMap()
        return map.entries.mapNotNull { entry ->
            val name = entry.key?.toString()?.trim().orEmpty()
            val headerValue = entry.value?.toString().orEmpty()
            if (name.isBlank() || name.lowercase() in FORBIDDEN_HEADERS) return@mapNotNull null
            if (name.any { it <= ' ' || it == '\u007f' } || headerValue.any { it == '\r' || it == '\n' }) return@mapNotNull null
            name to headerValue
        }.take(20).toMap()
    }

    private fun pickFile(answer: Map<String, Any?>): Map<String, Any?>? {
        val files = when (val value = answer["files"]) {
            is List<*> -> value
            else -> listOf(answer)
        }
        return files.filterIsInstance<Map<*, *>>().map { entry ->
            entry.entries.associate { it.key.toString() to it.value }
        }.firstOrNull { !(it["url"] as? String).isNullOrBlank() }
    }

    private fun audioMetadata(source: Map<String, Any?>, format: String?): AudioMetadata {
        val codec = (source["codec"] as? String)?.lowercase() ?: format
        val mimeType = (source["mimeType"] as? String)?.takeIf { it.isNotBlank() }
            ?: when (codec) {
                "flac" -> "audio/flac"
                "m4a", "aac", "alac" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                else -> "audio/mpeg"
            }
        val bitDepth = (source["bitDepth"] as? Number)?.toInt() ?: 0
        return AudioMetadata(
            mimeType = mimeType,
            container = format ?: codec,
            codec = codec,
            bitDepth = bitDepth,
            sampleRateHz = (source["sampleRate"] as? Number)?.toInt() ?: 0,
            qualityLabel = (source["source"] as? String)?.takeIf { it.isNotBlank() },
            lossless = codec == "flac" || codec == "alac",
        )
    }

    internal companion object {
        const val TAG = "Orpheon"
        const val AUDIO_TIMEOUT_MS = 12_000L
        /** Codec names of lossy audio. "m4a" is not one: such a file may also hold lossless audio. */
        private val LOSSY_CODECS = setOf("aac", "mp3", "opus", "vorbis")
        /** Largest difference between a DASH manifest's stated length and the catalog's. */
        const val DASH_DURATION_TOLERANCE_MS = 5_000L
        /**
         * Time a tap waits for the extension. Script extensions written for other hosts budget
         * about 13 s per lookup; most answer within 4 s, and 8 s lets their slower multi-request
         * matches finish instead of being stopped just before they answer.
         */
        const val INTERACTIVE_UNPINNED_TIMEOUT_MS = 8_000L
        /** Time a lookup engine may take to load the extension's script. */
        const val LOOKUP_LOAD_TIMEOUT_MS = 8_000L
        /**
         * Time a background lookup may take. The same extensions budget 9.5 s for a background
         * ("ahead") lookup, so a shorter limit stopped most of them before they answered.
         */
        const val PREFETCH_TIMEOUT_MS = 11_000L
        /** How long a song whose background lookup ran out of time waits before the next one. */
        const val BACKGROUND_TIMEOUT_RETRY_MS = 2 * 60_000L
        const val LOW_END_PREFETCH_TIMEOUT_MS = 14_000L

        /**
         * Version of the rules that trip the circuit breaker. A breaker saved under older rules
         * (which also counted background timeouts) is not restored.
         */
        const val CIRCUIT_RULES_VERSION = 2
        const val DOWNLOAD_TIMEOUT_MS = 30_000L
        const val STATUS_TIMEOUT_MS = 5_000L
        const val STATUS_CACHE_MS = 5 * 60_000L
        const val MIN_VERIFIED_TTL_MS = 20 * 60_000L
        const val DEFAULT_CACHE_TTL_MS = 25 * 60_000L
        const val MAX_VERIFIED_TTL_MS = 60 * 60_000L
        const val REFRESH_BEFORE_EXPIRY_MS = 5 * 60_000L
        const val AUTH_COOLDOWN_MS = 5 * 60_000L
        /** How long a transient lookup failure keeps a song from being asked again. */
        const val TRANSIENT_MISS_COOLDOWN_MS = 5 * 60_000L
        /** How long a "not available" or mismatched answer is remembered for a song. */
        const val CATALOG_MISS_TTL_MS = 3L * 24L * 60L * 60_000L
        const val UNCERTAIN_MISS_TTL_MS = 20 * 60_000L
        const val PINNED_RETRY_MIN_MS = 3_000L

        /**
         * How often a script is asked for one song while it answers with another recording. A
         * background lookup needs three: the first two may reach the same server.
         */
        const val MAX_RECORDING_ASKS = 3
        const val RECORDING_RETRY_MIN_MS = 2_000L
        const val MISS_RULES_VERSION = 2

        /** Version of the rules a stream was accepted under. Streams saved under older rules are not restored. */
        const val STREAM_RULES_VERSION = 2
        const val MAX_SAVED_MISSES = 4096
        const val MISS_KIND_CATALOG = "catalog"
        const val CIRCUIT_BREAKER_THRESHOLD = 6
        val CIRCUIT_BREAKER_STEPS_MS = longArrayOf(120_000L, 300_000L, 900_000L, 1_800_000L)
        const val MAX_CACHED_STREAMS = 1024
        val FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "cookie", "transfer-encoding")

        internal fun circuitCooldownForTrip(tripNumber: Int): Long {
            val idx = (tripNumber - 1).coerceIn(0, CIRCUIT_BREAKER_STEPS_MS.lastIndex)
            return CIRCUIT_BREAKER_STEPS_MS[idx]
        }

        internal fun shouldSkipInteractiveForCircuit(
            pinned: Boolean,
            nowMs: Long,
            circuitOpenUntilMs: Long,
            consecutiveMisses: Int,
        ): Boolean {
            if (pinned) return false
            // Only an open cooldown window skips the extension. After it ends the breaker is
            // half-open: the next request is a trial that closes it on success.
            return consecutiveMisses >= CIRCUIT_BREAKER_THRESHOLD && nowMs < circuitOpenUntilMs
        }

        /**
         * True when a verifier rejection reflects the network or server state rather than the
         * stream's content: HTTP errors, an empty or non-audio answer, or a failed probe. Such a
         * rejection may succeed on the next attempt, so it is not remembered as a catalog miss.
         */
        internal fun isTransientRejection(reason: String): Boolean {
            val lower = reason.lowercase()
            return lower.startsWith("http ") ||
                lower.startsWith("probe failed") ||
                lower.startsWith("empty response") ||
                lower.startsWith("unexpected content-type")
        }
    }
}
