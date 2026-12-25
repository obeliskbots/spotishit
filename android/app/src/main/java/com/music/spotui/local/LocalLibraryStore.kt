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

package com.music.spotui.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.music.spotui.data.preferences.bumpRecognitionRevision
import com.music.spotui.lyrics.LyricsText
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.ui.notification.PhoneCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * In-memory MediaStore audio cache observed via a [ContentObserver].
 *
 * Queries audio tracks from [MediaStore.Audio.Media.EXTERNAL_CONTENT_URI], groups them into
 * recently added tracks, albums, artists and folders, and maps content URIs back to filesystem
 * paths for sibling `.lrc` lyric lookups.
 */
object LocalLibraryStore {
    /** One change to a file is told several times within this time. */
    private const val SETTLE_MS = 350L

    /** Between two readings lie this many times the time that one takes, up to [MAX_REST_MS]. */
    private const val REST = 9L
    private const val MAX_REST_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _snapshot = MutableStateFlow(LocalLibrarySnapshot())
    val snapshot: StateFlow<LocalLibrarySnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var observerRegistered = false

    @Volatile
    private var pathByContentUri: Map<String, String> = emptyMap()

    private var refreshJob: Job? = null

    /** The wait after a change until the library is read again. */
    private var changeJob: Job? = null

    /** Whether the library was read since the app started. */
    @Volatile
    private var read = false

    /** Whether files changed while the app was hidden, which are read when somebody asks for them. */
    @Volatile
    internal var outdated = false

    /** When the library may be read again after a change, so that a row of changes costs little. */
    @Volatile
    private var nextReadAt = 0L

    /** Whether rows of a playlist depend on the files, so lists on screen are told when these change. */
    @Volatile
    private var askedByPlaylists = false

