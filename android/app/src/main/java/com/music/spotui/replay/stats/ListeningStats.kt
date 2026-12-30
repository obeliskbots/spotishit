/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/data/stats/ListeningStats.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.stats

import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.ChangeList
import com.music.spotui.replay.compat.*

import android.content.Context
import android.util.Log
import com.music.spotui.replay.compat.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * What this device has listened to, kept on this device.
 *
 * ## Aggregates, not an event log
 *
 * The obvious shape for listening history is a row per play, summed up when
 * something asks. It is also the shape that grows without bound on a phone
 * nobody is going to garbage-collect: a year of ordinary listening is tens of
 * thousands of rows, and every one of them is carried around so that a page
 * almost nobody opens can add them up once.
 *
 * So the addition happens on the way in. A track's total is a counter that goes
 * up while it plays, and reading the Replay is a merge of a handful of already
 * finished sums rather than a pass over history. The cost of that is what any
 * aggregate costs: the raw plays are gone, so a question nobody thought of in
 * advance cannot be answered later. Every question Replay asks is here.
 *
 * ## One file per month
 *
 * Buckets are calendar months in the device's own time zone, one JSON file
 * each. That is what makes "this year" and "all time" the same operation on
 * different numbers of files, and it means the only bucket held in memory is
 * the one being written to — the rest are read, merged and released.
 *
 * A month is also the granularity below which nothing on the Replay page asks a
 * question. Days are still counted, as a total per day inside the bucket, which
 * is enough for "your biggest day" without a file per day to get there.
 *
 * What is heard goes into a [ChangeList] beside the file of the open month, so that two minutes of
 * a song do not write the whole month again. The file itself is written when that list is full and
 * before anybody reads it.
 *
 * ## Nothing leaves the device
 *
 * There is no upload, no account and no id. [Backup] can write the whole thing
 * out as JSON because the user asked it to, and that is the only way any of this
 * goes anywhere.
 */
object ListeningStats {

    private lateinit var directory: File

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** The form of a line in a [ChangeList]. */
    private val lineJson = Json { ignoreUnknownKeys = true }

    /**
     * The month being written to, held open between samples.
     *
     * Guarded by its own lock rather than made thread-safe piecewise: a sample
     * touches four maps and two arrays and has to leave them agreeing with each
     * other, and the writer is one coroutine ticking every few seconds, so
     * there is nothing here for finer locking to win.
     */
    private var open: OpenBucket? = null

    private val lock = Any()

    /** Set when [open] has changes not yet on disk. */
    private var dirty = false

    /** Those changes, for the [ChangeList] of the month. Guarded by [lock]. */
    private val heard = ArrayList<Heard>()

    /** Whether changes lie in the [ChangeList] of the open month, which its file lacks. Guarded by [lock]. */
    private var listed = false

    /** Whether the open month has to be written as a whole, because an earlier write failed. Guarded by [lock]. */
    private var rewrite = false

    /** The [ChangeList] of the month that is written to. Guarded by [writeLock]. */
    private var changes: ChangeList? = null

    /**
     * Where every write to this folder happens.
     *
     * Its own scope rather than the caller's, because the caller is the
     * playback service and its scope is the main thread. [writeLock] serialises
     * them so a flush and a month rollover cannot be halfway into the same file
     * at once.
     */
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()

    /**
     * Bumped by every completed write and every import, so [summary] can tell
     * whether the answer it already has is still the answer.
     */
    @Volatile
    private var version = 0L

    /**
     * The last summary handed out, and what it was computed from. It is held softly: a summary of
     * a year holds thousands of entries, and when memory runs short the runtime may drop it, after
     * which the next request merges the months again.
     */
    private var cached: java.lang.ref.SoftReference<Cached>? = null

    private class Cached(
        val period: ReplayPeriod,
        val version: Long,
        val facts: Int,
        val day: LocalDate,
        val summary: ReplaySummary,
    )

    /**
     * Months filled from the play history the app kept before Replay recorded anything; see
     * [HistoryImporter]. Kept apart from this device's own months so the import can be
     * rebuilt without touching what the recorder counted, and merged in when read.
     */
    private lateinit var importedDirectory: File

    fun init(context: Context) {
        directory = File(context.filesDir, DIRECTORY)
        importedDirectory = File(context.filesDir, IMPORTED_DIRECTORY)
        // Other devices' months, added in by [summary]; see PeerListening.
        PeerListening.init(context)
        // Opening a month means reading and parsing it, and the first thing to
        // ask for one is the playback sampler — on the main thread, a few
        // seconds into the first track. Done here instead, it has happened long
        // before anything is playing.
        writer.launch { synchronized(lock) { bucketFor(YearMonth.now()) } }
        // The one-time import of the play history kept before Replay existed. It waits until
        // start-up has settled and does nothing once it has run.
        HistoryImporter.schedule(context)
    }

    private val ready: Boolean get() = this::directory.isInitialized

    // ── Writing ─────────────────────────────────────────────────────────────

    /**
     * Adds [playedMs] of [song] to the current month.
     *
     * [countsAsPlay] separates the two things a listener means by "played". The
     * minutes are what actually came out of the speaker and are added on every
     * sample; a *play* is a whole listen and is counted once, by whoever is
     * watching the track rather than here — see [ListeningRecorder], which holds
     * the play rule ([PlayRule]).
     */
    fun record(song: Song, playedMs: Long, countsAsPlay: Boolean) {
        if (!ready) return
        if (playedMs <= 0 && !countsAsPlay) return
        if (song.videoId.isBlank()) return
        val now = System.currentTimeMillis()
        val at = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        synchronized(lock) {
            val bucket = bucketFor(YearMonth.from(at))
            // Asked here rather than in the recorder, because here is where
            // the credit has already been reduced to a person: asking about
            // "Cheema Y & Gur Sidhu" gets a picture of nobody and a genre of
            // nothing.
            bucket.add(song, at, playedMs, countsAsPlay)?.let(ArtistFacts::noticed)
            noteHeard(Heard(song, at.toString(), playedMs, countsAsPlay), at)
            dirty = true
        }
    }

    /** Keeps [new] for the next write, together with what was heard of the same song in the same hour. */
    private fun noteHeard(new: Heard, at: ZonedDateTime) {
        val last = heard.lastOrNull()
        if (last != null && last.song == new.song && !(last.play && new.play) &&
            ZonedDateTime.parse(last.at).truncatedTo(ChronoUnit.HOURS) == at.truncatedTo(ChronoUnit.HOURS)
        ) {
            heard[heard.lastIndex] = new.copy(ms = last.ms + new.ms, play = last.play || new.play)
        } else {
            heard += new
        }
    }

    /**
     * Stores what was heard, if anything has changed.
     *
     * Called on a cadence rather than on every sample: the numbers are worth
     * losing a few seconds of, and a music player has better uses for its disk
     * than writing every time a track ticks over.
     */
    fun flush() {
        if (ready && (failedBuckets.isNotEmpty() || synchronized(lock) { dirty })) writer.launch { store(whole = false) }
    }

    /** Has the file of the open month hold everything, for a caller that is about to read it. */
    private suspend fun flushAndAwait() {
        if (ready) writer.launch { store(whole = true) }.join()
    }

