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

package com.music.spotui.tvsync

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.CacheDataSource
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.media.HeaderInjectingHttpDataSourceFactory
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.threads.Workers
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking

/**
 * Streams a track to the paired TV through this phone's own stream sources.
 *
 * The TV asks for a track it cannot find among the phone's downloads and cached copies
 * (`/v1/stream/relay`). The phone resolves it with the sources in its Playback order (stream
 * extensions and Orpheon extensions), reads the audio through its playback cache, so the phone
 * keeps a copy as well, and writes the requested byte ranges to the TV. A resolved stream is kept
 * for a few minutes per track, so the TV's probe, its playback request and later seeks share one
 * resolution. Direct is not used here: it plays only inside the phone's own player; its finished
 * copies are served as cached copies instead (see [PhoneCacheCatalog]). When the phone's order
 * reaches Direct before any source has the track, the phone answers that Direct is next and which
 * sources it already tried, so the TV continues the same order with its own Direct.
 */
@OptIn(UnstableApi::class)
object PhoneStreamRelay {

    private const val TAG = "PhoneStreamRelay"
    private const val SESSION_IDLE_MS = 8L * 60_000L
    private const val MAX_SESSIONS = 4

    /** Response header naming the sources the phone tried without a stream, comma separated. */
    const val HEADER_TRIED = "X-Spotishit-Tried"

    /** Response header naming the next source in the phone's order that the TV should use itself. */
    const val HEADER_NEXT = "X-Spotishit-Next"

    /** What a resolution attempt found when it found no stream. */
    private class Outcome {
        val tried = ArrayList<String>()
        var next: String = ""
    }

