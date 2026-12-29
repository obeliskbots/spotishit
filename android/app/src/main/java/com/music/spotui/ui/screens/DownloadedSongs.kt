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
package com.music.spotui.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.sourceLine
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.theme.ZiroTextPrimary
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The saved songs with the size and last change time of each file, and their total size. */
internal class SavedLibrary(
    val entries: List<Pair<SongsModel, String>>,
    val sizes: Map<String, Long>,
    val modified: Map<String, Long>,
) {
    val bytes: Long = sizes.values.sum()
}

/**
 * The last lists the Downloaded page read, kept for the life of the process. The page starts from
 * them when it opens again, for example on returning from Now Playing, and reads the files again
 * in the background. Starting with the songs already listed lets the list return to its saved
 * scroll position: a list that is first laid out with no songs moves its position to the top.
 */
private object DownloadedMemory {
    @Volatile var library: SavedLibrary? = null
    @Volatile var covers: Map<String, String> = emptyMap()
    @Volatile var sources: Map<String, DownloadSources.Source> = emptyMap()
    @Volatile var formats: Map<String, String> = emptyMap()
}

/** The quality rank a true lossless file starts at; higher ranks mean more bits or a higher rate. */
internal const val TRUE_LOSSLESS = 1_000_000

/** The bits and the sample rate of CD audio. */
private const val CD_BITS = 16
private const val CD_RATE_HZ = 44_100

/** The songs being saved now, and how often the saved ones have to be read again. */
internal class DownloadsNow {
    /** Each song with its progress in percent. */
    var running by mutableStateOf(SongPlayer.downloadingSnapshot())
        private set

    /** Counts the changes after which the files are read again. */
    var reload by mutableIntStateOf(0)
        private set

    fun readAgain() {
        reload++
    }

    /** Looks at the running downloads for as long as the page is there. */
    suspend fun follow() {
        while (true) {
            val snap = SongPlayer.downloadingSnapshot()
            // A download leaving the list means it finished, so the saved list is read again.
            if (snap.map { it.first }.toSet() != running.map { it.first }.toSet()) reload++
            running = snap
            // Progress moves every 400 ms while something downloads; otherwise a new download only
            // needs to appear, so the list is looked at less often.
            visibleDelay(if (snap.isEmpty()) 1_500 else 400)
        }
    }
}

/** What the Downloaded page lists: one entry per saved file, with what the orders, the filter and the rows need. */
internal class DownloadedSongs(
    /** Null until the files were read for the first time. */
    val library: SavedLibrary?,
    private val files: Map<String, Pair<SongsModel, String>>,
    val entries: List<LocalEntry>,
) {
    /** The files of [chosen] entries. */
    fun targets(chosen: List<LocalEntry>): List<DownloadDeletion.Target> =
        chosen.mapNotNull { entry -> files[entry.key]?.let { (song, path) -> DownloadDeletion.Target(song, path) } }
}