    /** As [flushAndAwait], for a caller that copies the files. Blocking. */
    internal fun writeWhole() = runBlocking { flushAndAwait() }

    /** Adds what was heard to the list beside the open month, or writes the [whole] month when that is asked for or needed. */
    private val failedBuckets = java.util.concurrent.ConcurrentHashMap<String, StoredBucket>()
    private suspend fun store(whole: Boolean) = writeLock.withLock {
        failedBuckets.values.toList().forEach { write(it.month, it) }
        val key: String
        val new: List<Heard>
        synchronized(lock) {
            key = open?.key ?: return@withLock
            if (!dirty && !(whole && listed)) return@withLock
            new = if (whole || rewrite) emptyList() else heard.toList()
        }
        if (new.isNotEmpty() && changesOf(key).add(new.map { lineJson.encodeToString(Heard.serializer(), it) })) {
            synchronized(lock) { noteStored(key, new) }
            version++
            return@withLock
        }
        val snapshot = synchronized(lock) {
            heard.clear()
            dirty = false
            listed = false
            open?.snapshot()
        } ?: return@withLock
        write(snapshot.month, snapshot)
    }

    /**
     * [stored] of the month [key] lies in its list now. What was heard of the last song since then
     * was added to its entry and stays for the next write, as do newer entries.
     */
    private fun noteStored(key: String, stored: List<Heard>) {
        if (open?.key != key || heard.size < stored.size) return
        val last = stored.last()
        val now = heard[stored.lastIndex]
        heard.subList(0, stored.size).clear()
        if (now != last) heard.add(0, now.copy(ms = now.ms - last.ms, play = now.play && !last.play))
        dirty = heard.isNotEmpty()
        listed = true
    }

    private fun changesOf(key: String): ChangeList {
        val file = File(directory, "$key.json")
        return changes?.takeIf { it.file == file } ?: ChangeList(file).also { changes = it }
    }

    /**
     * Serialises a month and swaps it into place. Runs on the writer, under [writeLock].
     *
     * Written aside and renamed, so a kill mid-write leaves the previous
     * month rather than a truncated one.
     */
    private fun write(key: String, snapshot: StoredBucket) {
        val written = runCatching {
            directory.mkdirs()
            writeTo(directory, key, snapshot)
            changesOf(key).clear()
            version++
        }.onFailure { Log.w(TAG, "Could not write listening bucket $key", it) }
        if (written.isFailure) failedBuckets[key] = snapshot else failedBuckets.remove(key)
        synchronized(lock) {
            if (open?.key == key) {
                rewrite = written.isFailure
                if (rewrite) dirty = true
            }
        }
    }

    /**
     * Writes [bucket] as the month [key] of [folder]. The text goes to the file as it is made: a
     * month has several hundred thousand characters, and holding them as one text took three times
     * that many bytes for a moment.
     */
    @OptIn(ExperimentalSerializationApi::class)
    private fun writeTo(folder: File, key: String, bucket: StoredBucket) {
        AtomicFiles.write(File(folder, "$key.json")) { stream ->
            json.encodeToStream(StoredBucket.serializer(), bucket, stream)
        }
    }

    /** The bucket for [month], loading or creating it and retiring the last one. */
    private fun bucketFor(month: YearMonth): OpenBucket {
        val key = month.toString()
        open?.takeIf { it.key == key }?.let { return it }
        // The month rolled over mid-session. Whatever the last one still held
        // has to reach disk before it is dropped on the floor.
        open?.let { previous ->
            val stale = previous.snapshot()
            writer.launch { writeLock.withLock { write(previous.key, stale) } }
        } ?: writer.launch { writeLock.withLock { completeEarlier(month) } }
        val unsaved = failedBuckets[key]
        val loaded = unsaved ?: read(key) ?: StoredBucket(month = key)
        return OpenBucket.of(key, loaded).also {
            open = it
            heard.clear()
            dirty = unsaved != null
            rewrite = unsaved != null
            listed = unsaved == null && addListed(it)
            prune()
        }
    }

    /**
     * Writes the months before [month] whose last songs still lie in their [ChangeList]s, because
     * the app ended before the next month began. Runs on the writer, under [writeLock].
     */
    private fun completeEarlier(month: YearMonth) {
        for (key in months().filter { it < month }.map(YearMonth::toString)) {
            if (!ChangeList(File(directory, "$key.json")).isNotEmpty()) continue
            if (failedBuckets.containsKey(key)) continue
            val bucket = OpenBucket.of(key, read(key) ?: continue)
            if (addListed(bucket)) write(key, bucket.snapshot())
        }
    }

    /** Adds what the [ChangeList] of the month holds beyond its file; false when there is nothing. */
    private fun addListed(bucket: OpenBucket): Boolean {
        val lines = ChangeList(File(directory, "${bucket.key}.json")).read()
        for (line in lines) {
            runCatching {
                val heard = lineJson.decodeFromString(Heard.serializer(), line)
                bucket.add(heard.song, ZonedDateTime.parse(heard.at), heard.ms, heard.play)
            }.onFailure { Log.w(TAG, "Discarding an unreadable entry of ${bucket.key}", it) }
        }
        return lines.isNotEmpty()
    }

    // ── Reading ─────────────────────────────────────────────────────────────

    /**
     * The Replay for [period], merged off disk.
     *
     * Off the main thread and off the open bucket both: the months it needs are
     * files, and the one being written to is flushed first so that the page
     * agrees with what has just been playing.
     */
    suspend fun summary(period: ReplayPeriod): ReplaySummary = withContext(Dispatchers.IO) {
        flushAndAwait()
        val today = LocalDate.now()
        val facts = ArtistFacts.revision.value
        // Every input to the merge, so the cache cannot be stale: which months
        // are on disk and what is in them ([version]), what is known about the
        // artists in them, which period was asked for, and — because "this
        // month" and "this year" are relative — what day it is. Opening the
        // Library tab asks for this, so it is asked often and usually for an
        // answer that has not changed.
        cached?.get()?.takeIf {
            it.period == period && it.version == version && it.facts == facts && it.day == today
        }?.let { return@withContext it.summary }

        val merged = MergedBucket()
        // This device's month first, then the imported play history and every
        // other device's copy of it — see [bucketsOf]. Each is a separate sum of
        // separate plays, so adding them is the whole of the merge.
        when {
            period.needsDayFilter() -> {
                // Week may span two months: read both, filter by day.
                val range = period.range(today)!!
                allMonths().filter { month ->
                    val start = month.atDay(1)
                    val end = month.atEndOfMonth()
                    !(end < range.first || start > range.second)
                }.forEach { month -> merged.addAll(month, range) }
            }
            else -> {
                allMonths().filter { period.covers(it, today) }
                    .forEach { month -> merged.addAll(month, null) }
            }
        }
        merged.toSummary(period, today).also {
            cached = java.lang.ref.SoftReference(Cached(period, version, facts, today, it))
        }
    }

