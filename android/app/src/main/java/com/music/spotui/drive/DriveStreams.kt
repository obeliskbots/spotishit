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
package com.music.spotui.drive

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.music.spotui.cache.DeferredStreamDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.di.PlaybackRecoveryPolicy
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import com.music.spotui.plugin.host.media.HeaderInjectingHttpDataSourceFactory
import com.music.spotui.threads.Workers
import com.music.spotui.update.NetworkNotice
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays and saves songs from Google Drive. A copy there stands behind the playback cache under a
 * key of its own, so it starts like a song whose opening is cached: the player reads what the phone
 * holds and takes the rest from Drive, and the phone keeps it again on the way.
 */
@OptIn(UnstableApi::class)
internal object DriveStreams {
    private const val TAG = "SpotishitDrive"

    /** Large files come in this many parts at once, each over a connection of its own. */
    private const val PARTS = 4

    /** The least size of a part; opening another connection takes longer than reading less. */
    private const val PART_BYTES = 2_000_000L

    /** How much of a song the phone keeps when it is sent; Drive answers well within that time. */
    private const val OPENING_MS = 6_000L

    /** How long a file that Drive did not give is not asked for. */
    private const val REFUSED_MS = 10L * 60L * 1000L

    /**
     * The files that Drive did not give when a song needed them, with the time since start-up. Their
     * songs play from their sources for [REFUSED_MS], or until the list of songs was read again.
     */
    private val refused = ConcurrentHashMap<String, Long>()

    /** The files that the player gave up, with the time since start-up; they are left alone as long. */
    private val broken = ConcurrentHashMap<String, Long>()

    private val readers = Workers.pool("Spotishit-drive-read", 2 * PARTS)

    /** The copy of [provider] for the song [trackId] and the quality [tier], or null. */
    fun find(context: Context, trackId: String, provider: String, tier: String): DriveCopy? =
        DriveCopies.of(context, trackId, tier).firstOrNull { it.name.provider == provider && it.usable }

    /** A copy of the song [trackId] that is as good as the quality [tier] asks for, or null. */
    fun best(context: Context, trackId: String, tier: String): DriveCopy? =
        DriveCopies.of(context, trackId, tier).filter { it.usable && it.meets(tier) }.maxByOrNull(DriveCopy::bytes)

    /** Whether the phone can play [copy] now: from its cache alone, or with a connection to Drive. */
    fun playable(context: Context, copy: DriveCopy): Boolean = !broken.holds(copy) && (
        PlaybackCache.isFullyCached(context, copy.name.key) || !refused.holds(copy) && !NetworkNotice.isOffline(context) &&
            DriveStore.now(context).problem != DriveStore.Problem.SIGNED_OUT
        )

    private fun Map<String, Long>.holds(copy: DriveCopy): Boolean =
        this[copy.file]?.let { SystemClock.elapsedRealtime() - it < REFUSED_MS } == true

    /** The player gave up the stream whose bytes are stored under [key]. A copy in Drive is not tried again for a while. */
    fun gaveUp(context: Context, key: String) {
        val copy = DriveCopies.under(context, key) ?: return
        Log.w(TAG, "the copy of ${copy.name.trackId} did not play")
        broken[copy.file] = SystemClock.elapsedRealtime()
    }

    private fun refuse(copy: DriveCopy) {
        refused[copy.file] = SystemClock.elapsedRealtime()
    }

    /** Has Drive asked again for the songs it did not give. */
    fun askAgain() {
        refused.clear()
        broken.clear()
    }

