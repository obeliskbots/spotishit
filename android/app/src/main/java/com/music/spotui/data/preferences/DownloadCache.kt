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

package com.music.spotui.data.preferences

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.update
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SPOTIFY_TRACK_PREFIX
import com.music.spotui.lossless.LosslessCheck
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.MusicFolder
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.stream.PlaybackOfflineLibrary
import com.music.spotui.stream.PublicFiles
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/*
 * Saved-download bookkeeping. Files are written by the download engines into the app's
 * private `downloads` directory and recorded in a DownloadIndex, which is the single list
 * the Downloads screen, playback and export use. The index replaces the earlier
 * `Downloads` preferences map; that map is migrated and cleared the first time the index
 * is opened.
 *
 * A second, separate store (`SpotifyCache`) remembers the media cache files written by
 * the protected playback path so they can be replayed without a new request.
 */

/** A cached media file of the protected playback path together with the track it belongs to. */
data class SpotifyCacheMeta(
    val song: SongsModel,
    val filePath: String,
    val cacheBytes: Long = 0L,
)

private const val TAG = "DownloadCache"
private const val DOWNLOADS_DIR = "downloads"
private const val LEGACY_PREF = "Downloads"
private const val SPOTIFY_CACHE_PREF = "SpotifyCache"

/** What the address of a song's page begins with, under which recognised files are listed. */
private const val TRACK_PAGE = "https://open.spotify.com/track/"
private val directCacheDurations = android.util.LruCache<Triple<String, Long, Long>, Long>(128)

private val cacheLock = Any()

@Volatile
private var cachedIndex: DownloadIndex? = null

private fun downloadsDir(context: Context): File = File(context.filesDir, DOWNLOADS_DIR).apply { mkdirs() }

/**
 * The process-wide index for the downloads directory. The first call loads the index,
 * migrates entries from the legacy preferences and removes leftover temporary files.
 */
private fun index(context: Context): DownloadIndex {
    MusicFolder.init(context)
    cachedIndex?.let { return it }
    synchronized(cacheLock) {
        cachedIndex?.let { return it }
        val created = DownloadIndex(downloadsDir(context), listOf(EpisodeDownloads.folder(context)))
        migrateLegacyDownloads(context, created)
        created.sweep()
        cachedIndex = created
        return created
    }
}

/**
 * Whether [song] is a podcast episode. Its download is known by its address alone: an episode is
 * never matched with a song's file by title and artist, nor a song with an episode's file.
 */
private fun isEpisode(song: SongsModel?): Boolean = EpisodeDownloads.isEpisode(song?.url)

/** Records a completed download and notifies artwork and lyric caches of the new file. */
fun addDownload(context: Context, song: SongsModel, filePath: String) {
    PlaybackArtwork.downloaded(context, song, filePath)
    if (!isEpisode(song)) SpicyData.prefetch(context, song)
    if (filePath.isBlank()) return
    val inFolder = DownloadFolder.isDocument(filePath)
    val file = File(filePath)
    if (!inFolder && !file.isFile) return
    val index = index(context)
    val path = if (inFolder) filePath else file.absolutePath
    LosslessCheck.fileReplaced(context, path)
    val previous = index.get(song.id.toString())?.path
    index.add(
        song.id.toString(),
        DownloadEntry(
            song = toIndexed(song),
            path = path,
            bytes = if (inFolder) DownloadFolder.find(context, filePath)?.bytes ?: return else file.length(),
            addedAt = System.currentTimeMillis(),
        ),
    )
    // The song's earlier file in a chosen folder gives way to this one.
    if (previous != null && previous != path && DownloadFolder.isDocument(previous)) DownloadFolder.remove(context, previous)
    index.lastSaveError?.let { Log.w(TAG, "download index save failed for ${song.id}: $it") }
    bumpRecognitionRevision()
}

/** Why the download index could not be written last time, or null when it was saved. */
fun downloadSaveError(context: Context): String? = index(context).lastSaveError

