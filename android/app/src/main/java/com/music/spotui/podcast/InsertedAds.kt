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

package com.music.spotui.podcast

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.Cache
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.di.SongPlayer
import com.music.spotui.threads.Workers
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Finds advertisements that a podcast host added to the audio file of an episode, so
 * [SponsorSkip] can move past them with the same Undo notice it uses for sponsor segments.
 *
 * Hosts that add advertisements join separately encoded files into the episode when it is
 * requested. The episode's own frames are then byte-identical in every copy, while the added
 * parts differ between listeners, requests and episodes. Three sources find them, all by
 * comparing frame hashes ([Mp3FrameHashes], [InsertedAdMatcher]) without decoding audio:
 *
 * 1. A library of advertisements found before (`library.bin`), which recognises them in any
 *    later episode.
 * 2. The frame hashes of episodes played before (`episodes/`): frames shared with another
 *    episode were joined in, because each recording is encoded on its own.
 * 3. On an unmetered network, a second copy of the episode requested under Spotishit's own name
 *    (setting "Compare with a second copy"), which the host usually fills with other
 *    advertisements. It is requested only while the difference between the file's length and the
 *    episode length the catalog lists is not yet accounted for.
 *
 * On an unmetered network the episode is read with the request the player makes (same address
 * and User-Agent), which returns the same file, so the whole file is known within seconds; what is
 * found is used only after the bytes the player cached are confirmed to be the same file. On a
 * metered network only the bytes the player has already cached are read, so no data is spent.
 * Each advertisement found is added to the library. An Undo on a skipped part keeps that part,
 * here and in later episodes (`kept.bin`).
 *
 * A download is checked as soon as its file is complete ([clean]), and what the host added is cut out of
 * the file when it accounts for the whole difference to the episode's length ([Mp3Cut]).
 *
 * Only MP3 files are read; other formats are left alone. Everything is stored on this device in
 * `no_backup/podcast-ads`, results in `spotishit_inserted_ad_results` and settings in
 * `spotishit_inserted_ads`.
 */
object InsertedAds {
    private const val TAG = "SpotishitAds"
    private const val PREFS = "spotishit_inserted_ads"
    private const val RESULTS_PREFS = "spotishit_inserted_ad_results"
    private const val KEY_ON = "on"
    private const val KEY_COMPARE = "compare_copy"

    /** The player's names for an episode that plays from the publisher's file, streamed or downloaded. */
    private val FILE_SOURCES = setOf("Podcast", "Downloaded")

    /** The category of the segments this class publishes. */
    const val CATEGORY = "inserted_ad"

    private const val FOLDER = "podcast-ads"
    private const val LIBRARY_FILE = "library.bin"
    private const val KEPT_FILE = "kept.bin"
    private const val EPISODES_FOLDER = "episodes"
    private const val LIBRARY_MAGIC = 0x53504144 // "SPAD"

    /** Found parts shorter than this are not skipped. */
    private const val MIN_AD_MS = 3_000L

    /** Found parts closer together than this are skipped as one. */
    private const val JOIN_GAP_MS = 2_000L

    /** A part shared with another episode that is longer than this means the same recording. */
    private const val MAX_AD_RUN_MS = 6L * 60_000L

    /** At most this share of an episode is ever skipped. */
    private const val MAX_SHARE = 0.6

    /** A run both copies share counts as an advertisement in the same place up to this length. */
    private const val SANDWICH_MAX_MS = 75_000L

    /** A second copy is requested only while at least this much added time is unaccounted for. */
    private const val COMPARE_MIN_UNEXPLAINED_MS = 15_000L

    /** Found time may exceed the length difference by this much (catalog lengths are approximate). */
    private const val EXCESS_SLACK_MS = 45_000L

    /** Parts are cut out of a downloaded file only when they are as long as the added time, give or take this much. */
    private const val CUT_SLACK_MS = 3_000L

    /** Storage that stays free while the shorter file is written beside the whole one. */
    private const val SPARE_BYTES = 32L * 1024L * 1024L

    /** Library passes during reading, after this many new bytes. */
    private const val PASS_BYTES = 1_500_000L

    /** Passes over earlier episodes while following the player's cache, after this many new bytes. */
    private const val CROSS_PASS_BYTES = 4_000_000L

    /** Bytes of the player's cached copy compared with the file that was read, per cached span. */
    private const val VERIFY_BYTES = 64 * 1024

    /** Cached spans of the player's copy compared at most. */
    private const val VERIFY_SPANS = 8

    /** Frames whose offset and hash are stored with a result, to recognise the same file later. */
    private const val SAMPLES = 12

    /** Frame hashes of earlier episodes kept: files and bytes. */
    private const val EPISODES_MAX_FILES = 40
    private const val EPISODES_MAX_BYTES = 30L * 1024L * 1024L

    /** Earlier episodes compared with each new one, newest first. */
    private const val EPISODES_COMPARED = 20

    /** An episode read only in part is remembered from this length on. */
    private const val REMEMBER_PARTIAL_MS = 5L * 60_000L

    /** Frames kept in the library at most (8 bytes each). */
    private const val LIBRARY_MAX_FRAMES = 700_000

    /** Stored results kept on the device. */
    private const val RESULTS_LIMIT = 300

    /** How long the second copy may still take after the first one was read. */
    private const val COMPARE_WAIT_MS = 4L * 60_000L

    /** How long the first copy may take while the second one is read beside it. */
    private const val READ_WITH_FIRST_MS = 10L * 60_000L

    private val worker = Workers.single("SpotishitAds")
    private val copyWorker = Workers.single("SpotishitAdsCopy")
    private val keepWorker = Workers.single("SpotishitAdsKeep")
    private val storeLock = Any()

    private val found = ConcurrentHashMap<String, List<LongRange>>()
    private val versionCounter = AtomicInteger()

