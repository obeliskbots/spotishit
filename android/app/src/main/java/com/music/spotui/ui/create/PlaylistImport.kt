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

package com.music.spotui.ui.create

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.update.ShownError
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** A catalog track chosen for one row of an imported file. */
data class ImportedSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val cover: String,
    val durationMs: Int,
    val explicit: Boolean,
)

/** One row of the file with the track it was matched to, or null when none was found. */
data class ImportRow(val source: CsvTrack, val match: ImportedSong?)

/**
 * Reads a playlist file chosen by the listener and finds each song in the Spotify catalog.
 *
 * Rows that carry a Spotify link use that track directly. Other rows are searched: first by ISRC
 * when the file has one, then by title and artist. Search results are scored on title, artist and
 * length, and a result is used only when the score passes [ImportScoring.ACCEPT].
 */
object PlaylistImport {
    private const val TAG = "PlaylistImport"
    private const val MAX_FILE_BYTES = 8L * 1024 * 1024
    private const val PARALLEL_SEARCHES = 4

    /** The file's display name without its extension, or "". */
    fun fileName(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull().orEmpty().substringBeforeLast('.').trim()

    /** Reads and parses the file at [uri]. Throws when it cannot be read or is too large. */
    suspend fun read(context: Context, uri: Uri): CsvPlaylist = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_FILE_BYTES) error("larger than 8 MB")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: error("no content")
        PlaylistCsv.parse(decode(bytes))
    }

    /**
     * Decodes file bytes: UTF-16 when the file starts with its byte order mark (as spreadsheet
     * programs write "Unicode text"), UTF-8 when the bytes are valid UTF-8, Windows-1252 otherwise.
     * Throws for a file that is no text, such as a spreadsheet's own format, whose bytes would
     * otherwise be looked up as names of songs.
     */
    internal fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        require(bytes.none { it == 0.toByte() }) { "not a text file" }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    /**
     * Matches every track of [playlist] against the catalog. [progress] receives the number of
     * rows finished so far. The order of the result follows the file.
     */
    suspend fun match(
        context: Context,
        playlist: CsvPlaylist,
        progress: (done: Int, found: Int) -> Unit,
    ): List<ImportRow> {
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context.applicationContext)) throw unreachable()
        return matchAll(playlist.tracks, progress, ::matchOne)
    }

    /**
     * What [find] answers for each of [tracks], in their order. A song whose search got no answer is
     * looked up once more after the others. If the connection is lost then, or the server refused every
     * song, the import fails, because its songs would be listed as ones that the catalog does not have.
     */
    internal suspend fun matchAll(
        tracks: List<CsvTrack>,
        progress: (done: Int, found: Int) -> Unit,
        find: suspend (CsvTrack) -> ImportedSong?,
    ): List<ImportRow> = coroutineScope {
        val done = AtomicInteger()
        val found = AtomicInteger()
        val refused = AtomicInteger()
        val gate = Semaphore(PARALLEL_SEARCHES)
        suspend fun lookUp(track: CsvTrack): ImportRow {
            val match = gate.withPermit { find(track) }
            if (match != null) found.incrementAndGet()
            val finished = done.incrementAndGet()
            withContext(Dispatchers.Main) { progress(finished, found.get()) }
            return ImportRow(track, match)
        }
        tracks.map { track ->
            async(Dispatchers.IO) {
                runCatching { lookUp(track) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrNull()
            }
        }
            .awaitAll()
            .mapIndexed { index, row ->
                async(Dispatchers.IO) {
                    row ?: runCatching { lookUp(tracks[index]) }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        .getOrElse {
                            // A server that refuses one song must not keep the others from the listener.
                            if (it !is Spotify.SpotifyException || refused.incrementAndGet() == tracks.size) throw unreachable()
                            ImportRow(tracks[index], null)
                        }
                }
            }
            .awaitAll()
    }

    private fun unreachable() = ShownError(Lang.t("Couldn't reach Spotify. Check your connection."))

    private suspend fun matchOne(track: CsvTrack): ImportedSong? {
        if (track.spotifyId.isNotEmpty()) {
            if (track.title.isNotEmpty()) {
                return ImportedSong(
                    id = track.spotifyId,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    cover = track.cover,
                    durationMs = track.durationMs,
                    explicit = false,
                )
            }
            Spotify.track(track.spotifyId).getOrNull()?.let { return it.toImported() }
            return ImportedSong(track.spotifyId, "Spotify track", "", "", "", 0, false)
        }
        if (track.isrc.length == 12) {
            val hits = search("isrc:${track.isrc}", 5)
            val best = hits.maxByOrNull { ImportScoring.score(track, it.name, it.artists.map { a -> a.name }, it.durationMs) }
            if (best != null) {
                val score = ImportScoring.score(track, best.name, best.artists.map { it.name }, best.durationMs)
                // An ISRC names one recording, so a weaker title agreement is enough.
                if (track.title.isEmpty() || score >= ImportScoring.ACCEPT_WITH_ISRC) return best.toImported()
            }
        }
        if (track.title.isEmpty()) return null
        val queries = buildList {
            add(listOf(track.title, track.leadArtist).filter { it.isNotBlank() }.joinToString(" "))
            val core = ImportScoring.coreTitle(track.title)
            if (core.isNotBlank() && core != ImportScoring.normalise(track.title)) {
                add(listOf(core, track.leadArtist).filter { it.isNotBlank() }.joinToString(" "))
            }
        }.distinct()
        var best: SpotifyTrack? = null
        var bestScore = 0.0
        for (query in queries) {
            for (hit in search(query, 10)) {
                val score = ImportScoring.score(track, hit.name, hit.artists.map { it.name }, hit.durationMs)
                if (score > bestScore) {
                    best = hit
                    bestScore = score
                }
            }
            if (bestScore >= ImportScoring.CONFIDENT) break
        }
        return best?.takeIf { bestScore >= ImportScoring.ACCEPT }?.toImported()
    }

    /** The songs found for [query]. Throws when the connection or the server gives no answer. */
    private suspend fun search(query: String, limit: Int): List<SpotifyTrack> =
        Spotify.search(query, types = listOf("track"), limit = limit)
            .onFailure { Log.w(TAG, "search failed: ${it.message}") }
            .getOrElse { if (isRefusal(it)) null else throw it }?.tracks?.items.orEmpty()
            .filter { it.id.isNotBlank() && it.isPlayable != false }

    /** Whether the server refused this one query, which it would do again. */
    private fun isRefusal(failure: Throwable): Boolean =
        failure is Spotify.SpotifyException && (failure.graphQlError || failure.incomplete || failure.statusCode == 400)

    private fun SpotifyTrack.toImported() = ImportedSong(
        id = id,
        title = name,
        artist = artists.joinToString(", ") { it.name },
        album = album?.name.orEmpty(),
        cover = album?.images?.minByOrNull { abs((it.width ?: 300) - 300) }?.url.orEmpty(),
        durationMs = durationMs,
        explicit = explicit,
    )

    /** Builds playable queue entries for [songs], in order. */
    fun songsOf(songs: List<ImportedSong>): List<SongsModel> = songs.map { song ->
        SongsModel(
            id = "track:${song.id}".hashCode() and 0x7fffffff,
            title = song.title.take(128),
            album = song.album,
            singer = song.artist,
            coverUri = song.cover,
            url = com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(song.id, song.title, song.artist),
            spotifyTrackId = song.id,
            explicit = song.explicit,
            durationMs = song.durationMs,
        )
    }
}