/** Deletes the file behind a download and drops it from the index. */
fun removeDownload(context: Context, songId: String) {
    val index = index(context)
    index.get(songId)?.let { entry ->
        if (DownloadFolder.isDocument(entry.path)) DownloadFolder.remove(context, entry.path)
        else runCatching { File(entry.path).delete() }
    }
    index.remove(songId)
    com.music.spotui.stream.DownloadRecognition.scheduleRefresh(context)
}

private val recognitionRevisionFlow = kotlinx.coroutines.flow.MutableStateFlow(0)

/** Observable revision bumped whenever recognized downloads on disk change. */
fun recognitionRevision(): kotlinx.coroutines.flow.StateFlow<Int> = recognitionRevisionFlow

/** Signals Compose observers that recognized downloads should be re-evaluated. */
fun bumpRecognitionRevision() {
    recognitionRevisionFlow.update { it + 1 }
}

/**
 * Whether the offline library or any recognized Spotishit music folder holds [song]. A local file
 * of a playlist counts as saved when the phone has a copy of it.
 */
fun isDownloaded(context: Context, song: SongsModel?): Boolean {
    if (song == null) return false
    if (PlaylistFiles.address(context, song.url) != null) return true
    if (PlaybackOfflineLibrary.downloaded(context, song.id.toString(), true)) return true
    if (isEpisode(song)) return false
    val allowSync = android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
    return com.music.spotui.stream.DownloadRecognition.findMatchWithIsrc(context, song, null, allowSync) != null
}

/** Whether the offline library or any recognized Spotishit music folder holds [songId]. */
fun isDownloaded(context: Context, songId: String): Boolean =
    PlaybackOfflineLibrary.downloaded(context, songId, true) ||
        com.music.spotui.stream.DownloadRecognition.findMatchForId(context, songId) != null

/** Returns the saved tracks using one disk snapshot for the whole list. Call off the UI thread. */
fun downloadedTrackIds(context: Context, songs: List<SongsModel>): Set<Int> {
    if (songs.isEmpty()) return emptySet()
    val index = index(context)
    val candidates = com.music.spotui.stream.DownloadRecognition.lookupIndex(context, true)
    val saved = index.all().filter { DownloadFolder.present(context, it.path) }
    val ownFiles = PlaylistFiles.onPhone(context, songs)
    if (saved.isEmpty() && candidates.isEmpty) return ownFiles
    val ids = saved.mapTo(HashSet()) { it.song.id }
    val urls = saved.mapTo(HashSet()) { it.song.url }
    val providerIds = saved.mapNotNullTo(HashSet()) { it.song.spotifyTrackId.takeIf(String::isNotBlank) }
    return buildSet {
        addAll(ownFiles)
        for (song in songs) {
            if (song.id in ids || song.spotifyTrackId in providerIds ||
                (song.url.isNotBlank() && song.url in urls) ||
                !isEpisode(song) && com.music.spotui.stream.DownloadRecognition.matches(context, song, candidates)
            ) {
                add(song.id)
            }
        }
    }
}

/** Raw entries persisted inside index.json without merging filesystem scan results. */
fun getIndexedDownloadEntries(context: Context): List<Pair<SongsModel, String>> =
    index(context).all().map { toSongModel(it) to it.path }

/** The song and file the download list holds under the app's [id], or null. */
fun indexedDownload(context: Context, id: String): Pair<SongsModel, String>? =
    index(context).get(id)?.let { toSongModel(it) to it.path }

