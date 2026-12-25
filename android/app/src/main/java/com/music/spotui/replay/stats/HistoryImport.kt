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
package com.music.spotui.replay.stats

import com.music.spotui.replay.compat.Song
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Turns the play history Spotishit kept before Replay existed into Replay months.
 *
 * ## The two sources
 *
 * - The play log (`files/nbplay/history.tsv`, written by `play/PlayHistory`): one line per
 *   finished play of a Spotify track, with its start time, track id, length, how far it played,
 *   title, artist and album. "How far it played" is the furthest position the player reached,
 *   so it is real listening, apart from forward seeks.
 * - The History screen's log (`ListeningHistory` preferences): one entry per playback start of
 *   any track, with title, artist, album and cover, but no track id and no played time. It is
 *   used for covers, and for plays the play log never saw (files on the phone, for example),
 *   whose played time is taken from the gap to the next start.
 *
 * ## What is counted, and how
 *
 * Every listen is filed exactly as [ListeningRecorder] files a live one: minutes per track,
 * lead artist and album, per day and per hour, and a play when [PlayRule] says so. Minutes are
 * spread over the hours they were heard in, starting at the play's start time.
 *
 * The play log writes a new line whenever the player reports the same track again, which
 * happens on pause and resume, and the resumed line's played time counts from the start of the
 * track. Consecutive lines for one track are therefore joined into one listen when the earlier
 * line stopped before the end of the track: the listen is credited with the furthest position
 * reached, once.
 *
 * ## Never counted twice
 *
 * The live recorder ([ListeningRecorder]) started on some day, the [Coverage.firstDay]. Plays
 * before that day can only be in the history, so they are imported. Plays after it were
 * recorded live, so they are left out. Plays on that day are imported only when the recorder
 * has nothing for the same track on that day. When the recorder has recorded nothing at all,
 * the day of the import takes its place, which leaves out only plays of a track the recorder has
 * also counted that day.
 *
 * Imported months are stored apart from the recorded ones (see [ListeningStats]), and a new
 * import replaces the old one, so running it again cannot add anything twice either.
 */
object HistoryImport {

    /**
     * The version of these rules. Raising it makes [HistoryImporter] run the import again, which
     * replaces what the previous version imported.
     */
    const val FORMAT = 1

    /** One finished line of the play log. */
    data class LoggedPlay(
        val ts: Long,
        val trackId: String,
        val lengthMs: Long,
        val playedMs: Long,
        val title: String,
        val artist: String,
        val album: String,
    )

    /** One entry of the History screen's log: a track started playing at [ts]. */
    data class StartedPlay(
        val ts: Long,
        val title: String,
        val artist: String,
        val album: String,
        val image: String,
    )

    /** [ms] of listening that started at [atMs]. */
    data class Part(val atMs: Long, val ms: Long)

    /**
     * One listen as it will be counted. [key] is the Spotify track id, or a key built from the
     * title and artist for a track without one. [timed] is false when the played time was taken
     * from the gap to the next start rather than measured by the player.
     */
    data class Listen(
        val key: String,
        val title: String,
        val artist: String,
        val album: String,
        val lengthMs: Long,
        val parts: List<Part>,
        val timed: Boolean,
    ) {
        val startMs: Long get() = parts.first().atMs
        val playedMs: Long get() = parts.sumOf { it.ms }

        /** Whether this listen counts as a play, by the recorder's rule. */
        val counts: Boolean get() = PlayRule.counts(playedMs, lengthMs)
    }

    /** What the live recorder has counted, by track and day; see the class note. */
    class Coverage internal constructor(
        /** The first day, `YYYY-MM-DD`, the recorder counted anything on, or null. */
        val firstDay: String?,
        private val keys: Set<String>,
    ) {
        /** Whether the recorder counted listening of [listen]'s track on [day]. */
        fun covers(listen: Listen, day: String): Boolean =
            idKey(listen.key, day) in keys || nameKey(nameOf(listen.title, listen.artist), day) in keys

        companion object {
            /** Nothing recorded yet. */
            val NONE = Coverage(null, emptySet())

            /** What [buckets], the recorder's own months, hold. */
            fun of(buckets: List<StoredBucket>): Coverage {
                val keys = HashSet<String>()
                var first: String? = null
                fun seen(day: String) {
                    if (parseDay(day) == null) return
                    if (first == null || day < first!!) first = day
                }
                buckets.forEach { bucket ->
                    bucket.tracks.forEach { track ->
                        track.days.forEach { (day, stats) ->
                            if (stats.ms <= 0 && stats.plays <= 0) return@forEach
                            keys += idKey(track.id, day)
                            keys += nameKey(nameOf(track.title, track.artist), day)
                            seen(day)
                        }
                    }
                    bucket.days.forEach { (day, ms) ->
                        if (ms > 0) seen(String.format(Locale.ROOT, "%s-%02d", bucket.month, day))
                    }
                }
                return Coverage(first, keys)
            }

            private fun idKey(id: String, day: String) = "id:$id|$day"
            private fun nameKey(name: String, day: String) = "name:$name|$day"
        }
    }