    /**
     * One calendar [year] in full, for the Replay year story.
     *
     * Apart from [summary] because it needs a year the periods can't name: from
     * January the 1st to the 15th the story is still about the year that just
     * ended, and [ReplayPeriod.THIS_YEAR] has already moved on. Not cached:
     * it is read once each time the story's button appears, a dozen month files
     * at most, and caching it here would evict the Library's Lifetime summary
     * from [cached] every time Home was opened.
     *
     * Peers are merged in exactly as [summary] does, so the year is every
     * synced device's year.
     */
    suspend fun year(year: Int): ReplayYearData = withContext(Dispatchers.IO) {
        flushAndAwait()
        val today = LocalDate.now()
        val months = allMonths().filter { it.year == year }
        val merged = MergedBucket()
        val dayMs = HashMap<String, Long>()
        val monthTops = ArrayList<ReplayMonthTop>()
        months.forEach { month ->
            val buckets = bucketsOf(month)
            merged.addAll(month, null, buckets)
            buckets.forEach { bucket ->
                bucket.days.forEach { (day, ms) ->
                    val date = "${bucket.month}-%02d".format(Locale.ROOT, day)
                    dayMs[date] = (dayMs[date] ?: 0L) + ms
                }
            }
            // A month on its own, for its top song only. Ranked by the same
            // merge as the year, so a month's chart agrees with the Replay's.
            val single = MergedBucket().apply { addAll(month, null, buckets) }
            single.toSummary(ReplayPeriod.THIS_YEAR, today).songs.firstOrNull()
                ?.let { monthTops += ReplayMonthTop(month, it) }
        }
        val summary = merged.toSummary(ReplayPeriod.THIS_YEAR, today).copy(label = year.toString())
        // The song that carried the busiest day: the track whose day entry for
        // that date is biggest. Months recorded before tracks kept per-day
        // entries have none, and the story picks another song.
        val busiestDaySong = summary.busiestDay?.let { date ->
            val month = runCatching { YearMonth.parse(date.take(7)) }.getOrNull() ?: return@let null
            val best = bucketsOf(month).flatMap { it.tracks }
                .groupBy { it.id }
                .mapValues { (_, entries) -> entries.sumOf { it.days[date]?.ms ?: 0L } }
                .filterValues { it > 0 }
                .maxByOrNull { it.value }
                ?.key ?: return@let null
            summary.songs.firstOrNull { it.song.videoId == best }?.song
        }
        ReplayYearData(year, summary, dayMs, monthTops, busiestDaySong)
    }

    /**
     * This device's copy of [month], then the imported play history for it, then every other
     * device's. Own first so that where two entries fold into one row (a local file, say), the
     * id that survives is one this phone can open. See [summary].
     */
    private fun bucketsOf(month: YearMonth): List<StoredBucket> =
        listOfNotNull(read(month.toString()), readImported(month.toString())) +
            PeerListening.buckets(month.toString())

    /** Adds every copy of [month] (see [bucketsOf]) to this merge, limited to [range] when given. */
    private fun MergedBucket.addAll(
        month: YearMonth,
        range: Pair<LocalDate, LocalDate>?,
        buckets: List<StoredBucket> = bucketsOf(month),
    ) {
        buckets.forEach { bucket ->
            if (add(bucket, range) && bucket.source == StoredBucket.SOURCE_HISTORY) fromHistory = true
        }
    }

    /** Every month with a file, oldest first. */
    fun months(): List<YearMonth> = if (ready) monthsIn(directory) else emptyList()

    /** Every month the imported play history has a file for, oldest first. */
    fun importedMonths(): List<YearMonth> = if (ready) monthsIn(importedDirectory) else emptyList()

    private fun monthsIn(folder: File): List<YearMonth> {
        val files = folder.listFiles() ?: return emptyList()
        return files.mapNotNull { file ->
            file.name.removeSuffix(".json").takeIf { it != file.name }
                ?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        }.sorted()
    }

    /** The id under which the song [title] by [artist] was recorded in [month], or null when it was not. */
    internal suspend fun idOf(title: String, artist: String, month: YearMonth): String? = withContext(Dispatchers.IO) {
        flushAndAwait()
        val key = albumKey(title, artist)
        listOfNotNull(read(month.toString()), readImported(month.toString())).firstNotNullOfOrNull { bucket ->
            bucket.tracks.firstOrNull { albumKey(it.title, it.artist) == key && !it.id.startsWith(HistoryImport.LOCAL_PREFIX) }?.id
        }
    }

    /**
     * Every month with listening on this device, in its imported play history or on any other
     * device synced to it, oldest first: what the Replay reads, where [months] is what this
     * device's recorder owns.
     */
    fun allMonths(): List<YearMonth> =
        (months() + importedMonths() + PeerListening.months()).distinct().sorted()

    /**
     * Months were added, replaced or removed outside the recorder (another device's months or
     * the imported play history): the summary held is no longer the answer.
     */
    fun sourcesChanged() {
        version++
        cached = null
        _sourceRevision.value++
    }

    private val _sourceRevision = MutableStateFlow(0)

    /** Bumped by [sourcesChanged], for a page that should redraw when it does. */
    val sourceRevision: StateFlow<Int> = _sourceRevision.asStateFlow()

    private fun read(key: String): StoredBucket? = readFrom(directory, key)

    private fun readImported(key: String): StoredBucket? =
        if (ready) readFrom(importedDirectory, key)?.copy(source = StoredBucket.SOURCE_HISTORY) else null