/** Every downloadable track with the file that holds it, including recognized legacy/external files. */
fun getDownloadedEntries(context: Context): List<Pair<SongsModel, String>> {
    val indexed = getIndexedDownloadEntries(context)
    val seenPaths = HashSet<String>(indexed.size * 2 + 16)
    val merged = ArrayList<Pair<SongsModel, String>>(indexed.size + 16)
    for (pair in indexed) {
        if (DownloadFolder.isDocument(pair.second)) {
            // Not listed while the card is out.
            if (DownloadFolder.present(context, pair.second) && seenPaths.add(pair.second)) merged.add(pair)
            continue
        }
        val f = File(pair.second)
        val canonical = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        // Two index records can name the same file (for example after Download again kept the
        // earlier file); the file is listed once, under the first record, so lists keyed by path
        // never hold the same key twice.
        if (!seenPaths.add(canonical)) continue
        merged.add(pair)
    }
    val recognized = com.music.spotui.stream.DownloadRecognition.allRecognized(context)
    for (candidate in recognized) {
        val canonical = if (DownloadFolder.isDocument(candidate.path)) candidate.path
        else runCatching { File(candidate.path).canonicalPath }.getOrDefault(candidate.path)
        if (!seenPaths.add(canonical)) continue
        val fallbackId = ("rec:" + canonical).hashCode().let { if (it == 0) 1 else if (it < 0) -it else it }
        val syntheticUrl = if (candidate.spotifyTrackId.isNotBlank()) {
            "$TRACK_PAGE${candidate.spotifyTrackId}"
        } else {
            "file://$canonical"
        }
        val model = SongsModel(
            id = fallbackId,
            title = candidate.title.ifBlank { candidate.fileName.substringBeforeLast('.') },
            album = candidate.album,
            singer = candidate.artist,
            coverUri = "",
            url = syntheticUrl,
            spotifyTrackId = candidate.spotifyTrackId,
            explicit = false,
            durationMs = candidate.durationMs.toInt(),
            addedAt = candidate.timestampMs,
            spotifyPlayable = true,
        )
        merged.add(model to candidate.path)
    }
    return merged
}

/** Every downloaded track, in index + recognized order. */
fun getDownloadedSongs(context: Context): List<SongsModel> =
    getDownloadedEntries(context).map { it.first }

/** The stored file that answers [query] by its source url or recognized identity, when present. */
fun downloadedPathForQuery(context: Context, query: String): String? {
    if (query.isBlank()) return null
    val entry = getIndexedDownloadEntries(context).firstOrNull { (song, path) ->
        song.url == query &&
            DownloadFolder.present(context, path)
    }
    if (entry != null) return entry.second
    if (EpisodeDownloads.isEpisode(query)) return null
    return com.music.spotui.stream.DownloadRecognition.findMatchForQuery(context, query)?.candidate?.path
}

/** Whether the saved song at [path] can be played now; a song on a card is looked for on the card itself. */
private fun opens(context: Context, path: String): Boolean =
    if (DownloadFolder.isDocument(path)) DownloadFolder.opens(context, path) else File(path).let { it.isFile && it.length() > 0 }

/** Whether [query] names a song of the catalog, by its ID or by the address of its page. */
internal fun isCatalogSong(query: String): Boolean =
    query.startsWith(SPOTIFY_TRACK_PREFIX) || query.startsWith(TRACK_PAGE)

/**
 * Whether [savedPlaybackPath] answers for [query] from memory, because it names a song of the catalog
 * and the saved files have been read. It may then be called on the main thread.
 */
fun savedFilesLoaded(context: Context, query: String): Boolean =
    isCatalogSong(query) && cachedIndex != null && com.music.spotui.stream.DownloadRecognition.isLoaded(context) &&
        // Files in a folder of the listener's choice are looked for in that folder.
        DownloadFolder.chosen(context) == null

/** Finds the saved file of a song. Reads storage unless [savedFilesLoaded]: call it off the main thread then. */
fun savedPlaybackPath(context: Context, song: SongsModel?, query: String): String? {
    // A file of the phone's music library plays from its own address.
    if (query.startsWith("content://")) return query
    indexedDownloadPath(context, song, query)?.let { return it }
    if (EpisodeDownloads.isEpisode(query)) return null
    return com.music.spotui.stream.DownloadRecognition.playbackPath(context, song, query)
        ?: PlaylistFiles.address(context, query)
}

