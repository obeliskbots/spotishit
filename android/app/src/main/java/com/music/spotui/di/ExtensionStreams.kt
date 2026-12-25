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

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.LruCache
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.drive.DriveCopies
import com.music.spotui.drive.DrivePlayback
import com.music.spotui.drive.DriveSongs
import com.music.spotui.drive.DriveStreams
import com.music.spotui.lossless.LosslessTap
import com.music.spotui.orpheon.OrpheonDash
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonTracks
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.ResolvedPlayback
import com.music.spotui.plugin.host.media.LoadingStreamDataSource
import com.music.spotui.plugin.host.media.Media3StreamSource
import com.music.spotui.plugin.host.media.ParcelFileDescriptorDataSource
import com.music.spotui.plugin.host.media.PluginStreamBridge
import com.music.spotui.plugin.host.media.ProducerLease
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.update.NetworkTimingDataSourceFactory
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "SongPlayer"

internal const val SPOTIFY_TRACK_PREFIX = "spotify:track:"

/**
 * How the streams of extensions are read and kept: where a stream continues when its cached part
 * ends, the key of its copy in the playback cache, and which copy can start a song without asking
 * the extension.
 *
 * It knows songs only through [songOf], which finds the song of a playback query, and asks
 * [isCurrentRequest] whether a request is still the one that plays. Copies and removals run in
 * [scope].
 */
