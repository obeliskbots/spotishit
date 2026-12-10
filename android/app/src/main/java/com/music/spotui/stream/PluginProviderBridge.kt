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

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.util.Log
import android.widget.LinearLayout
import android.widget.Toast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.commitDownload
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.desk.DeskIcons
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.ui.plugins.PluginsActivity
import com.music.spotui.update.NetworkNotice
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [ProviderBridge] backed by the started [PluginHost].
 *
 * Settings sections map to plugin capabilities:
 *  - `accounts`: plugins that provide a sign-in activity or Connect devices.
 *  - `audio`: plugins that match or stream tracks.
 *  - `data`: plugins that download, where their endpoint and cache settings are declared.
 *
 * Each matching plugin contributes one row that opens its page in the Extensions screens.
 * [available] reports whether an enabled, approved plugin declares a quality tier. Playback and
 * download dispatch do not use this bridge yet; the remaining methods keep their defaults.
 */
class PluginProviderBridge(private val host: PluginHost) : ProviderBridge {

    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Track URIs already offered from Search results, cleared when it grows past the limit. */
    private val offeredSearchTracks = HashSet<String>()
    private val pendingSearchLock = Any()
    private val pendingSearchTracks = mutableListOf<TrackDescriptor>()
    private var searchFlushJob: Job? = null

    init {
        jobs.launch {
            var lastTrackId: String? = null
            var lastObserverCount = -1
            var lastSnapshotSignature = ""
            while (true) {
                val observers = host.observerFanOut.subscriberCount
                if (observers != lastObserverCount) {
                    Log.d("SpotishitPlayback", "observer subscribers=$observers")
                    lastObserverCount = observers
                }
                if (observers > 0) {
                    val snapshot = withContext(Dispatchers.Main) { currentPlaybackSnapshot() }
                    val trackId = snapshot.track?.spotifyTrackId
                    val signature = "${snapshot.state}:${snapshot.track != null}:${snapshot.reportableToExternalSync}"
                    if (signature != lastSnapshotSignature) {
                        Log.d(
                            "SpotishitPlayback",
                            "snapshot state=${snapshot.state} trackPresent=${snapshot.track != null} reportable=${snapshot.reportableToExternalSync}",
                        )
                        lastSnapshotSignature = signature
                    }
                    if (snapshot.track != null || lastTrackId != null) {
                        host.observerFanOut.notifyPlaybackStateChanged(snapshot)
                        lastTrackId = trackId
                    }
                    delay(if (snapshot.state == PluginContract.PlaybackState.PLAYING) 1_000L else 4_000L)
                } else {
                    lastTrackId = null
                    delay(4_000L)
                }
            }
        }
    }

    private fun currentPlaybackSnapshot(): PlaybackSnapshot {
        val song = PlaybackQueue.snapshot(null).current as? SongsModel
        val provider = SongPlayer.currentSource
        val playing = SongPlayer.isPlaying() || SpotifyWebPlayer.isPlaying
        return PlaybackSnapshot(
            state = when {
                song == null -> PluginContract.PlaybackState.IDLE
                playing -> PluginContract.PlaybackState.PLAYING
                else -> PluginContract.PlaybackState.PAUSED
            },
            track = song?.let { PluginRoutes.descriptor(it, PluginContract.Quality.HIGH, pinned = false) },
            positionMs = SongPlayer.getCurrentPosition().coerceAtLeast(0L),
            durationMs = song?.durationMs?.toLong()?.coerceAtLeast(0L) ?: 0L,
            activeProviderId = provider.lowercase(),
            providerLabel = provider,
            reportableToExternalSync = song?.spotifyTrackId?.isNotBlank() == true &&
                !provider.equals("Spotify web", ignoreCase = true),
            queueUris = listOfNotNull(song?.url),
            timestampElapsedMs = SystemClock.elapsedRealtime(),
        )
    }

    override fun appendSettings(section: String, context: Context, column: LinearLayout) {
        for (plugin in pluginsFor(section)) {
            column.addView(
                pluginRow(context, plugin, section),
                LinearLayout.LayoutParams(-1, -2),
            )
        }
    }