/** The file the download index holds for a song, leaving out files only recognised as that song. */
fun indexedDownloadPath(context: Context, song: SongsModel?, query: String): String? {
    val index = index(context)
    val exact = song?.let { index.get(it.id.toString()) }
    if (exact != null && opens(context, exact.path)) return exact.path
    index.all().firstOrNull { entry ->
        (entry.song.url == query || (!song?.spotifyTrackId.isNullOrBlank() &&
            entry.song.spotifyTrackId == song?.spotifyTrackId)) &&
            opens(context, entry.path)
    }?.let { return it.path }
    return null
}

/** The addresses of the podcast episodes saved on the phone. Reads the disk; call off the main thread. */
fun downloadedEpisodes(context: Context): Set<String> =
    index(context).all().filter { EpisodeDownloads.isEpisode(it.song.url) && File(it.path).isFile }.mapTo(HashSet()) { it.song.url }

/** Moves a finished download into place through the media folder helper. */
fun commitDownload(context: Context, song: SongsModel, tmpFile: File, outFile: File): File? =
    MusicFolder.commit(context, song, tmpFile, outFile)

/**
 * Moves a finished download into place: syncs the temporary file, replaces the target,
 * syncs the directory and records the track in the index. Returns null when the temporary
 * file is missing or empty, or when the move failed.
 */
fun commitDownloadPrivate(context: Context, song: SongsModel, tmpFile: File, outFile: File): File? {
    if (!tmpFile.isFile || tmpFile.length() <= 0L) return null
    val result = runCatching {
        RandomAccessFile(tmpFile, "rw").use { it.fd.sync() }
        // The rename replaces an earlier copy in one step, so that copy stays usable until then.
        if (outFile.absolutePath != tmpFile.absolutePath && !tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            runCatching { tmpFile.delete() }
        }
        runCatching { RandomAccessFile(outFile.parentFile, "r").use { it.fd.sync() } }
        addDownload(context, song, outFile.absolutePath)
        outFile
    }
    return result.getOrNull()
}

/** Copies one downloaded file into the shared Music/spotui collection. */
fun exportDownload(context: Context, song: SongsModel): Boolean {
    val path = getDownloadedEntries(context).firstOrNull { it.first.id == song.id }?.second
        ?.takeIf { DownloadFolder.present(context, it) }
        ?: return false
    return exportFile(context, song, path)
}

/** Writes a copy of [path] to MediaStore under Music/spotui with a readable file name. */
private fun exportFile(context: Context, song: SongsModel, path: String): Boolean = runCatching {
    val source = DownloadFolder.asFile(context, path) ?: return false
    val extension = source.extension.ifBlank { "flac" }
    val mimeType = when (extension.lowercase(Locale.ROOT)) {
        "flac" -> "audio/flac"
        "wav", "wave" -> "audio/wav"
        "m4a", "mp4" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "ogg", "opus" -> "audio/ogg"
        "aac" -> "audio/aac"
        else -> "audio/*"
    }
    val displayName = "${sanitizeFileName("${song.singer} - ${song.title}")}.$extension"
    if (PublicFiles.direct) {
        if (!PublicFiles.allowed(context, ask = true)) return false
        PublicFiles.create(context, "${Environment.DIRECTORY_MUSIC}/spotui", displayName) { out ->
            source.inputStream().use { it.copyTo(out) }
        }
        return true
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/spotui")
    }
    val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        ?: return false
    val copied = runCatching {
        context.contentResolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
    }
    // A copy that was cut off, for example by a full phone, does not stay in the music library.
    if (copied.isFailure) context.contentResolver.delete(uri, null, null)
    copied.isSuccess
}.getOrDefault(false)

/** Replaces characters that are not allowed in a file name and trims the result to 120 characters. */
private fun sanitizeFileName(name: String): String =
    name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().take(120).ifBlank { "track" }

// ---------------------------------------------------------------------------------------
// Cached media of the protected playback path
// ---------------------------------------------------------------------------------------

