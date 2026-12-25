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

import com.metrolist.spotify.SpotifyLocalFile
import java.util.Locale

/** One song read from an imported playlist file. Empty strings and zero mean "not given". */
data class CsvTrack(
    /** 1-based line of the file the song came from, shown when it cannot be matched. */
    val line: Int,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Int = 0,
    val isrc: String = "",
    /** Spotify track id (22 base62 characters) when the file names one. */
    val spotifyId: String = "",
    /** Cover picture address when the file includes one. */
    val cover: String = "",
) {
    /** The first named artist, used for catalog searches. */
    val leadArtist: String
        get() = PlaylistCsv.splitArtists(artist).firstOrNull().orEmpty()
}

/** The songs read from a file, the name it suggests and how it was recognised. */
data class CsvPlaylist(
    /** Playlist name from a "Playlist name" column, empty when the file has none. */
    val name: String,
    val tracks: List<CsvTrack>,
    /** Short description of the recognised layout, for example "Exportify". */
    val format: String,
    /** Rows that held neither a title nor a Spotify link. */
    val skipped: Int,
)

/**
 * Reads playlist exports saved as CSV (comma, semicolon or tab separated).
 *
 * Recognised layouts:
 * - Exportify: "Track URI", "Track Name", "Artist Name(s)", "Album Name", "Duration (ms)", "ISRC".
 * - TuneMyMusic and Soundiiz: "Track name", "Artist name", "Album", "ISRC", "Spotify - id",
 *   "Playlist name" and similar headings.
 * - Any file with a header row naming a title or a Spotify link column, in any order.
 * - Files without a header: "title,artist[,album]" per line, or one Spotify link per line.
 *
 * Headers are matched without regard to case, spacing or punctuation. Quoted fields may contain
 * separators, doubled quotes and line breaks. A byte order mark at the start is ignored.
 */
object PlaylistCsv {
    private enum class Field { TITLE, ARTIST, ALBUM, DURATION, ISRC, SPOTIFY, COVER, PLAYLIST }

    // Normalised header text (lower case letters and digits only) for each field. The first
    // matching column wins, so the more specific names come first.
    private val aliases: Map<Field, List<String>> = mapOf(
        Field.TITLE to listOf("trackname", "tracktitle", "songname", "songtitle", "title", "track", "song", "name"),
        Field.ARTIST to listOf("artistnames", "artistname", "artists", "artist", "trackartist", "albumartistnames", "albumartistname", "performer", "creator"),
        Field.ALBUM to listOf("albumname", "albumtitle", "album", "release"),
        Field.DURATION to listOf("durationms", "durationmilliseconds", "trackdurationms", "duration", "length", "time"),
        Field.ISRC to listOf("isrc", "isrccode", "trackisrc"),
        Field.SPOTIFY to listOf("trackuri", "spotifyuri", "spotifytrackuri", "spotifyid", "spotifytrackid", "spotify", "trackid", "spotifyurl", "spotifylink", "uri", "trackurl", "url", "link"),
        Field.COVER to listOf("albumimageurl", "imageurl", "albumart", "artwork", "coverurl", "cover"),
        Field.PLAYLIST to listOf("playlistname", "playlist", "playlisttitle"),
    )

    private val base62Id = Regex("^[0-9A-Za-z]{22}$")
    private val trackLink = Regex("(?:spotify:track:|open\\.spotify\\.com/(?:[a-z-]+/)?track/)([0-9A-Za-z]{22})")
    private val clock = Regex("^(\\d{1,2}):(\\d{1,2})(?::(\\d{1,2}))?(?:\\.\\d+)?$")