    /** The result of [plan]. */
    data class Plan(
        /** The months to store, oldest first. */
        val buckets: List<StoredBucket>,
        /** The first month the sources reach back to, or null when they hold nothing. */
        val earliest: YearMonth?,
        /** Listens added to the months. */
        val imported: Int,
        /** Of those, the listens that count as plays. */
        val plays: Int,
        /** Listens left out because the recorder counted them. */
        val alreadyCounted: Int,
    )

    // ── Reading the sources ─────────────────────────────────────────────────

    /**
     * Parses the play log. A line has eight tab-separated fields: start time, Spotify track id,
     * the player's own id, length, played time, title, artist and album. Lines that do not parse
     * (a line still being written, for example) are skipped, and a line repeated with the same
     * start time and track is read once.
     */
    fun parsePlayLog(lines: Sequence<String>): List<LoggedPlay> {
        val seen = HashSet<String>()
        val out = ArrayList<LoggedPlay>()
        lines.forEach { line ->
            val fields = line.split('\t')
            if (fields.size < 8) return@forEach
            val ts = fields[0].trim().toLongOrNull() ?: return@forEach
            val id = fields[1].trim()
            val length = fields[3].trim().toLongOrNull() ?: return@forEach
            val played = fields[4].trim().toLongOrNull() ?: return@forEach
            if (ts <= 0 || !SPOTIFY_ID.matches(id) || played <= 0) return@forEach
            if (!seen.add("$ts|$id")) return@forEach
            out += LoggedPlay(
                ts = ts,
                trackId = id,
                lengthMs = length.coerceAtLeast(0),
                playedMs = played,
                title = fields[5].trim(),
                artist = fields[6].trim(),
                album = fields[7].trim(),
            )
        }
        return out
    }

    /**
     * The play log as listens: consecutive lines for the same track are joined when the earlier
     * line stopped before the end of the track (a pause and resume), as described in the class
     * note. Played time never exceeds the track's length.
     */
    fun listens(plays: List<LoggedPlay>): List<Listen> {
        class Open(val first: LoggedPlay, var lengthMs: Long, var furthest: Long, var lastTs: Long) {
            val parts = ArrayList<Part>()
        }
        val out = ArrayList<Open>()
        plays.sortedBy { it.ts }.forEach { play ->
            val played = if (play.lengthMs > 0) min(play.playedMs, play.lengthMs) else play.playedMs
            val last = out.lastOrNull()
            val length = max(last?.lengthMs ?: 0L, play.lengthMs)
            val resumed = last != null &&
                last.first.trackId == play.trackId &&
                play.ts - last.lastTs in 0..MAX_RESUME_GAP_MS &&
                if (length > 0) last.furthest < length - END_SLACK_MS else played >= last.furthest
            if (resumed) {
                last!!
                val extra = (played - last.furthest).coerceAtLeast(0)
                if (extra > 0) last.parts += Part(play.ts, extra)
                last.furthest = max(last.furthest, played)
                last.lengthMs = length
                last.lastTs = play.ts
            } else {
                out += Open(play, play.lengthMs, played, play.ts).apply { parts += Part(play.ts, played) }
            }
        }
        return out.map { open ->
            Listen(
                key = open.first.trackId,
                title = open.first.title,
                artist = open.first.artist,
                album = open.first.album,
                lengthMs = open.lengthMs,
                parts = open.parts.filter { it.ms > 0 },
                timed = true,
            )
        }.filter { it.parts.isNotEmpty() }
    }

    /**
     * Plays from the History screen's log that the play log has no line for, and the covers it
     * shows for the ones it does, keyed by [nameOf].
     *
     * A start is matched to a play-log line for the same title and artist within
     * [MATCH_WINDOW_MS]. An unmatched start of a track the play log knows, while the play log was
     * being kept, is a track skipped within its first seconds and is left out. Any other
     * unmatched start is a listen whose played time is the gap to the next start, when that gap
     * is under [MAX_UNTIMED_GAP_MS]; a longer gap may include a pause, and the most recent start
     * has no next one, so both are left out.
     */
    fun untimedListens(starts: List<StartedPlay>, plays: List<LoggedPlay>): Pair<List<Listen>, Map<String, String>> {
        val byName = HashMap<String, MutableList<Long>>()
        val idByName = HashMap<String, String>()
        plays.forEach { play ->
            val name = nameOf(play.title, play.artist)
            byName.getOrPut(name) { ArrayList() } += play.ts
            idByName.putIfAbsent(name, play.trackId)
        }
        val logStart = plays.minOfOrNull { it.ts }
        val covers = HashMap<String, String>()
        val out = ArrayList<Listen>()
        val ordered = starts.filter { it.ts > 0 && it.title.isNotBlank() }.sortedBy { it.ts }
        ordered.forEachIndexed { index, start ->
            val name = nameOf(start.title, start.artist)
            if (start.image.isNotBlank()) covers[name] = start.image
            val matched = byName[name]?.any { abs(it - start.ts) <= MATCH_WINDOW_MS } == true
            if (matched) return@forEachIndexed
            if (logStart != null && start.ts >= logStart - MATCH_WINDOW_MS && name in byName) return@forEachIndexed
            val next = ordered.getOrNull(index + 1) ?: return@forEachIndexed
            val gap = next.ts - start.ts
            if (gap <= 0 || gap > MAX_UNTIMED_GAP_MS) return@forEachIndexed
            out += Listen(
                key = idByName[name] ?: (LOCAL_PREFIX + name),
                title = start.title,
                artist = start.artist,
                album = start.album,
                lengthMs = 0L,
                parts = listOf(Part(start.ts, gap)),
                timed = false,
            )
        }
        return out to covers
    }