    private fun readFrom(folder: File, key: String): StoredBucket? {
        val file = File(folder, "$key.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString(StoredBucket.serializer(), file.readBytes().decodeToString()) }
            .onFailure { Log.w(TAG, "Discarding unreadable listening bucket $key", it) }
            .getOrNull()
    }

    // ── Imported play history ───────────────────────────────────────────────

    /**
     * What this phone's recorder has counted so far, for [HistoryImport] to leave out. Written
     * months are flushed first so a track that is playing now is part of the answer. Other
     * devices' months are not part of it: their plays are not in this phone's play history.
     */
    internal suspend fun coverage(): HistoryImport.Coverage = withContext(Dispatchers.IO) {
        flushAndAwait()
        HistoryImport.Coverage.of(months().mapNotNull { read(it.toString()) })
    }

    /**
     * Replaces the imported months with [buckets], keeping any earlier imported month before
     * [keepBefore], which the current play history no longer reaches back to. Every bucket is
     * written aside and renamed into place, like the recorder's own months.
     */
    internal suspend fun replaceImported(buckets: Collection<StoredBucket>, keepBefore: YearMonth?) =
        withContext(Dispatchers.IO) {
            if (!ready) return@withContext
            writeLock.withLock {
                importedDirectory.mkdirs()
                val fresh = buckets.associateBy { it.month }
                monthsIn(importedDirectory).forEach { month ->
                    val keep = keepBefore != null && month < keepBefore && month.toString() !in fresh
                    if (!keep) File(importedDirectory, "$month.json").delete()
                }
                fresh.forEach { (key, bucket) ->
                    runCatching { writeTo(importedDirectory, key, bucket.copy(source = null)) }
                        .onFailure { Log.w(TAG, "Could not write imported bucket $key", it) }
                }
            }
            sourcesChanged()
        }

    // ── Housekeeping ────────────────────────────────────────────────────────

    /**
     * Keeps the folder to [KEEP_MONTHS] and each bucket to its entry caps.
     *
     * Both are the same bet: what survives is what was actually listened to, so
     * eviction is by time played rather than by recency. A track heard once in
     * passing is the first thing out of a full bucket, and it was never going to
     * appear on any page this data exists to draw.
     */
    private fun prune() {
        val existing = months()
        if (existing.size > KEEP_MONTHS) {
            existing.take(existing.size - KEEP_MONTHS).forEach {
                File(directory, "$it.json").delete()
            }
        }
        open?.trim()
    }

    /**
     * [this] keyed by [key], with anything that lands on the same key added
     * together rather than overwriting.
     *
     * Needed because a key is *recomputed* on load rather than read back from
     * the file — see [NameEntry.key]. Two entries written under different keys
     * by an older build can therefore arrive at the same key now, and the
     * obvious `associateByTo` would silently drop one of their totals.
     */
    private inline fun <T : Any> List<T>.mergedBy(
        into: LinkedHashMap<String, T>,
        key: (T) -> String,
    ): LinkedHashMap<String, T> {
        forEach { entry ->
            val k = key(entry)
            val existing = into[k]
            if (existing == null) {
                into[k] = entry
            } else {
                @Suppress("UNCHECKED_CAST")
                (existing as NameEntry).absorb(entry as NameEntry)
            }
        }
        return into
    }

    private inline fun <K, V> MutableMap<K, V>.trimTo(limit: Int, crossinline weight: (V) -> Long) {
        if (size <= limit) return
        entries.sortedBy { weight(it.value) }
            .take(size - limit)
            .forEach { remove(it.key) }
    }

    // ── Backup ──────────────────────────────────────────────────────────────

    /**
     * Removes every recorded and imported month from this phone (Settings > Replay > Clear
     * Replay history). The play history is not imported again afterwards: see [HistoryImporter].
     */
    @JvmStatic
    fun clear() {
        synchronized(lock) {
            importAll(emptyList())
            if (ready) importedDirectory.listFiles()?.forEach { it.delete() }
        }
        HistoryImporter.cleared()
        sourcesChanged()
    }

    /** The number of months this phone holds listening for, recorded or imported. */
    @JvmStatic
    fun monthCount(): Int = if (ready) (months() + importedMonths()).distinct().size else 0

    /**
     * Replaces everything held with [buckets].
     *
     * A replace rather than a merge, and deliberately so: an import is a restore
     * onto a new device, and two copies of the same month added together would
     * silently double every number on the page with no way to tell afterwards.
     */
    fun importAll(buckets: List<StoredBucket>) {
        if (!ready) return
        // Serialize with the writer, so a write that is already running cannot put cleared months back.
        runBlocking {
            writeLock.withLock {
                synchronized(lock) {
                    open = null
                    dirty = false
                    heard.clear()
                    listed = false
                    rewrite = false
                    changes = null
                    failedBuckets.clear()
                    directory.listFiles()?.forEach { it.delete() }
                    directory.mkdirs()
                    version++
                    cached = null
                    buckets.forEach { bucket ->
                        val key = runCatching { YearMonth.parse(bucket.month).toString() }.getOrNull()
                            ?: return@forEach
                        runCatching {
                            AtomicFiles.writeText(
                                File(directory, "$key.json"),
                                json.encodeToString(StoredBucket.serializer(), bucket),
                            )
                        }.onFailure { Log.w(TAG, "Could not import bucket $key", it) }
                    }
                }
            }
        }
    }

    // ── Shapes ──────────────────────────────────────────────────────────────

    /**
     * One month in mutable form: the month being recorded, or a month the history import
     * ([HistoryImport]) is filling.
     *
     * Apart from [StoredBucket] because the stored shape is a schema and this
     * one is a working set: a counter that goes up thousands of times a session
     * wants to be a `var` in a map, and a file format wants to be immutable and
     * boring.
     */
    internal class OpenBucket(
        val key: String,
        val tracks: MutableMap<String, TrackEntry>,
        val artists: MutableMap<String, NameEntry>,
        val albums: MutableMap<String, NameEntry>,
        val hours: LongArray,
        val days: MutableMap<Int, Long>,
        /** Per-day totals over every track, artist and album. Key: "YYYY-MM-DD". */
        val trackDays: MutableMap<String, DayStats> = mutableMapOf(),
        val artistDays: MutableMap<String, DayStats> = mutableMapOf(),
        val albumDays: MutableMap<String, DayStats> = mutableMapOf(),
        /** Milliseconds per hour of each day, for periods shorter than a month. */
        val dayHours: MutableMap<String, MutableMap<Int, Long>> = mutableMapOf(),
    ) {
        /**
         * Adds [playedMs] of [song], heard at [at], to this month. [at] must fall in this
         * month. Returns the lead artist the listening was filed under, or null when the credit
         * names nobody.
         */
        fun add(song: Song, at: ZonedDateTime, playedMs: Long, countsAsPlay: Boolean): String? {
            val dayKey = dayKey(at)
            val track = tracks.getOrPut(song.videoId) {
                TrackEntry(
                    id = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    albumId = song.albumId,
                    artistId = song.artistId,
                    art = song.thumbnailUrl,
                )
            }
            track.ms += playedMs
            track.last = maxOf(track.last, at.toInstant().toEpochMilli())
            // Filled in as it becomes known: a track queued from search reaches
            // the player with no album, and the lookup that finds one lands
            // while it is already playing. The entry was created without it.
            if (track.album == null) track.album = song.albumName
            if (track.albumId == null) track.albumId = song.albumId
            if (track.artistId == null) track.artistId = song.artistId
            if (track.art == null) track.art = song.thumbnailUrl
            if (countsAsPlay) track.plays++
            trackDays.tally(dayKey, playedMs, countsAsPlay)
            track.days.tally(dayKey, playedMs, countsAsPlay)

            // The lead artist, not the credit as a string. A track billed
            // "Cheema Y & Gur Sidhu" is not a third artist who happens to share
            // both their names, and filing it as one is how a chart lists the
            // same person twice — once solo and again in each collaboration —
            // with their listening split between the rows.
            //
            // The *lead* rather than everyone named, which is the reading the
            // rest of the app already makes: a row's artist id points at
            // whoever its page opens, and crediting a feature the same as a
            // headline act puts a guest verse on a chart of what someone
            // listens to.
            val lead = song.leadArtist ?: primaryArtist(song.artist, TrackFacts.isTrackId(song.videoId))
            lead?.let { name ->
                val artist = artists.getOrPut(name.lowercase(Locale.ROOT)) {
                    NameEntry(name = name, art = song.thumbnailUrl)
                }
                artist.ms += playedMs
                if (countsAsPlay) artist.plays++
                if (artist.id == null) artist.id = song.artistId
                artistDays.tally(dayKey, playedMs, countsAsPlay)
                artist.days.tally(dayKey, playedMs, countsAsPlay)
            }

            song.albumName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                // Keyed on albumId when available (stable across artist-credit
                // variations), falling back to name+artist for local files.
                val key = albumKey(song.albumId, name, song.artist)
                val album = albums.getOrPut(key) {
                    NameEntry(name = name, sub = song.artist, art = song.thumbnailUrl)
                }
                album.ms += playedMs
                if (countsAsPlay) album.plays++
                if (album.id == null) album.id = song.albumId
                if (album.art == null) album.art = song.thumbnailUrl
                albumDays.tally(dayKey, playedMs, countsAsPlay)
                album.days.tally(dayKey, playedMs, countsAsPlay)
            }

            hours[at.hour] += playedMs
            dayHours.getOrPut(dayKey) { mutableMapOf() }.merge(at.hour, playedMs, Long::plus)
            days[at.dayOfMonth] = (days[at.dayOfMonth] ?: 0L) + playedMs
            return lead
        }

        /** Keeps the month to the per-month entry caps; see [prune]. */
        fun trim() {
            tracks.trimTo(MAX_TRACKS) { it.ms }
            artists.trimTo(MAX_NAMES) { it.ms }
            albums.trimTo(MAX_NAMES) { it.ms }
        }

        /**
         * The month as it is written to disk. Every counter is copied, because the copy is
         * encoded on the writer's thread while the sampler keeps adding to this one.
         */
        fun snapshot() = StoredBucket(
            month = key,
            tracks = tracks.values.map { it.deepCopy() },
            artists = artists.map { (key, entry) -> entry.deepCopy(key) },
            albums = albums.map { (key, entry) -> entry.deepCopy(key) },
            hours = hours.toList(),
            days = days.toMap(),
            trackDays = trackDays.mapValues { it.value.copy() },
            artistDays = artistDays.mapValues { it.value.copy() },
            albumDays = albumDays.mapValues { it.value.copy() },
            dayHours = dayHours.mapValues { it.value.toMap() },
        )

        companion object {
            fun of(key: String, stored: StoredBucket) = OpenBucket(
                key = key,
                tracks = stored.tracks.associateByTo(LinkedHashMap()) { it.id },
                artists = stored.artists.mergedBy(LinkedHashMap()) { it.name.lowercase(Locale.ROOT) },
                albums = stored.albums.mergedBy(LinkedHashMap()) { albumKey(it.id, it.name, it.sub.orEmpty()) },
                hours = LongArray(24) { stored.hours.getOrElse(it) { 0L } },
                days = stored.days.toMutableMap(),
                trackDays = stored.trackDays?.toMutableMap() ?: mutableMapOf(),
                artistDays = stored.artistDays?.toMutableMap() ?: mutableMapOf(),
                albumDays = stored.albumDays?.toMutableMap() ?: mutableMapOf(),
                dayHours = stored.dayHours?.mapValuesTo(mutableMapOf()) { it.value.toMutableMap() } ?: mutableMapOf(),
            )

            /** An empty month, for the history import. */
            fun empty(month: YearMonth) = of(month.toString(), StoredBucket(month = month.toString()))
        }
    }