/**
 * Scores how well a catalog track fits a row of an imported file, from 0 to about 1.1. Text is
 * compared after Unicode normalisation, so accented and non-Latin titles are matched as well.
 */
object ImportScoring {
    /** Lowest score at which a search result is used. */
    const val ACCEPT = 0.62

    /** Score at which the search stops trying other queries. */
    const val CONFIDENT = 0.9

    /** Lowest score for a result found by the row's ISRC. */
    const val ACCEPT_WITH_ISRC = 0.35

    private val versionWords = setOf(
        "live", "remix", "acoustic", "instrumental", "karaoke", "sped", "slowed", "reverb",
        "nightcore", "demo", "cover", "unplugged", "orchestral", "piano", "lofi", "8d", "extended",
    )
    private val brackets = Regex("[(\\[{][^)\\]}]*[)\\]}]")
    private val dash = Regex("\\s[-–—]\\s")
    private val featuring = Regex("\\s(?:feat\\.?|ft\\.?|featuring)\\s", RegexOption.IGNORE_CASE)
    private val noiseWords = setOf("remaster", "remastered", "version", "mono", "stereo", "edit", "radio", "single", "original", "mix", "the", "a")

    fun score(row: CsvTrack, title: String, artists: List<String>, durationMs: Int): Double {
        val titleScore = titleSimilarity(row.title, title)
        val sourceArtists = PlaylistCsv.splitArtists(row.artist)
        var total = if (sourceArtists.isEmpty()) {
            0.9 * titleScore
        } else {
            val artistScore = sourceArtists.maxOf { a -> artists.maxOfOrNull { similarity(normalise(a), normalise(it)) } ?: 0.0 }
            0.6 * titleScore + 0.3 * artistScore
        }
        if (row.durationMs > 0 && durationMs > 0) {
            val diff = abs(row.durationMs - durationMs)
            total += when {
                diff <= 3_000 -> 0.12
                diff <= 10_000 -> 0.05
                diff > 30_000 -> -0.2
                else -> 0.0
            }
        }
        return total
    }