    /** Parses [text], the whole file. */
    fun parse(text: String): CsvPlaylist {
        val clean = text.removePrefix("\uFEFF")
        val delimiter = detectDelimiter(clean)
        val rows = readRows(clean, delimiter)
        if (rows.isEmpty()) return CsvPlaylist("", emptyList(), "CSV", 0)

        val header = rows.first()
        val columns = mapHeader(header.cells)
        // A first row that already holds a track link is data, not a header.
        val firstHasLink = header.cells.any { spotifyTrackId(it).isNotEmpty() }
        val hasHeader = !firstHasLink && (columns.containsKey(Field.TITLE) || columns.containsKey(Field.SPOTIFY))
        val body = if (hasHeader) rows.drop(1) else rows
        val layout = if (hasHeader) columns else guessColumns(body)

        var playlistName = ""
        var skipped = 0
        val tracks = ArrayList<CsvTrack>(body.size)
        for (row in body) {
            if (row.cells.all { it.isBlank() }) continue
            fun cell(field: Field): String = layout[field]?.let { row.cells.getOrNull(it) }?.trim().orEmpty()

            if (playlistName.isEmpty()) playlistName = cell(Field.PLAYLIST)
            val link = cell(Field.SPOTIFY)
            var title = cell(Field.TITLE)
            var artist = cell(Field.ARTIST)
            var album = cell(Field.ALBUM)
            var durationMs = parseDuration(cell(Field.DURATION), layout.durationInMs(header.cells, hasHeader))
            // Exportify writes songs from local files as spotify:local:artist:album:title:seconds.
            SpotifyLocalFile.of(link)?.let { file ->
                if (artist.isEmpty()) artist = file.artist
                if (album.isEmpty()) album = file.album
                if (title.isEmpty()) title = file.title
                if (durationMs == 0) durationMs = file.durationMs
            }
            val spotifyId = spotifyTrackId(link)
            if (title.isEmpty() && spotifyId.isEmpty()) {
                skipped++
                continue
            }
            tracks += CsvTrack(
                line = row.line,
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                isrc = cell(Field.ISRC).uppercase(Locale.ROOT).filter { it.isLetterOrDigit() },
                spotifyId = spotifyId,
                cover = cell(Field.COVER).takeIf { it.startsWith("http") }.orEmpty(),
            )
        }
        return CsvPlaylist(playlistName, tracks, formatName(header.cells, hasHeader, layout), skipped)
    }

    /** The Spotify track id in [value] (a URI, an open.spotify.com link or a bare id), or "". */
    fun spotifyTrackId(value: String): String {
        val text = value.trim()
        if (text.isEmpty()) return ""
        trackLink.find(text)?.let { return it.groupValues[1] }
        return if (base62Id.matches(text)) text else ""
    }