/** Allows for encoder padding and rounding when comparing a complete copy with the track. */
fun isCompleteDirectCacheDuration(expectedMs: Long, actualMs: Long): Boolean =
    isCompleteDirectCacheDuration(expectedMs, actualMs, PCM_COPY_TOLERANCE_MS)

private fun isCompleteDirectCacheDuration(expectedMs: Long, actualMs: Long, toleranceMs: Long): Boolean =
    expectedMs > 0L && actualMs > 0L && kotlin.math.abs(expectedMs - actualMs) <= toleranceMs

/** Largest difference between a captured PCM copy and the catalog length of its track. */
private const val PCM_COPY_TOLERANCE_MS = 150L

/**
 * Largest difference for a compressed (AAC in MP4) copy. The encoder adds its start-up delay and
 * pads the last frame, which lengthens the file by up to about 100 ms at 44.1 kHz on top of the
 * PCM capture it was made from. Partial copies differ by seconds and are still rejected.
 */
private const val COMPRESSED_COPY_TOLERANCE_MS = 400L

/**
 * Whether [file] is a complete playback copy of [song], judged by its decoded length. Used by the
 * compressor to confirm a compressed copy before it replaces the PCM capture it was made from.
 */
fun isCompleteDirectCacheCopy(file: File, song: SongsModel): Boolean =
    isCompleteDirectCacheFile(file, song, 1L)

private fun isCompleteDirectCacheFile(file: File, song: SongsModel, minBytes: Long): Boolean {
    val size = file.length()
    if (!file.isFile || size < minBytes || song.durationMs <= 0) return false
    val key = Triple(file.absolutePath, size, file.lastModified())
    val tolerance = if (file.extension == "m4a") COMPRESSED_COPY_TOLERANCE_MS else PCM_COPY_TOLERANCE_MS
    val duration = directCacheDurations.get(key) ?: run {
        val measured = runCatching {
            if (file.extension == "wav") {
                RandomAccessFile(file, "r").use { wav ->
                    wav.seek(4)
                    val riffBytes = Integer.toUnsignedLong(Integer.reverseBytes(wav.readInt()))
                    if (riffBytes + 8L != size) return@runCatching 0L
                }
            }
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.absolutePath)
                reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                reader.release()
            }
        }.getOrDefault(0L)
        directCacheDurations.put(key, measured)
        // Logged once per file version (the result is cached above), so a copy that exists on
        // disk but is not used can be told apart from one that was never written.
        if (!isCompleteDirectCacheDuration(song.durationMs.toLong(), measured, tolerance)) {
            Log.i(
                TAG,
                "Direct playback copy ${file.name} not used: length ${measured} ms, " +
                    "track ${song.durationMs} ms, allowed difference ${tolerance} ms",
            )
        }
        measured
    }
    return isCompleteDirectCacheDuration(song.durationMs.toLong(), duration, tolerance)
}

/** Records the cached file of a track. */
fun addSpotifyCachedTrack(context: Context, song: SongsModel, cachePath: String, cacheBytes: Long = 0L): Boolean =
    context.getSharedPreferences(SPOTIFY_CACHE_PREF, Context.MODE_PRIVATE)
        .edit()
        .putString(song.id.toString(), song.toSpotifyCacheJson(cachePath, cacheBytes))
        .commit()

