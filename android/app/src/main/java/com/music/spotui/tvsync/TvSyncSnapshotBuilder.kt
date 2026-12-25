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

package com.music.spotui.tvsync

import android.content.Context
import android.net.Uri
import com.music.spotui.connect.ConnectManager
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.modes.AppModes
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.TvSyncStreamBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Collects the current Spotishit Mobile configuration into a [TvSyncSnapshot] for transmission to
 * paired Spotishit TV devices, and builds ZIP archives of installed Orpheon JS extensions on demand.
 */
object TvSyncSnapshotBuilder {

    /** Builds a snapshot honoring the user's [MobileSyncOptions]. */
    fun build(
        context: Context,
        phoneHost: String,
        phonePort: Int,
        options: MobileSyncOptions = TvSyncStore.mobileSyncOptions(context),
        bumpRevision: Boolean = false,
    ): TvSyncSnapshot {
        val app = context.applicationContext
        val revision = if (bumpRevision) {
            TvSyncStore.nextSyncRevision(app)
        } else {
            TvSyncStore.currentSyncRevision(app).coerceAtLeast(1L)
        }

        val account = if (options.syncAccount) buildAccount(app) else null
        val theme = if (options.syncThemeAndPrefs) buildTheme(app) else null
        val prefsJson = if (options.syncThemeAndPrefs) TvSyncStreamBridge.exportPreferencesJson(app) else null
        val qualityPrefs = if (options.syncThemeAndPrefs) collectQualityPrefs(app) else emptyMap()
        val extraBoolPrefs = if (options.syncThemeAndPrefs) collectExtraBoolPrefs(app) else emptyMap()
        val providerOrder = if (options.syncExtensions) ExtensionSetup.order(app) else emptyMap()
        val extensions = if (options.syncExtensions) ExtensionSetup.installed(app) else null
        val downloads = if (options.streamDownloadsToTv) collectDownloads(app) else emptyList()

        return TvSyncSnapshot(
            version = 1,
            revision = revision,
            exportedAtMs = System.currentTimeMillis(),
            phoneDeviceId = TvSyncStore.deviceId(app),
            phoneName = TvMode.deviceName(),
            phoneHost = phoneHost,
            phonePort = phonePort,
            streamDownloadsEnabled = options.streamDownloadsToTv,
            account = account,
            theme = theme,
            preferencesJson = prefsJson,
            qualityPrefs = qualityPrefs,
            extraBoolPrefs = extraBoolPrefs,
            providerOrder = providerOrder,
            extensions = extensions,
            downloads = downloads,
        )
    }

    /** Returns the current phone download manifest for `/v1/downloads/index`. */
    fun collectDownloads(context: Context): List<RemoteDownloadEntry> {
        val app = context.applicationContext
        val entries = runCatching { getDownloadedEntries(app) }.getOrDefault(emptyList())
        val history by lazy { com.music.spotui.data.preferences.getListeningHistory(app) }
        return entries.mapNotNull { (song, path) ->
            val inFolder = if (DownloadFolder.isDocument(path)) DownloadFolder.find(app, path) else null
            val bytes = inFolder?.bytes ?: File(path).length()
            if (bytes <= 0L) return@mapNotNull null
            val ext = File(inFolder?.name ?: path).extension.lowercase(Locale.ROOT)
            val mime = mimeTypeForExtension(ext)
            val quality = qualityLabelForExtension(ext)
            RemoteDownloadEntry(
                songId = song.id,
                spotifyTrackId = song.spotifyTrackId,
                url = song.url,
                title = song.title,
                singer = song.singer,
                album = song.album,
                // The TV cannot open this phone's files, so a saved or embedded picture is replaced
                // by a web address for the same cover when one is known.
                coverUri = com.music.spotui.di.ArtworkBackfill.webCoverForDownload(app, song) { history },
                durationMs = song.durationMs,
                bytes = bytes,
                ext = ext,
                mimeType = mime,
                qualityLabel = quality,
            )
        }
    }

    /**
     * Answers with the downloaded song that matches the query, and with the headers [about] gives for
     * it. A song in the chosen folder is sent straight from there: a copy of it would take seconds on
     * a slow card, longer than the TV waits. Returns null, with nothing written, when there is no such song.
     */
    fun serveDownload(
        context: Context,
        spotifyId: String,
        url: String,
        title: String,
        artist: String,
        output: OutputStream,
        range: String?,
        headOnly: Boolean,
        about: (RemoteDownloadEntry) -> Map<String, String>,
    ): RemoteDownloadEntry? {
        val app = context.applicationContext
        val (song, path) = findDownload(app, spotifyId, url, title, artist) ?: return null
        if (!DownloadFolder.isDocument(path)) {
            val file = File(path)
            val entry = entryOf(song, file.name, file.length())
            TvLanHttp.writeFileResponse(output, file, entry.mimeType, range, headOnly, about(entry))
            return entry
        }
        val entry = DownloadFolder.find(app, path)?.let { entryOf(song, it.name, it.bytes) } ?: return null
        val input = if (headOnly) null else runCatching { app.contentResolver.openInputStream(Uri.parse(path)) }.getOrNull() ?: return null
        input.use {
            TvLanHttp.writeRangedResponse(output, entry.bytes, entry.mimeType, range, headOnly, about(entry)) { start, length, sink ->
                TvLanHttp.copyRange(input!!, start, length, sink)
            }
        }
        return entry
    }

