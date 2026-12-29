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
import com.music.spotui.plugin.api.v1.IMusicLibraryProvider
import com.music.spotui.plugin.api.v1.IPluginSettingsProvider
import com.music.spotui.plugin.api.v1.IRadioProvider
import com.music.spotui.plugin.api.v1.LibraryItem
import com.music.spotui.plugin.api.v1.LyricsQuery
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.RadioSection
import com.music.spotui.plugin.api.v1.RadioStation
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.binding.BoundPluginSession
import com.music.spotui.plugin.host.binding.closeDescriptors
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
import com.music.spotui.plugin.host.bundle.SitePolicy
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/**
 * Coordinates capability-ordered dispatch across external plugins and [BuiltInProvider] hooks,
 * enforcing timeout budgets, fallback chains, pinned-track semantics, rate-limit cooldowns,
 * download watchdogs, and device condition gating.
 */
class PluginDispatcher(
    private val registry: ProviderRegistry,
    private val bindingManager: PluginBindingManager,
    trustStore: PluginTrustStore,
    private val catalog: PluginCatalog,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig = HostTimeoutConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val metadataResolver: (suspend (TrackDescriptor) -> TrackDescriptor?)? = null,
    prefetchRangeBytes: Long = 0L,
    statusProvider: (String) -> PluginStatus? = { bindingManager.getLatestStatus(it) },
    hasStoredAuthProvider: ((String) -> Boolean)? = null,
    prefetchScheduler: ExtensionPrefetchScheduler = ExtensionPrefetchScheduler(),
    missCacheFile: File? = null,
    /**
     * File that keeps confirmed per-track unavailability across restarts. Defaults to
     * `plugin-track-unavailable.txt` next to [missCacheFile].
     */
    unavailableFile: File? = missCacheFile?.let { File(it.parentFile, "plugin-track-unavailable.txt") },
    clockMs: () -> Long = { System.currentTimeMillis() },
    /** API 1.6: hosts the listener added for an extension, see [com.music.spotui.plugin.host.bundle.ListenerSites]. */
    private val listenerSites: (String) -> List<String> = { emptyList() },
    /** Whether a host is on the local network while extensions may not reach that, see [LocalNetworkAccess]. */
    private val refusesLocal: (host: String) -> Boolean = { false },
    /** Records how long each source takes to answer a playback lookup; null records nothing. */
    val sourceTimings: SourceTimings? = null,
    /** How long a download that waits for its sources does so. */
    downloadPatience: DownloadPatienceLimits = DownloadPatienceLimits(),
    /** How many downloads each source serves at the same time. */
    downloadPace: DownloadPace = DownloadPace(),
    /** Names of the files an extension writes that hold no more than the given number of bytes so far. */
    extensionFiles: (pluginId: String, bytes: Long) -> List<String> = { _, _ -> emptyList() },
) {
    private val memory = SourceMemory(
        missCacheFile, unavailableFile, clockMs, timeoutConfig.extensionDeathCooldownMs, sourceTimings,
    )
    private val turns = BackgroundTurns(registry, memory)
    private val effects = FailureEffects(registry, trustStore, bindingManager)
    private val signIn = SignInCheck(statusProvider, hasStoredAuthProvider)
    private val lookup = SourceLookup(bindingManager, timeoutConfig, signIn, refusesLocal, listenerSites)
    private val preparations = SongPreparations(clockMs)
    private val openings = SongOpenings(clockMs, { keepsOpenings(it) }, extensionFiles)
    private val playback = PlaybackSearch(
        registry, catalog, deviceConditionsProvider, timeoutConfig, ioDispatcher, memory, turns, effects, lookup,
        preparations, openings, sourceTimings, ::completeIdentity,
    )
    private val prefetch = PrefetchOffers(
        registry, bindingManager, catalog, deviceConditionsProvider, timeoutConfig, prefetchScheduler,
        prefetchRangeBytes, clockMs, memory, preparations, openings, sourceTimings, ::completeIdentity,
    )
    private val downloads = SourceDownloads(
        registry, bindingManager, deviceConditionsProvider, timeoutConfig, ioDispatcher, memory, openings, signIn,
        effects, turns, SourcePatience(registry, downloadPatience, clockMs), SourceLines(registry, downloadPace), clockMs,
        ::completeIdentity,
    )
    private val lyrics = LyricsSearch(
        registry, bindingManager, deviceConditionsProvider, timeoutConfig, ioDispatcher, effects, ::completeIdentity,
    )

    /**
     * When true, a download gives each extension more time: [PATIENT_DOWNLOAD_HANDSHAKE_MS] to
     * accept the request and [PATIENT_DOWNLOAD_WATCHDOG_MS] without progress before the next
     * source is asked. Set from the listener's "Wait for slow extensions" download setting.
     * Playback is not affected.
     */
    var patientDownloads: Boolean by downloads::patient

    /**
     * Called when a provider reports a rate limit, with its id and requested wait. A non-null
     * result replaces the host-wide cooldown for the provider (0 records none), for example
     * after the application moved the provider to another account.
     */
    var rateLimitRedirect: ((providerId: String, retryAfterMs: Long) -> Long?)? by effects::rateLimitRedirect

    /**
     * Optional replacement for [HostTimeoutConfig.extensionHedgeDelayMs], read once per playback
     * request. The application returns a longer delay on a weak connection, where a second extension
     * asked in parallel shares the little bandwidth there is with the first, and while the battery is
     * saved. 0 asks the extensions one after another; null keeps the default.
     */
    var hedgeDelayOverride: (() -> Long?)? by playback::hedgeDelayOverride

    /**
     * Called on a tap when a provider reports a sign-in or licence refusal. The application may
     * move the provider to another of its accounts that is not in `tried` (it adds the account
     * that was refused) and return true, in which case the same song is asked again. Returning
     * false keeps the refusal.
     */
    var accountRefusalRedirect: ((providerId: String, tried: MutableSet<String>) -> Boolean)? by playback::accountRefusalRedirect

    /**
     * When it returns true, a tap asks the sources strictly one after another in the configured
     * order: no later source is asked in parallel after the hedge delay, and a copy that a later
     * source already holds on the device does not start ahead of an earlier source. Background
     * work (prefetch, the next song) asks one source at a time either way.
     */
    var strictOrder: () -> Boolean by playback::strictOrder

    /**
     * Least time between two background requests (prefetch, the predictive cache, standby) to the
     * same extension, in milliseconds; 0, the default, leaves them unpaced. While the extension has
     * reported a rate limit within the last hour the spacing is four times as long. Songs prepared
     * in the background for a whole screen otherwise reach a source as a burst, and a source that
     * answers a burst with a rate limit then also refuses the listener's next tap. Taps are never
     * delayed; each tap holds the next background request to that extension back by one spacing.
     */
    var backgroundSpacingMs: Long by turns::spacingMs

    /**
     * Optional host-installed predicate queried before sending `CAP_PREFETCH` hints to an
     * external plugin. Return false to suppress prefetch for a provider (for instance when a
     * Spotify-backed plugin should yield while Direct is playing or rate-limited).
     */
    var prefetchAllowedForPlugin: (DiscoveredPlugin, String) -> Boolean by prefetch::allowedForPlugin

    /**
     * Optional host-installed check for offers that are not urgent: true when the host already holds
     * so much of the opening of a track, from the extension with the given id, that the extension can
     * supply the rest while it plays. Such a track is left out of the hint, because an extension may
     * fetch a whole song for every track it is offered. The extension is started and kept as before.
     */
    var opensFromCache: (pluginId: String, track: TrackDescriptor) -> Boolean by prefetch::opensFromCache

    /**
     * Optional host-installed measure of how many prepared songs the extension with the given id can
     * keep now. Some extensions prepare a song by downloading it whole; what does not fit into their
     * cache folder is removed before it is played and downloaded again. A hint therefore brings an
     * extension at most this many songs; the song that plays next is always offered. The default
     * sets no limit.
     */
    var preparedSongRoom: (pluginId: String) -> Int by prefetch::preparedSongRoom

    /**
     * Optional host-installed check for extensions that keep the opening they prepared for a song
     * when their request for the rest of it fails, and repeat the request once the song is played.
     * For these the rest is fetched only then. Other extensions are not affected.
     */
    @Volatile
    var keepsOpenings: (pluginId: String) -> Boolean = { false }

    /** Whether [pluginId] may request a song from byte [from] to its end now; see [keepsOpenings]. */
    internal fun mayFetchRest(pluginId: String, from: Long): Boolean = openings.mayFetchRest(pluginId, from)

    /**
     * Notes that the host only copies the opening of [track] from [pluginId], until the result is
     * closed. The lookup is made with `openingOnly` set.
     */
    fun readingOpening(pluginId: String, track: TrackDescriptor): Closeable =
        openings.reading(pluginId, track.spotifyTrackId)

    /**
     * Whether a prefetch offer may start the extensions that follow the first eligible one in the
     * offer. True, the default, binds every extension of the offer. When false, only the first
     * eligible extension may be started for an offer; the ones after it receive the hint only while
     * they are already bound, so speculative work never starts more than one extension process.
     */
    var prefetchStartsFallbacks: Boolean by prefetch::startsFallbacks

    /**
     * Most lookups one tap keeps in progress at once when it asks several extensions in parallel
     * (consecutive external extensions, or the lossless sources of a lossless tier). 0, the
     * default, sets no limit. With a limit, the next extension joins at its stagger time only while
     * fewer lookups than the limit are running. When a running lookup fails, the next extension
     * joins as soon as its stagger time has passed, and at once when no lookup is left running, as
     * without a limit. Each extension asked in parallel can mean another extension process.
     */
    var maxParallelLookups: Int by playback::maxParallelLookups

    /** Stream of user-actionable events (auth prompts, account suspensions). */
    val events: SharedFlow<DispatcherEvent> = effects.events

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
     * the spacing of background requests ([backgroundSpacingMs]), like a tap. One with
     * [openingOnly] is made for the first seconds of the song (see [readingOpening]). One with
     * [nextCopy] copies the song that plays next to the playback cache, once the current one plays;
     * it is not held back by the spacing either, but does not count as playback.
     *
     * A tap of a pinned song asks its source again for a few seconds while that takes no requests,
     * unless [waitsForPin] is false because the caller has something else to play.
     */
    suspend fun resolvePlayback(
        track: TrackDescriptor,
        interactiveTap: Boolean = true,
        pinnedProviderId: String? = null,
        excludedProviderIds: Set<String> = emptySet(),
        enrichIdentity: Boolean = true,
        isCurrent: () -> Boolean = { true },
        cachedStream: (String, TrackDescriptor) -> StreamResult? = { _, _ -> null },
        upNext: Boolean = false,
        openingOnly: Boolean = false,
        nextCopy: Boolean = false,
        waitsForPin: Boolean = true,
        claimBuiltIn: suspend (BuiltInProvider, TrackDescriptor) -> PluginHostResult<PlaybackClaim>? =
            BuiltInProvider::claimPlayback,
    ): PluginHostResult<ResolvedPlayback> = playback.resolve(
        track, interactiveTap, pinnedProviderId, excludedProviderIds, enrichIdentity, isCurrent, cachedStream, upNext,
        openingOnly, nextCopy, waitsForPin, claimBuiltIn,
    )

    /** See [PlaybackSearch.lastPlaybackSourceAtMs]. */
    fun lastPlaybackSourceAtMs(providerId: String): Long? = playback.lastPlaybackSourceAtMs(providerId)

    /** See [PrefetchOffers.dispatch]. */
    suspend fun dispatchPrefetch(
        tracks: List<TrackDescriptor>,
        urgent: Boolean,
        sourceContext: String = "queue",
        enrichIdentity: Boolean = true,
        pinnedProviderId: String? = null,
    ): Long? = prefetch.dispatch(tracks, urgent, sourceContext, enrichIdentity, pinnedProviderId)

    /** See [PrefetchOffers.cancel]. */
    suspend fun cancelPrefetch(epoch: Long) = prefetch.cancel(epoch)

    /** See [PrefetchOffers.cancelAll]. */
    suspend fun cancelAllPrefetches() = prefetch.cancelAll()

    /** See [SourceDownloads.download]. */
    suspend fun startDownload(
        track: TrackDescriptor,
        stagingDir: File,
        preferredQuality: String = track.preferredQuality,
        preferredProviderId: String? = null,
        onProgress: (DownloadProgress) -> Unit = {},
        excludedProviderIds: Set<String> = emptySet(),
        verify: (suspend (DownloadOutcome) -> PluginHostError?)? = null,
        rank: (suspend (DownloadOutcome) -> DownloadRank?)? = null,
        busy: BusySources = BusySources.LEFT_OUT,
        onStep: (DownloadStep) -> Unit = {},
        earlier: DownloadOutcome? = null,
        alone: Boolean = false,
    ): PluginHostResult<DownloadOutcome> = downloads.download(
        track, stagingDir, preferredQuality, preferredProviderId, onProgress, excludedProviderIds, verify, rank, busy, onStep, earlier, alone,
    )

    /** Asks the lyrics providers for [query] in order; an extension that is not running is started. */
    suspend fun fetchLyrics(query: LyricsQuery): PluginHostResult<ResolvedLyrics> =
        fetchLyrics(query, startStopped = true, omitted = null)

    /** [fetchLyrics] with a start policy, see [LyricsSearch.fetch]. */
    suspend fun fetchLyrics(
        query: LyricsQuery,
        startStopped: Boolean,
        omitted: MutableList<String>?,
        usable: ((ResolvedLyrics) -> Boolean)? = null,
    ): PluginHostResult<ResolvedLyrics> = lyrics.fetch(query, startStopped, omitted, usable)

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
                    withPart(candidate.id, PluginContract.Capability.CAP_CONNECT_DEVICES, session.connectPlugin) {
                        PluginHostResult.Success(it.remoteDevices.orEmpty())
                    }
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
                withPart(providerId, PluginContract.Capability.CAP_CONNECT_DEVICES, session.connectPlugin) {
                    outcomeOf(providerId, it.transferToRemote(deviceId, spotifyTrackId, positionMs))
                }
            }
        }
    }

    /** An extension answers a command with an error object; no object or its "ok" is a success. */
    private fun outcomeOf(pluginId: String, answer: PluginError?): PluginHostResult<PluginError> {
        val error = answer ?: PluginError.ok()
        return if (error.isSuccess) {
            PluginHostResult.Success(error)
        } else {
            PluginHostResult.Failure(PluginHostError.PluginReported(pluginId, error))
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
        call: (IRadioProvider) -> T,
    ): PluginHostResult<T> =
        withExtension(pluginId, operation, RADIO_TIMEOUT_MS, PluginContract.Capability.CAP_RADIO, { it.radioProvider }) {
            PluginHostResult.Success(call(it))
        }

    /**
     * Runs [call] on the extension [pluginId] with the interface that [part] returns, which belongs
     * to [capability].
     */
    private suspend fun <P : Any, T> withExtension(
        pluginId: String,
        operation: String,
        timeoutMs: Long,
        capability: Int,
        part: (BoundPluginSession) -> P?,
        call: (P) -> PluginHostResult<T>,
    ): PluginHostResult<T> {
        val plugin = catalog.findById(pluginId)
            ?: return PluginHostResult.Failure(PluginHostError.Disabled(pluginId))
        return bindingManager.execute(plugin = plugin, operationName = operation, timeoutMs = timeoutMs) { session ->
            withPart(pluginId, capability, part(session), call)
        }
    }

    /** The top level of [pluginId]'s music library (API 1.6), for example its servers or folders. */
    suspend fun libraryRoot(pluginId: String, request: Bundle): PluginHostResult<List<LibraryItem>> =
        withLibrary(pluginId, "getLibraryRoot") { library -> library.getLibraryRoot(request).orEmpty() }

    /** The entries inside [parentId] of [pluginId]'s music library. */
    suspend fun libraryChildren(
        pluginId: String,
        parentId: String,
        request: Bundle,
    ): PluginHostResult<List<LibraryItem>> =
        withLibrary(pluginId, "listChildren") { library -> library.listChildren(parentId, request).orEmpty() }

    /** Entries of [pluginId]'s music library that match [query]. */
    suspend fun searchLibrary(
        pluginId: String,
        query: String,
        request: Bundle,
    ): PluginHostResult<List<LibraryItem>> =
        withLibrary(pluginId, "searchLibrary") { library -> library.searchLibrary(query, request).orEmpty() }

    /**
     * A stream for the library track [trackId] of [pluginId]. The address must be an HTTPS URL
     * without user information whose host is one of the extension's sites or a server the
     * listener added for it; anything else is refused. One of the extension's own sites on the
     * local network is refused while extensions may not use that ([LocalNetworkAccess]).
     */
    suspend fun resolveLibraryTrack(pluginId: String, trackId: String, request: Bundle): PluginHostResult<StreamResult> {
        val result = withLibrary(pluginId, "resolveLibraryTrack") { library -> library.resolveLibraryTrack(trackId, request) }
        if (result !is PluginHostResult.Success) return result
        val stream = result.value
            ?: return PluginHostResult.Failure(PluginHostError.InvalidStreamResult(pluginId, "no stream"))
        if (stream.status != PluginContract.StreamStatus.OK) {
            stream.closeDescriptors()
            return PluginHostResult.Failure(
                stream.error?.let { PluginHostError.PluginReported(pluginId, it) }
                    ?: PluginHostError.InvalidStreamResult(pluginId, "the track cannot be played"),
            )
        }
        val plugin = catalog.findById(pluginId)
        val added = if (plugin?.listenerSites == true) runCatching { listenerSites(pluginId) }.getOrDefault(emptyList()) else emptyList()
        val site = SitePolicy.evaluate(stream.streamUrl, plugin?.allowedSites.orEmpty() + added)
        if (site !is SitePolicy.Decision.Allowed) {
            stream.closeDescriptors()
            return PluginHostResult.Failure(
                PluginHostError.InvalidStreamResult(pluginId, "the stream address is not on an allowed HTTPS server"),
            )
        }
        if (SitePolicy.evaluate(stream.streamUrl, added) !is SitePolicy.Decision.Allowed && refusesLocal(site.normalizedHost)) {
            stream.closeDescriptors()
            return PluginHostResult.Failure(PluginHostError.InvalidStreamResult(pluginId, LocalNetworkAccess.REFUSED))
        }
        return PluginHostResult.Success(stream)
    }

    /** The picture [artworkId] of [pluginId]'s music library as a readable descriptor, or null. */
    suspend fun libraryArtwork(pluginId: String, artworkId: String): PluginHostResult<ParcelFileDescriptor?> =
        withLibrary(pluginId, "openArtwork") { library -> library.openArtwork(artworkId) }

    private suspend fun <T> withLibrary(
        pluginId: String,
        operation: String,
        call: (IMusicLibraryProvider) -> T,
    ): PluginHostResult<T> =
        withExtension(pluginId, operation, LIBRARY_TIMEOUT_MS, PluginContract.Capability.CAP_LIBRARY, { it.libraryProvider }) {
            PluginHostResult.Success(call(it))
        }

    /** Fetches declarative [SettingItem] schema from [pluginId] using the 1,500 ms budget. */
    suspend fun getSettingsSchema(pluginId: String): PluginHostResult<List<SettingItem>> =
        withSettings(pluginId, "getSettingsSchema") { PluginHostResult.Success(it.settingsSchema.orEmpty()) }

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
        call: (IPluginSettingsProvider) -> PluginError?,
    ): PluginHostResult<PluginError> = withSettings(pluginId, opName) { outcomeOf(pluginId, call(it)) }

    private suspend fun <T> withSettings(
        pluginId: String,
        operation: String,
        call: (IPluginSettingsProvider) -> PluginHostResult<T>,
    ): PluginHostResult<T> = withExtension(
        pluginId,
        operation,
        timeoutConfig.settingsOperationTimeoutMs,
        PluginContract.Capability.CAP_SETTINGS_SCHEMA,
        { it.settingsProvider },
        call,
    )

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
        return lookup.resolve(candidate, refreshed, timeoutConfig.matchTappedTimeoutMs, true)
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
     * Milliseconds left in the rate-limit wait that [pluginId] last asked for, or 0. Background
     * schedulers check this before they offer work to the provider.
     */
    fun rateLimitRemainingMs(pluginId: String): Long = registry.rateLimitRemainingMs(pluginId)

    /** See [ProviderRegistry.rests]. */
    val rests: StateFlow<Int> get() = registry.rests

    /**
     * See [SourceMemory.isKnownUnavailable]. A source that refuses the sign-in for now has no song,
     * unless taps follow the order exactly ([strictOrder]) and ask it all the same.
     */
    fun isKnownUnavailable(pluginId: String, track: TrackDescriptor): Boolean =
        memory.isKnownUnavailable(pluginId, track) ||
            (memory.refusesSignIn(pluginId) && !runCatching { strictOrder() }.getOrDefault(false))

    /**
     * Whether the source [pluginId] has nothing to play for [track] at the moment: it does not have the
     * song ([isKnownUnavailable]), or it waits out a rate limit, which taps that follow the order exactly
     * ([strictOrder]) do not mind.
     */
    fun hasNothingNow(pluginId: String, track: TrackDescriptor): Boolean = isKnownUnavailable(pluginId, track) ||
        (registry.rateLimitRemainingMs(pluginId) > SHORT_REST_MS && !runCatching { strictOrder() }.getOrDefault(false))

    /**
     * Changes whenever a source was asked for the song tapped last, or answered that it cannot play
     * it. While it changes, the search for a source still moves on.
     */
    val tapProgress: Int get() = playback.tapProgress.get()

    /**
     * Notes that the song tapped last did not start. The next start of the same song asks the
     * sources first that were not asked yet, then those that were still working, then the others.
     */
    fun startGivenUp() = playback.unplayed.giveUp()

    /** Notes that the song tapped last is heard, or that its sources can answer differently now. */
    fun forgetGivenUpStarts() = playback.unplayed.forget()

    /** See [SourceMemory.reportWrongTrack]. */
    fun reportWrongTrack(pluginId: String, track: TrackDescriptor) = memory.reportWrongTrack(pluginId, track)

    /** See [SourceMemory.isWrongTrack]. */
    fun isWrongTrack(pluginId: String, track: TrackDescriptor): Boolean = memory.isWrongTrack(pluginId, track)

    /** See [SourceMemory.forgetTrackMisses]. */
    fun forgetTrackMisses(pluginId: String) = memory.forgetTrackMisses(pluginId)

    /** See [SourceMemory.backgroundHoldRemainingMs]. */
    fun backgroundHoldRemainingMs(pluginId: String): Long = memory.backgroundHoldRemainingMs(pluginId)

    /** See [SourceMemory.servesNothing]. */
    fun servesNothing(pluginId: String, tier: String): Boolean = memory.servesNothing(pluginId, tier)

    /** See [SourceMemory.noteNeeded]. */
    fun noteNeeded(pluginId: String, tier: String) = memory.noteNeeded(pluginId, tier)

    /** Checks complete local streams in provider order without asking providers to resolve audio. */
    suspend fun resolveCachedPlayback(
        track: TrackDescriptor,
        pinnedProviderId: String?,
        excludedProviderIds: Set<String>,
        cachedStream: (String, TrackDescriptor) -> StreamResult?,
    ): ResolvedPlayback? = playback.resolveCached(track, pinnedProviderId, excludedProviderIds, cachedStream)

    /** See [SourceMemory.servedRecently]. */
    fun servedRecently(pluginId: String): Boolean = memory.servedRecently(pluginId)

    companion object {
        /** A rate limit that ends within this time is hardly worth another source. */
        private const val SHORT_REST_MS = 3_000L

        /** Time an extension has to accept a download while [patientDownloads] is on. */
        const val PATIENT_DOWNLOAD_HANDSHAKE_MS: Long = 30_000L

        /** Time a download may go without progress while [patientDownloads] is on. */
        const val PATIENT_DOWNLOAD_WATCHDOG_MS: Long = 180_000L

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

        /** The source context of an offer that names the songs after the playing one. */
        const val QUEUE_NEXT = "queue_next"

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
    }
}