    /** Adds one sample to the day [key] of a per-day map. */
    private fun MutableMap<String, DayStats>.tally(key: String, playedMs: Long, countsAsPlay: Boolean) {
        val stats = getOrPut(key) { DayStats() }
        stats.ms += playedMs
        if (countsAsPlay) stats.plays++
    }

    /** `YYYY-MM-DD` of [at], always in ASCII digits whatever the app language is. */
    internal fun dayKey(at: ZonedDateTime): String =
        String.format(Locale.ROOT, "%04d-%02d-%02d", at.year, at.monthValue, at.dayOfMonth)

    /** Several months added together, on the way to a [ReplaySummary]. */
    private class MergedBucket {
        val tracks = HashMap<String, TrackEntry>()
        val artists = HashMap<String, NameEntry>()
        val albums = HashMap<String, NameEntry>()
        val hours = LongArray(24)
        val days = HashMap<String, Long>()
        var earliest: String? = null

        /**
         * Listening and plays over every track, including tracks a full month dropped from its
         * chart (see [MAX_TRACKS]): the per-day totals a month keeps, or the sum of its tracks
         * for months written before those totals existed.
         */
        var totalMs = 0L
        var totalPlays = 0

        /** Whether any of the listening came from the imported play history. */
        var fromHistory = false

        /**
         * Adds [bucket], limited to the days in [range] when one is given. The charts take
         * every entry; [toSummary] counts each entry's days inside the range. Returns whether
         * the bucket held any listening in the range.
         */
        fun add(bucket: StoredBucket, range: Pair<LocalDate, LocalDate>?): Boolean {
            fun inRange(dateKey: String): Boolean {
                if (range == null) return true
                val date = runCatching { LocalDate.parse(dateKey) }.getOrNull() ?: return false
                return date >= range.first && date <= range.second
            }
            bucket.tracks.forEach { entry ->
                tracks.merge(mergeKey(entry), entry.deepCopy()) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.artists.forEach { entry ->
                artists.merge(entry.name.lowercase(Locale.ROOT), entry.deepCopy()) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.albums.forEach { entry ->
                val key = albumKey(entry.id, entry.name, entry.sub.orEmpty())
                albums.merge(key, entry.deepCopy()) { a, b -> a.also { it.absorb(b) } }
            }

            // Hours of the day: the month's totals, or for a shorter range the days inside it.
            // Months written before per-day hours were kept have none to give a week.
            if (range == null) {
                repeat(24) { hours[it] += bucket.hours.getOrElse(it) { 0L } }
            } else {
                bucket.dayHours?.forEach { (date, perHour) ->
                    if (inRange(date)) perHour.forEach { (hour, ms) -> if (hour in 0..23) hours[hour] += ms }
                }
            }

            var heard = 0L
            bucket.days.forEach { (day, ms) ->
                val date = String.format(Locale.ROOT, "%s-%02d", bucket.month, day)
                if (inRange(date)) {
                    days[date] = (days[date] ?: 0L) + ms
                    heard += ms
                }
            }

            val perDay = bucket.trackDays
            if (perDay != null) {
                perDay.forEach { (date, stats) ->
                    if (inRange(date)) {
                        totalMs += stats.ms
                        totalPlays += stats.plays
                    }
                }
            } else {
                bucket.tracks.forEach { entry ->
                    val (ms, plays) = if (range == null) entry.ms to entry.plays else entry.weekRange(range)
                    totalMs += ms
                    totalPlays += plays
                }
            }

            val counted = heard > 0 || (range == null && bucket.tracks.isNotEmpty())
            if (counted && (earliest == null || bucket.month < earliest!!)) earliest = bucket.month
            return counted
        }

        fun toSummary(period: ReplayPeriod, today: LocalDate): ReplaySummary {
            // For weekly mode, compute per-entity totals from day-level sub-buckets.
            val weekRange = if (period.needsDayFilter()) period.range(today) else null

            val rankedSongs = if (weekRange != null) {
                tracks.values
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<TrackEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedSong(
                            song = Song(
                                videoId = entry.id,
                                title = entry.title,
                                artist = entry.artist,
                                thumbnailUrl = entry.art,
                                artistId = entry.artistId,
                                albumId = entry.albumId,
                                albumName = entry.album,
                            ),
                            ms = ms,
                            plays = plays,
                        )
                    }
            } else {
                tracks.values
                    .sortedWith(compareByDescending<TrackEntry> { it.ms }.thenByDescending { it.plays })
                    .map {
                        RankedSong(
                            song = Song(
                                videoId = it.id,
                                title = it.title,
                                artist = it.artist,
                                thumbnailUrl = it.art,
                                artistId = it.artistId,
                                albumId = it.albumId,
                                albumName = it.album,
                            ),
                            ms = it.ms,
                            plays = it.plays,
                        )
                    }
            }

            // The artist's own picture and page where one has been found, and
            // the track's sleeve where one hasn't -- see [ArtistFacts]. Resolved
            // here rather than stored in the bucket because it is a fact about
            // the artist, not about the evening they were played on: written
            // into every month it would freeze at whatever was known the first
            // time they came up, and be missing from every month before that.
            val people = foldArtists(artists.values)
            val rankedArtists = if (weekRange != null) {
                people
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<NameEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedEntry(
                            title = entry.name,
                            subtitle = entry.sub,
                            artworkUrl = ArtistFacts.imageFor(entry.name) ?: entry.art,
                            browseId = entry.id ?: ArtistFacts.browseIdFor(entry.name),
                            ms = ms,
                            plays = plays,
                        )
                    }
            } else {
                people
                    .sortedWith(compareByDescending<NameEntry> { it.ms }.thenByDescending { it.plays })
                    .map {
                        RankedEntry(
                            title = it.name,
                            subtitle = it.sub,
                            artworkUrl = ArtistFacts.imageFor(it.name) ?: it.art,
                            browseId = it.id ?: ArtistFacts.browseIdFor(it.name),
                            ms = it.ms,
                            plays = it.plays,
                        )
                    }
            }

            val releases = foldAlbumsByTitle(albums.values)
            val rankedAlbums = if (weekRange != null) {
                releases
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<NameEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedEntry(entry.name, entry.sub, entry.art, entry.id, ms, plays)
                    }
            } else {
                releases
                    .sortedWith(compareByDescending<NameEntry> { it.ms }.thenByDescending { it.plays })
                    .map { RankedEntry(it.name, it.sub, it.art, it.id, it.ms, it.plays) }
            }

