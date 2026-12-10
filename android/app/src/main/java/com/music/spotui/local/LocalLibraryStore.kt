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
import android.provider.MediaStore
import androidx.core.content.ContextCompat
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _snapshot = MutableStateFlow(LocalLibrarySnapshot())
    val snapshot: StateFlow<LocalLibrarySnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var observerRegistered = false

    @Volatile
    private var pathByContentUri: Map<String, String> = emptyMap()

    private var refreshJob: Job? = null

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
        if (current.hasPermission != granted || (granted && current.songs.isEmpty() && !current.loading)) {
            refresh(appCtx)
        }
    }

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
            val loaded = scanMediaStore(appCtx)
            _snapshot.value = loaded
        }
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
            lrcFile.readText(Charsets.UTF_8)
        }.getOrNull()
    }

    private fun registerObserver(appCtx: Context) {
        if (observerRegistered) return
        synchronized(this) {
            if (observerRegistered) return
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    scheduleDebouncedRefresh(appCtx)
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

    private fun scheduleDebouncedRefresh(appCtx: Context) {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(350L)
            if (hasAudioPermission(appCtx)) {
                _snapshot.value = scanMediaStore(appCtx)
            } else {
                pathByContentUri = emptyMap()
                _snapshot.value = LocalLibrarySnapshot(hasPermission = false, loading = false)
            }
        }
    }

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

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown title"
                    val rawArtist = cursor.getString(artistCol).orEmpty()
                    val artist = if (rawArtist.isBlank() || rawArtist == "<unknown>") "Unknown artist" else rawArtist
                    val rawAlbum = cursor.getString(albumCol).orEmpty()
                    val album = if (rawAlbum.isBlank() || rawAlbum == "<unknown>") "Unknown album" else rawAlbum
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
                    artist = first.artist,
                    artUri = group.firstNotNullOfOrNull { it.albumArtUri },
                    songs = group.sortedBy { it.title.lowercase(Locale.ROOT) },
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