/** The recorded cache entry of a track, when one is stored and has a file path. */
fun getSpotifyCachedInfo(context: Context, songId: String): SpotifyCacheMeta? {
    val raw = context.getSharedPreferences(SPOTIFY_CACHE_PREF, Context.MODE_PRIVATE)
        .getString(songId, null) ?: return null
    val meta = parseSpotifyCache(raw) ?: return null
    if (meta.filePath.isBlank()) return null
    val file = File(meta.filePath)
    if (file.parentFile == File(context.cacheDir, "spotify_playback_cache") &&
        (file.extension == "wav" || file.extension == "m4a")
    ) {
        val directory = File(context.noBackupFilesDir, "spotify_playback_cache")
        val persistentFile = File(directory, file.name)
        val migrated = isCompleteDirectCacheFile(persistentFile, meta.song, 1L) || (
            isCompleteDirectCacheFile(file, meta.song, 1L) &&
            (directory.isDirectory || directory.mkdirs()) &&
                moveCacheFileToPersistent(file, persistentFile)
            )
        if (migrated && persistentFile.isFile) {
            val updated = meta.copy(
                filePath = persistentFile.absolutePath,
                cacheBytes = persistentFile.length(),
            )
            addSpotifyCachedTrack(context, updated.song, updated.filePath, updated.cacheBytes)
            return updated
        }
    }
    return meta.takeIf { isCompleteDirectCacheFile(file, it.song, 1L) }
}

private fun moveCacheFileToPersistent(source: File, target: File): Boolean {
    if (!source.isFile) return false
    if (source.renameTo(target)) return true
    return runCatching {
        source.copyTo(target, overwrite = true)
        if (target.isFile && target.length() == source.length()) {
            source.delete()
            true
        } else {
            false
        }
    }.getOrDefault(false)
}

/** Every recorded Direct playback-cache copy whose file still exists. */
fun getSpotifyCachedEntries(context: Context): List<SpotifyCacheMeta> {
    val keys = context.getSharedPreferences(SPOTIFY_CACHE_PREF, Context.MODE_PRIVATE).all.keys.toList()
    return keys.mapNotNull { key ->
        getSpotifyCachedInfo(context, key)?.takeIf { File(it.filePath).isFile }
    }
}

/** The cached file path of a track, when the file still exists. */
fun getSpotifyCachedPath(context: Context, songId: String): String? {
    val meta = getSpotifyCachedInfo(context, songId) ?: return null
    if (!File(meta.filePath).exists()) return null
    return meta.filePath
}

/**
 * Resolves a persistent playback cache file for [song], checking the indexed entry first, then
 * the persistent playback cache directory on disk, and finally matching by Spotify track id or
 * queue URL across stored entries. Restores missing index records when the file is still on disk.
 */
fun findSpotifyCachedPath(context: Context, song: SongsModel, minBytes: Long = 64L * 1024L): String? {
    // The local song id is derived from a hash, so two tracks can share it. A record or file found
    // under the id is used only when the track it was recorded for does not name another Spotify
    // track id than the one looked up.
    val indexed = getSpotifyCachedInfo(context, song.id.toString())
    val indexedConflict = indexed != null && conflictingTrackIds(indexed.song, song)
    if (indexed != null && !indexedConflict) {
        val file = File(indexed.filePath)
        if (file.exists() && isCompleteDirectCacheFile(file, song, requiredCacheBytes(file, minBytes))) return indexed.filePath
    }

    val persistentDir = File(context.noBackupFilesDir, "spotify_playback_cache")
    // A file named after the id is not taken over when the record for that id belongs to another
    // track.
    if (song.id >= 0 && !indexedConflict) {
        for (ext in arrayOf("m4a", "wav")) {
            val candidate = File(persistentDir, "${song.id}.$ext")
            if (isCompleteDirectCacheFile(candidate, song, requiredCacheBytes(candidate, minBytes))) {
                addSpotifyCachedTrack(context, song, candidate.absolutePath, candidate.length())
                return candidate.absolutePath
            }
        }
    }

    val targetSpotifyId = spotifyTrackIdOf(song)
    val targetUrl = song.url.takeIf { it.isNotBlank() }
    if (targetSpotifyId != null || targetUrl != null) {
        val prefs = context.getSharedPreferences(SPOTIFY_CACHE_PREF, Context.MODE_PRIVATE)
        // The predictive cache asks this for every song it considers, so most entries are only
        // read as text. Entries are written by toSpotifyCacheJson with the same quoting as
        // JSONObject.quote, so an entry that matches by track id contains the id (in the
        // spotifyTrackId field or in its spotify:track: url) and one that matches by url contains
        // the quoted url. Entries without either are skipped before they are parsed.
        val quotedUrl = targetUrl?.let { JSONObject.quote(it) }
        for ((key, raw) in prefs.all) {
            val json = raw as? String ?: continue
            val mayMatch = (targetSpotifyId != null && json.contains(targetSpotifyId)) ||
                (quotedUrl != null && json.contains(quotedUrl))
            if (!mayMatch) continue
            val meta = parseSpotifyCache(json) ?: continue
            if (!sameCachedTrack(meta.song, targetSpotifyId, targetUrl)) continue
            // The record can be replaced after the snapshot was taken, so the match and the path
            // are both taken from the record as it is now.
            val current = getSpotifyCachedInfo(context, key) ?: continue
            if (!sameCachedTrack(current.song, targetSpotifyId, targetUrl)) continue
            if (conflictingTrackIds(current.song, song)) continue
            val file = File(current.filePath)
            if (file.exists() && isCompleteDirectCacheFile(file, song, requiredCacheBytes(file, minBytes))) {
                return file.absolutePath
            }
        }
    }
    return null
}