/** Reads the saved songs, and again when [reload] or the recognised files changed. */
@Composable
internal fun rememberDownloadedSongs(reload: Int): DownloadedSongs {
    val context = LocalContext.current
    // Saved songs with each file's size and change time, read off the main thread and again when
    // the recognised files change, a download finishes or songs are removed. The previous list
    // stays on screen meanwhile.
    val recognitionRev = recognitionRevision().collectAsState().value
    val library by produceState(DownloadedMemory.library, recognitionRev, reload) {
        value = withContext(Dispatchers.IO) { readSavedLibrary(context) }.also { DownloadedMemory.library = it }
    }
    val downloads = library?.entries.orEmpty()
    val localCovers by produceState(DownloadedMemory.covers, downloads) {
        val entries = downloads
        value = withContext(Dispatchers.IO) {
            val history by lazy { getListeningHistory(context) }
            buildMap {
                for ((song, path) in entries) {
                    ensureActive()
                    if (song.coverUri.isBlank()) {
                        ArtworkBackfill.localDownloadCover(context, song, path) { history }?.let { put(path, it) }
                    }
                }
            }
        }.also { DownloadedMemory.covers = it }
    }
    // Which source saved each file, read again when a record or a file check arrives.
    val sourcesRevision = DownloadSources.revision.intValue
    val sources by produceState(DownloadedMemory.sources, sourcesRevision) {
        value = withContext(Dispatchers.IO) { DownloadSources.all(context) }.also { DownloadedMemory.sources = it }
    }
    // The format of each file without a source record. Telling AAC from ALAC reads the start of
    // the file, so it is done here off the main thread instead of while a row is composed.
    val formats by produceState(DownloadedMemory.formats, downloads, sources) {
        val entries = downloads
        val known = sources
        value = withContext(Dispatchers.IO) {
            buildMap {
                for ((song, path) in entries) {
                    ensureActive()
                    if (known[song.url] == null) DownloadSources.formatOfFile(context, path)?.let { put(path, it.first) }
                }
            }
        }.also { DownloadedMemory.formats = it }
    }

    // The keys stay unique even if the same file appears twice: a repeated key makes the list fail
    // as soon as both rows are composed at once.
    val nameColor = ZiroTextPrimary
    val files = remember(library) {
        val lib = library
        if (lib == null) emptyMap() else uniqueKeys(lib.entries.map { it.second }).zip(lib.entries).toMap()
    }
    val entries = remember(files, sources, formats, localCovers, nameColor) {
        val lib = library ?: return@remember emptyList()
        files.map { (key, file) ->
            val (song, path) = file
            val source = sources[song.url]
            val cover = localCovers[path]
            LocalEntry(
                song = if (song.coverUri.isBlank() && cover != null) song.copy(coverUri = cover) else song,
                key = key,
                extension = source?.name,
                quality = downloadQuality(source, formats[path]),
                sizeBytes = lib.sizes[path] ?: 0L,
                addedAt = source?.savedAt?.takeIf { it > 0L } ?: lib.modified[path] ?: 0L,
                detail = source?.let { sourceLine(it, nameColor) } ?: formats[path]?.let { AnnotatedString(it) },
            )
        }
    }
    return remember(library, files, entries) { DownloadedSongs(library, files, entries) }
}

private fun readSavedLibrary(context: Context): SavedLibrary {
    val entries = getDownloadedEntries(context)
    val sizes = HashMap<String, Long>(entries.size * 2)
    val modified = HashMap<String, Long>(entries.size * 2)
    for ((_, path) in entries) {
        val file = File(path)
        val inFolder = if (DownloadFolder.isDocument(path)) DownloadFolder.find(context, path) else null
        if (inFolder != null) {
            sizes[path] = inFolder.bytes
            modified[path] = inFolder.modified
        } else if (file.isFile) {
            sizes[path] = file.length()
            modified[path] = file.lastModified()
        }
    }
    return SavedLibrary(entries, sizes, modified)
}

/**
 * How good a saved file is, for the Quality order: a lossless file ranks above a lossless container made
 * from lossy audio, which ranks above any lossy file; within each, more bits, a higher sample rate or a
 * higher bit rate rank higher. CD audio in a larger format counts as CD audio, and a file without a source
 * record is ranked by its format alone.
 */
private fun downloadQuality(source: DownloadSources.Source?, format: String?): Int = when {
    source == null -> if (format != null && LOSSLESS_FORMAT.containsMatchIn(format)) TRUE_LOSSLESS / 2 else 0
    // The higher numbers of such a file add nothing to what it holds.
    source.trueLossless && source.checkWarning -> TRUE_LOSSLESS + CD_BITS * 10_000 + CD_RATE_HZ / 100
    source.trueLossless -> TRUE_LOSSLESS + source.bitDepth * 10_000 + source.sampleRateHz / 100
    source.lossless -> TRUE_LOSSLESS / 2 + source.bitDepth * 10_000 + source.sampleRateHz / 100
    else -> source.kbps
}

/** Format names of lossless files, for files without a source record. */
private val LOSSLESS_FORMAT = Regex("(?i)flac|alac|wav|aiff")

/**
 * Returns [keys] with every repeat made unique by a suffix, so a list keyed by them never holds
 * the same key twice. The first occurrence keeps its key.
 */
internal fun uniqueKeys(keys: List<String>): List<String> {
    val seen = HashMap<String, Int>(keys.size * 2)
    return keys.map { key ->
        val count = seen[key] ?: 0
        seen[key] = count + 1
        if (count == 0) key else "$key#$count"
    }
}