    /** The stream of [copy]. Its address is a placeholder; [open] is asked for the bytes when they are needed. */
    fun stream(context: Context, copy: DriveCopy): StreamResult {
        record(context, copy)
        return StreamResult(
            transportType = PluginContract.TransportType.URL,
            streamUrl = "https://${DeferredStreamDataSource.PLACEHOLDER_HOST}/${Uri.encode(copy.name.asset)}",
            seekable = true,
            expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
            audio = about(copy),
            extras = Bundle().apply { putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, copy.name.asset) },
        )
    }

    private fun about(copy: DriveCopy): AudioMetadata = DriveCopy.metadataOf(copy.container, copy.quality, copy.bytes, copy.kbps)

    /**
     * The bytes stored under the cache [key] from Drive. Throws when Drive cannot be asked for them:
     * that is no fault of the source the copy came from, which can still play the song. Blocking.
     */
    fun open(context: Context, key: String): DeferredStreamDataSource.Resolved {
        val copy = DriveCopies.under(context, key) ?: throw unavailable("not in Google Drive any more")
        val token = runCatching { Drive.token(context, renew = false) }.getOrNull()
        if (token == null) {
            refuse(copy)
            throw unavailable("no access to Google Drive")
        }
        val headers = listOf(HeaderEntry("Authorization", "Bearer $token"))
        val source = HeaderInjectingHttpDataSourceFactory(headers, DeferredStreamDataSource.USER_AGENT).createDataSource()
        return DeferredStreamDataSource.Resolved(
            Watched(source) { answered(context, copy, it) },
            Drive.api(context).content(copy.file).toString(),
            copy.bytes,
        )
    }

    /** An interruption for the player ([PlaybackRecoveryPolicy.isNetworkPlaybackException]), which then opens the song again. */
    private fun unavailable(why: String) = IOException("No stream available: $why")

    /**
     * What the player is told when Drive answered with [error]. A file that is not there any more
     * leaves the list. For a refusal the player asks the source for another address by itself; when
     * Drive is only busy, it has to open the song once more.
     */
    private fun answered(context: Context, copy: DriveCopy, error: HttpDataSource.InvalidResponseCodeException): IOException {
        Log.w(TAG, "Drive answered ${error.responseCode} for ${copy.name.trackId}")
        refuse(copy)
        when (error.responseCode) {
            401 -> Drive.worker.execute { runCatching { Drive.token(context, renew = true) } }
            404 -> DriveCopies.remove(context, listOf(copy))
        }
        return if (PlaybackRecoveryPolicy.isRefusedAddress(error)) error else unavailable("Drive answered ${error.responseCode}")
    }

    /**
     * Keeps the first [bytes] of [copy] on the phone, or all of it when [bytes] is not positive, so
     * that its source need not prepare the song. False when Drive did not give it, or when it was
     * [stopped]. Blocking.
     */
    fun keepAhead(context: Context, copy: DriveCopy, bytes: Long, stopped: () -> Boolean): Boolean {
        val key = copy.name.key
        val wanted = if (bytes > 0L) minOf(bytes, copy.bytes) else copy.bytes
        if (PlaybackCache.cachedPrefixBytes(context, key) >= wanted) return true
        if (NetworkNotice.isOffline(context) || !PlaybackCache.admitStream(context, key, copy.bytes)) return false
        record(context, copy)
        val cache = PlaybackCache.cache(context)
        return attempt("not kept") {
            inParts(wanted) { from, length, failed ->
                val drive = open(context, key)
                val source = CacheDataSource(
                    cache, drive.customDataSource, FileDataSource(), PlaybackCache.sinkFactory(cache).createDataSink(),
                    CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR, null,
                )
                val part = DataSpec.Builder().setUri(drive.url).setKey(key).setPosition(from).setLength(length).build()
                lateinit var writer: CacheWriter
                writer = CacheWriter(source, part, null) { _, _, _ -> if (failed() || stopped()) writer.cancel() }
                writer.cache()
            }
            if (wanted == copy.bytes) PlaybackCache.notifyCacheUpdated()
            PlaybackCache.scheduleSweep()
        }
    }

    /**
     * Keeps the beginning of [copy] on the phone, read from the [sent] file itself, so that the song
     * starts at once when it is played from Drive later. Blocking.
     */
    fun keepOpening(context: Context, copy: DriveCopy, sent: DriveSongFile) {
        val audio = (copy.bytes - sent.added) * OPENING_MS / copy.song.durationMs.toLong().coerceAtLeast(OPENING_MS)
        record(context, copy)
        val cache = PlaybackCache.cache(context)
        attempt("opening not kept") {
            val source = CacheDataSource(
                cache, FileDataSource(), FileDataSource(), PlaybackCache.sinkFactory(cache).createDataSink(),
                CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR, null,
            )
            val opening = DataSpec.Builder().setUri(Uri.fromFile(sent.file)).setKey(copy.name.key).setLength(sent.added + audio).build()
            CacheWriter(source, opening, null, null).cache()
            PlaybackCache.scheduleSweep()
        }
    }

    /**
     * Downloads the song [trackId] in the quality [tier] into a new file in [folder] and tells
     * [progress] how many bytes of all came, or gives null when Drive has no such copy. Blocking.
     */
    fun download(
        context: Context,
        trackId: String,
        tier: String,
        folder: File,
        stopped: () -> Boolean,
        progress: (came: Long, all: Long) -> Unit,
    ): DownloadOutcome? {
        val copy = best(context, trackId, tier) ?: return null
        if (NetworkNotice.isOffline(context)) return null
        val id = UUID.randomUUID().toString()
        folder.mkdirs()
        val target = File(folder, "dl-$id.part")
        val startedAt = System.nanoTime()
        val saved = attempt("not downloaded") {
            val api = Drive.api(context)
            val came = AtomicLong()
            RandomAccessFile(target, "rw").use { file ->
                file.setLength(copy.bytes)
                inParts(copy.bytes) { from, length, failed ->
                    var at = from
                    api.read(copy.file, from, length) { piece, size ->
                        if (failed() || stopped()) throw IOException("Stopped")
                        file.channel.write(ByteBuffer.wrap(piece, 0, size), at)
                        at += size
                        progress(came.addAndGet(size.toLong()), copy.bytes)
                    }
                }
            }
        }
        if (!saved) {
            target.delete()
            return null
        }
        Log.i(TAG, "downloaded ${copy.bytes / 1_000} KB in ${(System.nanoTime() - startedAt) / 1_000_000L} ms")
        return DownloadOutcome(id, copy.name.provider, target, about(copy))
    }

    private inline fun attempt(what: String, work: () -> Unit): Boolean = try {
        work()
        true
    } catch (error: IOException) {
        Log.w(TAG, "$what: ${error.message}")
        false
    }

    /**
     * Runs [read] for each part of [length] bytes, all parts at once, and returns when the last one
     * has ended. After a part failed the others are told to stop, and its error is thrown.
     */
    internal fun inParts(length: Long, read: (from: Long, length: Long, stopped: () -> Boolean) -> Unit) {
        val parts = (length / PART_BYTES).coerceIn(1L, PARTS.toLong())
        val size = (length + parts - 1) / parts
        val failed = AtomicBoolean()
        val work = (0 until parts).map { part ->
            val from = part * size
            readers.submit {
                try {
                    if (!failed.get()) read(from, minOf(size, length - from), failed::get)
                } catch (error: Throwable) {
                    failed.set(true)
                    throw error
                }
            }
        }
        val errors = work.mapNotNull { part ->
            try {
                part.get().let { null }
            } catch (error: ExecutionException) {
                error.cause
            } catch (stopped: InterruptedException) {
                failed.set(true)
                InterruptedIOException("Stopped")
            }
        }
        errors.firstOrNull()?.let { throw it as? IOException ?: IOException(it) }
    }

    /** Notes in the playback cache what the copy is, as a source does for its streams. */
    private fun record(context: Context, copy: DriveCopy) = PlaybackCache.recordStreamMetadata(
        context = context,
        key = copy.name.key,
        length = copy.bytes,
        mimeType = copy.mime,
        qualityLabel = copy.quality,
        container = copy.container,
    )

    /** Reads from [source]; [answered] says what to throw when the service answered with an error. */
    private class Watched(
        private val source: DataSource,
        private val answered: (HttpDataSource.InvalidResponseCodeException) -> IOException,
    ) : DataSource by source {
        override fun open(dataSpec: DataSpec): Long = try {
            source.open(dataSpec)
        } catch (error: HttpDataSource.InvalidResponseCodeException) {
            throw answered(error)
        }

        // Delegation leaves out methods that a Java interface has a body for.
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    }
}