            // Genres are derived rather than stored — see [ArtistFacts]. An
            // artist with no tag yet simply doesn't vote, which is why this can
            // be an empty list on a page whose other charts are full.
            val genreMs = LinkedHashMap<String, Long>()
            val genrePlays = LinkedHashMap<String, Int>()
            val genreArt = LinkedHashMap<String, String?>()
            rankedArtists.forEach { artist ->
                ArtistFacts.genresFor(artist.title).forEach { genre ->
                    genreMs[genre] = (genreMs[genre] ?: 0L) + artist.ms
                    genrePlays[genre] = (genrePlays[genre] ?: 0) + artist.plays
                    if (genreArt[genre] == null) genreArt[genre] = artist.artworkUrl
                }
            }
            // Anything still missing a picture is asked about now, so opening
            // the page is a second way for these to fill in — the first being
            // playing the music, which is no help to someone who has just
            // installed a build that started collecting them.
            rankedArtists.take(ARTISTS_TO_RESOLVE)
                .filter { it.artworkUrl == null || it.browseId == null }
                .forEach { ArtistFacts.noticed(it.title) }

            val rankedGenres = genreMs.entries
                .sortedByDescending { it.value }
                .map {
                    RankedEntry(
                        title = it.key,
                        subtitle = null,
                        artworkUrl = genreArt[it.key],
                        browseId = null,
                        ms = it.value,
                        plays = genrePlays[it.key] ?: 0,
                    )
                }

            val busiest = days.entries.maxByOrNull { it.value }
            return ReplaySummary(
                period = period,
                label = period.label(today),
                // From the per-day totals rather than the chart, which a busy month trims.
                totalMs = maxOf(totalMs, rankedSongs.sumOf { it.ms }),
                totalPlays = maxOf(totalPlays, rankedSongs.sumOf { it.plays }),
                songs = rankedSongs,
                artists = rankedArtists,
                albums = rankedAlbums,
                genres = rankedGenres,
                hourOfDay = hours.toList(),
                busiestDay = busiest?.key,
                busiestDayMs = busiest?.value ?: 0L,
                distinctSongs = rankedSongs.size,
                distinctArtists = rankedArtists.size,
                distinctAlbums = rankedAlbums.size,
                since = earliest,
                fromHistory = fromHistory,
            )
        }
    }

    /**
     * How an album is filed: uses [albumId] as the primary key when available
     * (stable across different artist-credit strings), falling back to name+artist
     * for local files that have no ID.
     *
     * Joined on a NUL rather than a space, because that is the one character
     * neither half can contain: with a space, "Greatest Hits" by "Vol 2" and
     * "Greatest Hits Vol" by "2" are the same key. Contrived, but the class of
     * bug is not, and a separator that cannot collide costs nothing.
     *
     * Concatenated rather than interpolated so the separator is visible in the
     * source — a NUL inside a template string is an invisible character in the
     * middle of a line, which is exactly how this file spent a while being
     * treated as a binary by every tool that looked at it.
     */
    private fun albumKey(name: String, artist: String): String =
        name.lowercase(Locale.ROOT) + ALBUM_KEY_SEPARATOR + artist.lowercase(Locale.ROOT)

    /** @see albumKey(albumId, name, artist) — overload for keyed lookups. */
    private fun albumKey(albumId: String?, name: String, artist: String): String =
        albumId?.let { it } ?: albumKey(name, artist)

    /**
     * Which row of the song chart [entry] is added into.
     *
     * A track's id, except for a file on the device: its id is a `content://`
     * or `file://` address that only means something on the phone that played
     * it, so the same song played from two phones' storage would otherwise be
     * two rows. Those fold by title and artist instead, as do tracks the play history import
     * found without a catalog id (see [HistoryImport.LOCAL_PREFIX]).
     */
    internal fun mergeKey(entry: TrackEntry): String =
        if (entry.id.startsWith("content://") || entry.id.startsWith("file://") ||
            entry.id.startsWith(HistoryImport.LOCAL_PREFIX)
        ) {
            "local" + ALBUM_KEY_SEPARATOR + albumKey(entry.title, entry.artist)
        } else {
            entry.id
        }

    /**
     * [albums] with every entry that would be drawn as the same row folded into one.
     *
     * Filing by [albumKey] (id first) keeps one release apart from another, but
     * it also keeps one album apart from *itself*: a month written before the
     * track carried an album id files it by name, a later month files it by id,
     * and YouTube hands out more than one id for the same record. Over a year
     * those land as two entries with the same title and artist, which splits the
     * album's minutes across two rows and gives the Replay list two items with
     * the same key, which Compose answers by crashing.
     *
     * Entries with an id go first so the one that survives can still open the
     * album page; among those, the most played one's picture and id win.
     * Copies are folded, never the entries passed in.
     */
    internal fun foldAlbumsByTitle(albums: Collection<NameEntry>): List<NameEntry> {
        val folded = LinkedHashMap<String, NameEntry>()
        albums
            .sortedWith(compareByDescending<NameEntry> { it.id != null }.thenByDescending { it.ms })
            .forEach { entry ->
                val key = albumKey(entry.name, entry.sub.orEmpty())
                val existing = folded[key]
                if (existing == null) {
                    folded[key] = entry.copy(days = entry.days.mapValuesTo(mutableMapOf()) { it.value.copy() })
                } else {
                    existing.absorb(entry)
                }
            }
        return folded.values.toList()
    }

    /**
     * [artists] with the rows of one person folded into one: rows with the same catalog id, and a
     * row without an id that is the first part of a longer name. "Tyler, The Creator" and
     * "Simon & Garfunkel" were filed under their first part as long as only the joined credit of
     * the song was known. Copies are folded, never the entries passed in.
     */
    internal fun foldArtists(artists: Collection<NameEntry>): List<NameEntry> {
        val whole = ArrayList<NameEntry>(artists.size)
        val byId = HashMap<String, NameEntry>()
        val byFirstPart = HashMap<String, NameEntry>()
        artists.sortedByDescending { it.name.length }.forEach { entry ->
            val id = entry.id
            val same = if (id != null) byId[id] else byFirstPart[entry.name.lowercase(Locale.ROOT)]
            if (same != null) {
                same.absorb(entry)
                return@forEach
            }
            val kept = entry.deepCopy()
            whole += kept
            if (id != null) byId[id] = kept
            primaryArtist(entry.name)?.takeIf { it != entry.name }?.let { byFirstPart[it.lowercase(Locale.ROOT)] = kept }
        }
        return whole
    }

    /** @see albumKey */
    private val ALBUM_KEY_SEPARATOR = Char(UNIT_SEPARATOR).toString()

    /**
     * ASCII 0x1F, which exists for exactly this and cannot occur in a title.
     *
     * Built from its code point rather than written as an escape: a control
     * character spelt out in a string literal is an invisible byte in the
     * middle of a line, and this file spent a while being treated as a binary
     * by every tool that looked at it because of one.
     */
    private const val UNIT_SEPARATOR = 31

    /**
     * The first of the people named on a track's credit.
     *
     * Split conservatively, and on punctuation rather than on words: `,`, `&`,
     * `x` and the feature markers are how every catalogue this app reads joins
     * two artists, while " and " and " with " are as often part of a band's
     * actual name — "Florence and the Machine", "Nick Cave and the Bad Seeds" —
     * so they are left alone. A name is still split wrongly now and then
     * ("Simon & Garfunkel"), which costs one duplicated chart row; not splitting
     * at all costs a row for every collaboration anyone has ever recorded.
     *
     * The app joins the artists of a [catalog] track with ", " only, so an "&" there belongs to a
     * name.
     */
    fun primaryArtist(credit: String, catalog: Boolean = false): String? {
        lastCredit?.let { (raw, fromCatalog, name) -> if (raw == credit && fromCatalog == catalog) return name }
        val name = credit.split(if (catalog) CATALOG_SEPARATOR else CREDIT_SEPARATORS)
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        // Memoised on the last credit seen, because the caller is the playback
        // sampler: it asks about the same string a dozen times a minute for as
        // long as a track is playing, and a regex split per tick is work with a
        // known answer.
        lastCredit = Triple(credit, catalog, name)
        return name
    }

    @Volatile
    private var lastCredit: Triple<String, Boolean, String?>? = null

    private val CATALOG_SEPARATOR = Regex(", ")

    private val CREDIT_SEPARATORS = Regex(
        """\s*,\s*|\s+&\s+|\s+x\s+|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+""",
        RegexOption.IGNORE_CASE,
    )

    private const val TAG = "ReplayListening"
    private const val DIRECTORY = "listening"

    /** Where the months filled from the play history are kept; see [HistoryImporter]. */
    private const val IMPORTED_DIRECTORY = "listening-imported"

    /** How far down the artist chart a page opening will send lookups for. */
    private const val ARTISTS_TO_RESOLVE = 15

    /** Three years, which is longer than "all time" means to most people. */
    private const val KEEP_MONTHS = 36

    /**
     * Per-month caps. Generous enough that nobody reaches them by listening,
     * tight enough that a bucket stays well under a hundred kilobytes.
     */
    private const val MAX_TRACKS = 600
    private const val MAX_NAMES = 400
}

