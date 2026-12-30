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

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.music.spotui.cache.CachedSong
import com.music.spotui.data.api.LikeQueue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.commitDownload
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DrivePlayback
import com.music.spotui.drive.DriveSongs
import com.music.spotui.drive.DriveStreams
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.BusySources
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.dispatch.tellsNoFile
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.update.NetworkNotice
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    /** The plugin download and lossless copy requests in progress, by song address. */
    private val running = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /** Track URIs already offered from Search results, cleared when it grows past the limit. */
    private val offeredSearchTracks = HashSet<String>()
    private val pendingSearchLock = Any()
    private val pendingSearchSongs = mutableListOf<SongsModel>()
    private var searchFlushJob: Job? = null

    /** The rows on screen that were offered last, with the time (elapsed realtime) of the offer. */
    private class RowsOffer(val songs: List<SongsModel>, val atMs: Long)

    @Volatile
    private var rowsOffer: RowsOffer? = null

    /** The rows that may not have been prepared yet when [stopPreparing] ended their offer. */
    @Volatile
    private var rowsEnded: List<SongsModel> = emptyList()

    @Volatile
    private var nextEnded = false

    init {
        jobs.launch {
            host.observerFanOut.subscribers.collectLatest { observers ->
                Log.d("SpotishitPlayback", "observer subscribers=$observers")
                if (observers > 0) reportPlayback()
            }
        }
    }

    /** Reports the playback to the subscribed observers, each second while a song plays. */
    private suspend fun reportPlayback() {
        var lastTrackId: String? = null
        var lastSnapshotSignature = ""
        while (true) {
            val snapshot = withContext(Dispatchers.Main) { currentPlaybackSnapshot() }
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
                lastTrackId = snapshot.track?.spotifyTrackId
            }
            delay(if (snapshot.state == PluginContract.PlaybackState.PLAYING) 1_000L else 4_000L)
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

    /**
     * Returns `true` when an enabled plugin with stream capability and approval for that
     * capability declares [tier]. A plugin that declares no tiers accepts every tier. For the
     * lossless tiers the source must also return lossless audio ([LosslessSources]): several
     * sources accept the Lossless setting but return compressed audio, and counting them made the
     * setting look available when it changed nothing.
     */
    override fun available(provider: String, context: Context): Boolean =
        if (provider == "lossless" || provider == "hires" || provider == "atmos") {
            com.music.spotui.extensions.LosslessSources.anyActive()
        } else host.catalog.plugins.value.any { plugin ->
            host.trustStore.isPluginEnabled(plugin) &&
                host.trustStore.approvedCapabilitiesFor(plugin) and
                PluginContract.Capability.CAP_MEDIA_STREAM != 0 &&
                (plugin.supportedQualities.isEmpty() || provider in plugin.supportedQualities)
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
        if (!PluginRoutes.downloadRouted(model.url)) return false
        val host = PluginRoutes.host() ?: return false
        val appContext = context.applicationContext
        val tier = PluginRoutes.downloadTier(appContext)
        val track = PluginRoutes.descriptor(model, tier, pinned = false)
        sweepStaleStaging(appContext)
        PluginRoutes.beginDownload(PluginRoutes.DownloadJob(appContext, model, callback))
        val reported = AtomicBoolean(false)
        val job = jobs.launch(start = CoroutineStart.LAZY) {
            try {
                val outcome = try {
                    runDownload(appContext, model, host, track, tier, losslessOnly = false)
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "Plugin download ended before completion", error)
                    DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.OTHER))
                } finally {
                    PluginRoutes.endDownload(track.spotishitTrackId)
                }
                withContext(Dispatchers.Main) {
                    if (!reported.compareAndSet(false, true)) return@withContext
                    val saved = outcome is DownloadResult.Saved
                    if (outcome is DownloadResult.Failed) SongPlayer.lastDownloadError = outcome.message
                    DownloadReuse.complete(callback, saved)
                    if (saved) SongPlayer.onDownloadsChanged?.invoke()
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                // The listener stopped the download: the request ends as not saved, once.
                Log.i(TAG, "download of '${model.title}' stopped by the listener")
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (reported.compareAndSet(false, true)) {
                        SongPlayer.lastDownloadError = STOPPED_MESSAGE
                        runCatching { DownloadReuse.complete(callback, false) }
                    }
                }
                throw error
            } finally {
                running.remove(model.url, coroutineContext[Job])
            }
        }
        // A download stopped before its work began never reaches the code above that reports it.
        job.invokeOnCompletion { cause ->
            if (!reported.compareAndSet(false, true)) return@invokeOnCompletion
            PluginRoutes.endDownload(track.spotishitTrackId)
            val stopped = cause == null || cause is kotlinx.coroutines.CancellationException
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (stopped) SongPlayer.lastDownloadError = STOPPED_MESSAGE
                runCatching { DownloadReuse.complete(callback, false) }
            }
        }
        running[model.url] = job
        job.start()
        return true
    }

    /**
     * Stops the plugin downloads of the songs with addresses [urls] that are in progress. Each
     * stopped request ends as not saved, and a partly transferred file is not kept. Returns the
     * number of requests stopped.
     */
    fun cancelDownloads(urls: Collection<String>): Int {
        var stopped = 0
        for (url in urls) {
            val job = running.remove(url) ?: continue
            job.cancel()
            stopped++
        }
        if (stopped > 0) Log.i(TAG, "stopped $stopped download(s) in progress")
        return stopped
    }

    /**
     * Asks the sources in the Downloads order that can deliver lossless audio for a lossless copy
     * of [song], which is saved in a lossy format. The lossless file replaces the saved one (the
     * music folder keeps the better copy and removes the other). When no such source has the song,
     * the saved file stays as it is. Returns false when no request was started, for example because
     * the download quality is not lossless. Otherwise [done] is called once on the main thread,
     * with true when the song now has a lossless file, and otherwise with a short note when a
     * source that can deliver lossless audio needs its sign-in renewed.
     */
    fun upgrade(context: Context, song: SongsModel, done: (Boolean, String?) -> Unit): Boolean {
        if (!PluginRoutes.downloadRouted()) return false
        val host = PluginRoutes.host() ?: return false
        val appContext = context.applicationContext
        val tier = PluginRoutes.downloadTier(appContext)
        if (!PluginRoutes.isLosslessTier(tier)) return false
        val track = PluginRoutes.descriptor(song, tier, pinned = false)
        sweepStaleStaging(appContext)
        PluginRoutes.beginDownload(PluginRoutes.DownloadJob(appContext, song, null))
        val reported = AtomicBoolean(false)
        val job = jobs.launch(start = CoroutineStart.LAZY) {
            try {
                val before = withContext(Dispatchers.IO) { savedPath(appContext, song) }
                val outcome = try {
                    runDownload(appContext, song, host, track, tier, losslessOnly = true)
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "Lossless copy request ended before completion", error)
                    DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.OTHER))
                } finally {
                    PluginRoutes.endDownload(track.spotishitTrackId)
                }
                val upgraded = withContext(Dispatchers.IO) {
                    if (outcome !is DownloadResult.Saved) return@withContext false
                    val after = savedPath(appContext, song)
                    // The lookup index drops the replaced file at once, so the song is not counted twice.
                    if (before != null && before != after) DownloadRecognition.forgetFiles(appContext, listOf(before))
                    com.music.spotui.downloads.DownloadSources.formatOfFile(appContext, after)?.second == true
                }
                val signIn = (outcome as? DownloadResult.Failed)?.signInNeeded?.takeIf { !upgraded }
                Log.i(
                    TAG,
                    "lossless copy of '${song.title}': " + when {
                        upgraded -> "saved"
                        signIn != null -> "$signIn needs its sign-in renewed, saved file kept"
                        else -> "none found, saved file kept"
                    },
                )
                withContext(Dispatchers.Main) {
                    if (!reported.compareAndSet(false, true)) return@withContext
                    if (outcome is DownloadResult.Failed) SongPlayer.lastDownloadError = outcome.message
                    done(upgraded, signIn?.let { "$it needs you to sign in again · kept the saved file" })
                    if (upgraded) SongPlayer.onDownloadsChanged?.invoke()
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                // Stopped by the listener: the song keeps its saved file.
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (reported.compareAndSet(false, true)) done(false, null)
                }
                throw error
            } finally {
                running.remove(song.url, coroutineContext[Job])
            }
        }
        job.invokeOnCompletion {
            if (!reported.compareAndSet(false, true)) return@invokeOnCompletion
            PluginRoutes.endDownload(track.spotishitTrackId)
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(false, null) }
        }
        running[song.url] = job
        job.start()
        return true
    }

    /** The saved file of [song] from the download index, else from the music folder scan. */
    private fun savedPath(context: Context, song: SongsModel): String? =
        downloadedPathForQuery(context, song.url)
            ?: DownloadRecognition.recognizedPath(context, song, null, false)?.takeIf { it.isNotBlank() }

    /** How a plugin download request ended. */
    private sealed class DownloadResult {
        object Saved : DownloadResult()

        /** A finished transfer that is not saved anywhere yet. */
        class Fetched(val outcome: DownloadOutcome) : DownloadResult()

        /** [signInNeeded] names a source that refused because its sign-in has to be renewed. */
        class Failed(val message: String, val signInNeeded: String? = null, val nobodyHasIt: Boolean = false) : DownloadResult()
    }

    /**
     * Gets a file of [song] for a place other than the phone's music, from the sources in the
     * Downloads order that [accepts] allows or from [only] one of them. Tells [progress] how many bytes
     * of all came and [step] what is done meanwhile. A download that the listener follows [waits] for a
     * source that takes no requests at the moment. ALAC is already stored as FLAC. The file belongs to
     * the caller. A failure names its reason. A search that goes on after it was stopped passes the
     * [earlier] answers, which are completed here. A song that is asked for [alone] stands before those
     * of lists.
     */
    internal suspend fun fetchFile(
        context: Context,
        song: SongsModel,
        tier: String,
        losslessOnly: Boolean,
        accepts: (providerId: String) -> Boolean,
        only: String? = null,
        waits: Boolean = false,
        step: (DownloadStep) -> Unit = {},
        earlier: EarlierAnswers = EarlierAnswers(),
        alone: Boolean = false,
        progress: (came: Long, all: Long) -> Unit,
    ): Result<DownloadOutcome> {
        val host = PluginRoutes.host() ?: return Result.failure(IOException(DownloadRules.message(DownloadRules.Failure.UNAVAILABLE)))
        val appContext = context.applicationContext
        sweepStaleStaging(appContext)
        val refused = PluginRoutes.savingSourceIds().filterNotTo(HashSet(), accepts) + ProviderDefaults.DIRECT_ID
        val request = FileRequest(song, host, PluginRoutes.descriptor(song, tier, pinned = false), tier, losslessOnly, refused, only, waits, step, progress, earlier, alone)
        return when (val result = fetch(appContext, request)) {
            is DownloadResult.Fetched -> Result.success(asFlac(result.outcome, song).outcome)
            is DownloadResult.Failed -> Result.failure(if (result.nobodyHasIt) NobodyHasSong() else IOException(result.message))
            DownloadResult.Saved -> Result.failure(IOException(DownloadRules.message(DownloadRules.Failure.OTHER)))
        }
    }

    /** What is asked for a file of one song; the sources [refused] are left out, and all but [only] one when it is given. */
    private class FileRequest(
        val song: SongsModel,
        val host: PluginHost,
        val track: TrackDescriptor,
        val tier: String,
        val losslessOnly: Boolean,
        val refused: Set<String> = emptySet(),
        val only: String? = null,
        val waits: Boolean = true,
        val step: (DownloadStep) -> Unit = { SongPlayer.downloadStep(song.url, it) },
        val progress: (came: Long, all: Long) -> Unit = { came, all -> SongPlayer.updateDownloadProgress(song.url, came, all) },
        val answers: EarlierAnswers = EarlierAnswers(),
        val alone: Boolean = false,
    )

    /** Runs one download request of the phone: the song from Drive or a source, and its save. */
    private suspend fun runDownload(
        appContext: Context,
        model: SongsModel,
        host: PluginHost,
        track: TrackDescriptor,
        tier: String,
        losslessOnly: Boolean,
    ): DownloadResult {
        val identity = runCatching { PluginRoutes.resolveIdentity(track) }.getOrNull()
        val bestIsrc = identity?.isrc?.takeIf { it.isNotBlank() } ?: track.isrc
        // A download again (the song menu or its Sources sheet) always transfers a new file, even
        // when a matching file is already on the phone; one chosen source is the only one asked.
        val again = !losslessOnly && PluginRoutes.isRedownload(model.url)
        val chosen = if (losslessOnly) null else PluginRoutes.downloadOnlyFor(model.url)
        if (!losslessOnly && !again && DownloadRecognition.findMatchWithIsrc(appContext, model, bestIsrc, true) != null) {
            Log.i(TAG, "skipping plugin download for '${model.title}'; already recognized locally")
            return DownloadResult.Saved
        }
        if (com.music.spotui.library.ServerLibrary.isServer(model.url)) return fromServer(appContext, model, stagingFolder(appContext), tier)
        val request = FileRequest(model, host, track, tier, losslessOnly, alone = !losslessOnly && SongPlayer.downloadsAlone(model.url))
        // The copies of the cache and of Drive are not for a song that the listener wants from a certain source.
        val anySource = chosen == null && SongSources.keptDownload(appContext, model).isEmpty()
        val cached = if (anySource && !again) fromCache(appContext, request) else null
        val best = searchesBest(appContext, tier)
        if (anySource && !again && !best) {
            val ready = cached ?: fromDrive(appContext, request)
            if (ready != null && keep(appContext, model, ready) == DownloadResult.Saved) return DownloadResult.Saved
        }
        val result = fetch(appContext, request, earlier = cached.takeIf { best })
        return if (result is DownloadResult.Fetched) keep(appContext, model, result.outcome) else result
    }

    private fun stagingFolder(context: Context) = File(context.cacheDir, "plugin-downloads").apply { mkdirs() }

    /**
     * Whether a download looks for the best quality: every lossless source is asked and the best file
     * is kept, unless the first one is already the highest quality.
     */
    private fun searchesBest(context: Context, tier: String): Boolean =
        PluginRoutes.isLosslessTier(tier) && com.music.spotui.extensions.SourceRules.bestQuality(context)

    /** How long the song of [request] lasts by the catalog, or 0 when that is not known. */
    private suspend fun expectedMs(request: FileRequest): Long =
        request.track.durationMs.takeIf { it > 0L } ?: runCatching { PluginRoutes.resolveIdentity(request.track) }.getOrNull()?.durationMs ?: 0L

    /**
     * Asks the sources for the file of [request]. A stalled transfer is dispatched again up to
     * [DownloadRules.MAX_ATTEMPTS] times; any other failure ends the request at once.
     *
     * The request follows the identity rules of playback: for a track the catalog reports as not
     * playable the catalog sources are left out ([PluginRoutes.unplayableExclusions]), and each
     * finished file is checked by [checkDownloadedFile]. A request for a lossless file only leaves
     * out the sources that cannot deliver lossless audio too. A search for the best file starts with
     * the [earlier] one, when there is one.
     */
    private suspend fun fetch(appContext: Context, request: FileRequest, earlier: DownloadOutcome? = null): DownloadResult {
        val model = request.song
        val host = request.host
        val track = request.track
        val tier = request.tier
        val losslessOnly = request.losslessOnly
        val chosen = if (losslessOnly) null else request.only ?: PluginRoutes.downloadOnlyFor(model.url)
        if (chosen != null) Log.i(TAG, "download of '${model.title}' asks only $chosen")
        val expectedMs = expectedMs(request)
        val sources = PluginRoutes.downloadSourceIds(tier)
        val unplayable = PluginRoutes.unplayableExclusions(model)
        if (unplayable.isNotEmpty()) {
            Log.i(TAG, "'${model.title}' is not playable in the catalog; its download leaves out the catalog sources")
        }
        // A source that the order of this quality leaves out can be kept, as it can be chosen.
        val kept = SongSources.keptDownload(appContext, model).takeIf {
            !losslessOnly && it !in unplayable && it !in request.refused && it !in request.answers.without() &&
                (it in sources || it in PluginRoutes.savingSourceIds())
        }
        val turn = DownloadTurn(chosen?.takeIf { it !in request.refused }, kept)
        val staging = stagingFolder(appContext)
        DownloadTrackInfo.lookAhead(model.spotifyTrackId)
        val bestSearch = searchesBest(appContext, tier)
        if (bestSearch) Log.i(TAG, "download of '${model.title}' searches every lossless source for the best file")
        // Without the best-quality search, a Lossless download takes the first lossless file. A
        // lossless source that sends a compressed file is kept as a fallback while the other
        // lossless sources are asked; the sources without lossless audio follow only when none of
        // them has a lossless file (the dispatcher asks lossless sources first at this tier).
        val rank: (suspend (DownloadOutcome) -> com.music.spotui.plugin.host.dispatch.DownloadRank?)? = when {
            bestSearch -> { outcome -> DownloadQualityRank.read(appContext, outcome) }
            PluginRoutes.isLosslessTier(tier) && !losslessOnly -> { outcome -> DownloadQualityRank.firstLossless(outcome) }
            else -> null
        }
        var attempt = 0
        while (true) {
            attempt++
            val only = turn.only
            val excluded = if (only != null) {
                sources.filterTo(HashSet()) { it != only }
            } else {
                unplayable + request.refused + request.answers.without() + if (losslessOnly) PluginRoutes.lossySourceIds() else emptySet()
            }
            when (val result = host.dispatcher.startDownload(
                track, staging, preferredQuality = tier,
                preferredProviderId = only,
                onProgress = { request.progress(it.bytesWritten, it.totalBytes) },
                excludedProviderIds = excluded,
                verify = { outcome -> checkDownloadedFile(model, host, track, expectedMs, outcome, losslessOnly) },
                rank = rank,
                busy = if (request.waits) BusySources.AWAITED else BusySources.REPORTED,
                onStep = {
                    request.answers.note(it)
                    request.step(it)
                },
                earlier = earlier,
                alone = request.alone,
            )) {
                is PluginHostResult.Success -> {
                    Log.i(TAG, "plugin download for '${model.title}' tier=$tier served by ${result.value.providerId}")
                    return DownloadResult.Fetched(result.value)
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
                    if (turn.next()) {
                        Log.i(TAG, "$only had no file for '${model.title}'; the usual order follows")
                        attempt = 0
                        continue
                    }
                    // A download from one chosen source reports that source's own reason.
                    val error = request.answers.completed(result.error)
                    val message = chosen?.let { singleSourceReason(error) }
                        ?: DownloadFailures.reason(error, LikeQueue.offline(), com.music.spotui.downloads.DownloadSources::nameOf)
                        ?: DownloadRules.message(failure)
                    return DownloadResult.Failed(message, signInNeededBy(error), nobodyHas(error))
                }
            }
        }
    }

    /** Saves the finished transfer [outcome] of [model] and records its source. */
    private suspend fun keep(appContext: Context, model: SongsModel, outcome: DownloadOutcome): DownloadResult {
        DownloadActivity.work(model.url, DownloadBoard.Work.Saving)
        val converted = asFlac(outcome, model)
        val served = converted.outcome
        return when (saveBounded(appContext, model, served)) {
            true -> {
                // A built-in provider that saved the file itself records its own source.
                if (!served.committed) {
                    com.music.spotui.downloads.DownloadSources.record(
                        appContext, model.url, served.providerId, served.metadata,
                        convertedFrom = converted.convertedFrom.orEmpty(),
                    )
                }
                DownloadResult.Saved
            }
            false -> DownloadResult.Failed(
                if (DownloadFailures.noRoom(appContext, served.stagingFile)) "Not enough storage"
                else DownloadRules.message(DownloadRules.Failure.SAVE_FAILED),
            )
            null -> DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.SAVE_TIMED_OUT))
        }
    }

    /**
     * [outcome] with ALAC in MP4 stored as FLAC with the same samples. This happens on this worker
     * thread and before the save, so the save, tags, record and lossless check see FLAC. The songs of
     * several downloads are converted one after the other, which keeps the processor cool.
     */
    private suspend fun asFlac(outcome: DownloadOutcome, model: SongsModel): com.music.spotui.downloads.AlacDownloadConversion.Converted {
        val job = kotlin.coroutines.coroutineContext[Job]
        try {
            return converting.withLock {
                com.music.spotui.downloads.AlacDownloadConversion.toFlac(outcome, model.title) { job?.isActive == false }
            }
        } catch (stopped: kotlinx.coroutines.CancellationException) {
            // Stopped while the songs before it were converted, so nobody takes the file.
            outcome.stagingFile?.delete()
            throw stopped
        }
    }

    private val converting = Mutex()

    /**
     * The lossless copy of the song of [request] that playing it left on the phone, as a file of its own,
     * or null without one. It takes no request to a source. Only copies of sources whose files may
     * leave the app are used ([DriveSongs.takes]); the others are asked for a file of theirs.
     */
    private suspend fun fromCache(appContext: Context, request: FileRequest): DownloadOutcome? {
        val song = request.song
        if (!PluginRoutes.isLosslessTier(request.tier)) return null
        val sources = PluginRoutes.downloadSourceIds(request.tier).filter(DriveSongs::takes) -
            PluginRoutes.unplayableExclusions(song) - PluginRoutes.switchedOffFor(appContext, song)
        val copy = CachedSong.find(appContext, song, request.tier) { it in sources } ?: return null
        val id = UUID.randomUUID().toString()
        val file = File(stagingFolder(appContext), "dl-$id.part")
        val written = runCatching { copy.writeTo(appContext, file) }.onFailure { Log.w(TAG, "'${song.title}' not read from the cache", it) }
        val about = DriveCopy.metadataOf(copy.container, copy.quality, copy.bytes, DriveCopy.kbpsOf(copy.bytes, song.durationMs))
        val outcome = DownloadOutcome(id, copy.provider, file, about)
        val fits = written.getOrDefault(false) &&
            checkDownloadedFile(song, request.host, request.track, expectedMs(request), outcome, request.losslessOnly) == null
        if (!fits) {
            file.delete()
            return null
        }
        Log.i(TAG, "download of '${song.title}' has the copy of ${copy.provider} that the phone kept")
        return outcome
    }

    /**
     * The song of [request] from the listener's Google Drive, which has it ready at full speed, or null
     * when it holds no good copy of the quality asked for.
     */
    private suspend fun fromDrive(appContext: Context, request: FileRequest): DownloadOutcome? {
        val job = kotlin.coroutines.coroutineContext[Job]
        val outcome = DriveStreams.download(
            appContext, request.song.spotifyTrackId, request.tier, stagingFolder(appContext), { job?.isActive == false }, request.progress,
        ) ?: return null
        if (checkDownloadedFile(request.song, request.host, request.track, expectedMs(request), outcome, request.losslessOnly) == null) return outcome
        outcome.stagingFile?.delete()
        return null
    }

    /** Downloads a song of a library extension, which only that extension can name a file for. */
    private suspend fun fromServer(appContext: Context, model: SongsModel, staging: File, tier: String): DownloadResult =
        com.music.spotui.library.ServerDownload.fetch(model, staging, tier) { written, total ->
            SongPlayer.updateDownloadProgress(model.url, written, total)
        }.fold(
            onSuccess = { keep(appContext, model, it) },
            onFailure = {
                Log.w(TAG, "download of '${model.title}' from its library failed: ${it.message}")
                DownloadResult.Failed(DownloadRules.message(DownloadRules.Failure.OTHER))
            },
        )

    /** The message for listeners that the source in [error] gave for refusing, or null when it gave none. */
    private fun singleSourceReason(error: PluginHostError): String? {
        val errors = when (error) {
            is PluginHostError.AllProvidersFailed -> error.attempts.map { it.error }
            else -> listOf(error)
        }
        return errors.firstNotNullOfOrNull { item ->
            when (item) {
                is PluginHostError.PluginReported -> item.pluginError.userMessage ?: item.pluginError.message
                is PluginHostError.PinnedUnavailable -> item.userMessage
                else -> item.userMessage
            }?.takeIf { it.isNotBlank() && !SongSources.namesServerStatus(it) }
        }
    }

    /** The name of the first source in [error] that refused because it needs its sign-in renewed. */
    private fun signInNeededBy(error: PluginHostError): String? {
        val reported = when (error) {
            is PluginHostError.AllProvidersFailed -> error.attempts.map { it.error }
            else -> listOf(error)
        }.filterIsInstance<PluginHostError.PluginReported>()
        val refusal = reported.firstOrNull { it.pluginError.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED }
            ?: return null
        return com.music.spotui.downloads.DownloadSources.nameOf(refusal.pluginId)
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
     * Checks a finished transfer before it is saved, with the rule playback applies to a prepared
     * stream: the length of its audio must match the catalog length of the track (see
     * [TrackIdentityCheck]). A provider whose file does not match served another recording; it is
     * recorded as such, so playback and later downloads skip it for this track, and the next
     * provider is asked. With [losslessOnly] the file must also hold lossless audio. Returns the
     * reason the file is not saved, or null when it is.
     */
    private fun checkDownloadedFile(
        model: SongsModel,
        host: PluginHost,
        track: TrackDescriptor,
        expectedMs: Long,
        outcome: DownloadOutcome,
        losslessOnly: Boolean,
    ): PluginHostError? {
        val file = outcome.stagingFile ?: return null
        val providerId = outcome.providerId
        val name = com.music.spotui.downloads.DownloadSources.nameOf(providerId)
        if (losslessOnly && !DownloadFileCheck.lossless(file, outcome.metadata)) {
            Log.i(TAG, "download of '${model.title}' from $providerId is not lossless; asking the next source")
            return notSaved(providerId, "$name sent a compressed file, not a lossless one")
        }
        val actualMs = DownloadFileCheck.lengthMs(file)
        val catalogSource = PluginRoutes.isCatalogSource(providerId)
        if (!TrackIdentityCheck.lengthMismatch(expectedMs, actualMs, catalogSource)) return null
        Log.w(
            TAG,
            "download of '${model.title}' from $providerId lasts ${actualMs / 1000} s but the track lasts " +
                "${expectedMs / 1000} s (catalogSource=$catalogSource); asking the next source",
        )
        host.dispatcher.reportWrongTrack(providerId, track)
        return notSaved(providerId, "$name sent a different recording (${actualMs / 1000} s, the song is ${expectedMs / 1000} s)")
    }

    private fun notSaved(providerId: String, message: String): PluginHostError =
        PluginHostError.PluginReported(
            providerId,
            com.music.spotui.plugin.api.v1.PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = message),
        )

    /**
     * Commits a finished transfer on its own thread and waits at most [DownloadRules.SAVE_LIMIT_MS].
     * Returns true or false for the result, or null when the save did not finish in time. A save
     * that finishes after the limit is logged and its result is not reported to the row.
     */
    private suspend fun saveBounded(appContext: Context, model: SongsModel, outcome: DownloadOutcome): Boolean? {
        val job = kotlin.coroutines.coroutineContext[Job]
        if (job != null && !job.isActive) return null
        val done = CompletableDeferred<Boolean>()
        val worker = Thread({
            if (job != null && !job.isActive) {
                done.complete(false)
            } else {
                done.complete(runCatching { commitOutcome(appContext, model, outcome) }.getOrDefault(false))
            }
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
        if (!urgent) rowsOffer = RowsOffer(rawSongs, SystemClock.elapsedRealtime())
        jobs.launch {
            val tier = PluginRoutes.playbackTier(appContext)
            val directCacheWins = isDirectCacheAheadOfExtensions(appContext, tier)
            val tracks = rawSongs
                .asSequence()
                .filterNot { hasCopy(appContext, it, tier, directCacheWins) }
                .take(limit)
                .toList()
            if (tracks.isEmpty()) return@launch
            PlaybackStart.auditEvent("prefetch_dispatched_visible")
            offer(host, appContext, tracks, tier, urgent, sourceContext = "queue")
        }
    }

    /**
     * Offers [songs] to the sources that may play them: a song with a source of its own only to
     * that one, and the others in the order of the listener. An extension works on the newest offer
     * only, so the first song is among the last ones offered.
     */
    private suspend fun offer(
        host: PluginHost, context: Context, songs: List<SongsModel>, tier: String, urgent: Boolean, sourceContext: String,
    ) {
        for ((pin, group) in songs.groupBy { PluginRoutes.pinFor(context, it) }.entries.reversed()) {
            if (pin is PluginRoutes.Pin.Unrouted) continue
            val providerId = (pin as? PluginRoutes.Pin.Host)?.providerId
            val leads = group.first() === songs.first()
            host.dispatcher.dispatchPrefetch(
                tracks = group.map { PluginRoutes.descriptor(it, tier, pinned = providerId != null) },
                urgent = urgent && leads,
                sourceContext = if (leads || sourceContext != PluginDispatcher.QUEUE_NEXT) sourceContext else "queue",
                enrichIdentity = false,
                pinnedProviderId = providerId,
            )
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
        val currentIndex = SongPlayer.occurrence(songs, id)
        if (currentIndex < 0) return
        val tail = if (currentIndex >= 0) songs.drop(currentIndex + 1) else songs
        if (tail.isEmpty()) return
        val appContext = context.applicationContext
        nextEnded = false
        jobs.launch {
            val tier = PluginRoutes.playbackTier(appContext)
            val directCacheWins = isDirectCacheAheadOfExtensions(appContext, tier)
            val queueBudgetAllowed = com.music.spotui.cache.BackgroundBudget.allows(
                appContext,
                com.music.spotui.cache.BackgroundBudget.Work.QUEUE,
            )
            val nextLimit = if (queueBudgetAllowed) MAX_NEXT_PREFETCH_TRACKS else 1
            // Only the songs that play soon count. Looking further for one that has no copy yet would
            // start the extension with each song of a list that is saved but for its end.
            val tracks = tail.take(nextLimit).filterNot { hasCopy(appContext, it, tier, directCacheWins) }
            if (tracks.isEmpty()) return@launch
            // When the predictive playback cache is active it already caches the immediate next
            // track (Tier.NEXT) into PlaybackCache. Passing urgent=false here lets extensions
            // warm cached-key items for free without firing duplicate license requests alongside
            // PredictiveCache (which can trigger HTTP 429 on Spotify's license endpoint).
            val predictiveActive = com.music.spotui.cache.CacheSettings.smartPrefetch(appContext) &&
                com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled(appContext)
            PlaybackStart.auditEvent("prefetch_dispatched_next")
            offer(
                host, appContext, tracks, tier,
                urgent = !predictiveActive,
                sourceContext = PluginDispatcher.QUEUE_NEXT,
            )
        }
    }

    override fun stopPreparing() {
        rowsEnded = rowsOffer?.takeIf { SystemClock.elapsedRealtime() - it.atMs < ROWS_PREPARING_MS }?.songs.orEmpty()
        nextEnded = true
        jobs.launch { host.dispatcher.cancelAllPrefetches() }
    }

    override fun prepareAgain(context: Context) {
        val rows = rowsEnded
        rowsEnded = emptyList()
        if (rows.isNotEmpty()) prefetch(rows, context, urgent = false)
    }

    override fun nextOfferEnded(): Boolean = nextEnded

    private fun isDirectCacheAheadOfExtensions(context: Context, tier: String): Boolean {
        return tier == PluginContract.Quality.DATA_SAVER ||
            tier == PluginContract.Quality.HIGH ||
            PluginRoutes.sourceRows(context, tier).firstOrNull()?.providerId == ProviderDefaults.DIRECT_ID
    }

    /** Whether a tap on [song] plays a copy on the phone or in Google Drive, so that no source prepares it. */
    private fun hasCopy(context: Context, song: SongsModel, tier: String, directCacheWins: Boolean): Boolean {
        val download = PlaybackOfflineLibrary.savedPath(context, song, downloadedPathForQuery(context, song.url))
        // A local file that only its own copy can play is not offered to the sources either.
        if (!download.isNullOrEmpty() || PlaylistFiles.needsOwnCopy(song.url)) return true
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
        return DrivePlayback.ahead(context, song) != null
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
        val song = SongsModel(
            // The number by which a tapped result is known, for the copies on the phone.
            id = "track:$id".hashCode() and Int.MAX_VALUE,
            title = title.orEmpty(), album = album.orEmpty(), singer = artists.orEmpty(), coverUri = "",
            url = uri, spotifyTrackId = id, durationMs = durationMs,
        )
        val immediateBatch: List<SongsModel>? = synchronized(pendingSearchLock) {
            pendingSearchSongs.add(song)
            if (pendingSearchSongs.size >= SEARCH_BATCH_IMMEDIATE_LIMIT) {
                pendingSearchSongs.toList().also { pendingSearchSongs.clear() }
            } else {
                searchFlushJob?.cancel()
                searchFlushJob = jobs.launch {
                    kotlinx.coroutines.delay(SEARCH_COALESCE_MS)
                    flushPendingSearchSongs()
                }
                null
            }
        }
        if (immediateBatch != null) {
            flushSearchBatch(immediateBatch)
        }
    }

    private fun flushPendingSearchSongs() {
        val batch = synchronized(pendingSearchLock) {
            if (pendingSearchSongs.isEmpty()) return
            pendingSearchSongs.toList().also { pendingSearchSongs.clear() }
        }
        flushSearchBatch(batch)
    }

    private fun flushSearchBatch(songs: List<SongsModel>) {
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
        rowsOffer = RowsOffer(songs, SystemClock.elapsedRealtime())
        jobs.launch {
            val tier = PluginRoutes.playbackTier(ctx)
            val directCacheWins = isDirectCacheAheadOfExtensions(ctx, tier)
            val offered = songs.filterNot { hasCopy(ctx, it, tier, directCacheWins) }
                .take(com.music.spotui.cache.BackgroundBudget.visibleRows(budget, songs.size))
            if (offered.isEmpty()) return@launch
            PlaybackStart.auditEvent("prefetch_dispatched_search")
            offer(host, ctx, offered, tier, urgent = false, sourceContext = "search")
        }
    }

    /**
     * Stores a completed staged file in the folder the listener chose for downloads, or in the app's
     * download folder through the shipped commit.
     */
    private fun commitOutcome(appContext: Context, song: SongsModel, outcome: DownloadOutcome): Boolean {
        if (outcome.committed) return true
        val staged = outcome.stagingFile ?: return false
        val extension = outcome.metadata.container?.takeIf { it.isNotBlank() } ?: "m4a"
        val folder = File(appContext.filesDir, "downloads").apply { mkdirs() }
        val place = File(folder, "${song.id}.$extension")
        if (DownloadFolder.takes(appContext, song, outcome.providerId)) {
            if (DownloadFolder.save(appContext, song, staged, place) != null) return true
            DownloadFolder.tellSavedOnPhone()
        }
        return commitDownload(appContext, song, staged, place) != null
    }

    private companion object {
        const val TAG: String = "SpotishitPlugins"

        /** The reason shown for a download the listener stopped. */
        const val STOPPED_MESSAGE: String = "Stopped"

        /** Operation name the host uses for the download watchdog timeout. */
        const val DOWNLOAD_WATCHDOG: String = "downloadWatchdog"

        /** Set once the staging files of an earlier process have been removed. */
        val stagingSwept = AtomicBoolean(false)

        /** Upper bound on songs offered to one prefetch batch. */
        const val MAX_PREFETCH_TRACKS: Int = 24

        /** The longest that extensions work on the rows of one offer. */
        const val ROWS_PREPARING_MS: Long = 60_000L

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

/** Every source was asked for a song and answered that it has none. */
internal class NobodyHasSong : IOException(DownloadRules.message(DownloadRules.Failure.UNAVAILABLE))

/**
 * Whether every source that [error] tells about answered that it has no such file. A source that could
 * not answer, for example without a connection, may have it at another time, and so may one that is
 * not asked for a while because it had too many requests: then nobody was asked. The same holds for
 * a source that names a failing server as the reason, whatever code it gives.
 */
internal fun nobodyHas(error: PluginHostError): Boolean =
    error is PluginHostError.AllProvidersFailed && error.attempts.isNotEmpty() && error.attempts.all { it.error.tellsNoFile }