    /** A resolved stream the TV can read ranges of. */
    private class Session(
        val trackId: String,
        val key: String,
        val uri: Uri,
        val upstream: DataSource.Factory,
        @Volatile var length: Long,
        val mimeType: String,
        val label: String,
        val release: (() -> Unit)?,
    ) {
        @Volatile var usedAtMs: Long = SystemClock.elapsedRealtime()
        /** Requests currently being written to the TV; a session in use is not released. */
        val readers = java.util.concurrent.atomic.AtomicInteger()
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    // Loads the start of a newly resolved stream into the phone's cache, one at a time.
    private val warmer = Workers.single("Spotishit-relay-warm")
    private const val WARM_BYTES = 1L shl 20

    // Drops written bytes; used when only the cache should be filled (works on every API level).
    private val DISCARD = object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
    private val locks = ConcurrentHashMap<String, Any>()

    /** Handles one relay request from [tvName]. Runs on the companion server's client thread. */
    fun serve(context: Context, query: Map<String, String>, rangeHeader: String?, headOnly: Boolean, output: OutputStream, tvName: String) {
        val app = context.applicationContext
        val trackId = query["spotifyId"].orEmpty().trim()
        if (trackId.length != 22) {
            TvLanHttp.writeResponse(output, 400, contentType = "text/plain", body = "Missing track".toByteArray())
            return
        }
        // A copy that became complete after the TV's last index refresh is served from disk.
        PhoneCacheCatalog.find(app, trackId)?.let { copy ->
            Log.i(TAG, "relay $trackId to $tvName from a cached copy")
            PhoneCacheCatalog.serve(app, copy, output, rangeHeader, headOnly)
            return
        }
        val outcome = Outcome()
        val session = sessionFor(app, trackId, query, outcome)
        if (session == null) {
            TvLanHttp.writeResponse(
                output,
                404,
                contentType = "text/plain",
                body = "No source has this track".toByteArray(),
                extraHeaders = mapOf(
                    HEADER_TRIED to outcome.tried.joinToString(","),
                    HEADER_NEXT to outcome.next,
                ),
            )
            return
        }
        try {
            session.usedAtMs = SystemClock.elapsedRealtime()
            if (headOnly && session.length > 0L) {
                // A probe usually comes just before playback or for the next track: the start of the
                // stream is read into the phone's cache now, so the TV's first read is served locally.
                warmer.execute {
                    session.readers.incrementAndGet()
                    try {
                        runCatching {
                            copy(app, session, 0L, minOf(WARM_BYTES, session.length), DISCARD)
                        }
                    } finally {
                        session.readers.decrementAndGet()
                    }
                }
            }
            val headers = mapOf(
                TvLanHttp.HEADER_QUALITY to session.label,
                TvLanHttp.HEADER_MIME to session.mimeType,
            )
            if (session.length <= 0L) {
                writeUnknownLength(app, session, output, headOnly, headers)
                return
            }
            TvLanHttp.writeRangedResponse(
                output = output,
                total = session.length,
                contentType = session.mimeType,
                rangeHeader = rangeHeader,
                headOnly = headOnly,
                extraHeaders = headers,
            ) { start, length, sink -> copy(app, session, start, length, sink) }
        } finally {
            session.usedAtMs = SystemClock.elapsedRealtime()
            session.readers.decrementAndGet()
        }
    }

    /** Drops every resolved stream, for example when the phone is unpaired. */
    fun clear() {
        for (session in sessions.values) runCatching { session.release?.invoke() }
        sessions.clear()
    }

    private fun sessionFor(context: Context, trackId: String, query: Map<String, String>, outcome: Outcome): Session? {
        // Addresses of sources are valid for a limited time, so one that was not used for a while is asked for again.
        trim()
        sessions[trackId]?.let { it.readers.incrementAndGet(); return it }
        val lock = locks.getOrPut(trackId) { Any() }
        synchronized(lock) {
            sessions[trackId]?.let { it.readers.incrementAndGet(); return it }
            makeRoom()
            val started = SystemClock.elapsedRealtime()
            val created = runCatching { resolve(context, trackId, query, outcome) }
                .onFailure { Log.w(TAG, "relay $trackId failed: ${it.javaClass.simpleName} ${it.message}") }
                .getOrNull()
            val ms = SystemClock.elapsedRealtime() - started
            if (created == null) {
                Log.i(TAG, "relay $trackId: no source in $ms ms (tried ${outcome.tried}, next '${outcome.next}')")
                return null
            }
            Log.i(TAG, "relay $trackId resolved by ${created.label} in $ms ms (${created.length} B)")
            sessions[trackId] = created
            created.readers.incrementAndGet()
            return created
        }
    }

    /** Drops [session]; the next request for its song asks the sources again. */
    private fun drop(session: Session) {
        if (sessions.remove(session.trackId, session)) runCatching { session.release?.invoke() }
    }

    /** Reads from the source of [session], which stays in use meanwhile and is dropped when the source refuses or breaks off. */
    private inline fun <T> reading(session: Session, read: () -> T): T = try {
        session.usedAtMs = SystemClock.elapsedRealtime()
        read()
    } catch (e: IOException) {
        Log.i(TAG, "relay ${session.trackId}: ${session.label} ended with ${e.javaClass.simpleName}")
        drop(session)
        throw e
    }

    private fun trim() {
        val now = SystemClock.elapsedRealtime()
        for (session in sessions.values) if (session.readers.get() == 0 && now - session.usedAtMs > SESSION_IDLE_MS) drop(session)
    }

    private fun makeRoom() {
        while (sessions.size >= MAX_SESSIONS) {
            val oldest = sessions.values.filter { it.readers.get() == 0 }.minByOrNull { it.usedAtMs } ?: break
            sessions.remove(oldest.trackId, oldest)
            runCatching { oldest.release?.invoke() }
        }
    }

    /** Asks the sources in the phone's Playback order for [trackId] and opens the first stream found. */
    private fun resolve(context: Context, trackId: String, query: Map<String, String>, outcome: Outcome): Session? {
        if (!PluginRoutes.streamRouted()) return null
        val song = SongsModel(
            id = 0,
            title = query["title"].orEmpty(),
            album = query["album"].orEmpty(),
            singer = query["artist"].orEmpty(),
            coverUri = query["cover"].orEmpty(),
            url = "https://open.spotify.com/track/$trackId",
            spotifyTrackId = trackId,
            durationMs = query["durationMs"]?.toIntOrNull() ?: 0,
        )
        val tier = PluginRoutes.playbackTier(context)
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
        val excluded = PluginRoutes.switchedOffFor(context, song)
        val canonical = "spotify:track:$trackId"
        val names = PluginRoutes.sourceRows(context, tier).associate { it.providerId to it.displayName }
        cachedStartSession(context, trackId, song, tier, excluded, names, outcome)?.let { return it }
        for (row in PluginRoutes.sourceRows(context, tier)) {
            if (row.providerId in excluded) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) {
                // Direct plays only in this phone's own player, so the TV plays it itself; the
                // sources after Direct are not asked here, which keeps the user's order.
                outcome.next = row.providerId
                return null
            }
            outcome.tried += row.providerId
            if (row.providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
                val provider = OrpheonRuntime.streamProvider(row.providerId) ?: continue
                if (provider.isCatalogMiss(descriptor) || provider.isPaused()) continue
                val stream = runCatching { runBlocking { provider.warmStream(descriptor) } }.getOrNull() ?: continue
                val url = stream.streamUrl?.takeIf { it.isNotBlank() && stream.transportType == PluginContract.TransportType.URL }
                    ?: continue
                val asset = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() } ?: url
                val key = PlaybackCache.extensionKey(row.providerId, tier, canonical, asset)
                val stored = remember(context, key, stream)
                return Session(
                    trackId = trackId,
                    key = stored,
                    uri = Uri.parse(url),
                    upstream = HeaderInjectingHttpDataSourceFactory(stream.headers, DeferredStreamDataSource.USER_AGENT),
                    length = knownLength(context, key, stream),
                    mimeType = mimeOf(stream),
                    label = label(names[row.providerId] ?: row.displayName, stream),
                    release = null,
                )
            }
            val host = PluginRoutes.host() ?: continue
            val resolved = runBlocking {
                host.dispatcher.resolvePlayback(
                    track = descriptor,
                    interactiveTap = true,
                    pinnedProviderId = row.providerId,
                    enrichIdentity = true,
                )
            } as? PluginHostResult.Success ?: continue
            val stream = resolved.value.streamResult ?: continue
            if (!stream.seekable ||
                (stream.transportType != PluginContract.TransportType.URL &&
                    stream.transportType != PluginContract.TransportType.SEEKABLE_FD)
            ) {
                runCatching { stream.streamFd?.close() }
                runCatching { stream.introPrefixFd?.close() }
                continue
            }
            val resolvedTier = resolved.value.streamTier ?: tier
            val asset = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                ?: if (stream.transportType == PluginContract.TransportType.URL) stream.streamUrl.orEmpty()
                else PlaybackCache.externalAssetKey(row.providerId, resolvedTier, trackId)
            val key = PlaybackCache.extensionKey(row.providerId, resolvedTier, canonical, asset)
            val bridged = host.streamBridge.bridge(
                pluginId = row.providerId,
                streamResult = stream,
                title = song.title,
                artist = song.singer,
                coverUri = song.coverUri,
                album = song.album,
            ) as? PluginHostResult.Success
            if (bridged == null) {
                runCatching { stream.streamFd?.close() }
                runCatching { stream.introPrefixFd?.close() }
                continue
            }
            val media = bridged.value
            val uri = media.mediaItem.localConfiguration?.uri
            if (uri == null) {
                media.close()
                continue
            }
            val stored = remember(context, key, stream)
            return Session(
                trackId = trackId,
                key = stored,
                uri = uri,
                upstream = media.dataSourceFactory,
                length = knownLength(context, key, stream),
                mimeType = mimeOf(stream),
                label = label(resolved.value.providerDisplayName.ifBlank { names[row.providerId] ?: row.displayName }, stream),
                release = { runCatching { media.close() } },
            )
        }
        return null
    }

    /**
     * A session for a song whose first [PlaybackCache.INSTANT_START_BYTES] or more are already in
     * the phone's cache from a source in the Playback order (ahead of Direct). The cached bytes are
     * served at once; the source is asked for the rest only when a read passes the cached part.
     */
    private fun cachedStartSession(
        context: Context,
        trackId: String,
        song: SongsModel,
        tier: String,
        excluded: Set<String>,
        names: Map<String, String>,
        outcome: Outcome,
    ): Session? {
        val cache = runCatching { PlaybackCache.cache(context) }.getOrNull() ?: return null
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
            .filter { it.startsWith("extension|") && it.contains("spotify:track:$trackId") }
        if (keys.isEmpty()) return null
        for (row in PluginRoutes.sourceRows(context, tier)) {
            if (row.providerId in excluded) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) return null
            val key = keys.firstOrNull { it.startsWith("extension|${row.providerId}|") } ?: continue
            val length = PlaybackCache.contentLength(context, key)
            if (length <= 0L || PlaybackCache.cachedPrefixBytes(context, key) < PlaybackCache.INSTANT_START_BYTES) continue
            val container = PlaybackCache.streamContainer(context, key).orEmpty().lowercase(Locale.ROOT)
            val mime = PlaybackCache.streamMimeType(context, key)?.takeIf { it.isNotBlank() } ?: when (container) {
                "flac" -> "audio/flac"
                "m4a", "mp4", "aac" -> "audio/mp4"
                "ogg", "opus" -> "audio/ogg"
                "webm" -> "audio/webm"
                else -> continue
            }
            val label = TvLanHttp.joinLabel(listOf(names[row.providerId] ?: row.displayName, PlaybackCache.streamQualityLabel(context, key).orEmpty()))
            val providerId = row.providerId
            val upstream = com.music.spotui.cache.DeferredStreamDataSource.Factory(
                label = song.title.ifBlank { trackId },
                resolver = { resolveFor(context, providerId, song, tier) },
                expectedLength = length,
                onLengthMismatch = { PlaybackCache.removeCopy(context, key, expectedLength = length) },
            )
            Log.i(TAG, "relay $trackId from the phone's cached start ($label)")
            return Session(
                trackId = trackId,
                key = key,
                uri = Uri.parse("https://${com.music.spotui.cache.DeferredStreamDataSource.PLACEHOLDER_HOST}/relay/$trackId"),
                upstream = upstream,
                length = length,
                mimeType = mime,
                label = label,
                release = null,
            )
        }
        return null
    }

    /** Resolves [providerId]'s stream of [song] when a relayed read passes the cached start. */
    private fun resolveFor(context: Context, providerId: String, song: SongsModel, tier: String): com.music.spotui.cache.DeferredStreamDataSource.Resolved? {
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = true)
        val orpheon = OrpheonRuntime.streamProvider(providerId)
        if (orpheon != null) {
            val stream = runCatching { runBlocking { orpheon.warmStream(descriptor) } }.getOrNull() ?: return null
            return com.music.spotui.cache.DeferredStreamDataSource.Resolved.of(stream)
        }
        val host = PluginRoutes.host() ?: return null
        val resolved = runBlocking {
            host.dispatcher.resolvePlayback(
                track = descriptor,
                interactiveTap = true,
                pinnedProviderId = providerId,
                enrichIdentity = false,
            )
        } as? PluginHostResult.Success ?: return null
        val stream = resolved.value.streamResult ?: return null
        if (stream.transportType == PluginContract.TransportType.URL) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return com.music.spotui.cache.DeferredStreamDataSource.Resolved.of(stream)
        }
        val bridged = host.streamBridge.bridge(
            pluginId = providerId,
            streamResult = stream,
            title = song.title,
            artist = song.singer,
            coverUri = song.coverUri,
            album = song.album,
        ) as? PluginHostResult.Success ?: run {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return null
        }
        return com.music.spotui.cache.DeferredStreamDataSource.Resolved(
            contentLength = knownLength(context, "", stream),
            customDataSource = bridged.value.dataSourceFactory.createDataSource(),
            onClose = { bridged.value.close() },
        )
    }

    /**
     * Records the length and format of [stream] under [key] and returns the key its bytes are
     * cached under: [key], or a key of its own when a different copy under [key] is in use (see
     * PlaybackCache.admitStream), so the two files are never mixed.
     */
    private fun remember(context: Context, baseKey: String, stream: StreamResult): String {
        val length = stream.audio?.contentLengthBytes ?: -1L
        val key = if (PlaybackCache.admitStream(context, baseKey, length)) baseKey else "$baseKey#length=$length"
        PlaybackCache.recordStreamMetadata(
            context = context,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
        )
        return key
    }

    private fun knownLength(context: Context, key: String, stream: StreamResult): Long {
        stream.audio?.contentLengthBytes?.takeIf { it > 0L }?.let { return it }
        PlaybackCache.contentLength(context, key).takeIf { it > 0L }?.let { return it }
        val growing = stream.extras.getBoolean(com.music.spotui.plugin.host.media.PluginStreamBridge.EXTRA_PROGRESSIVE_FD, false)
        if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && !growing) {
            runCatching { stream.streamFd?.statSize ?: -1L }.getOrDefault(-1L).takeIf { it > 0L }?.let { return it }
        }
        return -1L
    }

    private fun mimeOf(stream: StreamResult): String {
        stream.audio?.mimeType?.takeIf { it.isNotBlank() }?.let { return it }
        return when (stream.audio?.container.orEmpty().lowercase(Locale.ROOT)) {
            "flac" -> "audio/flac"
            "m4a", "mp4", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "webm" -> "audio/webm"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }
    }

    private fun label(provider: String, stream: StreamResult): String =
        TvLanHttp.joinLabel(listOf(provider, stream.audio?.qualityLabel.orEmpty()))

    /** A data source that reads [session] through the playback cache, filling it as it goes. */
    private fun source(context: Context, session: Session): CacheDataSource {
        val cache = PlaybackCache.cache(context)
        return CacheDataSource(
            cache,
            session.upstream.createDataSource(),
            FileDataSource(),
            PlaybackCache.sinkFactory(cache).createDataSink(),
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            null,
        )
    }

    private fun copy(context: Context, session: Session, start: Long, length: Long, sink: OutputStream) {
        val source = source(context, session)
        val spec = DataSpec.Builder()
            .setUri(session.uri)
            .setKey(session.key)
            .setPosition(start)
            .setLength(length)
            .build()
        try {
            reading(session) { source.open(spec) }
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val n = reading(session) { source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()) }
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                sink.write(buffer, 0, n)
                remaining -= n
            }
            sink.flush()
        } finally {
            runCatching { source.close() }
        }
    }

    /**
     * Writes a stream whose length is not known yet (an extension still producing the file) as
     * one response that ends when the stream ends. Range requests are not offered for it.
     */
    private fun writeUnknownLength(context: Context, session: Session, output: OutputStream, headOnly: Boolean, extra: Map<String, String>) {
        val source = source(context, session)
        try {
            val spec = DataSpec.Builder().setUri(session.uri).setKey(session.key).setPosition(0L).build()
            val opened = reading(session) { source.open(spec) }
            if (opened > 0L && opened != C.LENGTH_UNSET.toLong()) session.length = opened
            val head = StringBuilder()
                .append("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ").append(session.mimeType).append("\r\n")
                .append("Connection: close\r\n")
            if (session.length > 0L) head.append("Content-Length: ").append(session.length).append("\r\n")
            for ((k, v) in extra) head.append(k).append(": ").append(v).append("\r\n")
            head.append("\r\n")
            output.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            if (headOnly) {
                output.flush()
                return
            }
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = reading(session) { source.read(buffer, 0, buffer.size) }
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                output.write(buffer, 0, n)
            }
            output.flush()
        } finally {
            runCatching { source.close() }
        }
    }
}