internal class ExtensionStreams(
    private val scope: CoroutineScope,
    private val songOf: (query: String) -> SongsModel?,
    private val isCurrentRequest: (query: String, token: Long) -> Boolean,
) {
    /** The addresses extensions gave lately, by track, extension and quality. */
    private val recentPluginUrls = LruCache<Triple<String, String, String>, StreamResult>(256)

    /** The copies of extension files that are running, by cache key. */
    private val activeFdMirrors = ConcurrentHashMap<String, Job>()

    /**
     * Keeps the address an extension gave, so that the song can start from it again. The opening
     * that was sent along is left out, because it is read once.
     */
    private fun rememberAddress(canonicalTrack: String, providerId: String, tier: String, stream: StreamResult) {
        recentPluginUrls.put(Triple(canonicalTrack, providerId, tier), stream.copy(introPrefixFd = null, introPrefixBytes = 0))
    }

    /** Forgets every address whose stream is stored under [key]. */
    fun forgetAddresses(key: String) {
        for ((route, stream) in recentPluginUrls.snapshot()) {
            if (pluginMediaKey(route.first, route.second, route.third, stream) == key) recentPluginUrls.remove(route)
        }
    }

    /**
     * Keeps what makes [stream] start at once next time: its address, or a copy of the file that an
     * extension hands over as a descriptor.
     */
    fun keepForReplay(
        appContext: Context,
        key: String,
        query: String,
        song: SongsModel,
        providerId: String,
        tier: String,
        stream: StreamResult,
        source: Media3StreamSource,
    ) {
        val canonicalTrack = canonicalPluginTrackKey(query, song)
        if (stream.transportType == PluginContract.TransportType.URL &&
            !DeferredStreamDataSource.isPlaceholder(stream.streamUrl)
        ) {
            rememberAddress(canonicalTrack, providerId, tier, stream)
        } else if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && stream.seekable) {
            mirrorSeekableFdToPlaybackCache(appContext, key, stream, source.mediaItem.localConfiguration?.uri, providerId)
        }
    }

    /**
     * The upstream for a bridged plugin stream. A stream served from the playback cache before
     * its address is known (see [recentPluginStream]) gets an upstream that asks the provider for
     * a current address when playback reaches the first byte that is not cached. When the song
     * starts [midway], that is the first byte it plays, so the provider is asked at once.
     */
    fun pluginUpstream(
        appContext: Context,
        query: String,
        song: SongsModel,
        providerId: String,
        tier: String,
        stream: StreamResult,
        source: Media3StreamSource,
        token: Long = -1L,
        onDeferredCreated: ((DeferredStreamDataSource.Factory) -> Unit)? = null,
        cacheReliable: Boolean = true,
        midway: Boolean = false,
    ): DataSource.Factory {
        if (!DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) {
            return NetworkTimingDataSourceFactory(source.dataSourceFactory, "plugin-stream")
        }
        val expected = stream.audio?.contentLengthBytes ?: -1L
        val key = pluginMediaKey(query, providerId, tier, stream, song)
        if (cacheReliable && key != null && PlaybackCache.isFullyCached(appContext, key)) {
            return PlaceholderDataSource.FACTORY
        }
        val resolver = resolver@{
            if (token >= 0L && !isCurrentRequest(query, token)) return@resolver null
            // Only Drive has the rest of its own copy; the source's stream is another file.
            if (key != null && DriveSongs.owns(key)) {
                return@resolver DriveStreams.open(appContext, key)
            }
            val descriptor = PluginRoutes.descriptor(song, tier, pinned = true)
            val orpheon = OrpheonRuntime.streamProvider(providerId)
            if (orpheon != null) {
                // The song is known to be available from this provider (its bytes are cached), so
                // the request skips the miss and circuit checks that protect unpinned taps.
                val result = runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(15_000L) { orpheon.resolveStream(descriptor, null) }
                }
                throwIfServerFailed(result)
                val fresh = (result as? PluginHostResult.Success)?.value ?: return@resolver null
                val address = DeferredStreamDataSource.Resolved.of(fresh) ?: return@resolver null
                rememberAddress(canonicalPluginTrackKey(query, song), providerId, tier, fresh)
                return@resolver address
            }
            val host = PluginRoutes.host() ?: return@resolver null
            val answer = runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(20_000L) {
                    host.dispatcher.resolvePlayback(
                        track = descriptor,
                        interactiveTap = true,
                        pinnedProviderId = providerId,
                        enrichIdentity = false,
                        isCurrent = { token < 0L || isCurrentRequest(query, token) },
                        cachedStream = { _, _ -> null },
                    )
                }
            }
            throwIfServerFailed(answer)
            val resolved = answer as? PluginHostResult.Success ?: return@resolver null
            val fresh = resolved.value.streamResult ?: return@resolver null
            if (fresh.transportType == PluginContract.TransportType.URL) {
                runCatching { fresh.streamFd?.close() }
                runCatching { fresh.introPrefixFd?.close() }
                return@resolver DeferredStreamDataSource.Resolved.of(fresh)
            }
            val bridged = host.streamBridge.bridge(
                pluginId = providerId,
                streamResult = fresh,
                title = song.title,
                artist = song.singer,
                coverUri = song.coverUri,
                album = song.album,
            ) as? PluginHostResult.Success ?: run {
                runCatching { fresh.streamFd?.close() }
                runCatching { fresh.introPrefixFd?.close() }
                return@resolver null
            }
            val length = resolveStreamLength(fresh)
            DeferredStreamDataSource.Resolved(
                contentLength = length,
                customDataSource = bridged.value.dataSourceFactory.createDataSource(),
                onClose = { bridged.value.close() },
            )
        }
        val deferred = DeferredStreamDataSource.Factory(
            label = song.title.ifBlank { query },
            resolver = resolver,
            expectedLength = expected,
            onLengthMismatch = {
                if (key != null) removeWrongCopy(appContext, key, expected)
            },
            // Start resolving the rest of the track shortly after the cached intro begins playing
            // so playback transitions seamlessly past the intro with no mid-track stall.
            lookAhead = token >= 0L,
            startDelayMs = if (midway) 0L else DeferredStreamDataSource.DEFAULT_EARLY_DELAY_MS,
        )
        onDeferredCreated?.invoke(deferred)
        return NetworkTimingDataSourceFactory(deferred, "plugin-deferred")
    }

    /**
     * Reports an [answer] that did not come, or that names a failing server, as an interruption: the
     * source may have the rest of the song later, unlike one that answers that it has none.
     */
    private fun throwIfServerFailed(answer: PluginHostResult<*>?) {
        val failed = answer == null || answer is PluginHostResult.Failure && PlaybackRecoveryPolicy.isPassingPluginError(answer.error)
        if (failed) throw IOException("The source did not answer")
    }

    /**
     * True when the playback cache holds enough of [providerId]'s stream of [song] to start it.
     * An external extension's copy may be stored under the asset name the extension gave it
     * rather than the default one, so the same search the tap's cached start uses
     * ([recentPluginStream]) decides when the default key holds nothing. Blocking: call off the
     * main thread.
     */
    fun firstSourceIntroCached(appContext: Context, song: SongsModel, providerId: String, tier: String): Boolean {
        if (!isSpotifyPlaybackCacheEnabled(appContext)) return false
        if (providerId == ProviderDefaults.DIRECT_ID) return false
        val spotifyId = song.spotifyTrackId.takeIf { it.length == 22 } ?: return false
        val canonicalTrack = "$SPOTIFY_TRACK_PREFIX$spotifyId"
        val orpheon = providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)
        val key = if (orpheon) {
            val provider = OrpheonRuntime.streamProvider(providerId) ?: return false
            val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
            PlaybackCache.extensionKey(providerId, tier, canonicalTrack, provider.assetKey(descriptor))
        } else {
            val asset = PlaybackCache.externalAssetKey(providerId, tier, spotifyId)
            PlaybackCache.extensionKey(providerId, tier, canonicalTrack, asset)
        }
        if (PlaybackCache.hasInstantStart(appContext, key)) return true
        if (orpheon) return false
        return runCatching { recentPluginStream(appContext, canonicalTrack, providerId, tier) }.getOrNull() != null
    }

    private fun resolveStreamLength(stream: StreamResult): Long {
        val declared = stream.audio?.contentLengthBytes ?: -1L
        if (declared > 0L) return declared
        val growing = stream.extras.getBoolean(
            PluginStreamBridge.EXTRA_PROGRESSIVE_FD,
            false,
        )
        if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && !growing) {
            return runCatching { stream.streamFd?.statSize ?: -1L }.getOrDefault(-1L)
        }
        return -1L
    }

    /**
     * Removes the cached copy under [key] that playback found wrong (a recording of another
     * length, a malformed file, a stream that no longer matches it). The removal runs in the
     * background through PlaybackCache.removeCopy: the copy stays while a player holds it, and a
     * copy written under [key] since this decision, one of another length than [knownLength],
     * stays as well. Main thread.
     */
    fun removeWrongCopy(
        appContext: Context,
        key: String,
        knownLength: Long = PlaybackCache.contentLength(appContext, key),
    ) {
        scope.launch(Dispatchers.IO) {
            PlaybackCache.removeCopy(appContext, key, expectedLength = knownLength)
        }
    }

    /**
     * Checks the cached bytes of [key] against [stream] and records its length and format
     * metadata. Returns false when a different copy under [key] is in use elsewhere (see
     * PlaybackCache.admitStream); the stream then plays without being cached under [key].
     */
    fun preparePluginCacheKey(appContext: Context, key: String, stream: StreamResult): Boolean {
        if (DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) return true
        val length = resolveStreamLength(stream)
        if (!PlaybackCache.admitStream(appContext, key, length)) return false
        PlaybackCache.recordStreamMetadata(
            context = appContext,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
            pipeOnly = stream.transportType == PluginContract.TransportType.PIPE_FD && !stream.seekable,
        )
        return true
    }

    /**
     * Copies a seekable-FD extension stream into [PlaybackCache] on a
     * background thread using a duplicated descriptor, so the full track is cached for future
     * zero-IPC replays even if playback is paused or skipped early.
     *
     * While the extension [providerId] is still writing the file, the copy holds its own bounded
     * lease on the extension's binding, so a skip that closes the player's stream source (and its
     * lease) does not let the binding manager unbind the extension in the middle of the copy. The
     * lease ends when the file reaches its declared length, when it stops growing, or when the
     * copy ends.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun mirrorSeekableFdToPlaybackCache(
        appContext: Context,
        key: String,
        stream: StreamResult,
        uri: Uri?,
        providerId: String,
    ) {
        if (uri == null || PlaybackCache.isFullyCached(appContext, key)) return
        val existing = activeFdMirrors[key]
        if (existing?.isActive == true) return
        val dupFd = runCatching { stream.streamFd?.dup() }.getOrNull() ?: return
        val length = resolveStreamLength(stream)
        val growing = length > 0L && stream.extras.getBoolean(
            PluginStreamBridge.EXTRA_PROGRESSIVE_FD,
            false,
        )
        val lease = if (growing) mirrorLease(providerId) else null
        // Started only after it is registered and its completion handler is installed, so the
        // handler always finds its own entry, also for a copy cancelled before it starts.
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                // Give ExoPlayer a brief uncontested head start on the initial chunks.
                delay(1_200L)
                if (PlaybackCache.isFullyCached(appContext, key)) return@launch
                val cache = PlaybackCache.cache(appContext)
                val upstream = ParcelFileDescriptorDataSource(
                    parcelFileDescriptor = dupFd,
                    seekable = true,
                    declaredLengthBytes = if (length > 0L) length else C.LENGTH_UNSET.toLong(),
                    closeFdOnClose = false,
                    growing = growing,
                    producerLease = lease,
                )
                val cacheSource = CacheDataSource(
                    cache,
                    upstream,
                    FileDataSource(),
                    PlaybackCache.sinkFactory(cache).createDataSink(),
                    CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
                    null,
                )
                val spec = DataSpec.Builder()
                    .setUri(uri)
                    .setKey(key)
                    .setPosition(0L)
                    .setLength(if (length > 0L) length else C.LENGTH_UNSET.toLong())
                    .build()
                CacheWriter(cacheSource, spec, null, null).cache()
                var cached = PlaybackCache.cachedPrefixBytes(appContext, key)
                // If ExoPlayer briefly held a cache-fragment write lock while actively streaming,
                // run follow-up passes so any remaining fragments are committed cleanly.
                var pass = 0
                while (length > 0L && cached < length && pass < 2) {
                    pass++
                    delay(1_500L)
                    if (PlaybackCache.isFullyCached(appContext, key)) break
                    runCatching { CacheWriter(cacheSource, spec, null, null).cache() }
                    cached = PlaybackCache.cachedPrefixBytes(appContext, key)
                }
                if (length <= 0L && cached > 0L) {
                    PlaybackCache.recordContentLength(appContext, key, cached)
                }
                if (PlaybackCache.isFullyCached(appContext, key)) {
                    PlaybackCache.evictDuplicateProviders(
                        appContext,
                        PlaybackCache.spotifyIdOf(key),
                        key,
                    )
                    PlaybackCache.notifyCacheUpdated()
                }
                Log.i(TAG, "cached extension FD stream key=$key (${cached / 1024} KB)")
                PlaybackCache.scheduleSweep()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                Log.d(TAG, "extension FD cache mirror skipped for $key: ${error.javaClass.simpleName}")
            } finally {
                runCatching { dupFd.close() }
            }
        }
        activeFdMirrors[key] = job
        // Runs also when the copy is cancelled before it starts, so the entry, the duplicate
        // descriptor and the binding hold are released either way (closing the descriptor again
        // does nothing). Only this copy's own entry is removed, never a newer copy of the key.
        job.invokeOnCompletion {
            activeFdMirrors.remove(key, job)
            runCatching { dupFd.close() }
            lease?.release()
        }
        job.start()
    }

    /**
     * A hold on the binding of the extension [providerId] for a copy of a file it is still
     * writing, limited to [PluginStreamBridge.GROWING_LEASE_MAX_MS].
     * Null when the extension is not bound (nothing to keep) or the host has not started.
     */
    private fun mirrorLease(providerId: String): ProducerLease? = runCatching {
        val manager = SpotishitPlugins.host?.bindingManager ?: return@runCatching null
        // One call checks the binding and takes the hold, so a session that ends in between is
        // never replaced by a later one that cannot supply this file.
        val hold = manager.holdLeaseIfBound(
            providerId,
            PluginStreamBridge.GROWING_LEASE_MAX_MS,
        ) ?: return@runCatching null
        ProducerLease(hold)
    }.getOrNull()

    /** A cache-backed data source factory that writes through the shared playback cache. */
    fun pluginCacheFactory(appContext: Context, upstream: DataSource.Factory): CacheDataSource.Factory {
        val cache = PlaybackCache.cache(appContext)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(PlaybackCache.sinkFactory(cache))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** True when an extension answered with an HLS playlist address. */
    private fun isHlsPluginStream(stream: StreamResult): Boolean =
        stream.transportType == PluginContract.TransportType.URL &&
            PluginStreamBridge.isHlsStream(stream.streamUrl, stream.audio?.mimeType)

    /** True when an extension answered with a DASH manifest (see `OrpheonDash`). */
    private fun isDashPluginStream(stream: StreamResult): Boolean =
        stream.transportType == PluginContract.TransportType.URL &&
            PluginStreamBridge.isDashStream(stream.streamUrl, stream.audio?.mimeType)

    /**
     * Media source for an extension's URL stream: HLS and DASH are read from their segments,
     * anything else as one progressive file. A DASH manifest arrives inline as a `data:` address
     * and is parsed here, so only its segments are requested over the network.
     */
    fun pluginMediaSource(stream: StreamResult, mediaItem: MediaItem, factory: DataSource.Factory): MediaSource {
        // An error status from the extension's server hands over to the next source after one
        // retry instead of the player's long series of retries (see ExtensionStreamRetryPolicy).
        val retries = ExtensionStreamRetryPolicy()
        if (mediaItem.localConfiguration?.drmConfiguration != null || isHlsPluginStream(stream)) {
            return HlsMediaSource.Factory(factory).setLoadErrorHandlingPolicy(retries).createMediaSource(mediaItem)
        }
        if (isDashPluginStream(stream)) {
            val bytes = OrpheonDash.bytesOf(stream.streamUrl)
            if (bytes != null) {
                val manifest = DashManifestParser()
                    .parse(Uri.parse("https://dash.manifest.invalid/"), ByteArrayInputStream(bytes))
                return DashMediaSource.Factory(factory)
                    .setLoadErrorHandlingPolicy(retries)
                    .createMediaSource(manifest, mediaItem)
            }
        }
        return ProgressiveMediaSource.Factory(whileLoading(stream, factory))
            .setLoadErrorHandlingPolicy(retries)
            .createMediaSource(mediaItem)
    }

    /** [factory], made seekable for a pipe whose extension knows only how long the song is at most. */
    private fun whileLoading(stream: StreamResult, factory: DataSource.Factory): DataSource.Factory {
        val atMost = stream.extras.getLong(PluginStreamBridge.EXTRA_LENGTH_AT_MOST, 0L)
        val lengthKnown = (stream.audio?.contentLengthBytes ?: 0L) > 0L
        if (stream.transportType != PluginContract.TransportType.PIPE_FD || lengthKnown || atMost <= 0L) return factory
        return LoadingStreamDataSource.Factory(factory, atMost)
    }

    /**
     * Keeps the opening of a FLAC or ALAC pipe stream that the playback cache does not store, so
     * the lossless check can read it (see [LosslessTap]). The stream is
     * registered under a result key made of the source, quality, track and the stream's announced
     * sample rate and bit depth, which stays the same when the song plays again. Other streams
     * get [upstream] unchanged.
     */
    fun losslessTap(
        appContext: Context,
        upstream: DataSource.Factory,
        stream: StreamResult,
        source: Media3StreamSource,
        providerId: String,
        tier: String,
        query: String,
        song: SongsModel?,
    ): DataSource.Factory {
        if (stream.transportType != PluginContract.TransportType.PIPE_FD) return upstream
        val audio = stream.audio ?: return upstream
        if (!LosslessTap.wanted(audio.mimeType, audio.codec, audio.container)) return upstream
        val key = PlaybackCache.extensionKey(
            providerId,
            tier,
            canonicalPluginTrackKey(query, song),
            "pipe:${audio.sampleRateHz}:${audio.bitDepth}",
        )
        return LosslessTap.wrap(appContext, upstream, source.mediaItem.localConfiguration?.uri, key)
    }

    fun pluginMediaKey(
        query: String,
        provider: String,
        tier: String,
        stream: StreamResult,
        song: SongsModel? = songOf(query),
    ): String? {
        // A pipe stream has no seekable file behind it; it is cached only when the extension
        // names a stable key for the file it sends. The playback cache then holds the bytes the
        // player reads, so the lossless check can read them, and a later seekable copy of the
        // same file uses the same key.
        if (!stream.seekable && stream.transportType != PluginContract.TransportType.PIPE_FD) return null
        // An HLS playlist or a DASH manifest is read as many files, so it has no single cache key.
        if (isHlsPluginStream(stream) || isDashPluginStream(stream)) return null
        val canonicalTrack = canonicalPluginTrackKey(query, song)
        val asset = when (stream.transportType) {
            PluginContract.TransportType.URL ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: stream.streamUrl?.takeIf { it.isNotBlank() }
                    ?: return null
            PluginContract.TransportType.SEEKABLE_FD ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: PlaybackCache.externalAssetKey(
                        provider,
                        tier,
                        canonicalTrack.removePrefix(SPOTIFY_TRACK_PREFIX),
                    )
            PluginContract.TransportType.PIPE_FD ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: return null
            else -> return null
        }
        return PlaybackCache.extensionKey(provider, tier, canonicalTrack, asset)
    }

    fun recentPluginStream(
        context: Context,
        query: String,
        provider: String,
        tier: String,
        completeOnly: Boolean = false,
    ): StreamResult? {
        if (!isSpotifyPlaybackCacheEnabled(context)) return null
        val cache = PlaybackCache.cache(context)
        val song = songOf(query)
        val canonicalTrack = canonicalPluginTrackKey(query, song)
        val stream = recentPluginUrls.get(Triple(canonicalTrack, provider, tier))
            ?: recentPluginUrls.get(Triple(query, provider, tier))
        if (stream != null) {
            val key = pluginMediaKey(query, provider, tier, stream, song) ?: return null
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (length > 0L && cache.isCached(key, 0L, length)) return stream
            val fresh = stream.expiresAtEpochMs > System.currentTimeMillis() + 30_000L
            if (!completeOnly && fresh && cache.isCached(key, 0L, 128L * 1024L)) return stream
        }
        // Persistent playback-cache start for Orpheon extensions. After an app or device restart
        // the in-memory address list above is empty, but the media cache still holds the bytes.
        // A still-valid verified address from the provider is used directly; otherwise, when at
        // least the opening of the song is cached, playback starts from the cache at once and the
        // address is resolved when playback reaches the first byte that is not cached.
        if (provider.startsWith("orpheon.")) {
            val trackId = song?.spotifyTrackId?.takeIf { it.isNotBlank() }
                ?: canonicalTrack.removePrefix(SPOTIFY_TRACK_PREFIX)
            val extId = provider.removePrefix("orpheon.")
            val asset = "$extId|$trackId|${OrpheonTracks.quality(tier)}"
            val key = PlaybackCache.extensionKey(provider, tier, canonicalTrack, asset)
            val prefix = PlaybackCache.cachedPrefixBytes(context, key)
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (completeOnly) {
                if (length <= 0L || prefix < length) return null
            } else if (prefix < PlaybackCache.INSTANT_START_BYTES) return null
            if (song != null && (length <= 0L || prefix < length)) {
                val verified = OrpheonRuntime.streamProvider(provider)
                    ?.cachedStream(PluginRoutes.descriptor(song, tier, pinned = false))
                if (verified != null && verified.transportType == PluginContract.TransportType.URL) return verified
            }
            val extras = Bundle().apply {
                putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, asset)
            }
            return StreamResult(
                transportType = PluginContract.TransportType.URL,
                streamUrl = "https://${DeferredStreamDataSource.PLACEHOLDER_HOST}/${Uri.encode(asset)}",
                seekable = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
                audio = AudioMetadata(
                    mimeType = "audio/flac",
                    container = "flac",
                    codec = "flac",
                    lossless = true,
                    contentLengthBytes = length,
                ),
                extras = extras,
            )
        }
        // Persistent playback-cache start for external extensions (such as NoteBurner or YouTube).
        // When the track bytes are already held in PlaybackCache, playback starts immediately
        // without spawning or binding the extension process; uncached tails resolve lazily on demand.
        val trackId = song?.spotifyTrackId?.takeIf { it.isNotBlank() }
            ?: canonicalTrack.removePrefix(SPOTIFY_TRACK_PREFIX)
        if (trackId.isNotBlank()) {
            val keyPrefix = PlaybackCache.extensionKey(provider, tier, canonicalTrack, "")
            val preferredAsset = PlaybackCache.externalAssetKey(provider, tier, trackId)
            val asset = PlaybackCache.cachedExtensionAsset(
                keys = { runCatching { cache.keys }.getOrDefault(emptySet()) },
                keyPrefix = keyPrefix,
                preferredAsset = preferredAsset,
            ) { candidateKey ->
                // The copies from Google Drive are chosen by DrivePlayback.
                !DriveSongs.owns(candidateKey) &&
                    if (completeOnly) PlaybackCache.isFullyCached(context, candidateKey)
                    else PlaybackCache.hasInstantStart(context, candidateKey)
            }
            if (asset != null) {
                val key = keyPrefix + asset
                val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                val mime = PlaybackCache.streamMimeType(context, key) ?: "audio/mp4"
                val container = PlaybackCache.streamContainer(context, key) ?: "m4a"
                val quality = PlaybackCache.streamQualityLabel(context, key) ?: "Cached"
                val extras = Bundle().apply {
                    putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, asset)
                }
                return StreamResult(
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://${DeferredStreamDataSource.PLACEHOLDER_HOST}/${Uri.encode(asset)}",
                    seekable = true,
                    expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
                    audio = AudioMetadata(
                        mimeType = mime,
                        container = container,
                        qualityLabel = quality,
                        contentLengthBytes = length,
                    ),
                    extras = extras,
                )
            }
        }
        return null
    }

    /**
     * The copy of [song] in the listener's Google Drive, or the whole copy that the phone holds
     * itself; null when Drive has none to play ([DrivePlayback]). [failed] says that a source has
     * failed at the song already.
     */
    suspend fun driveStream(
        context: Context,
        host: PluginHost,
        song: SongsModel,
        track: TrackDescriptor,
        pinnedProviderId: String?,
        excluded: Set<String>,
        failed: Boolean = false,
    ): PluginHostResult.Success<ResolvedPlayback>? {
        if (!isSpotifyPlaybackCacheEnabled(context) || DriveCopies.hasNone(context, track.spotifyTrackId.orEmpty())) return null
        return withContext(Dispatchers.IO) {
            DrivePlayback.resolve(context, host, track, pinnedProviderId, excluded, failed) { provider, whole ->
                recentPluginStream(context, song.url, provider, track.preferredQuality, completeOnly = whole)
            }?.let { PluginHostResult.Success(it) }
        }
    }

    /**
     * What plays [track] when its sources do not: any copy in the listener's Google Drive, or null when
     * there is none to play.
     */
    suspend fun driveCopyInstead(context: Context, track: TrackDescriptor): PluginHostResult.Success<ResolvedPlayback>? {
        if (!isSpotifyPlaybackCacheEnabled(context) || DriveCopies.hasNone(context, track.spotifyTrackId.orEmpty())) return null
        return withContext(Dispatchers.IO) { DrivePlayback.instead(context, track) }?.let { PluginHostResult.Success(it) }
    }

    suspend fun findCompleteCachedStream(
        context: Context,
        query: String,
        song: SongsModel,
        preferredTier: String,
        pinnedProviderId: String?,
        excluded: Set<String>,
    ): ResolvedPlayback? {
        if (!isSpotifyPlaybackCacheEnabled(context)) return null
        val host = PluginRoutes.host() ?: return null
        val tiers = listOf(preferredTier, PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIGH,
            PluginContract.Quality.DATA_SAVER).distinct()
        for (tier in tiers) {
            host.dispatcher.resolveCachedPlayback(
                track = PluginRoutes.descriptor(song, tier, pinned = pinnedProviderId != null),
                pinnedProviderId = pinnedProviderId,
                excludedProviderIds = excluded,
                cachedStream = { provider, _ -> recentPluginStream(context, query, provider, tier, completeOnly = true) },
            )?.let { return it }
            DrivePlayback.offline(context, song.spotifyTrackId, excluded)
                ?.takeIf { pinnedProviderId == null || pinnedProviderId == it.providerId }?.let { return it }
        }
        return null
    }

    companion object {
        /**
         * Whether a player can play the cached copy under [key] alone: its hold was taken without a
         * removal in progress ([held]) and the copy is complete. Called after the hold is taken, so a
         * copy removed between the route that found it and the player that adopts it is not used.
         */
        fun playsFromCacheAlone(appContext: Context, key: String?, held: Boolean): Boolean =
            held && key != null && PlaybackCache.isFullyCached(appContext, key)
    }
}

/** The key of a track that is the same for every screen it was started from; other queries stay as they are. */
internal fun canonicalPluginTrackKey(query: String, song: SongsModel? = null): String {
    val songId = song?.spotifyTrackId?.trim().orEmpty()
    if (songId.length == 22) return "spotify:track:$songId"
    if (query.startsWith("spotify:track:")) {
        val base = query.substringBefore('|')
        val id = base.removePrefix("spotify:track:")
        if (id.length == 22) return "spotify:track:$id"
        return base
    }
    return query
}