/** A part of [song] that was heard: [ms] of it up to [at], and whether it became a play in it. */
@Serializable
private data class Heard(val song: Song, val at: String, val ms: Long, val play: Boolean)

/** Daily-level listening for a single track or artist. */
@Serializable
public data class DayStats(
    var ms: Long = 0L,
    var plays: Int = 0,
)

/** One track's totals inside a bucket. */
@Serializable
data class TrackEntry(
    val id: String,
    val title: String = "",
    val artist: String = "",
    var album: String? = null,
    var albumId: String? = null,
    var artistId: String? = null,
    var art: String? = null,
    var ms: Long = 0L,
    var plays: Int = 0,
    var last: Long = 0L,
    /** Per-day breakdown for weekly queries. Key: "YYYY-MM-DD". */
    var days: MutableMap<String, DayStats> = mutableMapOf(),
) {
    /** A copy that shares no counter with this entry. */
    fun deepCopy(): TrackEntry = copy(days = days.mapValuesTo(mutableMapOf()) { it.value.copy() })

    fun absorb(other: TrackEntry) {
        ms += other.ms
        plays += other.plays
        last = maxOf(last, other.last)
        if (album == null) album = other.album
        if (albumId == null) albumId = other.albumId
        if (artistId == null) artistId = other.artistId
        if (art == null) art = other.art
        // Merge per-day sub-buckets.
        if (other.days.isNotEmpty()) {
            other.days.forEach { (dateKey, stats) ->
                days.computeIfAbsent(dateKey) { DayStats() }.also { existing ->
                    existing.ms += stats.ms
                    existing.plays += stats.plays
                }
            }
        }
    }

    /** Sum ms/plays for days that fall within [range]. Falls back to full totals if .days is empty. */
    fun weekRange(range: Pair<LocalDate, LocalDate>): Pair<Long, Int> {
        var totalMs = 0L
        var totalPlays = 0
        if (days.isNotEmpty()) {
            for ((dateStr, stats) in days) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date >= range.first && date <= range.second) {
                    totalMs += stats.ms
                    totalPlays += stats.plays
                }
            }
        } else {
            // Legacy data: .days was never populated — use overall totals.
            return ms to plays
        }
        return totalMs to totalPlays
    }
}

/**
 * One artist's or album's totals.
 *
 * [key] is the map key it was stored under. Written for a reader's benefit and
 * for anything downstream of an export; it is deliberately *not* read back.
 *
 * Reading it was the original design, on the reasoning that a stored key cannot
 * be spelt differently by a later build. What that actually buys is the
 * opposite: an entry keyed by an older build keeps its old key forever, so the
 * same artist ends up in two rows the moment the spelling changes and there is
 * no way back. Recomputing on load means a change heals itself — see
 * [OpenBucket.of] and the merge it does on the way in.
 */