    /**
     * Returns `true` when an enabled plugin with stream capability and approval for that
     * capability declares [tier]. A plugin that declares no tiers accepts every tier.
     */
    override fun available(provider: String, context: Context): Boolean =
        host.catalog.plugins.value.any { plugin ->
            host.trustStore.isPluginEnabled(plugin) &&
                host.trustStore.approvedCapabilitiesFor(plugin) and
                PluginContract.Capability.CAP_MEDIA_STREAM != 0 &&
                (plugin.supportedQualities.isEmpty() || provider in plugin.supportedQualities)
        }

    private fun pluginsFor(section: String): List<DiscoveredPlugin> {
        val valid = host.catalog.plugins.value.filter { it.isValid }
        return when (section) {
            "accounts" -> valid.filter {
                it.hasCapability(PluginContract.Capability.CAP_AUTH_ACTIVITY)
            }
            "audio" -> valid.filter {
                it.hasCapability(PluginContract.Capability.CAP_MEDIA_MATCH) ||
                    it.hasCapability(PluginContract.Capability.CAP_MEDIA_STREAM)
            }
            "data" -> valid.filter { it.hasCapability(PluginContract.Capability.CAP_DOWNLOAD) }
            else -> emptyList()
        }
    }

    private fun pluginRow(context: Context, plugin: DiscoveredPlugin, section: String): View {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 20), dp(context, 13), dp(context, 16), dp(context, 13))
            minimumHeight = dp(context, 66)
            background = RippleDrawable(ColorStateList.valueOf(0x16ffffff), null, ColorDrawable(-1))
            isFocusable = true
        }
        val labels = PlaybackSetupUi.column(context, 0)
        labels.addView(
            PlaybackSettingsUi.text(
                context,
                plugin.displayName,
                16,
                0,
                ThemeStore.map(PlaybackSetupUi.TEXT),
            ),
        )
        val detail = PlaybackSettingsUi.text(
            context,
            sectionHint(section) + " · " + statusLabel(plugin),
            12,
            0,
            ThemeStore.map(PlaybackSetupUi.MUTED),
        )
        labels.addView(
            detail,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 4) },
        )
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(
            ImageView(context).apply {
                setImageDrawable(DeskIcons(4, ThemeStore.map(PlaybackSetupUi.TEXT), dp(context, 18)))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)),
        )
        row.setOnClickListener { PluginsActivity.openPlugin(context, plugin.pluginId) }
        return row
    }

    private fun sectionHint(section: String): String = when (section) {
        "accounts" -> Lang.t("Account")
        "audio" -> Lang.t("Playback provider")
        else -> Lang.t("Downloads and cache")
    }

    private fun statusLabel(plugin: DiscoveredPlugin): String =
        when (host.trustStore.approvalStateFor(plugin)) {
            PluginApprovalState.PENDING_APPROVAL -> Lang.t("Approval required")
            PluginApprovalState.REVOKED_CERT_CHANGED -> Lang.t("Signature changed, approval required")
            PluginApprovalState.APPROVED_DISABLED -> Lang.t("Disabled")
            PluginApprovalState.APPROVED_ENABLED -> Lang.t("Enabled")
        }

    /**
     * Routes a download through the plugin host when an approved download plugin is connected.
     * The host orders candidates by the user's Download order for the download quality, and a
     * built-in provider such as Direct may commit the file itself. Without a connected download
     * plugin this returns false, and the shipped download route runs.
     *
     * A transfer with no bytes and no progress for [DownloadRules.STALL_MS] is retried once. The
     * save of a finished transfer is bounded by [DownloadRules.SAVE_LIMIT_MS]. Every request ends
     * with one completion: saved, or failed with a short reason stored in [SongPlayer.lastDownloadError].
     */
    override fun download(context: Context, song: Any?, callback: Any?): Boolean {
        val model = song as? SongsModel ?: return false
        if (!PluginRoutes.downloadRouted()) return false
        val host = PluginRoutes.host() ?: return false
        val appContext = context.applicationContext
        val tier = PluginRoutes.downloadTier(appContext)
        val track = PluginRoutes.descriptor(model, tier, pinned = false)
        sweepStaleStaging(appContext)
        PluginRoutes.beginDownload(PluginRoutes.DownloadJob(appContext, model, callback))
        jobs.launch {
            val outcome = try {
                runDownload(appContext, model, host, track, tier)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Plugin download ended before completion", error)
                DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.OTHER))
            } finally {
                PluginRoutes.endDownload(track.spotishitTrackId)
            }
            withContext(Dispatchers.Main) {
                val saved = outcome is DownloadResult.Saved
                if (outcome is DownloadResult.Failed) SongPlayer.lastDownloadError = outcome.message
                DownloadReuse.complete(callback, saved)
                if (saved) SongPlayer.onDownloadsChanged?.invoke()
            }
        }
        return true
    }

    /** How a plugin download request ended. */
    private sealed class DownloadResult {
        object Saved : DownloadResult()
        class Failed(val message: String) : DownloadResult()
    }

    /**
     * Runs the dispatch and the save for one request. A stalled transfer is dispatched again up to
     * [DownloadRules.MAX_ATTEMPTS] times; any other failure ends the request at once.
     */
    private suspend fun runDownload(
        appContext: Context,
        model: SongsModel,
        host: PluginHost,
        track: TrackDescriptor,
        tier: String,
    ): DownloadResult {
        val resolvedIsrc = runCatching { PluginRoutes.resolveIdentity(track) }.getOrNull()?.isrc
        val bestIsrc = resolvedIsrc?.takeIf { it.isNotBlank() } ?: track.isrc
        if (DownloadRecognition.findMatchWithIsrc(appContext, model, bestIsrc, true) != null) {
            Log.i(TAG, "skipping plugin download for '${model.title}'; already recognized locally")
            return DownloadResult.Saved
        }
        val staging = File(appContext.cacheDir, "plugin-downloads").apply { mkdirs() }
        var attempt = 0
        while (true) {
            attempt++
            when (val result = host.dispatcher.startDownload(
                track, staging, preferredQuality = tier,
                onProgress = { SongPlayer.updateDownloadProgress(model.url, it.bytesWritten, it.totalBytes) },
            )) {
                is PluginHostResult.Success -> {
                    Log.i(TAG, "plugin download for '${model.title}' tier=$tier served by ${result.value.providerId}")
                    return when (saveBounded(appContext, model, result.value)) {
                        true -> DownloadResult.Saved
                        false -> DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.SAVE_FAILED))
                        null -> DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.SAVE_TIMED_OUT))
                    }
                }
                is PluginHostResult.Failure -> {
                    val failure = classify(result.error)
                    if (failure == DownloadRules.Failure.STALLED || result.error is PluginHostError.Timeout) {
                        NetworkNotice.recordTimeout("plugin-download")
                    }
                    Log.w(TAG, "plugin download failed for '${model.title}' attempt=$attempt: ${result.error}")
                    if (DownloadRules.shouldRetry(failure, attempt)) {
                        Log.i(TAG, "plugin download for '${model.title}' is retried once after a stall")
                        continue
                    }
                    return DownloadResult.Failed(DownloadRules.message(failure))
                }
            }
        }
    }

    /** Maps a host error to the failure kind that decides retry and the message. */
    private fun classify(error: PluginHostError): DownloadRules.Failure = when (error) {
        is PluginHostError.Timeout ->
            if (error.operation == DOWNLOAD_WATCHDOG) DownloadRules.Failure.STALLED else DownloadRules.Failure.OTHER
        is PluginHostError.AllProvidersFailed -> when {
            error.attempts.isEmpty() -> DownloadRules.Failure.UNAVAILABLE
            error.attempts.any { isStall(it.error) } -> DownloadRules.Failure.STALLED
            else -> DownloadRules.Failure.OTHER
        }
        else -> DownloadRules.Failure.OTHER
    }

    private fun isStall(error: PluginHostError): Boolean =
        error is PluginHostError.Timeout && error.operation == DOWNLOAD_WATCHDOG

    /**
     * Commits a finished transfer on its own thread and waits at most [DownloadRules.SAVE_LIMIT_MS].
     * Returns true or false for the result, or null when the save did not finish in time. A save
     * that finishes after the limit is logged and its result is not reported to the row.
     */
    private suspend fun saveBounded(appContext: Context, model: SongsModel, outcome: DownloadOutcome): Boolean? {
        val done = CompletableDeferred<Boolean>()
        val worker = Thread({
            done.complete(runCatching { commitOutcome(appContext, model, outcome) }.getOrDefault(false))
        }, "Spotishit-plugin-save")
        worker.isDaemon = true
        worker.start()
        val result = withTimeoutOrNull(DownloadRules.SAVE_LIMIT_MS) { done.await() }
        if (result == null) Log.w(TAG, "save of '${model.title}' did not finish in ${DownloadRules.SAVE_LIMIT_MS} ms")
        return result
    }

    /**
     * Removes the staging files that an earlier process left in the plugin download folder. It runs
     * once per process, before the first transfer of this process starts, so it never removes a file
     * that belongs to a transfer in progress. Temporary tag and lyric files are not touched here,
     * because the library repair may be using them.
     */
    private fun sweepStaleStaging(appContext: Context) {
        if (!stagingSwept.compareAndSet(false, true)) return
        var removed = 0
        File(appContext.cacheDir, "plugin-downloads").listFiles()?.forEach { file ->
            if (file.isFile && file.delete()) removed++
        }
        if (removed > 0) Log.i(TAG, "removed $removed staging file(s) from an earlier run")
    }

    /**
     * Offers the songs to the plugin host's prefetch path, in the Playback order for the current
     * quality. Tracks that already have a usable local copy (download or playback cache that wins
     * ahead of remote providers) are filtered out on the IO dispatcher so remote prefetch slots
     * focus on tracks that actually need network resolution.
     */
    override fun prefetch(songs: List<*>, context: Context, urgent: Boolean) {
        if (!PluginRoutes.streamRouted()) return
        if (PlaybackStart.shouldSuppressExtensionPrefetch(context)) {
            PlaybackStart.auditEvent("prefetch_suppressed_visible")
            return
        }
        val host = PluginRoutes.host() ?: return
        val appContext = context.applicationContext
        // Screen offers only help a possible tap; they wait while the screen is off or the device
        // saves energy or data, and fewer rows are offered on a metered network.
        val budget = com.music.spotui.cache.BackgroundBudget.conditions(appContext)
        if (!urgent && !com.music.spotui.cache.BackgroundBudget.allows(budget, com.music.spotui.cache.BackgroundBudget.Work.VISIBLE)) {
            PlaybackStart.auditEvent("prefetch_deferred_visible")
            return
        }
        val limit = if (urgent) MAX_PREFETCH_TRACKS else com.music.spotui.cache.BackgroundBudget.visibleRows(budget, MAX_PREFETCH_TRACKS)
        val rawSongs = songs.filterIsInstance<SongsModel>()
        if (rawSongs.isEmpty()) return
        jobs.launch {
            val tier = PluginRoutes.playbackTier(appContext)
            val directCacheWins = isDirectCacheAheadOfExtensions(appContext, tier)
            val tracks = rawSongs
                .asSequence()
                .filterNot { isLocallyServed(appContext, it, tier, directCacheWins) }
                .take(limit)
                .map { PluginRoutes.descriptor(it, tier, pinned = false) }
                .toList()
            if (tracks.isEmpty()) return@launch
            PlaybackStart.auditEvent("prefetch_dispatched_visible")
            host.dispatcher.dispatchPrefetch(tracks, urgent, enrichIdentity = false)
        }
    }

    /**
     * Offers the upcoming tracks after [id] in [queue] to the plugin host as urgent queue prefetch.
     */
    override fun next(context: Context, queue: Any?, id: Int) {
        if (!PluginRoutes.streamRouted()) return
        if (PlaybackStart.shouldSuppressExtensionPrefetch(context)) {
            PlaybackStart.auditEvent("prefetch_suppressed_next")
            return
        }
        val host = PluginRoutes.host() ?: return
        val songs = (queue as? List<*>)?.filterIsInstance<SongsModel>().orEmpty()
        if (songs.isEmpty()) return
        val currentIndex = songs.indexOfFirst { it.id == id }
        val tail = if (currentIndex >= 0) songs.drop(currentIndex + 1) else songs
        if (tail.isEmpty()) return
        val appContext = context.applicationContext
        jobs.launch {
            val tier = PluginRoutes.playbackTier(appContext)
            val directCacheWins = isDirectCacheAheadOfExtensions(appContext, tier)
            val queueBudgetAllowed = com.music.spotui.cache.BackgroundBudget.allows(
                appContext,
                com.music.spotui.cache.BackgroundBudget.Work.QUEUE,
            )
            val nextLimit = if (queueBudgetAllowed) MAX_NEXT_PREFETCH_TRACKS else 1
            val tracks = tail
                .asSequence()
                .filterNot { isLocallyServed(appContext, it, tier, directCacheWins) }
                .take(nextLimit)
                .map { PluginRoutes.descriptor(it, tier, pinned = false) }
                .toList()
            if (tracks.isEmpty()) return@launch
            // When the predictive playback cache is active it already caches the immediate next
            // track (Tier.NEXT) into PlaybackCache. Passing urgent=false here lets extensions
            // warm cached-key items for free without firing duplicate license requests alongside
            // PredictiveCache (which can trigger HTTP 429 on Spotify's license endpoint).
            val predictiveActive = com.music.spotui.cache.CacheSettings.smartPrefetch(appContext) &&
                com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled(appContext)
            PlaybackStart.auditEvent("prefetch_dispatched_next")
            host.dispatcher.dispatchPrefetch(
                tracks,
                urgent = !predictiveActive,
                sourceContext = "queue_next",
                enrichIdentity = false,
            )
        }
    }

    private fun isDirectCacheAheadOfExtensions(context: Context, tier: String): Boolean {
        return tier == PluginContract.Quality.DATA_SAVER ||
            tier == PluginContract.Quality.HIGH ||
            PluginRoutes.sourceRows(context, tier).firstOrNull()?.providerId == ProviderDefaults.DIRECT_ID
    }

    private fun isLocallyServed(context: Context, song: SongsModel, tier: String, directCacheWins: Boolean): Boolean {
        val download = PlaybackOfflineLibrary.savedPath(context, song, downloadedPathForQuery(context, song.url))
        if (!download.isNullOrEmpty()) return true
        val spotifyId = song.spotifyTrackId.takeIf { it.length == 22 }
        if (spotifyId != null && com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled(context)) {
            val canonicalTrack = "spotify:track:$spotifyId"
            for (row in PluginRoutes.sourceRows(context, tier)) {
                if (row.providerId == ProviderDefaults.DIRECT_ID) break
                val key = if (row.providerId.startsWith(com.music.spotui.orpheon.OrpheonRuntime.PROVIDER_PREFIX)) {
                    val provider = com.music.spotui.orpheon.OrpheonRuntime.streamProvider(row.providerId) ?: continue
                    val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
                    com.music.spotui.cache.PlaybackCache.extensionKey(row.providerId, tier, canonicalTrack, provider.assetKey(descriptor))
                } else {
                    val asset = com.music.spotui.cache.PlaybackCache.externalAssetKey(row.providerId, tier, spotifyId)
                    com.music.spotui.cache.PlaybackCache.extensionKey(row.providerId, tier, canonicalTrack, asset)
                }
                if (com.music.spotui.cache.PlaybackCache.isFullyCached(context, key)) return true
            }
        }
        if (directCacheWins && Tune.cacheAllowed(context, song)) {
            val cached = findSpotifyCachedPath(context, song, 32L * 1024L)
            if (!cached.isNullOrEmpty()) return true
        }
        return false
    }

    /**
     * Offers visible Search results to the plugin host's prefetch path, labelled with `"search"`.
     * Rows emitted during a single layout/bind pass are coalesced into one batch before dispatch so
     * sequential rows do not cancel or starve earlier visible items.
     */
    override fun searchRow(
        context: Context,
        uri: String?,
        id: String?,
        title: String?,
        artists: String?,
        album: String?,
        durationMs: Int,
    ) {
        if (uri == null || id == null) return
        if (!uri.startsWith(SPOTIFY_TRACK_URI_PREFIX) || !SPOTIFY_ID.matches(id)) return
        if (!PluginRoutes.streamRouted()) return
        if (PlaybackStart.shouldSuppressExtensionPrefetch(context)) {
            PlaybackStart.auditEvent("prefetch_suppressed_search")
            return
        }
        val firstOffer = synchronized(offeredSearchTracks) {
            if (offeredSearchTracks.size >= MAX_OFFERED_SEARCH_TRACKS) offeredSearchTracks.clear()
            offeredSearchTracks.add(uri)
        }
        if (!firstOffer) return
        val track = TrackDescriptor(
            spotishitTrackId = uri,
            spotifyTrackId = id,
            title = title.orEmpty(),
            artists = listOfNotNull(artists?.takeIf { it.isNotBlank() }),
            album = album?.takeIf { it.isNotBlank() },
            durationMs = durationMs.coerceAtLeast(0).toLong(),
            uri = uri,
            preferredQuality = PluginRoutes.playbackTier(context.applicationContext),
            pinned = false,
        )
        val immediateBatch: List<TrackDescriptor>? = synchronized(pendingSearchLock) {
            pendingSearchTracks.add(track)
            if (pendingSearchTracks.size >= SEARCH_BATCH_IMMEDIATE_LIMIT) {
                pendingSearchTracks.toList().also { pendingSearchTracks.clear() }
            } else {
                searchFlushJob?.cancel()
                searchFlushJob = jobs.launch {
                    kotlinx.coroutines.delay(SEARCH_COALESCE_MS)
                    flushPendingSearchTracks()
                }
                null
            }
        }
        if (immediateBatch != null) {
            flushSearchBatch(immediateBatch)
        }
    }

    private fun flushPendingSearchTracks() {
        val batch = synchronized(pendingSearchLock) {
            if (pendingSearchTracks.isEmpty()) return
            pendingSearchTracks.toList().also { pendingSearchTracks.clear() }
        }
        flushSearchBatch(batch)
    }

    private fun flushSearchBatch(tracks: List<TrackDescriptor>) {
        val host = PluginRoutes.host() ?: return
        val ctx = com.music.spotui.MyApplication.instance
        if (PlaybackStart.shouldSuppressExtensionPrefetch(ctx)) {
            PlaybackStart.auditEvent("prefetch_suppressed_search_batch")
            return
        }
        val budget = com.music.spotui.cache.BackgroundBudget.conditions(ctx)
        if (!com.music.spotui.cache.BackgroundBudget.allows(budget, com.music.spotui.cache.BackgroundBudget.Work.VISIBLE)) {
            PlaybackStart.auditEvent("prefetch_deferred_search")
            return
        }
        val tier = PluginRoutes.playbackTier(ctx)
        val offered = tracks.take(com.music.spotui.cache.BackgroundBudget.visibleRows(budget, tracks.size))
        PlaybackStart.auditEvent("prefetch_dispatched_search")
        jobs.launch { host.dispatcher.dispatchPrefetch(offered, false, "search", enrichIdentity = false) }
    }

    /** Stores a completed staged file in the app's download folder through the shipped commit. */
    private fun commitOutcome(appContext: Context, song: SongsModel, outcome: DownloadOutcome): Boolean {
        if (outcome.committed) return true
        val staged = outcome.stagingFile ?: return false
        val extension = outcome.metadata.container?.takeIf { it.isNotBlank() } ?: "m4a"
        val folder = File(appContext.filesDir, "downloads").apply { mkdirs() }
        return commitDownload(appContext, song, staged, File(folder, "${song.id}.$extension")) != null
    }

    private fun dp(context: Context, value: Int): Int = PlaybackSetupUi.dp(context, value)

    private companion object {
        const val TAG: String = "SpotishitPlugins"

        /** Operation name the host uses for the download watchdog timeout. */
        const val DOWNLOAD_WATCHDOG: String = "downloadWatchdog"

        /** Set once the staging files of an earlier process have been removed. */
        val stagingSwept = AtomicBoolean(false)

        /** Upper bound on songs offered to one prefetch batch. */
        const val MAX_PREFETCH_TRACKS: Int = 24

        /** Number of upcoming queue tracks prewarmed when a song starts. */
        const val MAX_NEXT_PREFETCH_TRACKS: Int = 4

        /** Batch size that flushes accumulated Search row prewarm offers at once. */
        const val SEARCH_BATCH_IMMEDIATE_LIMIT: Int = 6

        /** Window to coalesce sequential Search row callbacks into one prefetch batch. */
        const val SEARCH_COALESCE_MS: Long = 50L

        /** Number of Search tracks remembered as offered before the set is cleared. */
        const val MAX_OFFERED_SEARCH_TRACKS: Int = 512

        const val SPOTIFY_TRACK_URI_PREFIX: String = "spotify:track:"

        /** A Spotify track identifier: 22 base62 characters. */
        val SPOTIFY_ID: Regex = Regex("[A-Za-z0-9]{22}")
    }
}