/**
 * The smallest size a cached copy must have to be used: [minBytes], or at most 32 KiB for a
 * compressed M4A copy, which holds a short recording in fewer bytes than the uncompressed WAV the
 * default is set for. Every branch of [findSpotifyCachedPath] uses the same rule.
 */
private fun requiredCacheBytes(file: File, minBytes: Long): Long =
    if (file.extension.equals("m4a", ignoreCase = true)) minOf(minBytes, 32L * 1024L) else minBytes

/** The Spotify track id of [song], from its own field or from a `spotify:track:` url. */
private fun spotifyTrackIdOf(song: SongsModel): String? =
    song.spotifyTrackId.takeIf { it.isNotBlank() } ?: extractSpotifyTrackIdFromUrl(song.url)

/** Whether both songs name a Spotify track id and the two ids differ. */
private fun conflictingTrackIds(recorded: SongsModel, wanted: SongsModel): Boolean {
    val first = spotifyTrackIdOf(recorded) ?: return false
    val second = spotifyTrackIdOf(wanted) ?: return false
    return first != second
}

/** Whether a recorded song matches the looked-up track id or source url. */
private fun sameCachedTrack(recorded: SongsModel, spotifyId: String?, url: String?): Boolean =
    (spotifyId != null && spotifyTrackIdOf(recorded) == spotifyId) ||
        (url != null && recorded.url == url)

private fun extractSpotifyTrackIdFromUrl(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val base = url.substringBefore('|')
    return when {
        base.startsWith("spotify:track:") -> base.removePrefix("spotify:track:").takeIf { it.length == 22 }
        else -> null
    }
}

/** Whether a track has a cached file. A missing file removes the stale entry. */
fun hasSpotifyCachedTrack(context: Context, songId: String): Boolean {
    val meta = getSpotifyCachedInfo(context, songId) ?: return false
    if (File(meta.filePath).exists()) return true
    removeSpotifyCache(context, songId)
    return false
}

/** Drops the cache entry of a track. */
fun removeSpotifyCache(context: Context, songId: String) {
    context.getSharedPreferences(SPOTIFY_CACHE_PREF, Context.MODE_PRIVATE)
        .edit()
        .remove(songId)
        .apply()
}

/** Reads a stored cache entry; null when the JSON is incomplete or malformed. */
private fun parseSpotifyCache(json: String): SpotifyCacheMeta? = runCatching {
    val obj = JSONObject(json)
    val song = SongsModel(
        id = obj.getInt("id"),
        title = obj.getString("title"),
        album = obj.optString("album"),
        singer = obj.getString("singer"),
        coverUri = obj.optString("coverUri"),
        url = obj.getString("url"),
        spotifyTrackId = obj.optString("spotifyTrackId"),
        explicit = obj.optBoolean("explicit", false),
        durationMs = obj.optInt("durationMs", 0),
    )
    SpotifyCacheMeta(
        song = song,
        filePath = obj.optString("cachePath"),
        cacheBytes = obj.optLong("cacheBytes", 0L),
    )
}.getOrNull()

