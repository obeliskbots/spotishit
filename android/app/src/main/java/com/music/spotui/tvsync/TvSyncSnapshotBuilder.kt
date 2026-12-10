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
import com.music.spotui.connect.ConnectManager
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.modes.AppModes
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.registry.SharedPreferencesProviderOrderingStorage
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.TvSyncStreamBridge
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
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
        val providerOrder = if (options.syncExtensions) collectProviderOrder(app) else emptyMap()
        val extensions = if (options.syncExtensions) collectExtensions(app) else null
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
            val file = File(path)
            if (!file.isFile || file.length() <= 0L) return@mapNotNull null
            val ext = file.extension.lowercase(Locale.ROOT)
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
                bytes = file.length(),
                ext = ext,
                mimeType = mime,
                qualityLabel = quality,
            )
        }
    }

    /** Resolves a local downloaded file on the phone matching the TV's query parameters. */
    fun resolveDownloadedFile(
        context: Context,
        spotifyId: String,
        url: String,
        title: String,
        artist: String,
    ): Pair<File, RemoteDownloadEntry>? {
        val app = context.applicationContext
        val entries = runCatching { getDownloadedEntries(app) }.getOrDefault(emptyList())
        val wantId = spotifyId.trim()
        val wantUrl = url.trim()
        val wantKey = if (title.isNotBlank()) PhoneDownloadCatalog.titleArtistKey(title, artist) else ""

        fun toResult(song: com.music.spotui.data.entity.SongsModel, file: File): Pair<File, RemoteDownloadEntry> {
            val ext = file.extension.lowercase(Locale.ROOT)
            return file to RemoteDownloadEntry(
                songId = song.id,
                spotifyTrackId = song.spotifyTrackId,
                url = song.url,
                title = song.title,
                singer = song.singer,
                album = song.album,
                coverUri = song.coverUri,
                durationMs = song.durationMs,
                bytes = file.length(),
                ext = ext,
                mimeType = mimeTypeForExtension(ext),
                qualityLabel = qualityLabelForExtension(ext),
            )
        }

        if (wantId.isNotEmpty()) {
            entries.firstOrNull { (song, path) ->
                song.spotifyTrackId.equals(wantId, ignoreCase = true) && File(path).let { it.isFile && it.length() > 0L }
            }?.let { (song, path) -> return toResult(song, File(path)) }
        }
        if (wantUrl.isNotEmpty()) {
            entries.firstOrNull { (song, path) ->
                song.url == wantUrl && File(path).let { it.isFile && it.length() > 0L }
            }?.let { (song, path) -> return toResult(song, File(path)) }
        }
        if (wantKey.isNotEmpty()) {
            entries.firstOrNull { (song, path) ->
                PhoneDownloadCatalog.titleArtistKey(song.title, song.singer) == wantKey &&
                    File(path).let { it.isFile && it.length() > 0L }
            }?.let { (song, path) -> return toResult(song, File(path)) }
        }
        return null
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

    private fun collectProviderOrder(context: Context): Map<String, List<String>> {
        val prefs = context.getSharedPreferences(
            SharedPreferencesProviderOrderingStorage.DEFAULT_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val out = LinkedHashMap<String, List<String>>()
        for ((key, value) in prefs.all) {
            val raw = value as? String ?: continue
            val list = runCatching {
                val arr = JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i)
                        if (item.isNotBlank()) add(item)
                    }
                }
            }.getOrNull() ?: continue
            if (list.isNotEmpty()) out[key] = list
        }
        return out
    }

    private fun collectExtensions(context: Context): SyncedExtensions {
        val extPrefs = context.getSharedPreferences("spotishit_extensions", Context.MODE_PRIVATE)
        val host = SpotishitPlugins.host
        val bundles = host?.bundleRepository?.listInstalled().orEmpty().map { installed ->
            val plugin = host?.catalog?.findById(installed.manifest.id)
            val enabled = plugin?.let { host.trustStore.isPluginEnabled(it) } ?: true
            val kvFile = File(installed.dataDir, "kv.json")
            val kvJson = if (kvFile.isFile && kvFile.length() in 1L..256_000L) {
                runCatching { kvFile.readText(StandardCharsets.UTF_8) }.getOrNull()
            } else {
                null
            }
            SyncedBundleExtension(
                id = installed.manifest.id,
                name = installed.manifest.name,
                version = installed.activeVersion,
                enabled = enabled,
                kvJson = kvJson,
            )
        }

        val orpheonPrefs = context.getSharedPreferences("orpheon_extensions", Context.MODE_PRIVATE)
        val orpheonSettingsAll = orpheonPrefs.all
        val orpheonList = OrpheonRuntime.installedPackages().map { pkg ->
            val id = pkg.manifest.id
            val prefix = "$id:"
            val strMap = LinkedHashMap<String, String>()
            val boolMap = LinkedHashMap<String, Boolean>()
            for ((k, v) in orpheonSettingsAll) {
                if (!k.startsWith(prefix)) continue
                val sub = k.removePrefix(prefix)
                if (sub == "enabled") continue
                when (v) {
                    is Boolean -> boolMap[sub] = v
                    is String -> strMap[sub] = v
                }
            }
            val sourceTxt = runCatching { File(pkg.directory, "source.txt").readText().trim() }.getOrDefault("")
            SyncedOrpheonExtension(
                id = id,
                name = pkg.manifest.name,
                version = pkg.manifest.version,
                enabled = OrpheonRuntime.isEnabled(id),
                source = sourceTxt,
                settings = strMap,
                boolSettings = boolMap,
            )
        }

        return SyncedExtensions(
            allowHostAccounts = extPrefs.getBoolean("allow_host_accounts", false),
            autoUpdate = extPrefs.getBoolean("auto_update", true),
            developerMode = extPrefs.getBoolean("developer_mode", false),
            catalogIndexUrl = extPrefs.getString("catalog_index_url", null),
            bundles = bundles,
            orpheon = orpheonList,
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