@Serializable
data class NameEntry(
    val name: String = "",
    val sub: String? = null,
    var art: String? = null,
    var id: String? = null,
    var ms: Long = 0L,
    var plays: Int = 0,
    val key: String? = null,
    /** Per-day breakdown for weekly queries. Key: "YYYY-MM-DD". */
    var days: MutableMap<String, DayStats> = mutableMapOf(),
) {
    /** A copy that shares no counter with this entry. */
    fun deepCopy(key: String? = this.key): NameEntry =
        copy(key = key, days = days.mapValuesTo(mutableMapOf()) { it.value.copy() })

    fun absorb(other: NameEntry) {
        ms += other.ms
        plays += other.plays
        if (art == null) art = other.art
        if (id == null) id = other.id
        // Merge per-day sub-buckets.
        if (other.days.isNotEmpty()) {
            other.days.forEach { (dateKey, stats) ->
                days.computeIfAbsent(dateKey) { DayStats() }.also { existing ->
                    existing.ms += stats.ms
                    existing.plays += stats.plays
                }
            }
        }
    }

    /** Sum ms/plays for days that fall within [range]. Falls back to full totals if .days is empty. */
    fun weekRange(range: Pair<LocalDate, LocalDate>): Pair<Long, Int> {
        var totalMs = 0L
        var totalPlays = 0
        if (days.isNotEmpty()) {
            for ((dateStr, stats) in days) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date >= range.first && date <= range.second) {
                    totalMs += stats.ms
                    totalPlays += stats.plays
                }
            }
        } else {
            // Legacy data: .days was never populated — use overall totals.
            return ms to plays
        }
        return totalMs to totalPlays
    }
}

/** One calendar month on disk. */
@Serializable
data class StoredBucket(
    val version: Int = 1,
    val month: String,
    val tracks: List<TrackEntry> = emptyList(),
    val artists: List<NameEntry> = emptyList(),
    val albums: List<NameEntry> = emptyList(),
    /** Milliseconds played per hour of the day, 0..23. */
    val hours: List<Long> = List(24) { 0L },
    /** Milliseconds played per day of the month. */
    val days: Map<Int, Long> = emptyMap(),
    /** Per-day sub-buckets for tracks. Key: "YYYY-MM-DD". */
    val trackDays: Map<String, DayStats>? = null,
    /** Per-day sub-buckets for artists. Key: "YYYY-MM-DD". */
    val artistDays: Map<String, DayStats>? = null,
    /** Per-day sub-buckets for albums. Key: "YYYY-MM-DD". */
    val albumDays: Map<String, DayStats>? = null,
    /**
     * Milliseconds played per hour of each day, keyed `YYYY-MM-DD` and then by hour 0..23, so a
     * week can say when it was listened to. Absent in months written before it was kept.
     */
    val dayHours: Map<String, Map<Int, Long>>? = null,
    /**
     * Where the month came from when it was not recorded live: [SOURCE_HISTORY] for a month
     * filled from the play history. Set when the month is read, never written to disk.
     */
    @kotlinx.serialization.Transient
    val source: String? = null,
) {
    companion object {
        /** [source] of a month filled from the play history by [HistoryImport]. */
        const val SOURCE_HISTORY = "history"
    }
}

/** A row on one of the four charts. */
data class RankedEntry(
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val browseId: String?,
    val ms: Long,
    val plays: Int,
)

/** A calendar year, for the Replay year story. See [ListeningStats.year]. */
data class ReplayYearData(
    val year: Int,
    val summary: ReplaySummary,
    /** Milliseconds listened per day, keyed `YYYY-MM-DD`. Days with nothing are absent. */
    val dayMs: Map<String, Long>,
    /** Each month's top song, oldest month first. Months with nothing are absent. */
    val monthTops: List<ReplayMonthTop>,
    /** The song played most on [ReplaySummary.busiestDay], when the months kept per-day counts. */
    val busiestDaySong: Song?,
)

/** One month's top song. */
data class ReplayMonthTop(val month: YearMonth, val song: RankedSong)

/** A song row, which keeps the whole [Song] so tapping it can play it. */
data class RankedSong(val song: Song, val ms: Long, val plays: Int)

/** How far back a Replay reaches. */
enum class ReplayPeriod(val chip: String) {
    THIS_WEEK("This week"),
    THIS_MONTH("This month"),
    THIS_YEAR("This year"),
    ALL_TIME("All time"),
    ;

    /** The inclusive date range this period covers. Null for ALL_TIME. */
    fun range(today: LocalDate): Pair<LocalDate, LocalDate>? = when (this) {
        THIS_WEEK -> {
            val start = today.with(java.time.DayOfWeek.MONDAY)
            start to today
        }
        THIS_MONTH -> {
            val ym = YearMonth.from(today)
            ym.atDay(1) to ym.atEndOfMonth()
        }
        THIS_YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
        ALL_TIME -> null
    }

    fun covers(month: YearMonth, today: LocalDate): Boolean = when (this) {
        THIS_WEEK -> {
            val range = month.atDay(1)..month.atEndOfMonth()
            val weekStart = today.with(java.time.DayOfWeek.MONDAY)
            val weekEnd = today
            !(weekEnd < range.start || weekStart > range.endInclusive)
        }
        THIS_MONTH -> month == YearMonth.from(today)
        THIS_YEAR -> month.year == today.year
        ALL_TIME -> true
    }

    /** Whether this period needs day-level filtering (week spans potentially multiple months). */
    fun needsDayFilter(): Boolean = this == THIS_WEEK

    fun label(today: LocalDate): String = when (this) {
        THIS_WEEK -> "This week"
        THIS_MONTH -> YearMonth.from(today).month.name.lowercase(Locale.ROOT)
            .replaceFirstChar { it.uppercase(Locale.ROOT) } + " ${today.year}"
        THIS_YEAR -> today.year.toString()
        ALL_TIME -> "All time"
    }
}

/**
 * Everything the Replay page and the stories draw, worked out once.
 *
 * Deliberately a plain value with the charts already sorted: the stories flip
 * between eight views of the same numbers, and recomputing a ranking per page
 * would put a sort on the swipe.
 */
data class ReplaySummary(
    val period: ReplayPeriod,
    val label: String,
    val totalMs: Long,
    val totalPlays: Int,
    val songs: List<RankedSong>,
    val artists: List<RankedEntry>,
    val albums: List<RankedEntry>,
    val genres: List<RankedEntry>,
    val hourOfDay: List<Long>,
    /** `YYYY-MM-DD` of the day with the most listening, or null. */
    val busiestDay: String?,
    val busiestDayMs: Long,
    val distinctSongs: Int,
    val distinctArtists: Int,
    val distinctAlbums: Int,
    /** The earliest month with anything in it, `YYYY-MM`. */
    val since: String?,
    /**
     * Whether part of this listening was filled in from the play history the app kept before
     * Replay recorded it, rather than recorded live; see [HistoryImport].
     */
    val fromHistory: Boolean = false,
) {
    val minutes: Long get() = totalMs / 60_000
    val hours: Long get() = totalMs / 3_600_000

    /**
     * Whether there is anything at all to draw.
     *
     * One track is enough. There was a minimum here — five minutes, on the
     * reasoning that a chart of two songs is not a chart — and it was wrong in
     * the only way that matters: someone who has just played a couple of songs
     * and gone looking for the page they heard about is told they have not
     * listened to anything, which is both untrue and indistinguishable from the
     * feature being broken. A small Replay is a small Replay, and it grows.
     */
    val isEmpty: Boolean get() = songs.isEmpty()

    /** The hour of the day with the most listening, or null if nothing was. */
    val peakHour: Int? get() = hourOfDay.withIndex()
        .filter { it.value > 0 }
        .maxByOrNull { it.value }
        ?.index
}