    /** Splits an artist cell such as "A, B & C feat. D" into names, in order. */
    fun splitArtists(value: String): List<String> =
        value.split(Regex("\\s*(?:,|;|\\s&\\s|\\sx\\s|\\s(?:feat\\.?|ft\\.?|featuring|with)\\s)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /**
     * Converts a duration cell to milliseconds. Accepts "m:ss", "h:mm:ss", milliseconds and
     * seconds; a plain number is read as milliseconds when [millis] is true (the header says so)
     * or when it is too large to be seconds.
     */
    fun parseDuration(value: String, millis: Boolean): Int {
        val text = value.trim()
        if (text.isEmpty()) return 0
        clock.matchEntire(text)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            val c = m.groupValues[3].toIntOrNull()
            val seconds = if (c == null) a * 60 + b else a * 3600 + b * 60 + c
            return seconds * 1000
        }
        val number = text.replace(',', '.').toDoubleOrNull() ?: return 0
        if (number <= 0) return 0
        return when {
            millis || number >= 10_000 -> number.toInt()
            else -> (number * 1000).toInt()
        }
    }

    // ── Reading ────────────────────────────────────────────────────────

    private class Row(val line: Int, val cells: List<String>)

    /** Picks the separator used most often outside quotes on the first non-empty line. */
    private fun detectDelimiter(text: String): Char {
        val counts = mutableMapOf(',' to 0, ';' to 0, '\t' to 0)
        var quoted = false
        var seen = false
        for (ch in text) {
            when {
                ch == '"' -> quoted = !quoted
                !quoted && (ch == '\n' || ch == '\r') -> if (seen) break
                !quoted && ch in counts -> {
                    counts[ch] = counts.getValue(ch) + 1
                    seen = true
                }
                !ch.isWhitespace() -> seen = true
            }
        }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
    }

    /** Splits [text] into rows of cells following RFC 4180 quoting. */
    private fun readRows(text: String, delimiter: Char): List<Row> {
        val rows = ArrayList<Row>()
        val cells = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var line = 1
        var rowLine = 1
        var i = 0
        fun endCell() {
            cells += cell.toString()
            cell.setLength(0)
        }
        fun endRow() {
            endCell()
            if (cells.any { it.isNotBlank() }) rows += Row(rowLine, cells.toList())
            cells.clear()
            rowLine = line
        }
        while (i < text.length) {
            val ch = text[i]
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else {
                        quoted = false
                    }
                } else {
                    if (ch == '\n') line++
                    cell.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> if (cell.isBlank()) {
                        cell.setLength(0)
                        quoted = true
                    } else {
                        cell.append(ch)
                    }
                    delimiter -> endCell()
                    '\r' -> {
                        line++
                        if (i + 1 < text.length && text[i + 1] == '\n') i++
                        endRow()
                    }
                    '\n' -> {
                        line++
                        endRow()
                    }
                    else -> cell.append(ch)
                }
            }
            i++
        }
        if (cell.isNotEmpty() || cells.isNotEmpty()) endRow()
        return rows
    }

    // ── Columns ────────────────────────────────────────────────────────

    private fun normalise(header: String): String =
        header.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }

    /** Maps each known field to the first header cell that names it. */
    private fun mapHeader(cells: List<String>): Map<Field, Int> {
        val names = cells.map { normalise(it) }
        val taken = HashSet<Int>()
        val out = LinkedHashMap<Field, Int>()
        // Fields with unambiguous names are placed first, so "name" is left for the title.
        val order = listOf(Field.SPOTIFY, Field.ISRC, Field.PLAYLIST, Field.ARTIST, Field.ALBUM, Field.DURATION, Field.COVER, Field.TITLE)
        for (field in order) {
            for (alias in aliases.getValue(field)) {
                val index = names.indexOfFirst { it == alias }
                if (index >= 0 && index !in taken) {
                    out[field] = index
                    taken += index
                    break
                }
            }
        }
        // "Spotify - id" (Soundiiz, TuneMyMusic) and similar headings that only start with a name.
        if (Field.SPOTIFY !in out) {
            val index = names.indices.firstOrNull { names[it].startsWith("spotify") && it !in taken }
            if (index != null) {
                out[Field.SPOTIFY] = index
                taken += index
            }
        }
        return out
    }

    /** Column layout for a file without a header row. */
    private fun guessColumns(rows: List<Row>): Map<Field, Int> {
        val first = rows.firstOrNull()?.cells.orEmpty()
        val linkColumn = first.indexOfFirst { spotifyTrackId(it).isNotEmpty() }
        if (linkColumn >= 0) {
            val out = mutableMapOf(Field.SPOTIFY to linkColumn)
            val others = first.indices.filter { it != linkColumn }
            others.getOrNull(0)?.let { out[Field.TITLE] = it }
            others.getOrNull(1)?.let { out[Field.ARTIST] = it }
            return out
        }
        val out = mutableMapOf(Field.TITLE to 0)
        if (first.size > 1) out[Field.ARTIST] = 1
        if (first.size > 2) out[Field.ALBUM] = 2
        return out
    }

    private fun Map<Field, Int>.durationInMs(header: List<String>, hasHeader: Boolean): Boolean {
        if (!hasHeader) return false
        val index = this[Field.DURATION] ?: return false
        val name = normalise(header.getOrNull(index).orEmpty())
        return name.endsWith("ms") || name.contains("millisecond")
    }

    private fun formatName(header: List<String>, hasHeader: Boolean, layout: Map<Field, Int>): String {
        if (!hasHeader) return if (layout.containsKey(Field.SPOTIFY)) "Spotify links" else "Plain list"
        val names = header.map { normalise(it) }.toSet()
        return when {
            "trackuri" in names && "artistnames" in names -> "Exportify"
            names.any { it.startsWith("spotify") && it.endsWith("id") } -> "TuneMyMusic or Soundiiz"
            "playlistname" in names -> "TuneMyMusic or Soundiiz"
            else -> "CSV"
        }
    }
}