    /** The downloaded song that matches the id, else the address, else the title and artist, with its path. */
    private fun findDownload(app: Context, spotifyId: String, url: String, title: String, artist: String): Pair<SongsModel, String>? {
        val entries = runCatching { getDownloadedEntries(app) }.getOrDefault(emptyList())
        val wantId = spotifyId.trim()
        val wantUrl = url.trim()
        val wantKey = if (title.isNotBlank()) PhoneDownloadCatalog.titleArtistKey(title, artist) else ""
        fun first(matches: (SongsModel) -> Boolean) =
            entries.firstOrNull { (song, path) -> matches(song) && DownloadFolder.present(app, path) }

        if (wantId.isNotEmpty()) first { it.spotifyTrackId.equals(wantId, ignoreCase = true) }?.let { return it }
        if (wantUrl.isNotEmpty()) first { it.url == wantUrl }?.let { return it }
        if (wantKey.isNotEmpty()) return first { PhoneDownloadCatalog.titleArtistKey(it.title, it.singer) == wantKey }
        return null
    }

    private fun entryOf(song: SongsModel, fileName: String, bytes: Long): RemoteDownloadEntry {
        val ext = File(fileName).extension.lowercase(Locale.ROOT)
        return RemoteDownloadEntry(
            songId = song.id,
            spotifyTrackId = song.spotifyTrackId,
            url = song.url,
            title = song.title,
            singer = song.singer,
            album = song.album,
            coverUri = song.coverUri,
            durationMs = song.durationMs,
            bytes = bytes,
            ext = ext,
            mimeType = mimeTypeForExtension(ext),
            qualityLabel = qualityLabelForExtension(ext),
        )
    }

    /** Packages an installed Orpheon JS extension folder into an in-memory ZIP archive. */
    fun zipOrpheonExtension(context: Context, extensionId: String): ByteArray? {
        val pkg = OrpheonRuntime.packageForId(extensionId) ?: return null
        val root = pkg.directory
        if (!root.isDirectory) return null
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            root.walkTopDown().forEach { file ->
                if (!file.isFile) return@forEach
                val rel = file.relativeTo(root).path.replace('\\', '/')
                if (rel == "source.txt") return@forEach
                zos.putNextEntry(ZipEntry(rel))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun buildAccount(context: Context): SyncedAccount {
        val modes = AppModes.ensure(context)
        val hasPlayback = TvSyncStreamBridge.hasPlaybackAccount(context)
        return SyncedAccount(
            spDc = SpotifySession.spDc(context),
            spKey = SpotifySession.spKey(context),
            spotifyMode = modes.spotify,
            localMode = modes.local,
            playbackAccountEnabled = hasPlayback,
            playbackSpDc = if (hasPlayback) TvSyncStreamBridge.playbackAccountSpDc(context) else "",
            playbackSpKey = if (hasPlayback) TvSyncStreamBridge.playbackAccountSpKey(context) else "",
            connectEnabled = ConnectManager.isConnectEnabled(context),
        )
    }

    private fun buildTheme(context: Context): SyncedTheme {
        val themePrefs = ThemeStore.prefs(context)
        val lookPrefs = Looks.prefs(context)
        return SyncedTheme(
            name = ThemeStore.currentName(context),
            palette = ThemeStore.current(context),
            amoled = ThemeStore.amoled(context),
            savedThemesJson = themePrefs.getString("saved", "[]") ?: "[]",
            lookActiveJson = lookPrefs.getString("active", "") ?: "",
            lookSavedJson = lookPrefs.getString("saved", "[]") ?: "[]",
            languageCode = TvSyncStreamBridge.languageTag(context),
        )
    }

    private fun collectQualityPrefs(context: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val settings = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
        settings.getString("stream_quality_wifi", null)?.let { out["settings.stream_quality_wifi"] = it }
        settings.getString("stream_quality_cellular", null)?.let { out["settings.stream_quality_cellular"] = it }
        settings.getString("download_quality", null)?.let { out["settings.download_quality"] = it }
        return out
    }

    private fun collectExtraBoolPrefs(context: Context): Map<String, Boolean> {
        val settings = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
        return linkedMapOf(
            "settings.preload_enabled" to settings.getBoolean("preload_enabled", true),
            "settings.skip_unavailable" to settings.getBoolean(PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE, true),
            "settings.spotify_playback_cache_enabled" to settings.getBoolean("spotify_playback_cache_enabled", true),
            "settings.auto_download_after_play_enabled" to settings.getBoolean("auto_download_after_play_enabled", false),
        )
    }

    internal fun mimeTypeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "flac" -> "audio/flac"
        "wav", "wave" -> "audio/wav"
        "m4a", "mp4" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "ogg", "opus" -> "audio/ogg"
        else -> "audio/octet-stream"
    }

    internal fun qualityLabelForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "flac" -> "FLAC · From Phone"
        "wav", "wave" -> "WAV · From Phone"
        "m4a", "mp4" -> "M4A · From Phone"
        "mp3" -> "MP3 · From Phone"
        "ogg", "opus" -> "OGG · From Phone"
        else -> "Downloaded · From Phone"
    }
}
