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

package com.music.spotui.lossless

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.di.SongPlayer
import com.music.spotui.threads.Workers
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * Checks whether the lossless file that is playing holds lossless audio (see [SpectrumCheck] and
 * [LosslessVerdict]). It understands FLAC files and ALAC in an MP4 container. Some sources offer
 * files that were decoded from MP3 or AAC, or
 * "hi-res" files resampled from CD-quality audio; the format alone cannot show this, the audio can.
 *
 * About six seconds after a lossless track starts on the active player, the check reads the file's
 * bytes without any network request: for streams, the part of the file that the playback cache
 * already holds under the item's cache key, or for a pipe stream the playback cache does not
 * store, the opening that [LosslessTap] kept while the player read it; for files on the phone, a
 * stretch from the first quarter of the file (or from the start for ALAC). It decodes up to 40
 * seconds of audio on a background thread (well under a second on current phones), stores the
 * result by cache key or file, and publishes it as [current] for Now Playing and Stats for nerds.
 * Results are kept in `files/lossless-checks.json`, so a file is checked once.
 *
 * A song that returns under another cache key is not checked again. Each result is also stored
 * under the song's track key (the source, quality and track of an extension stream, with the
 * stream's sample rate and channels; see [trackKey]), which stays the same when only the stream
 * address changes, and under the FLAC content key (the MD5 of the decoded audio that FLAC keeps
 * in its stream header, with the sample count; see [contentKey]), which matches the same audio
 * from any source or a saved copy. A known content key is read from the first 64 KB of the file
 * and skips the decoding.
 *
 * A stored result is shown as soon as the song starts: by cache key or file when the player
 * moves to the item, by track key or content key once the player knows the stream's format. The
 * stored results are read from storage on the background thread when the first player is built.
 * [current] always belongs to the song on the active player: it is cleared when a new song is
 * requested, when another player takes over (see [activePlayerChanged]), and when the playing
 * stream is not FLAC or ALAC.
 */
object LosslessCheck {
    private const val TAG = "SpotishitLossless"
    private const val FIRST_CHECK_MS = 6_000L
    private const val RETRY_MS = 5_000L
    private const val MAX_ATTEMPTS = 10
    private const val SKIP_SECONDS = 5.0
    private const val MEASURE_SECONDS = 40.0
    private const val MAX_READ_BYTES = 40 * 1024 * 1024
    private const val HEADER_BYTES = 64 * 1024
    private const val MAX_STORED = 1_200
    private const val STORE_FILE = "lossless-checks.json"

    /**
     * Version of the stored results. Version 1 could verify a file made from a lossy one when
     * shaped dither or clipping filled the band above the cut-off; its verified results are
     * dropped when read, so those songs are checked again the next time they play.
     */
    private const val STORE_VERSION = 2

    /**
     * The track key of an extension stream's cache key: the source, quality and track without the
     * stream address, with the stream's [sampleRate] and [channels]. Null for other keys.
     */
    internal fun trackKey(cacheKey: String, sampleRate: Int, channels: Int): String? {
        if (!cacheKey.startsWith("extension|")) return null
        val parts = cacheKey.split('|', limit = 5)
        if (parts.size < 5 || parts[1].isBlank() || parts[3].isBlank()) return null
        return "track|${parts[1]}|${parts[2]}|${parts[3]}|$sampleRate|$channels"
    }

    /**
     * The content key of a FLAC stream: the MD5 of its decoded audio and its sample count from
     * STREAMINFO. Null when the encoder left the MD5 unset (all zero) or the stream is not FLAC.
     */
    internal fun contentKey(info: FlacReader.StreamInfo?): String? {
        val md5 = info?.md5 ?: return null
        if (md5.size != 16 || md5.all { it == 0.toByte() }) return null
        return "md5|" + md5.joinToString("") { "%02x".format(it.toInt() and 0xFF) } + "|" + info.totalSamples
    }

    /** The key of a file on the phone. [address] is its path or its `content://` address. */
    internal fun savedKey(address: String): String = "saved:$address"

    private fun savedKey(uri: Uri): String = savedKey(if (uri.scheme == "content") uri.toString() else uri.path.orEmpty())