/** Serializes a cache entry. The field names are the stored keys and must stay unchanged. */
private fun SongsModel.toSpotifyCacheJson(cachePath: String, cacheBytes: Long = 0L): String = JSONObject().apply {
    put("id", id)
    put("title", title)
    put("album", album)
    put("singer", singer)
    put("coverUri", coverUri)
    put("url", url)
    put("spotifyTrackId", spotifyTrackId)
    put("explicit", explicit)
    put("durationMs", durationMs)
    put("cachePath", cachePath)
    put("cacheBytes", cacheBytes)
}.toString()

// ---------------------------------------------------------------------------------------
// Legacy migration and conversion helpers
// ---------------------------------------------------------------------------------------

/**
 * Moves the entries of the old `Downloads` preferences map into the index. Only files that
 * still exist inside the downloads directory are kept; the old map is cleared afterwards.
 */
private fun migrateLegacyDownloads(context: Context, index: DownloadIndex) {
    val legacy = context.getSharedPreferences(LEGACY_PREF, Context.MODE_PRIVATE)
    val all = legacy.all
    if (all.isEmpty()) return
    val root = runCatching { downloadsDir(context).canonicalPath }.getOrNull()
    val now = System.currentTimeMillis()
    val migrated = LinkedHashMap<String, DownloadEntry>()
    for ((key, value) in all) {
        val json = value as? String ?: continue
        val (song, path) = parseLegacyDownload(json) ?: continue
        val file = File(path)
        val canonical = runCatching { file.canonicalPath }.getOrNull()
        if (!file.isFile || file.length() <= 0L) continue
        if (canonical == null) continue
        val privateDownload = root != null && canonical.startsWith(root + File.separator)
        if (!privateDownload && !MusicFolder.validStoredFile(file)) continue
        migrated[key] = DownloadEntry(
            song = toIndexed(song),
            path = file.absolutePath,
            bytes = file.length(),
            addedAt = now,
        )
    }
    if (migrated.isNotEmpty()) {
        index.addAll(migrated)
        if (index.lastSaveError == null) {
            val edit = legacy.edit()
            migrated.keys.forEach(edit::remove)
            edit.apply()
        }
    }
}

/** Reads a track and its file path from a legacy `Downloads` entry. */
private fun parseLegacyDownload(json: String): Pair<SongsModel, String>? = runCatching {
    val obj = JSONObject(json)
    val song = SongsModel(
        id = obj.getInt("id"),
        title = obj.getString("title"),
        album = obj.optString("album"),
        singer = obj.getString("singer"),
        coverUri = obj.optString("coverUri"),
        url = obj.getString("url"),
        spotifyTrackId = obj.optString("spotifyTrackId"),
        explicit = obj.optBoolean("explicit", false),
        durationMs = obj.optInt("durationMs", 0),
    )
    song to obj.optString("filePath")
}.getOrNull()

private fun toIndexed(song: SongsModel): IndexedSong = IndexedSong(
    id = song.id,
    title = song.title,
    album = song.album,
    singer = song.singer,
    coverUri = song.coverUri,
    url = song.url,
    spotifyTrackId = song.spotifyTrackId,
    explicit = song.explicit,
    durationMs = song.durationMs,
)

private fun toSong(song: IndexedSong): SongsModel = SongsModel(
    id = song.id,
    title = song.title,
    album = song.album,
    singer = song.singer,
    coverUri = song.coverUri,
    url = song.url,
    spotifyTrackId = song.spotifyTrackId,
    explicit = song.explicit,
    durationMs = song.durationMs,
)

private fun toSongModel(entry: DownloadEntry): SongsModel = toSong(entry.song)