    /** Parts of an episode the listener chose to play with Undo during this play, in milliseconds. */
    private val keptNow = ConcurrentHashMap<String, MutableList<LongRange>>()

    /** Changes whenever a result is published or withdrawn. */
    val version: Int get() = versionCounter.get()

    @Volatile
    private var current: Job? = null

    // Length and position of the episode that plays, written on the main thread by [observe].
    @Volatile
    private var observedEpisode = ""

    @Volatile
    private var observedDurationMs = 0L

    @Volatile
    private var observedPositionMs = 0L

    private var libraryEntries: MutableList<LibraryEntry>? = null
    private var keptEntries: MutableList<LibraryEntry>? = null

    private class LibraryEntry(val hashes: LongArray, var lastUsed: Long)

    private val client: OkHttpClient by lazy {
        com.music.spotui.net.SharedHttp.base.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    // ---- settings -------------------------------------------------------------------------

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether inserted advertisements are found and skipped. On by default. */
    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        if (!on) {
            current?.cancel()
            found.clear()
            versionCounter.incrementAndGet()
        }
    }

    /** Whether a second copy may be requested on unmetered networks. On by default. */
    @JvmStatic
    fun compareEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_COMPARE, true)

    @JvmStatic
    fun setCompareEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_COMPARE, on).apply()
    }

    // ---- playback -------------------------------------------------------------------------

    /**
     * Starts looking for inserted advertisements in the episode [episodeId] that the player
     * streams from [url]. [expectedMs] is the episode length the catalog lists (0 when unknown).
     * Called on the main thread when the episode starts; never waits.
     */
    @JvmStatic
    fun start(context: Context, episodeId: String, url: String, expectedMs: Long) {
        if (episodeId.isBlank() || !url.startsWith("http", ignoreCase = true) || !enabled(context)) return
        begin(context, episodeId, url, expectedMs, null)
    }

    /**
     * Starts looking for inserted advertisements in the downloaded [file] of [episodeId], which is
     * read from the phone. As for a streamed episode, a second copy is requested only on an
     * unmetered network. Called on the main thread when the episode starts; never waits.
     */
    @JvmStatic
    fun startSaved(context: Context, episodeId: String, file: File, expectedMs: Long) {
        if (episodeId.isBlank() || !enabled(context)) return
        begin(context, episodeId, file.path, expectedMs, file)
    }

    /** How a check of a downloaded file ended. */
    internal enum class Cleaned {
        /** The parts are cut out of the file. */
        CUT,

        /** Nothing was added, or it was found and is skipped when the episode plays, or the file cannot be read. */
        DONE,

        /** Parts are missing, because there was no unmetered network or no answer; a later check can find them. */
        LATER,
    }

    /**
     * Looks for inserted advertisements in the complete [file] of [episodeId], which does not play, and cuts
     * them out. [address] is where the file came from; a second copy is requested only on an unmetered network
     * and only when the file is longer than the episode ([expectedMs]) by more than what is found without it.
     *
     * The file is changed only when the parts found are as long as that difference. Otherwise it stays whole,
     * and what was found is skipped when the episode plays, where Undo brings a part back. Blocks the calling
     * thread; [stopped] is asked while it reads.
     */
    internal fun clean(context: Context, episodeId: String, file: File, address: String, expectedMs: Long, stopped: () -> Boolean = { false }): Cleaned {
        val app = context.applicationContext
        if (!enabled(app) || !file.isFile) return Cleaned.DONE
        val job = Job(app, episodeId, address, expectedMs, file, playing = false, stopped = stopped)
        job.run()
        val check = job.checked ?: return if (job.unreadable) Cleaned.DONE else Cleaned.LATER
        if (check.missingMs > CUT_SLACK_MS) return Cleaned.LATER
        if (check.ranges.isEmpty() || !check.exact || stopped()) return Cleaned.DONE
        if (file.parentFile.let { it == null || it.usableSpace < file.length() + SPARE_BYTES }) return Cleaned.DONE
        val shorter = File(file.parentFile, file.name + ".cut")
        if (!Mp3Cut.write(file, check.frames, check.ranges, shorter)) {
            Log.w(TAG, "$episodeId: the parts could not be cut out; they are skipped")
            return Cleaned.DONE
        }
        val before = file.length()
        // From here on the file has no such parts, and a result for its old form would skip the wrong ones.
        forget(app, episodeId)
        val replaced = !stopped() && runCatching { Files.move(shorter.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING) }.isSuccess
        if (!replaced) {
            shorter.delete()
            return Cleaned.LATER
        }
        Log.i(TAG, "$episodeId: ${check.ranges.size} part(s) cut out, ${(before - file.length()) / 1024} KB")
        Mp3Cut.read(file)?.let { store(app, episodeId, it, emptyList()) }
        return Cleaned.CUT
    }

    /** Stores the result for the file of [frames]: the [ranges] to skip and a few frames that recognise the file. */
    private fun store(context: Context, episodeId: String, frames: Mp3FrameHashes, ranges: List<LongRange>) {
        val count = frames.count
        val picks = (listOf(0, 1, 2) + List(SAMPLES) { it * (count - 1) / (SAMPLES - 1).coerceAtLeast(1) }).distinct().filter { it in 0 until count }
        store(context, episodeId, frames.bytesRead, ranges, picks.map { frames.offset(it) to frames.hash(it) })
    }

    private fun begin(context: Context, episodeId: String, url: String, expectedMs: Long, file: File?) {
        val running = current
        if (running != null && !running.cancelled && !running.finished && running.episodeId == episodeId && running.url == url) return
        running?.cancel()
        keptNow.remove(episodeId)
        if (found.remove(episodeId) != null) versionCounter.incrementAndGet()
        val job = Job(context.applicationContext, episodeId, url, expectedMs, file)
        current = job
        worker.execute(job)
    }

    /** Records the length and position of the episode that plays; called by [SponsorSkip] on the main thread. */
    internal fun observe(episodeId: String, durationMs: Long, positionMs: Long) {
        observedEpisode = episodeId
        observedDurationMs = durationMs
        observedPositionMs = positionMs
    }

    /**
     * The parts of [episodeId] to skip in the file that plays now; empty while none are known.
     * Each segment's id names its start, so it stays the same when more of the part is found.
     */
    fun segments(context: Context, episodeId: String): List<SponsorSegments.Segment> {
        if (!enabled(context)) return emptyList()
        val ranges = found[episodeId] ?: return emptyList()
        return ranges.map { SponsorSegments.Segment(it.first, it.last, CATEGORY, "ad:${it.first}") }
    }

    /**
     * The inserted parts found in the file of the episode that plays now, in file time, or an
     * empty list when the episode plays the catalog copy (which has none) or nothing was found.
     */
    private fun currentRanges(): List<LongRange> {
        // Another device plays its own copy, and its positions are not those of a file here.
        if (com.music.spotui.connect.RemoteFollow.active) return emptyList()
        val query = com.music.spotui.di.SongPlayer.currentRequest
        if (!query.startsWith("episode:") || com.music.spotui.di.SongPlayer.currentSource !in FILE_SOURCES) return emptyList()
        return found[query.removePrefix("episode:").substringBefore('?')].orEmpty()
    }

    /**
     * Converts a position in the playing episode's file to the episode's catalog time, which the
     * transcript and chapters use: the inserted parts before it are left out, and a position inside
     * one counts as the point where it starts.
     */
    @JvmStatic
    fun toCatalogMs(fileMs: Long): Long = toCatalogMs(fileMs, currentRanges())

    /** [toCatalogMs] for the file that plays now, also after another copy of the episode has taken over. */
    internal fun catalogClock(): (Long) -> Long {
        val ranges = currentRanges()
        return { toCatalogMs(it, ranges) }
    }

    /** Whether the episode that plays comes from the publisher's file, to which its host may have added parts. */
    internal fun playsFile(): Boolean = SongPlayer.currentSource in FILE_SOURCES

    /** Converts a catalog time (a transcript line or a chapter) to the position in the playing file. */
    @JvmStatic
    fun toFileMs(catalogMs: Long): Long = toFileMs(catalogMs, currentRanges())

    /**
     * The catalog time of [positionMs] in [episodeId], the episode that plays, or null while it
     * plays from the publisher's file and the parts added to that file are not known.
     */
    internal fun catalogPlace(episodeId: String, positionMs: Long): Long? {
        if (SongPlayer.currentSource !in FILE_SOURCES) return positionMs
        return found[episodeId]?.let { toCatalogMs(positionMs, it) }
    }

    internal fun toCatalogMs(fileMs: Long, ranges: List<LongRange>): Long {
        var removed = 0L
        for (range in ranges.sortedBy { it.first }) {
            if (range.first >= fileMs) break
            removed += minOf(fileMs, range.last) - range.first
        }
        return (fileMs - removed).coerceAtLeast(0L)
    }

    internal fun toFileMs(catalogMs: Long, ranges: List<LongRange>): Long {
        var position = catalogMs
        for (range in ranges.sortedBy { it.first }) {
            if (range.first > position) break
            // A catalog time at or after an inserted part's start lies after that part in the file.
            position += range.last - range.first
        }
        return position
    }

    /**
     * The listener chose Undo on a skipped part: it plays, in this episode and wherever it is
     * found later, and the library entries that matched it are dropped.
     */
    fun undone(context: Context, episodeId: String, segment: SponsorSegments.Segment) {
        val range = segment.startMs..segment.endMs
        keptNow.computeIfAbsent(episodeId) { java.util.Collections.synchronizedList(ArrayList()) }.add(range)
        found.computeIfPresent(episodeId) { _, ranges -> ranges.filter { it.last <= range.first || it.first >= range.last } }
        versionCounter.incrementAndGet()
        val job = current?.takeIf { it.episodeId == episodeId } ?: return
        keepWorker.execute {
            runCatching { job.keep(segment.startMs, segment.endMs) }
                .onFailure { Log.w(TAG, "could not keep a part of $episodeId: ${it.message}") }
        }
    }

    private fun publish(episodeId: String, ranges: List<LongRange>) {
        val kept = keptNow[episodeId]?.let { synchronized(it) { it.toList() } }.orEmpty()
        val shown = if (kept.isEmpty()) ranges else ranges.filter { r -> kept.none { k -> r.first < k.last && r.last > k.first } }
        if (found[episodeId] == shown) return
        found[episodeId] = shown
        versionCounter.incrementAndGet()
    }

    // ---- one episode ----------------------------------------------------------------------

    private class Job(
        val app: Context,
        val episodeId: String,
        val url: String,
        val expectedMs: Long,
        /** The downloaded file the player plays, or null when it streams from [url]. */
        val file: File?,
        /** Whether the episode plays. Otherwise nothing is published, and [checked] holds what was found. */
        val playing: Boolean = true,
        private val stopped: () -> Boolean = { false },
    ) : Runnable {
        @Volatile
        var cancelled = false
            get() = field || stopped()

        /** What was found in a file that was read to its end, and whether that is all that was added to it. */
        class Check(val frames: Mp3FrameHashes, val ranges: List<IntRange>, val exact: Boolean, val missingMs: Long)

        var checked: Check? = null
            private set
        val unreadable: Boolean get() = frames.unsupported

        @Volatile
        var finished = false
        private val calls = ConcurrentHashMap.newKeySet<Call>()

        /** The file being read: the player's copy. */
        @Volatile
        private var frames = Mp3FrameHashes()
        private var crossRanges: List<IntRange> = emptyList()
        private var crossFrom = 0
        private var verified = false

        fun cancel() {
            cancelled = true
            calls.forEach { runCatching { it.cancel() } }
        }

        fun track(call: Call) {
            calls += call
        }

        private fun stillPlaying(): Boolean =
            SongPlayer.currentRequest.removePrefix("episode:").substringBefore('?') == episodeId

        private fun active(): Boolean = !cancelled && (!playing || stillPlaying())

        override fun run() {
            try {
                if (active()) work()
            } catch (t: Throwable) {
                if (!cancelled) Log.w(TAG, "inserted ad check stopped for $episodeId: ${t.message}")
            } finally {
                finished = true
                calls.clear()
            }
        }

        private fun work() {
            val cache = PlaybackCache.cache(app)
            if (playing && reuseStored(cache)) return
            val unmetered = unmetered(app)
            val playerMs = if (!playing) 0L else waitFor(5_000L) { observedDurationMs.takeIf { observedEpisode == episodeId && it > 0L } } ?: 0L
            val excessMs = if (expectedMs > 0L && playerMs > 0L) playerMs - expectedMs else -1L
            // The length of a file that does not play is known once it was read, which takes a moment only.
            val compare = playing && unmetered && compareEnabled(app) && (excessMs < 0L || excessMs >= COMPARE_MIN_UNEXPLAINED_MS)
            Log.i(
                TAG,
                "$episodeId: checking (${if (unmetered) "whole file" else "cached bytes only"}, file ${playerMs / 1000} s, " +
                    "listed ${expectedMs / 1000} s, second copy ${if (compare) "yes" else "no"}${if (file != null) ", downloaded" else ""})",
            )
            val library = library(app)
            var second = if (compare) SecondCopy(this).also { copyWorker.execute(it) } else null
            var complete: Boolean
            try {
                complete = if (unmetered && file == null) readNetwork(cache, library) else readCache(cache, library)
                if (unmetered && file == null && !cancelled && !frames.unsupported && frames.count > 0 && !verifyAgainstPlayer(cache, finalCheck = true)) {
                    // The player plays another copy (for example one cached on an earlier day):
                    // only that copy's cached bytes count.
                    Log.w(TAG, "$episodeId: the player's copy differs from the file read; using its cached bytes")
                    second?.cancel()
                    second = null
                    withdraw()
                    frames = Mp3FrameHashes()
                    crossRanges = emptyList()
                    crossFrom = 0
                    complete = readCache(cache, library)
                }
            } catch (t: Throwable) {
                second?.cancel()
                throw t
            }
            if (frames.unsupported) {
                second?.cancel()
                Log.i(TAG, "$episodeId: not an MP3 file; not checked")
                return
            }
            if (cancelled || frames.count == 0) {
                second?.cancel()
                return
            }
            val a = frames.hashesInPlace()
            val count = frames.count
            val minFrames = frames.msToFrames(MIN_AD_MS)
            val joinFrames = frames.msToFrames(JOIN_GAP_MS)
            val matches = library.match(a, count)
            val libraryRanges = InsertedAdMatcher.merge(matches.map { it.range }, joinFrames, 1)
            crossPass()
            val cross = crossRanges
            var explainedMs = msOf(InsertedAdMatcher.merge(libraryRanges + cross, joinFrames, minFrames))
            val excess = if (expectedMs > 0L && complete) frames.durationMs() - expectedMs else -1L
            var copyRanges = emptyList<IntRange>()
            var sandwichRanges = emptyList<IntRange>()
            if (!playing && complete && unmetered && compareEnabled(app) && excess - explainedMs >= COMPARE_MIN_UNEXPLAINED_MS) {
                second = SecondCopy(this).also { it.run() }
            }
            val copyJob = second
            if (copyJob != null) {
                if (excess >= 0L && excess - explainedMs < 10_000L) {
                    copyJob.cancel()
                    Log.i(TAG, "$episodeId: second copy not needed (${explainedMs / 1000} s of ${excess / 1000} s found)")
                } else {
                    val copy = copyJob.await(COMPARE_WAIT_MS)
                    if (copy != null && copy.count > 0 && !cancelled) {
                        val comparison = InsertedAdMatcher.compareCopies(a, count, copy.hashesInPlace(), copy.count, minFrames)
                        copyRanges = comparison.inserted
                        explainedMs = msOf(InsertedAdMatcher.merge(libraryRanges + cross + copyRanges, joinFrames, minFrames))
                        if (excess >= 0L) {
                            var unexplained = excess - explainedMs
                            val accepted = ArrayList<IntRange>()
                            for (run in InsertedAdMatcher.sandwiched(comparison, joinFrames, frames.msToFrames(SANDWICH_MAX_MS))) {
                                val runMs = frames.timeMs(run.aEnd) - frames.timeMs(run.aStart)
                                if (unexplained >= runMs - 5_000L) {
                                    accepted += run.aStart until run.aEnd
                                    unexplained -= runMs
                                }
                            }
                            sandwichRanges = accepted
                        }
                    }
                }
            }
            if (cancelled) return
            var ranges = InsertedAdMatcher.merge(libraryRanges + cross + copyRanges + sandwichRanges, joinFrames, minFrames)
            if (excess >= 0L && msOf(ranges) > excess + maxOf(EXCESS_SLACK_MS, excess * 15 / 100)) {
                Log.w(TAG, "$episodeId: ${msOf(ranges) / 1000} s found for ${excess / 1000} s added; using the library and earlier episodes only")
                ranges = InsertedAdMatcher.merge(libraryRanges + cross, joinFrames, minFrames)
            }
            ranges = withoutKept(a, count, ranges)
            if (ranges.sumOf { it.last - it.first + 1 } > count * MAX_SHARE) {
                Log.w(TAG, "$episodeId: more than ${(MAX_SHARE * 100).toInt()} % of the episode matched; nothing is skipped")
                ranges = emptyList()
            }
            show(ranges)
            Log.i(
                TAG,
                "$episodeId: ${ranges.size} inserted part(s), ${msOf(ranges) / 1000} s (library ${msOf(libraryRanges) / 1000} s, " +
                    "earlier episodes ${msOf(cross) / 1000} s, second copy ${msOf(copyRanges) / 1000} s, " +
                    "between ${msOf(sandwichRanges) / 1000} s; read ${frames.durationMs() / 1000} s${if (complete) "" else " in part"}, " +
                    "listed ${expectedMs / 1000} s): " +
                    ranges.joinToString { "${frames.timeMs(it.first) / 1000}-${frames.timeMs(it.last + 1) / 1000} s" },
            )
            if (!complete && frames.durationMs() < REMEMBER_PARTIAL_MS) return
            touchLibrary(matches.map { it.entry }.toSet())
            val learned = InsertedAdMatcher.subtract(InsertedAdMatcher.merge(cross + copyRanges + sandwichRanges, 0, 1), libraryRanges)
                .filter { it.last - it.first + 1 >= minFrames && frames.timeMs(it.last + 1) - frames.timeMs(it.first) <= MAX_AD_RUN_MS }
            learn(a, withoutKept(a, count, learned))
            rememberEpisode(a, count)
            if (!complete) return
            store(app, episodeId, frames, ranges.map { frames.timeMs(it.first)..frames.timeMs(it.last + 1) })
            if (playing) return
            val foundMs = msOf(ranges)
            checked = Check(frames, ranges, exact = excess >= 0L && kotlin.math.abs(excess - foundMs) <= CUT_SLACK_MS, missingMs = excess - foundMs)
        }

        /**
         * Publishes the stored result when it was made for the file the player plays now, which
         * is recognised by stored frame samples found in the player's cached bytes.
         */
        private fun reuseStored(cache: Cache): Boolean {
            val stored = readStored(app, episodeId) ?: return false
            val ok = waitFor(10_000L) {
                val length = playerLength()
                when {
                    length > 0L && length != stored.fileLength -> false
                    else -> samplesMatch(cache, stored.samples)
                }
            } ?: false
            if (!ok) return false
            publish(episodeId, stored.ranges)
            Log.i(TAG, "$episodeId: ${stored.ranges.size} stored part(s) for the same file")
            return true
        }

        /** True when two or more samples are cached and all match, false on a mismatch, null while unknown. */
        private fun samplesMatch(cache: Cache, samples: List<Pair<Long, Long>>): Boolean? {
            val source = CacheDataSource(cache, null)
            val buffer = ByteArray(2_048)
            var matched = 0
            for ((offset, hash) in samples) {
                if (file == null && !cache.isCached(url, offset, buffer.size.toLong())) continue
                val read = readCached(source, offset, buffer, buffer.size)
                val size = Mp3FrameHashes.rawFrameSize(buffer, 0)
                if (read <= 0 || size <= 0 || size > read) continue
                if (Mp3FrameHashes.frameHash(buffer, 0, size) != hash) return false
                matched++
            }
            return if (matched >= 2) true else null
        }

        /** Reads the file with the player's request; returns whether it was read to the end. */
        private fun readNetwork(cache: Cache, library: InsertedAdMatcher.AdLibrary): Boolean {
            val request = Request.Builder().url(url)
                .header("User-Agent", SongPlayer.STREAM_USER_AGENT)
                .header("Accept-Encoding", "identity")
                .build()
            val call = client.newCall(request)
            track(call)
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "$episodeId: file request answered ${response.code}")
                    return false
                }
                val input = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var nextPass = PASS_BYTES
                while (true) {
                    if (!active()) return false
                    val n = input.read(buffer)
                    if (n < 0) break
                    frames.feed(buffer, 0, n)
                    if (frames.unsupported) return false
                    if (frames.bytesRead >= nextPass) {
                        nextPass = frames.bytesRead + PASS_BYTES
                        pass(cache, library, network = true, cross = false)
                    }
                }
            }
            frames.finish()
            pass(cache, library, network = true, cross = true)
            return true
        }

        /** Reads what the player cached, following it while the episode plays; returns whether all was read. */
        private fun readCache(cache: Cache, library: InsertedAdMatcher.AdLibrary): Boolean {
            val source = CacheDataSource(cache, null)
            val buffer = ByteArray(256 * 1024)
            var position = 0L
            var nextPass = PASS_BYTES
            var nextCross = CROSS_PASS_BYTES
            while (active()) {
                val total = playerLength()
                if (total > 0L && position >= total) {
                    frames.finish()
                    pass(cache, library, network = false, cross = true)
                    return true
                }
                val cached = if (file != null) total - position else cache.getCachedLength(url, position, Long.MAX_VALUE)
                if (cached <= 0L) {
                    if (file != null) break
                    // The player has not cached the next bytes yet. When it plays far beyond them
                    // (after a seek), they are not coming and the reading ends.
                    if (observedEpisode == episodeId && observedPositionMs > frames.durationMs() + 15L * 60_000L) break
                    Thread.sleep(1_500L)
                    continue
                }
                val read = readCached(source, position, buffer, minOf(cached, buffer.size.toLong()).toInt())
                if (read <= 0) break
                frames.feed(buffer, 0, read)
                position += read
                if (frames.unsupported) return false
                if (frames.bytesRead >= nextPass) {
                    nextPass = frames.bytesRead + PASS_BYTES
                    val withCross = frames.bytesRead >= nextCross
                    if (withCross) nextCross = frames.bytesRead + CROSS_PASS_BYTES
                    pass(cache, library, network = false, cross = withCross)
                }
            }
            return false
        }

        /** The length of the file the player plays, or a value of 0 or less while it is not known. */
        private fun playerLength(): Long = file?.length() ?: PlaybackCache.contentLength(app, url)

        private fun readCached(source: CacheDataSource, position: Long, buffer: ByteArray, length: Int): Int {
            if (file != null) return readFile(file, position, buffer, length)
            val spec = DataSpec.Builder().setUri(Uri.parse(url)).setKey(url).setPosition(position).setLength(length.toLong()).build()
            var read = 0
            try {
                source.open(spec)
                while (read < length) {
                    val n = source.read(buffer, read, length - read)
                    if (n < 0) break
                    read += n
                }
            } catch (t: Throwable) {
                if (read == 0) return -1
            } finally {
                runCatching { source.close() }
            }
            return read
        }

        /** Reads up to [length] bytes of the downloaded [saved] at [position]; returns how many, or -1. */
        private fun readFile(saved: File, position: Long, buffer: ByteArray, length: Int): Int = runCatching {
            RandomAccessFile(saved, "r").use { input ->
                input.seek(position)
                var read = 0
                while (read < length) {
                    val n = input.read(buffer, read, length - read)
                    if (n < 0) break
                    read += n
                }
                read
            }
        }.getOrDefault(-1)

        /**
         * Matches the library (and with [cross] the earlier episodes) against what was read so
         * far and publishes the parts found. A file read over the network is used only once it
         * was confirmed to be the player's copy.
         */
        private fun pass(cache: Cache, library: InsertedAdMatcher.AdLibrary, network: Boolean, cross: Boolean) {
            if (frames.count == 0) return
            if (network && !verified && !verifyAgainstPlayer(cache, finalCheck = false)) return
            if (cross) crossPass()
            val a = frames.hashesInPlace()
            val count = frames.count
            val joinFrames = frames.msToFrames(JOIN_GAP_MS)
            val matched = if (library.entries.isEmpty()) emptyList() else library.match(a, count).map { it.range }
            val ranges = InsertedAdMatcher.merge(matched + crossRanges, joinFrames, frames.msToFrames(MIN_AD_MS))
            show(withoutKept(a, count, ranges))
        }

        /** Compares the frames read since the last pass with the episodes played before. */
        private fun crossPass() {
            val count = frames.count
            if (count - crossFrom < InsertedAdMatcher.MIN_RUN) return
            val a = frames.hashesInPlace()
            val from = (crossFrom - InsertedAdMatcher.MIN_RUN).coerceAtLeast(0)
            val maxRun = frames.msToFrames(MAX_AD_RUN_MS)
            val out = ArrayList<IntRange>(crossRanges)
            for (file in episodeFiles(app).filter { it.nameWithoutExtension != episodeId }.take(EPISODES_COMPARED)) {
                if (cancelled) break
                val other = readHashes(file) ?: continue
                out += InsertedAdMatcher.sharedWithOtherEpisode(a, count, other, other.size, maxRun, from = from)
            }
            crossRanges = InsertedAdMatcher.merge(out, frames.msToFrames(JOIN_GAP_MS), 1)
            crossFrom = count
        }

        private fun show(ranges: List<IntRange>) {
            if (!playing) return
            publish(episodeId, ranges.map { frames.timeMs(it.first)..frames.timeMs(it.last + 1) })
        }

        private fun withdraw() {
            if (found.remove(episodeId) != null) versionCounter.incrementAndGet()
        }

        private fun msOf(ranges: List<IntRange>): Long = ranges.sumOf { frames.timeMs(it.last + 1) - frames.timeMs(it.first) }

        /**
         * Whether the bytes the player cached are the file that was read: up to [VERIFY_SPANS]
         * cached spans, spread over the file, are compared frame by frame with the hashes read.
         * The final check also needs the recorded length to match, and when nothing could be
         * compared, a known and equal length. Before the end, at least one frame must match.
         */
        private fun verifyAgainstPlayer(cache: Cache, finalCheck: Boolean): Boolean {
            val length = PlaybackCache.contentLength(app, url)
            if (finalCheck && length > 0L && length != frames.bytesRead) {
                Log.w(TAG, "$episodeId: player copy is $length bytes, the file read is ${frames.bytesRead}")
                return false
            }
            val spans = runCatching { cache.getCachedSpans(url).filter { it.isCached }.sortedBy { it.position } }.getOrDefault(emptyList())
            val chosen = if (spans.size <= VERIFY_SPANS) spans else List(VERIFY_SPANS) { spans[it * (spans.size - 1) / (VERIFY_SPANS - 1)] }
            val source = CacheDataSource(cache, null)
            val buffer = ByteArray(VERIFY_BYTES)
            var compared = 0
            for (span in chosen) {
                val want = minOf(span.length, VERIFY_BYTES.toLong()).toInt()
                if (want <= 0) continue
                val read = readCached(source, span.position, buffer, want)
                if (read <= 0) continue
                val result = compareFrames(span.position, buffer, read)
                if (result < 0) return false
                compared += result
            }
            if (compared > 0) verified = true
            return compared > 0 || (finalCheck && length > 0L && length == frames.bytesRead)
        }

        /**
         * Compares the frames read that lie wholly within [length] bytes at file offset [start]
         * with those bytes. Returns how many matched, or -1 when one differed.
         */
        private fun compareFrames(start: Long, bytes: ByteArray, length: Int): Int {
            var lo = 0
            var hi = frames.count
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (frames.offset(mid) < start) lo = mid + 1 else hi = mid
            }
            var matched = 0
            var i = lo
            while (i < frames.count) {
                val relative = frames.offset(i) - start
                if (relative + 4 > length) break
                val size = Mp3FrameHashes.rawFrameSize(bytes, relative.toInt())
                if (size <= 0 || relative + size > length) break
                if (Mp3FrameHashes.frameHash(bytes, relative.toInt(), size) != frames.hash(i)) return -1
                matched++
                i++
            }
            return matched
        }

        /** Ranges that mostly match the kept library (parts the listener chose to play) are left out. */
        private fun withoutKept(a: LongArray, count: Int, ranges: List<IntRange>): List<IntRange> {
            if (ranges.isEmpty()) return ranges
            val kept = keptLibrary(app)
            if (kept.entries.isEmpty()) return ranges
            val keptRanges = kept.match(a, count).map { it.range }
            return ranges.filter { r -> InsertedAdMatcher.overlap(listOf(r), keptRanges) * 2 < r.last - r.first + 1 }
        }

        private fun learn(a: LongArray, ranges: List<IntRange>) {
            if (ranges.isEmpty()) return
            synchronized(storeLock) {
                val entries = libraryEntriesLocked(app)
                val now = System.currentTimeMillis()
                for (r in ranges) entries += LibraryEntry(a.copyOfRange(r.first, r.last + 1), now)
                trimLibrary(entries)
                writeEntries(File(folder(app), LIBRARY_FILE), entries)
            }
            Log.i(TAG, "$episodeId: ${ranges.size} new advertisement(s) remembered")
        }

        private fun touchLibrary(used: Set<Int>) {
            if (used.isEmpty()) return
            synchronized(storeLock) {
                val entries = libraryEntriesLocked(app)
                val now = System.currentTimeMillis()
                used.forEach { entries.getOrNull(it)?.lastUsed = now }
                writeEntries(File(folder(app), LIBRARY_FILE), entries)
            }
        }

        private fun rememberEpisode(a: LongArray, count: Int) {
            synchronized(storeLock) {
                val dir = File(folder(app), EPISODES_FOLDER).apply { mkdirs() }
                DataOutputStream(File(dir, "$episodeId.bin").outputStream().buffered()).use { out ->
                    out.writeInt(count)
                    for (i in 0 until count) out.writeLong(a[i])
                }
                var bytes = 0L
                dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty().forEachIndexed { index, f ->
                    bytes += f.length()
                    if (index >= EPISODES_MAX_FILES || bytes > EPISODES_MAX_BYTES) f.delete()
                }
            }
        }

        /** Adds the frames of [startMs, endMs) to the kept library and drops library entries inside them. */
        fun keep(startMs: Long, endMs: Long) {
            val reader = frames
            val count = reader.count
            if (count == 0) return
            val first = reader.msToFrames(startMs).coerceIn(0, count)
            val last = reader.msToFrames(endMs).coerceIn(first, count)
            if (last - first < InsertedAdMatcher.MIN_RUN) return
            val part = LongArray(last - first) { reader.hash(first + it) }
            synchronized(storeLock) {
                val entries = libraryEntriesLocked(app)
                val drop = InsertedAdMatcher.AdLibrary(entries.map { it.hashes }).match(part, part.size).map { it.entry }.toSet()
                if (drop.isNotEmpty()) {
                    val remaining = entries.filterIndexed { index, _ -> index !in drop }
                    entries.clear()
                    entries += remaining
                    writeEntries(File(folder(app), LIBRARY_FILE), entries)
                }
                val kept = keptEntriesLocked(app)
                kept += LibraryEntry(part, System.currentTimeMillis())
                while (kept.size > 1 && kept.sumOf { it.hashes.size } > LIBRARY_MAX_FRAMES / 4) kept.removeAt(0)
                writeEntries(File(folder(app), KEPT_FILE), kept)
            }
            forget(app, episodeId)
            Log.i(TAG, "$episodeId: ${startMs / 1000}-${endMs / 1000} s kept after Undo")
        }

        private fun <T : Any> waitFor(timeoutMs: Long, value: () -> T?): T? {
            val until = System.currentTimeMillis() + timeoutMs
            while (!cancelled) {
                value()?.let { return it }
                if (System.currentTimeMillis() >= until) return null
                Thread.sleep(250L)
            }
            return null
        }
    }

    /**
     * The second copy of the episode, requested under Spotishit's own name so the host chooses
     * its advertisements anew. Only frame hashes are kept, and reading stops when the network
     * becomes metered.
     */
    private class SecondCopy(private val job: Job) : Runnable {
        @Volatile
        private var stopped = false

        @Volatile
        private var call: Call? = null
        private val done = CountDownLatch(1)

        @Volatile
        private var result: Mp3FrameHashes? = null

        fun cancel() {
            stopped = true
            runCatching { call?.cancel() }
        }

        fun await(timeoutMs: Long): Mp3FrameHashes? {
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                cancel()
                return null
            }
            return result
        }

        override fun run() {
            try {
                if (stopped || job.cancelled) return
                // A downloaded episode is compared with the file its publisher serves now.
                val address = if (job.file == null || !job.playing) job.url else runBlocking { Podcasts.audioUrl(job.app, job.episodeId) }?.first ?: return
                val request = Request.Builder().url(address)
                    .header("User-Agent", "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME} (Android; podcast comparison)")
                    .header("Accept-Encoding", "identity")
                    .build()
                val c = client.newCall(request)
                call = c
                job.track(c)
                if (stopped) return
                val copy = Mp3FrameHashes(recordOffsets = false)
                c.execute().use { response ->
                    if (!response.isSuccessful) return
                    val input = response.body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var checked = 0L
                    val until = System.currentTimeMillis() + COMPARE_WAIT_MS + READ_WITH_FIRST_MS
                    while (!stopped && !job.cancelled) {
                        if (System.currentTimeMillis() > until) return
                        val n = input.read(buffer)
                        if (n < 0) break
                        copy.feed(buffer, 0, n)
                        if (copy.unsupported) return
                        if (copy.bytesRead - checked > 4_000_000L) {
                            checked = copy.bytesRead
                            if (!unmetered(job.app)) return
                        }
                    }
                }
                if (stopped || job.cancelled) return
                copy.finish()
                result = copy
            } catch (t: Throwable) {
                if (!stopped && !job.cancelled) Log.w(TAG, "second copy of ${job.episodeId} not read: ${t.message}")
            } finally {
                done.countDown()
            }
        }
    }

    // ---- storage --------------------------------------------------------------------------

    private class Stored(val fileLength: Long, val ranges: List<LongRange>, val samples: List<Pair<Long, Long>>)

    private fun folder(context: Context): File = File(context.noBackupFilesDir, FOLDER).apply { mkdirs() }

    private fun results(context: Context): SharedPreferences =
        context.getSharedPreferences(RESULTS_PREFS, Context.MODE_PRIVATE)

    /** A stored result: `v2|at|fileLength|start-end;...|offset:hash,...`, times in milliseconds. */
    private fun readStored(context: Context, episodeId: String): Stored? {
        val raw = results(context).getString(episodeId, null) ?: return null
        val parts = raw.split('|')
        if (parts.size != 5 || parts[0] != "v2") return null
        val length = parts[2].toLongOrNull() ?: return null
        val ranges = parts[3].split(';').mapNotNull { part ->
            val s = part.substringBefore('-').toLongOrNull() ?: return@mapNotNull null
            val e = part.substringAfter('-', "").toLongOrNull() ?: return@mapNotNull null
            s..e
        }
        val samples = parts[4].split(',').mapNotNull { part ->
            val o = part.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val h = part.substringAfter(':', "").toLongOrNull() ?: return@mapNotNull null
            o to h
        }
        if (samples.size < 2) return null
        return Stored(length, ranges, samples)
    }

    private fun store(context: Context, episodeId: String, fileLength: Long, ranges: List<LongRange>, samples: List<Pair<Long, Long>>) {
        val prefs = results(context)
        val editor = prefs.edit()
        val all = prefs.all
        if (all.size >= RESULTS_LIMIT) {
            all.entries.sortedBy { (it.value as? String)?.split('|')?.getOrNull(1)?.toLongOrNull() ?: 0L }
                .take(all.size - RESULTS_LIMIT + 1)
                .forEach { editor.remove(it.key) }
        }
        val text = ranges.joinToString(";") { "${it.first}-${it.last}" }
        val sampleText = samples.joinToString(",") { "${it.first}:${it.second}" }
        editor.putString(episodeId, "v2|${System.currentTimeMillis()}|$fileLength|$text|$sampleText").apply()
    }

    private fun forget(context: Context, episodeId: String) {
        results(context).edit().remove(episodeId).apply()
    }

    private fun library(context: Context): InsertedAdMatcher.AdLibrary = synchronized(storeLock) {
        InsertedAdMatcher.AdLibrary(libraryEntriesLocked(context).map { it.hashes })
    }

    private fun keptLibrary(context: Context): InsertedAdMatcher.AdLibrary = synchronized(storeLock) {
        InsertedAdMatcher.AdLibrary(keptEntriesLocked(context).map { it.hashes })
    }

    private fun libraryEntriesLocked(context: Context): MutableList<LibraryEntry> =
        libraryEntries ?: readEntries(File(folder(context), LIBRARY_FILE)).also { libraryEntries = it }

    private fun keptEntriesLocked(context: Context): MutableList<LibraryEntry> =
        keptEntries ?: readEntries(File(folder(context), KEPT_FILE)).also { keptEntries = it }

    /** Drops the entries used longest ago until the library fits [LIBRARY_MAX_FRAMES]. */
    private fun trimLibrary(entries: MutableList<LibraryEntry>) {
        var total = entries.sumOf { it.hashes.size }
        if (total <= LIBRARY_MAX_FRAMES) return
        for (entry in entries.sortedBy { it.lastUsed }) {
            if (total <= LIBRARY_MAX_FRAMES) break
            entries.remove(entry)
            total -= entry.hashes.size
        }
    }

    private fun readEntries(file: File): MutableList<LibraryEntry> {
        if (!file.isFile) return ArrayList()
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val out = ArrayList<LibraryEntry>()
                if (input.readInt() != LIBRARY_MAGIC) return@use out
                val n = input.readInt()
                repeat(n) {
                    val used = input.readLong()
                    val size = input.readInt()
                    if (size <= 0 || size > LIBRARY_MAX_FRAMES) return@use out
                    out += LibraryEntry(LongArray(size) { input.readLong() }, used)
                }
                out
            }
        }.getOrElse {
            Log.w(TAG, "${file.name} could not be read: ${it.message}")
            ArrayList()
        }
    }

    private fun writeEntries(file: File, entries: List<LibraryEntry>) {
        val temp = File(file.parentFile, file.name + ".tmp")
        DataOutputStream(temp.outputStream().buffered()).use { out ->
            out.writeInt(LIBRARY_MAGIC)
            out.writeInt(entries.size)
            for (e in entries) {
                out.writeLong(e.lastUsed)
                out.writeInt(e.hashes.size)
                for (h in e.hashes) out.writeLong(h)
            }
        }
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    private fun episodeFiles(context: Context): List<File> =
        File(folder(context), EPISODES_FOLDER).listFiles { f -> f.isFile && f.name.endsWith(".bin") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    private fun readHashes(file: File): LongArray? = runCatching {
        DataInputStream(file.inputStream().buffered()).use { input ->
            val count = input.readInt()
            if (count <= 0 || count > 2_000_000) return@use null
            LongArray(count) { input.readLong() }
        }
    }.getOrNull()

    /** Replaces the network check in tests. */
    @Volatile
    internal var unmeteredOverride: ((Context) -> Boolean)? = null

    /** Clears what is kept in memory between episodes; for tests that start from an empty state. */
    internal fun resetForTests() {
        current?.cancel()
        current = null
        found.clear()
        keptNow.clear()
        synchronized(storeLock) {
            libraryEntries = null
            keptEntries = null
        }
        observedEpisode = ""
        observedDurationMs = 0L
        observedPositionMs = 0L
    }

    /** Whether the active network is unmetered and validated (Data Saver applies to metered networks only). */
    private fun unmetered(context: Context): Boolean = unmeteredOverride?.invoke(context) ?: runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !cm.isActiveNetworkMetered &&
            !com.music.spotui.net.MeteredNetwork.isBuiltIn(context)
    }.getOrDefault(false)
}