    /** Title similarity in 0..1, lowered when one title names a version the other does not. */
    fun titleSimilarity(a: String, b: String): Double {
        val fullA = normalise(a)
        val fullB = normalise(b)
        if (fullA.isEmpty() || fullB.isEmpty()) return 0.0
        val coreA = coreTitle(a)
        val coreB = coreTitle(b)
        var sim = maxOf(similarity(fullA, fullB), similarity(coreA, coreB))
        val versionsA = fullA.split(' ').filter { it in versionWords }.toSet()
        val versionsB = fullB.split(' ').filter { it in versionWords }.toSet()
        if (versionsA != versionsB) sim -= 0.3
        return sim.coerceIn(0.0, 1.0)
    }

    /** The title without bracketed parts, " - suffix" parts and featured artists, normalised. */
    fun coreTitle(title: String): String {
        val noBrackets = title.replace(brackets, " ")
        val noSuffix = noBrackets.split(dash).first()
        val noFeat = noSuffix.split(featuring).first()
        return normalise(noFeat)
    }

    /** Lower case, accents removed, punctuation turned into spaces; letters of any script kept. */
    fun normalise(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        val sb = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            when {
                Character.getType(ch) == Character.NON_SPACING_MARK.toInt() -> Unit
                ch == '&' -> sb.append(" and ")
                Character.isLetterOrDigit(ch) -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        return sb.toString().split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    /**
     * Dice coefficient over word sets, ignoring words that do not tell versions apart. Text
     * without spaces (for example Japanese or Chinese titles) is compared by character pairs.
     */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val wordsA = a.split(' ').filter { it !in noiseWords }.toSet().ifEmpty { a.split(' ').toSet() }
        val wordsB = b.split(' ').filter { it !in noiseWords }.toSet().ifEmpty { b.split(' ').toSet() }
        if (wordsA == wordsB) return 1.0
        val words = 2.0 * wordsA.intersect(wordsB).size / (wordsA.size + wordsB.size)
        val pairsA = pairs(a.replace(" ", ""))
        val pairsB = pairs(b.replace(" ", ""))
        val chars = if (pairsA.isEmpty() || pairsB.isEmpty()) 0.0
        else 2.0 * pairsA.intersect(pairsB).size / (pairsA.size + pairsB.size)
        return maxOf(words, chars * 0.95)
    }

    private fun pairs(text: String): Set<String> =
        if (text.length < 2) setOf(text) else (0 until text.length - 1).mapTo(HashSet()) { text.substring(it, it + 2) }
}