    // ── Planning ────────────────────────────────────────────────────────────

    /**
     * The months to store for [plays] and [starts], leaving out what [coverage] says the
     * recorder counted. [facts] gives catalog facts for a Spotify track id. [today] stands in
     * for the recorder's first day when it has recorded nothing.
     */
    fun plan(
        plays: List<LoggedPlay>,
        starts: List<StartedPlay>,
        coverage: Coverage,
        facts: (String) -> TrackFacts.Facts?,
        zone: ZoneId,
        today: LocalDate,
    ): Plan {
        val (untimed, covers) = untimedListens(starts, plays)
        val all = (listens(plays) + untimed).sortedBy { it.startMs }
        val cutoff = coverage.firstDay ?: ListeningStats.dayKey(today.atStartOfDay(zone))
        val months = TreeMap<YearMonth, ListeningStats.OpenBucket>()
        var imported = 0
        var counted = 0
        var skipped = 0
        all.forEach { listen ->
            val day = ListeningStats.dayKey(Instant.ofEpochMilli(listen.startMs).atZone(zone))
            if (day > cutoff || (day == cutoff && coverage.covers(listen, day))) {
                skipped++
                return@forEach
            }
            val known = facts(listen.key)
            val song = Song(
                videoId = listen.key,
                title = listen.title,
                artist = listen.artist,
                thumbnailUrl = known?.art ?: covers[nameOf(listen.title, listen.artist)],
                artistId = known?.artistId,
                albumId = known?.albumId,
                albumName = listen.album.takeIf { it.isNotBlank() } ?: known?.albumName,
                durationMs = listen.lengthMs.takeIf { it > 0 } ?: known?.durationMs ?: 0L,
                leadArtist = known?.artistName,
            )
            val length = song.durationMs
            val countsAsPlay = PlayRule.counts(listen.playedMs, length)
            var playPending = countsAsPlay
            listen.parts.forEach { part ->
                hourSlices(part, zone).forEach { (at, ms) ->
                    val bucket = months.getOrPut(YearMonth.from(at)) { ListeningStats.OpenBucket.empty(YearMonth.from(at)) }
                    bucket.add(song, at, ms, playPending)
                    playPending = false
                }
            }
            imported++
            if (countsAsPlay) counted++
        }
        months.values.forEach { it.trim() }
        val earliest = (plays.map { it.ts } + starts.map { it.ts }).filter { it > 0 }.minOrNull()
            ?.let { YearMonth.from(Instant.ofEpochMilli(it).atZone(zone)) }
        return Plan(
            buckets = months.values.map { it.snapshot() },
            earliest = earliest,
            imported = imported,
            plays = counted,
            alreadyCounted = skipped,
        )
    }

    /** [part] cut at every hour boundary in [zone], so each slice is filed under its own hour. */
    internal fun hourSlices(part: Part, zone: ZoneId): List<Pair<ZonedDateTime, Long>> {
        val out = ArrayList<Pair<ZonedDateTime, Long>>()
        var at = part.atMs
        var left = part.ms
        while (left > 0) {
            val time = Instant.ofEpochMilli(at).atZone(zone)
            val nextHour = time.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
            val slice = min(left, (nextHour - at).coerceAtLeast(1))
            out += time to slice
            at += slice
            left -= slice
        }
        return out
    }

    /** A track's title and artist as one comparable key: lower case, spaces collapsed. */
    fun nameOf(title: String, artist: String): String =
        normal(title) + SEPARATOR + normal(artist)

    private fun normal(text: String): String =
        text.trim().lowercase(Locale.ROOT).replace(SPACES, " ")

    private fun parseDay(day: String): LocalDate? = runCatching { LocalDate.parse(day) }.getOrNull()

    private val SPACES = Regex("\\s+")
    private val SPOTIFY_ID = Regex("[0-9A-Za-z]{22}")
    private val SEPARATOR = Char(31).toString()

    /** Key prefix for a track that has no Spotify id; see [ListeningStats.mergeKey]. */
    const val LOCAL_PREFIX = "history:"

    /** A start and a play-log line this close together are the same play. */
    const val MATCH_WINDOW_MS = 15_000L

    /** The longest gap to the next start that is taken as the played time of an untimed play. */
    const val MAX_UNTIMED_GAP_MS = 10 * 60_000L

    /** A play that stopped this close to the end of the track reached the end. */
    const val END_SLACK_MS = 10_000L

    /** A track resumed after a longer pause than this is a new listen. */
    const val MAX_RESUME_GAP_MS = 6 * 60 * 60_000L
}