    /** A stored result with the source that served the file. */
    class Entry(val verdict: LosslessVerdict, val source: String)

    /** The result for the item that is playing, or null while it is unchecked or not FLAC or ALAC. */
    val current = mutableStateOf<LosslessVerdict?>(null)

    /** True while the playing item is being checked. */
    val checking = mutableStateOf(false)

    // Created on first use, so the key helpers above work without an Android main thread.
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Workers.background("lossless-check")
    private val results = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > MAX_STORED
    }
    @Volatile private var appContext: Context? = null
    @Volatile private var loaded = false
    private val loadQueued = AtomicBoolean(false)
    private var currentKey: String? = null
    private var inFlight: String? = null
    private var contentLookup: String? = null
    // One pending check per player: background and standby players must not cancel the check of
    // the active player. Each task holds its player until it runs, and removes its entry when it
    // does, so a released player is kept at most until its check is due.
    private val pending = java.util.WeakHashMap<ExoPlayer, Runnable>()

    /** Starts watching [player]; called for every player the app builds. */
    fun attach(context: Context, player: ExoPlayer) {
        val app = context.applicationContext
        appContext = app
        preload(app)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player === SongPlayer.activeExoPlayer()) refresh(player)
                schedule(player, FIRST_CHECK_MS, 0)
            }

            override fun onTracksChanged(tracks: Tracks) {
                // The stream's format is known from here, so a result stored under its track key
                // or content key can be shown, and a stream that is not lossless shows none.
                if (player === SongPlayer.activeExoPlayer()) refresh(player)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) schedule(player, FIRST_CHECK_MS, 0)
            }
        })
    }

    /**
     * Called when a new song is requested, before any player holds it, so that the result of the
     * song before is not shown for it.
     */
    fun songRequested() {
        clearCurrent()
    }

    /**
     * Called when [player] becomes the player of the current song (the end of a crossfade, or a
     * switch between a song and its video). The result shown so far belonged to the player
     * before. The new player's stored result is shown at once, and its check is scheduled again,
     * because a check that came due while the player was not yet active did nothing.
     */
    fun activePlayerChanged(player: ExoPlayer) {
        refresh(player)
        val played = runCatching { player.currentPosition }.getOrDefault(0L)
        schedule(player, (FIRST_CHECK_MS - played).coerceIn(500L, FIRST_CHECK_MS), 0)
    }

    /**
     * True when a result is stored under [key]. False while the stored results are still being
     * read, which only means that a file may be read for a check that is not needed.
     */
    fun isKnown(key: String): Boolean {
        appContext?.let(::preload)
        return loaded && synchronized(results) { results.containsKey(key) }
    }

    /**
     * Forgets the result of the file at [address], which now holds another sound: a new copy of a
     * song takes the place and the name of the earlier one.
     */
    fun fileReplaced(context: Context, address: String) {
        val app = context.applicationContext
        val key = savedKey(address)
        val known = synchronized(results) { results.remove(key) } != null
        worker.execute {
            runCatching {
                ensureLoaded(app)
                val stored = synchronized(results) { results.remove(key) } != null
                if (known || stored) save(app, synchronized(results) { results.toList() })
            }
        }
    }

    /** Stored results for [source], as counts by kind. */
    fun tally(source: String): Map<LosslessVerdict.Kind, Int> {
        if (source.isBlank()) return emptyMap()
        val counts = HashMap<LosslessVerdict.Kind, Int>()
        synchronized(results) {
            for (entry in results.values) if (entry.source == source) counts.merge(entry.verdict.kind, 1, Int::plus)
        }
        return counts
    }

    private fun clearCurrent() {
        currentKey = null
        current.value = null
        checking.value = false
    }

    private fun schedule(player: ExoPlayer, delayMs: Long, attempt: Int) {
        pending.remove(player)?.let(main::removeCallbacks)
        val task = Runnable {
            pending.remove(player)
            consider(player, attempt)
        }
        pending[player] = task
        main.postDelayed(task, delayMs)
    }

    /** What identifies the playing item's result: its keys and where its bytes can be read. */
    private class Identity(
        val key: String,
        val alias: String?,
        val cacheKey: String?,
        val tap: LosslessTap.Tap?,
        val uri: Uri,
        val local: Boolean,
    )

    @OptIn(UnstableApi::class)
    private fun identify(player: ExoPlayer, format: Format?): Identity? {
        val config = player.currentMediaItem?.localConfiguration ?: return null
        val uri = config.uri
        val cacheKey = config.customCacheKey
        val local = cacheKey == null && (uri.scheme == null || uri.scheme == "file" || uri.scheme == "content")
        val tapKey = if (cacheKey == null && !local) LosslessTap.keyFor(uri) else null
        val key = cacheKey ?: tapKey ?: if (local) savedKey(uri) else return null
        val alias = format?.let { trackKey(cacheKey ?: tapKey.orEmpty(), it.sampleRate, it.channelCount) }
        return Identity(key, alias, cacheKey, if (tapKey != null) LosslessTap.find(uri) else null, uri, local)
    }

    /** The selected audio format of the player's current item from its tracks, or null while they are unknown. */
    private fun trackFormat(player: ExoPlayer): Format? {
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
            for (i in 0 until group.length) if (group.isTrackSelected(i)) return group.getTrackFormat(i)
        }
        return null
    }

    private fun supported(format: Format): Boolean {
        val mime = format.sampleMimeType
        return mime == MimeTypes.AUDIO_FLAC || mime == MimeTypes.AUDIO_ALAC || format.codecs.equals("alac", ignoreCase = true)
    }

    /**
     * Shows the stored result for the item on the active [player] without decoding anything, or
     * clears [current] when it belongs to another item or the stream is not lossless. When no
     * result is stored and the stream is FLAC, its content key is looked up on the worker thread.
     */
    private fun refresh(player: ExoPlayer) {
        val context = appContext ?: return
        if (player !== SongPlayer.activeExoPlayer()) return
        if (SongPlayer.webPlaybackActive()) {
            clearCurrent()
            return
        }
        val format = trackFormat(player)
        if (format != null && !supported(format)) {
            clearCurrent()
            return
        }
        val id = identify(player, format)
        if (id == null) {
            clearCurrent()
            return
        }
        if (id.key != currentKey) clearCurrent()
        currentKey = id.key
        if (current.value != null || !loaded) return
        val stored = lookup(context, id)
        if (stored != null) {
            show(stored.verdict)
            return
        }
        if (format?.sampleMimeType == MimeTypes.AUDIO_FLAC) lookupContent(context, id)
    }

    private fun show(verdict: LosslessVerdict) {
        current.value = verdict
        checking.value = false
    }

    /** The result stored under the item's key or track key. A track key match is also stored under the key. */
    private fun lookup(context: Context, id: Identity): Entry? {
        synchronized(results) { results[id.key] }?.let { return it }
        val alias = id.alias ?: return null
        val found = synchronized(results) { results[alias] } ?: return null
        // The same song from the same source and quality at a new address.
        remember(context, listOf(id.key), found)
        return found
    }

    /** Reads the start of the item's file on the worker thread and shows a result stored under its content key. */
    private fun lookupContent(context: Context, id: Identity) {
        if (contentLookup == id.key || inFlight == id.key) return
        contentLookup = id.key
        val source = SongPlayer.currentSource
        worker.execute {
            val content = runCatching {
                header(context, id)?.let { contentKey(FlacReader.streamInfo(it, it.size)) }
            }.getOrNull()
            val known = content?.let(::knownContent)
            main.post {
                if (contentLookup == id.key) contentLookup = null
                if (known != null && currentKey == id.key && current.value == null) {
                    remember(context, listOfNotNull(id.key, id.alias), Entry(known, source))
                    show(known)
                }
            }
        }
    }

    /** The first bytes of the item's file, at most [HEADER_BYTES], or null when none are available. */
    @OptIn(UnstableApi::class)
    private fun header(context: Context, id: Identity): ByteArray? {
        val cacheKey = id.cacheKey
        val tap = id.tap
        return when {
            cacheKey != null -> {
                val cache = PlaybackCache.cache(context)
                val cached = cache.getCachedLength(cacheKey, 0L, HEADER_BYTES.toLong())
                if (cached <= 0L) null else readSpans(cache, cacheKey, cached.toInt())
            }
            tap != null -> LosslessTap.read(tap, minOf(tap.bytes, HEADER_BYTES.toLong()).toInt())
            id.local -> open(context, id.uri)?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    ByteArray(minOf(input.channel.size(), HEADER_BYTES.toLong()).toInt()).also { readFully(input, it) }
                }
            }
            else -> null
        }
    }

    @OptIn(UnstableApi::class)
    private fun consider(player: ExoPlayer, attempt: Int) {
        val context = appContext ?: return
        if (player !== SongPlayer.activeExoPlayer()) return
        if (SongPlayer.webPlaybackActive()) {
            clearCurrent()
            return
        }
        val format = player.audioFormat ?: trackFormat(player)
        if (format == null || !supported(format)) {
            clearCurrent()
            return
        }
        val id = identify(player, format)
        if (id == null) {
            clearCurrent()
            return
        }
        if (id.key != currentKey) clearCurrent()
        currentKey = id.key
        if (!loaded) {
            // The stored results are still being read; the check waits for them.
            preload(context)
            schedule(player, 1_000L, attempt)
            return
        }
        val stored = lookup(context, id)
        if (stored != null) {
            show(stored.verdict)
            return
        }
        val tap = id.tap
        if (id.cacheKey == null && !id.local && tap == null) {
            // A pipe stream whose opening was not kept: checking it would mean downloading it again.
            checking.value = false
            return
        }
        if (inFlight == id.key) return
        // A file not checked yet is not decoded in the battery saving modes; stored results
        // above are still shown.
        if (com.music.spotui.power.PowerMode.saving(context)) {
            checking.value = false
            return
        }
        inFlight = id.key
        // Now Playing shows "Checking" from here until the result arrives.
        if (current.value == null) checking.value = true
        val key = id.key
        val alias = id.alias
        val cacheKey = id.cacheKey
        val source = SongPlayer.currentSource
        val title = player.mediaMetadata.title?.toString().orEmpty()
        worker.execute {
            val outcome = runCatching {
                when {
                    cacheKey != null -> checkCached(context, cacheKey)
                    tap != null -> checkTap(tap)
                    else -> checkLocal(context, id.uri, ::knownContent)
                }
            }.onFailure { Log.w(TAG, "check failed for '$title': ${it.message}") }.getOrNull()
            main.post {
                inFlight = null
                val known = outcome?.stored
                when {
                    outcome == null -> if (currentKey == key) checking.value = false
                    known != null -> {
                        // The same audio was checked before under another key; nothing was decoded.
                        remember(context, listOfNotNull(key, alias), Entry(known, source))
                        tap?.let { worker.execute { LosslessTap.release(it) } }
                        Log.i(TAG, "'$title' from ${source.ifBlank { "?" }}: ${known.kind} (stored result for the same audio)")
                        if (currentKey == key) show(known)
                    }
                    outcome.retry && attempt + 1 < MAX_ATTEMPTS && currentKey == key ->
                        schedule(player, RETRY_MS, attempt + 1)
                    else -> {
                        val result = outcome.result
                        if (result != null) {
                            val verdict = result.verdict
                            // A result that more audio could change is shown but not kept, so the
                            // song is checked again when more of it is available.
                            if (!outcome.retry) {
                                remember(context, listOfNotNull(key, alias, outcome.contentKey), Entry(verdict, source))
                                tap?.let { worker.execute { LosslessTap.release(it) } }
                            }
                            val report = result.report
                            Log.i(
                                TAG,
                                "'$title' from ${source.ifBlank { "?" }}: ${verdict.kind} cutoff=${verdict.cutoffHz} " +
                                    "top=${verdict.topHz} bits=${verdict.usedBits}/${report?.bitsPerSample} " +
                                    "windows=${report?.loudWindows} step=${report?.stepHz} noise=${report?.noiseFromHz} " +
                                    "(${outcome.bytes / 1024} KB${if (tap != null) " kept from the stream" else ""}, ${outcome.ms} ms)",
                            )
                            if (currentKey == key) show(verdict)
                        } else if (currentKey == key) {
                            checking.value = false
                        }
                    }
                }
            }
        }
    }

    /**
     * What one check found; [retry] asks for another try once more of the stream is available.
     * [stored] is a result found under the file's [contentKey] without decoding.
     */
    internal class Outcome(
        val result: LosslessAnalysis.Result?,
        val retry: Boolean,
        val bytes: Int,
        val ms: Long,
        val stored: LosslessVerdict? = null,
        val contentKey: String? = null,
    )

    /** The stored verdict for a content key, or null. */
    private fun knownContent(key: String): LosslessVerdict? = synchronized(results) { results[key] }?.verdict

    @OptIn(UnstableApi::class)
    private fun checkCached(context: Context, key: String): Outcome =
        checkCache(PlaybackCache.cache(context), key, SKIP_SECONDS, ::knownContent)

    /** Checks the opening of a pipe stream that [LosslessTap] kept. */
    internal fun checkTap(tap: LosslessTap.Tap, skipSeconds: Double = SKIP_SECONDS, known: (String) -> LosslessVerdict? = ::knownContent): Outcome {
        val available = tap.bytes
        return checkPrefix(
            available = available,
            total = if (tap.ended) available else -1L,
            skipSeconds = skipSeconds,
            known = known,
            readRange = { pos, buf, off, len -> LosslessTap.readRange(tap, pos, buf, off, len) },
            read = { LosslessTap.read(tap, it) },
        )
    }

    /**
     * Reads the cached beginning of the stream stored under [key] in [cache] and checks it. When
     * [known] has a verdict for the stream's [contentKey], that verdict is returned undecoded.
     */
    @OptIn(UnstableApi::class)
    internal fun checkCache(
        cache: androidx.media3.datasource.cache.Cache,
        key: String,
        skipSeconds: Double,
        known: (String) -> LosslessVerdict? = { null },
    ): Outcome {
        val cached = cache.getCachedLength(key, 0L, Long.MAX_VALUE)
        val total = runCatching {
            androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(key))
        }.getOrDefault(-1L)
        return checkPrefix(
            available = cached,
            total = total,
            skipSeconds = skipSeconds,
            known = known,
            readRange = { pos, buf, off, len -> readSpansRange(cache, key, pos, buf, off, len) },
            read = { readSpans(cache, key, it) },
        )
    }

    /**
     * Checks the first [available] bytes of a file of [total] bytes (-1 when unknown), which
     * [read] returns on request. When [readRange] is supplied, the audio is streamed in a bounded
     * window instead of allocating up to [MAX_READ_BYTES] at once.
     */
    internal fun checkPrefix(
        available: Long,
        total: Long,
        skipSeconds: Double,
        known: (String) -> LosslessVerdict?,
        readRange: ((Long, ByteArray, Int, Int) -> Int)? = null,
        read: (Int) -> ByteArray?,
    ): Outcome {
        if (available <= 0L) return Outcome(null, retry = true, bytes = 0, ms = 0)
        val header = read(minOf(available, HEADER_BYTES.toLong()).toInt()) ?: return Outcome(null, retry = true, bytes = 0, ms = 0)
        val flacInfo = FlacReader.streamInfo(header, header.size)
        var alacInfo = if (flacInfo == null) AlacReader.streamInfo(header, header.size) else null
        var head = header
        if (flacInfo == null && alacInfo == null) {
            // An MP4 whose moov box does not fit in the first 64 KB (long sample tables or cover
            // art) is read up to the end of that box.
            val moovEnd = AlacReader.moovEnd(header, header.size)
            if (moovEnd > header.size && moovEnd <= MAX_READ_BYTES) {
                if (moovEnd > available) return Outcome(null, retry = total <= 0L || available < total, bytes = 0, ms = 0)
                head = read(moovEnd.toInt()) ?: return Outcome(null, retry = true, bytes = 0, ms = 0)
                alacInfo = AlacReader.streamInfo(head, head.size)
            }
        }
        val info = flacInfo ?: alacInfo
        val content = if (alacInfo == null) contentKey(flacInfo) else null
        content?.let(known)?.let { return Outcome(null, retry = false, bytes = head.size, ms = 0, stored = it, contentKey = content) }
        val wanted = wantedBytes(info, skipSeconds + MEASURE_SECONDS, if (alacInfo != null) 1.0 else 0.8) + head.size.toLong()
        val length = minOf(available, wanted, MAX_READ_BYTES.toLong()).toInt()
        val started = System.nanoTime()
        val result = if (alacInfo != null) {
            val file = when {
                length <= head.size -> SlidingBytes.of(head)
                readRange != null -> SlidingBytes(length.toLong(), read = readRange)
                else -> SlidingBytes.of(read(length) ?: return Outcome(null, retry = true, bytes = 0, ms = 0))
            }
            val streamed = LosslessAnalysis.analyseAlac(file, AlacReader.config(head), alacInfo, skipSeconds, MEASURE_SECONDS)
            // Part of the stream was removed while it was read: the check needs another try.
            if (file.cut) return Outcome(null, retry = true, bytes = 0, ms = 0)
            streamed
        } else if (readRange != null && length > head.size) {
            var pos = 0L
            var cutShort = false
            val streamed = LosslessAnalysis.analyseChunked(skipSeconds, MEASURE_SECONDS, flacInfo, readNext = { buf, off, maxLen ->
                val remaining = length - pos
                if (remaining <= 0L) -1
                else {
                    val take = minOf(maxLen.toLong(), remaining).toInt()
                    val n = readRange(pos, buf, off, take)
                    if (n > 0) pos += n else cutShort = true
                    n
                }
            })
            // Part of the stream was removed while it was read: the check needs another try.
            if (cutShort) return Outcome(null, retry = true, bytes = 0, ms = 0)
            streamed
        } else {
            val bytes = if (length <= head.size) head else read(length) ?: return Outcome(null, retry = true, bytes = 0, ms = 0)
            LosslessAnalysis.analyse(bytes, bytes.size, skipSeconds, MEASURE_SECONDS, flacInfo)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        // More of the file may arrive while it plays: try again when the part read was too short.
        val stillLoading = total <= 0L || available < total
        val tooShort = available < wanted && stillLoading && LosslessVerdict.wantsMoreAudio(result)
        return Outcome(result, retry = tooShort, bytes = length, ms = ms, contentKey = content)
    }

    /** Reads up to [length] contiguous cached bytes of [key] starting at [from] into [into]. */
    @OptIn(UnstableApi::class)
    internal fun readSpansRange(
        cache: androidx.media3.datasource.cache.Cache,
        key: String,
        from: Long,
        into: ByteArray,
        dstOff: Int,
        length: Int,
    ): Int {
        if (length <= 0) return -1
        var cursor = from
        var filled = 0
        for (span in cache.getCachedSpans(key)) {
            if (filled >= length) break
            if (!span.isCached) break
            if (span.position + span.length <= cursor) continue
            if (span.position > cursor) break
            val file = span.file ?: break
            val skip = cursor - span.position
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(skip)
                val take = minOf((span.length - skip).toInt(), length - filled)
                raf.readFully(into, dstOff + filled, take)
                filled += take
                cursor += take
            }
        }
        return if (filled > 0) filled else -1
    }

    /** Reads the first [length] bytes of [key] from the cache, or null when they are not all cached. */
    @OptIn(UnstableApi::class)
    internal fun readSpans(cache: androidx.media3.datasource.cache.Cache, key: String, length: Int): ByteArray? {
        val out = ByteArray(length)
        var filled = 0
        for (span in cache.getCachedSpans(key)) {
            if (filled >= length) break
            if (!span.isCached || span.position > filled) break
            val file = span.file ?: break
            val skip = filled - span.position
            if (skip >= span.length) continue
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(skip)
                val take = minOf((span.length - skip).toInt(), length - filled)
                raf.readFully(out, filled, take)
                filled += take
            }
        }
        return if (filled >= length) out else null
    }

    /**
     * Checks a saved lossless file at [path] (a file path or a `content://` address) and returns
     * the verdict, or null when the file cannot be read. Used for downloads; reads only the file.
     * Runs on the caller's thread, which must not be the main thread.
     */
    fun checkSavedFile(context: Context, path: String): LosslessVerdict? = runCatching {
        val uri = if (path.startsWith("content://")) Uri.parse(path) else Uri.fromFile(File(path))
        ensureLoaded(context)
        val outcome = checkLocal(context, uri, ::knownContent)
        val verdict = outcome.stored ?: outcome.result?.verdict
        // A saved copy of audio already checked while streaming reuses that result, and a new
        // result is kept under its content key for the stream of the same audio.
        if (verdict != null && outcome.stored == null && outcome.contentKey != null) {
            remember(context, listOf(outcome.contentKey), Entry(verdict, ""))
        }
        verdict
    }.onFailure { Log.w(TAG, "saved file check failed: ${it.javaClass.simpleName}") }.getOrNull()

    private fun open(context: Context, uri: Uri): android.os.ParcelFileDescriptor? =
        if (uri.scheme == "content") {
            context.contentResolver.openFileDescriptor(uri, "r")
        } else {
            android.os.ParcelFileDescriptor.open(File(uri.path ?: return null), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        }

    /** Reads a stretch of a file on the phone and checks it: from the start for ALAC, from a quarter of the way in for FLAC. */
    private fun checkLocal(context: Context, uri: Uri, known: (String) -> LosslessVerdict? = { null }): Outcome {
        val started = System.nanoTime()
        val descriptor = open(context, uri) ?: return Outcome(null, false, 0, 0)
        descriptor.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { input ->
                val channel = input.channel
                val size = channel.size()
                val header = ByteArray(minOf(size, HEADER_BYTES.toLong()).toInt())
                readFully(input, header)
                val flacInfo = FlacReader.streamInfo(header, header.size)
                var alacInfo = if (flacInfo == null) AlacReader.streamInfo(header, header.size) else null
                var head = header
                var moovEnd = 0L
                if (flacInfo == null && alacInfo == null) {
                    // A moov box larger than the first 64 KB (cover art, long tables) is read whole.
                    val end = AlacReader.moovEnd(header, header.size)
                    if (end > header.size && end <= minOf(size, MAX_READ_BYTES.toLong())) {
                        head = ByteArray(end.toInt())
                        channel.position(0)
                        readFully(input, head)
                        alacInfo = AlacReader.streamInfo(head, head.size)
                        moovEnd = end
                    }
                }
                if (alacInfo != null) {
                    // ALAC lives in MP4 fragments, so the stretch is read from the start after a short intro.
                    val wanted = wantedBytes(alacInfo, MEASURE_SECONDS + SKIP_SECONDS, 1.0).toLong() + moovEnd
                    val length = minOf(size, wanted, MAX_READ_BYTES.toLong()).toInt()
                    val opening = SlidingBytes(length.toLong()) { position, into, offset, count ->
                        channel.position(position)
                        input.read(into, offset, count)
                    }
                    val result = LosslessAnalysis.analyseAlac(opening, AlacReader.config(head), alacInfo, SKIP_SECONDS, MEASURE_SECONDS)
                    return Outcome(result, retry = false, bytes = length, ms = (System.nanoTime() - started) / 1_000_000)
                } else {
                    val content = contentKey(flacInfo)
                    content?.let(known)?.let {
                        return Outcome(null, retry = false, bytes = header.size, ms = 0, stored = it, contentKey = content)
                    }
                    val wanted = wantedBytes(flacInfo, MEASURE_SECONDS).toLong()
                    val from = if (size > wanted * 2) size / 4 else 0L
                    val length = minOf(size - from, wanted).toInt()
                    channel.position(from)
                    var remaining = length
                    val result = LosslessAnalysis.analyseChunked(0.0, MEASURE_SECONDS, flacInfo, readNext = { buf, off, maxLen ->
                        if (remaining <= 0) -1
                        else {
                            val take = minOf(maxLen, remaining)
                            val n = input.read(buf, off, take)
                            if (n > 0) remaining -= n
                            n
                        }
                    })
                    return Outcome(result, retry = false, bytes = length, ms = (System.nanoTime() - started) / 1_000_000, contentKey = content)
                }
            }
        }
    }

    /**
     * Fills [into] from [input]. A stream is read rather than its channel, because a channel copies
     * through a second buffer of the same size, which stays with the thread.
     */
    private fun readFully(input: FileInputStream, into: ByteArray) {
        var filled = 0
        while (filled < into.size) {
            val count = input.read(into, filled, into.size - filled)
            if (count < 0) break
            filled += count
        }
    }

    /**
     * Bytes that hold about [seconds] of the stream. [ratio] is the share of PCM size the codec
     * keeps: FLAC usually keeps 50 to 70 %, ALAC a little more of the PCM size.
     */
    private fun wantedBytes(info: FlacReader.StreamInfo?, seconds: Double, ratio: Double = 0.8): Int {
        val rate = info?.sampleRate?.takeIf { it > 0 } ?: 48_000
        val channels = info?.channels?.takeIf { it > 0 } ?: 2
        val bits = info?.bitsPerSample?.takeIf { it > 0 } ?: 24
        val pcmPerSecond = rate.toLong() * channels * bits / 8
        return (pcmPerSecond * ratio * seconds).toLong().coerceIn(2L * 1024 * 1024, MAX_READ_BYTES.toLong()).toInt()
    }

    private fun remember(context: Context, keys: List<String>, entry: Entry) {
        if (keys.isEmpty()) return
        synchronized(results) { keys.forEach { results[it] = entry } }
        // The snapshot is taken on the worker after the stored results were read, so an early
        // result cannot replace the file with a shorter list.
        worker.execute {
            runCatching {
                ensureLoaded(context)
                save(context, synchronized(results) { results.toList() })
            }
        }
    }

    /** Reads the stored results on the worker thread, then shows a stored result for the playing item. */
    private fun preload(context: Context) {
        if (loaded || !loadQueued.compareAndSet(false, true)) return
        worker.execute {
            ensureLoaded(context)
            main.post { SongPlayer.activeExoPlayer()?.let { if (current.value == null) refresh(it) } }
        }
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        try {
            val file = File(context.filesDir, STORE_FILE)
            if (!file.isFile) return
            runCatching {
                val stored = parseStore(file.readText())
                synchronized(results) {
                    // A result found since the app started is newer than the stored one.
                    for ((key, entry) in stored) if (!results.containsKey(key)) results[key] = entry
                }
            }.onFailure { Log.w(TAG, "stored results could not be read: ${it.message}") }
        } finally {
            loaded = true
        }
    }

    /** The results in the stored JSON [text], oldest first, without version 1 verified results (see [STORE_VERSION]). */
    internal fun parseStore(text: String): List<Pair<String, Entry>> {
        val root = JSONObject(text)
        val items = root.optJSONObject("items") ?: return emptyList()
        val older = root.optInt("version", 1) < STORE_VERSION
        val out = ArrayList<Pair<String, Entry>>()
        for (key in items.keys()) {
            val o = items.optJSONObject(key) ?: continue
            val kind = runCatching { LosslessVerdict.Kind.valueOf(o.optString("kind")) }.getOrNull() ?: continue
            if (older && (kind == LosslessVerdict.Kind.VERIFIED || kind == LosslessVerdict.Kind.HIRES_VERIFIED)) continue
            out += key to Entry(
                LosslessVerdict(
                    kind = kind,
                    label = o.optString("label"),
                    detail = o.optString("detail"),
                    cutoffHz = o.optInt("cutoff", 0).takeIf { it > 0 },
                    topHz = o.optInt("top", 0),
                    usedBits = o.optInt("bits", 0),
                ),
                o.optString("source"),
            )
        }
        return out
    }

    private fun save(context: Context, entries: List<Pair<String, Entry>>) {
        val items = JSONObject()
        for ((key, entry) in entries) {
            val v = entry.verdict
            items.put(
                key,
                JSONObject()
                    .put("kind", v.kind.name)
                    .put("label", v.label)
                    .put("detail", v.detail)
                    .put("cutoff", v.cutoffHz ?: 0)
                    .put("top", v.topHz)
                    .put("bits", v.usedBits)
                    .put("source", entry.source),
            )
        }
        val file = File(context.filesDir, STORE_FILE)
        val temp = File(context.filesDir, "$STORE_FILE.tmp")
        temp.writeText(JSONObject().put("version", STORE_VERSION).put("items", items).toString())
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }
}