    /** Returns the runtime permission required to read local audio on this Android version. */
    @JvmStatic
    fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    /** Returns true when audio storage permission is currently granted. */
    @JvmStatic
    fun hasAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, audioPermission()) == PackageManager.PERMISSION_GRANTED

    /** Ensures the ContentObserver is registered and refreshes the cache if needed. */
    @JvmStatic
    fun ensureStarted(context: Context) {
        val appCtx = context.applicationContext
        registerObserver(appCtx)
        val granted = hasAudioPermission(appCtx)
        val current = _snapshot.value
        if (current.hasPermission != granted || (granted && (outdated || current.songs.isEmpty() && !current.loading))) {
            refresh(appCtx)
        }
    }

    /**
     * The songs on this phone, for matching the local files of a playlist. The first call reads the
     * library; on the main thread it only starts that and returns what is known so far.
     */
    internal fun songs(context: Context): List<LocalSong> {
        val appCtx = context.applicationContext
        if (!hasAudioPermission(appCtx)) return emptyList()
        askedByPlaylists = true
        if (!read || outdated) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (refreshJob?.isActive != true) refresh(appCtx)
            } else {
                registerObserver(appCtx)
                synchronized(scope) { if (!read || outdated) readFiles(appCtx) }
            }
        }
        return _snapshot.value.songs
    }

    /** The song whose MediaStore address is [contentUri], or null when the library read so far has none. */
    fun find(contentUri: String): LocalSong? = _snapshot.value.songs.firstOrNull { it.contentUri.toString() == contentUri }

    /** Schedules an asynchronous MediaStore rescan. */
    @JvmStatic
    fun refresh(context: Context) {
        val appCtx = context.applicationContext
        registerObserver(appCtx)
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val granted = hasAudioPermission(appCtx)
            if (!granted) {
                pathByContentUri = emptyMap()
                _snapshot.value = LocalLibrarySnapshot(hasPermission = false, loading = false)
                return@launch
            }
            _snapshot.value = _snapshot.value.copy(hasPermission = true, loading = _snapshot.value.songs.isEmpty())
            readFiles(appCtx)
        }
    }

    private fun readFiles(appCtx: Context) = synchronized(scope) {
        val startedAt = SystemClock.elapsedRealtime()
        outdated = false
        publish(scanMediaStore(appCtx))
        val endedAt = SystemClock.elapsedRealtime()
        nextReadAt = endedAt + (REST * (endedAt - startedAt)).coerceAtMost(MAX_REST_MS)
    }

    private fun publish(loaded: LocalLibrarySnapshot) {
        val changed = loaded.songs != _snapshot.value.songs
        _snapshot.value = loaded
        read = true
        if (changed && askedByPlaylists) bumpRecognitionRevision()
    }

    /**
     * Resolves the filesystem path for a MediaStore content URI or file path, then returns the
     * contents of a sibling `.lrc` file if one exists next to the audio file.
     */
    @JvmStatic
    fun readSiblingLrc(uriOrPath: String?): String? {
        if (uriOrPath.isNullOrBlank()) return null
        val audioPath = when {
            uriOrPath.startsWith("content://") -> pathByContentUri[uriOrPath]
            uriOrPath.startsWith("file://") -> Uri.parse(uriOrPath).path
            else -> uriOrPath
        } ?: return null
        return runCatching {
            val audioFile = File(audioPath)
            val parent = audioFile.parentFile ?: return@runCatching null
            val baseName = audioFile.nameWithoutExtension
            if (baseName.isBlank()) return@runCatching null
            val lrcFile = File(parent, "$baseName.lrc")
            if (!lrcFile.isFile || !lrcFile.canRead()) return@runCatching null
            if (lrcFile.length() > 4L * 1024L * 1024L) return@runCatching null
            LyricsText.decode(lrcFile.readBytes())
        }.getOrNull()
    }

    /** Has [context] notice changes of the phone's music from now on. */
    internal fun watchFiles(context: Context) = registerObserver(context.applicationContext)

    private fun registerObserver(appCtx: Context) {
        if (observerRegistered) return
        synchronized(this) {
            if (observerRegistered) return
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    filesChanged(appCtx)
                }
            }
            runCatching {
                appCtx.contentResolver.registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    true,
                    observer,
                )
                observerRegistered = true
            }
        }
    }

    /**
     * Reads the library soon after a change. While many files change one after another, such as
     * during a download of songs, the reading takes at most a small part of the time, and while the
     * app is hidden it waits until somebody asks.
     */
    private fun filesChanged(appCtx: Context) {
        outdated = true
        PhoneCovers.askAgain()
        if (!SpicyPerformance.inFront() || changeJob?.isActive == true) return
        changeJob = scope.launch {
            delay(maxOf(SETTLE_MS, nextReadAt - SystemClock.elapsedRealtime()))
            if (outdated && SpicyPerformance.inFront()) refresh(appCtx)
        }
    }

    /** The songs of one album by disc and track; those without a number follow by title. */
    internal fun inAlbumOrder(songs: List<LocalSong>): List<LocalSong> =
        songs.sortedWith(compareBy({ it.track <= 0 }, { it.track }, { it.title.lowercase(Locale.ROOT) }))

    private fun scanMediaStore(appCtx: Context): LocalLibrarySnapshot {
        val songs = mutableListOf<LocalSong>()
        val uriToPath = HashMap<String, String>()
        val albumArtBase = Uri.parse("content://media/external/audio/albumart")

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TRACK,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        runCatching {
            appCtx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val trackCol = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown title"
                    val rawArtist = cursor.getString(artistCol).orEmpty()
                    val artist = if (rawArtist.isBlank() || rawArtist == "<unknown>") LocalSong.UNKNOWN_ARTIST else rawArtist
                    val rawAlbum = cursor.getString(albumCol).orEmpty()
                    val album = if (rawAlbum.isBlank() || rawAlbum == "<unknown>") LocalSong.UNKNOWN_ALBUM else rawAlbum
                    val albumId = cursor.getLong(albumIdCol)
                    val durationMs = cursor.getLong(durationCol)
                    val dateAdded = cursor.getLong(addedCol)
                    val filePath = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else ""

                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val artUri = if (albumId > 0L) ContentUris.withAppendedId(albumArtBase, albumId) else null
                    val parentFile = if (filePath.isNotBlank()) File(filePath).parentFile else null
                    val folderPath = parentFile?.absolutePath ?: ""
                    val folderName = parentFile?.name?.takeIf { it.isNotBlank() } ?: "Device"

                    if (filePath.isNotBlank()) {
                        uriToPath[contentUri.toString()] = filePath
                    }

                    songs.add(
                        LocalSong(
                            id = id,
                            contentUri = contentUri,
                            filePath = filePath,
                            title = title,
                            artist = artist,
                            album = album,
                            albumId = albumId,
                            albumArtUri = artUri,
                            durationMs = durationMs,
                            dateAddedSec = dateAdded,
                            folderPath = folderPath,
                            folderName = folderName,
                            track = if (trackCol >= 0) cursor.getInt(trackCol) else 0,
                        )
                    )
                }
            }
        }

        pathByContentUri = uriToPath

        val recentlyAdded = songs.sortedByDescending { it.dateAddedSec }
        val albums = songs.groupBy { it.albumId to it.album }
            .values
            .map { group ->
                val first = group.first()
                LocalAlbum(
                    id = first.albumId,
                    name = first.album,
                    // A song with a guest names both artists, so the name that most songs carry counts.
                    artist = group.groupingBy { it.artist }.eachCount().maxBy { it.value }.key,
                    artUri = group.firstNotNullOfOrNull { it.albumArtUri },
                    songs = inAlbumOrder(group),
                )
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }

        val artists = songs.groupBy { it.artist }
            .values
            .map { group ->
                val first = group.first()
                LocalArtist(
                    name = first.artist,
                    artUri = group.firstNotNullOfOrNull { it.albumArtUri },
                    songs = group.sortedBy { it.title.lowercase(Locale.ROOT) },
                )
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }

        val folders = songs.groupBy { it.folderPath.ifBlank { it.folderName } }
            .values
            .map { group ->
                val first = group.first()
                LocalFolder(
                    path = first.folderPath,
                    name = first.folderName,
                    songs = group.sortedBy { it.title.lowercase(Locale.ROOT) },
                )
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }

        return LocalLibrarySnapshot(
            hasPermission = true,
            loading = false,
            songs = songs,
            recentlyAdded = recentlyAdded,
            albums = albums,
            artists = artists,
            folders = folders,
        )
    }
}
