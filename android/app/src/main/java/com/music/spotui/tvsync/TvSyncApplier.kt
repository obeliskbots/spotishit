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
import android.util.Log
import com.music.spotui.connect.ConnectManager
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.extensions.BundleExtensionStore
import com.music.spotui.modes.AppModes
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.registry.SharedPreferencesProviderOrderingStorage
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.TvSyncStreamBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Applies a [TvSyncSnapshot] received from Spotishit Mobile onto Spotishit TV.
 *
 * Updates account credentials, theme/look/language preferences, playback/download provider order,
 * Orpheon JS extensions (downloaded directly from the phone), catalog `.sxt` bundles (verified
 * through [BundleExtensionStore]), and the paired phone's downloadable track index.
 */
object TvSyncApplier {

    private const val TAG = "TvSyncApplier"

    suspend fun apply(
        context: Context,
        phone: PairedPhone,
        snapshot: TvSyncSnapshot,
        onProgress: (TvSyncProgress) -> Unit = { TvSyncStore.updateSyncProgress(it) },
    ): Result<String> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val steps = mutableListOf<String>()
        // The snapshot is stamped by the phone moments before it arrives, which gives the
        // difference between the two clocks. Requests to the phone are signed in its time.
        if (snapshot.exportedAtMs > 0L) {
            TvLanHttp.setPeerClockOffset(app, snapshot.exportedAtMs - System.currentTimeMillis())
        }

        fun emit(stage: String) {
            onProgress(TvSyncProgress(active = true, stage = stage, completedSteps = steps.toList()))
        }

        runCatching {
            val pairKey = TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64)

            // 1. Account & Spotify session
            snapshot.account?.let { acc ->
                emit("Connecting your account…")
                if (acc.spDc.isNotBlank()) {
                    SpotifySession.setSpDc(app, acc.spDc)
                    SpotifySession.setSpKey(app, acc.spKey)
                }
                AppModes.setModes(app, spotify = acc.spotifyMode || !acc.localMode, local = acc.localMode, chosen = true)
                TvSyncStreamBridge.applyPlaybackAccount(
                    app,
                    acc.playbackAccountEnabled,
                    acc.playbackSpDc,
                    acc.playbackSpKey,
                )
                ConnectManager.setConnectEnabled(app, acc.connectEnabled)
                runCatching { SpotifyTokenProvider.ensureToken(app) }
                steps += "Account synced"
            }

            // 2. Theme, Look, Language & Personal preferences
            if (snapshot.preferencesJson != null || snapshot.theme != null || snapshot.qualityPrefs.isNotEmpty()) {
                emit("Applying your theme and preferences…")
                snapshot.preferencesJson?.let { json ->
                    TvSyncStreamBridge.restorePreferencesJson(app, json)
                }
                snapshot.theme?.let { theme ->
                    val themePrefs = ThemeStore.prefs(app).edit()
                    if (theme.savedThemesJson.isNotBlank()) {
                        themePrefs.putString("saved", theme.savedThemesJson)
                    }
                    themePrefs.commit()
                    if (theme.palette.isNotBlank()) {
                        runCatching { ThemeStore.apply(app, theme.name, theme.palette) }
                    }
                    ThemeStore.amoled(app, theme.amoled)

                    val lookPrefs = Looks.prefs(app).edit()
                    if (theme.lookActiveJson.isNotBlank()) lookPrefs.putString("active", theme.lookActiveJson)
                    if (theme.lookSavedJson.isNotBlank()) lookPrefs.putString("saved", theme.lookSavedJson)
                    lookPrefs.commit()
                    LookUi.init(app)

                    if (theme.languageCode.isNotBlank()) {
                        TvSyncStreamBridge.applyLanguageTag(app, theme.languageCode)
                    }
                }
                applyQualityAndExtraPrefs(app, snapshot.qualityPrefs, snapshot.extraBoolPrefs)
                ThemeStore.init(app)
                LookUi.init(app)
                TvSyncStore.bumpThemeRevision()
                val themeLabel = snapshot.theme?.name?.takeIf { it.isNotBlank() } ?: "Default"
                steps += "Theme & choices applied ($themeLabel)"
            }

            // 3. Playback & download provider order
            if (snapshot.providerOrder.isNotEmpty()) {
                emit("Syncing playback and download order…")
                applyProviderOrder(app, snapshot.providerOrder)
                steps += "Playback & download order synced"
            }

            // 4. Extensions (Orpheon JS + catalog .sxt bundles)
            snapshot.extensions?.let { ext ->
                val extPrefs = app.getSharedPreferences("spotishit_extensions", Context.MODE_PRIVATE).edit()
                extPrefs.putBoolean("allow_host_accounts", ext.allowHostAccounts)
                extPrefs.putBoolean("auto_update", ext.autoUpdate)
                extPrefs.putBoolean("developer_mode", ext.developerMode)
                if (!ext.catalogIndexUrl.isNullOrBlank()) {
                    extPrefs.putString("catalog_index_url", ext.catalogIndexUrl)
                }
                extPrefs.commit()

                var installedCount = 0

                // 4a. Orpheon JS extensions fetched directly from the paired phone
                if (ext.orpheon.isNotEmpty()) {
                    emit("Downloading ${ext.orpheon.size} Orpheon extension(s) from phone…")
                    val orpheonPrefs = app.getSharedPreferences("orpheon_extensions", Context.MODE_PRIVATE)
                    for (item in ext.orpheon) {
                        val existing = OrpheonRuntime.packageForId(item.id)
                        val needsInstall = existing == null || existing.manifest.version != item.version
                        if (needsInstall) {
                            val fetched = fetchOrpheonZipFromPhone(phone, pairKey, item.id)
                            if (fetched != null) {
                                val temp = File(app.cacheDir, "tv-sync-orpheon-${UUID.randomUUID()}.zip")
                                try {
                                    temp.writeBytes(fetched)
                                    val result = OrpheonRuntime.install(temp)
                                    if (result.isSuccess) installedCount++
                                } finally {
                                    temp.delete()
                                }
                            } else if (item.source.startsWith("address:")) {
                                val addr = item.source.removePrefix("address:").trim()
                                if (addr.isNotBlank()) {
                                    if (OrpheonRuntime.installFromAddress(app, addr).isSuccess) installedCount++
                                }
                            }
                        } else {
                            installedCount++
                        }
                        val edit = orpheonPrefs.edit()
                        edit.putBoolean("${item.id}:enabled", item.enabled)
                        for ((k, v) in item.settings) edit.putString("${item.id}:$k", v)
                        for ((k, v) in item.boolSettings) edit.putBoolean("${item.id}:$k", v)
                        edit.commit()
                    }
                    OrpheonRuntime.refresh()
                }

                // 4b. Sandboxed .sxt bundles installed via verified catalog + settings sync
                if (ext.bundles.isNotEmpty()) {
                    emit("Installing ${ext.bundles.size} extension bundle(s)…")
                    val host = SpotishitPlugins.host
                    val store = BundleExtensionStore(app)
                    runCatching { store.refreshCatalog(force = true) }
                    for (bundle in ext.bundles) {
                        val current = host?.bundleRepository?.findInstalled(bundle.id)
                        if (current == null || (bundle.version.isNotBlank() && current.activeVersion != bundle.version)) {
                            runCatching { store.install(bundle.id) }
                        }
                        val nowInstalled = host?.bundleRepository?.findInstalled(bundle.id)
                        if (nowInstalled != null) {
                            installedCount++
                            if (!bundle.kvJson.isNullOrBlank()) {
                                runCatching {
                                    nowInstalled.dataDir.mkdirs()
                                    File(nowInstalled.dataDir, "kv.json")
                                        .writeText(bundle.kvJson, StandardCharsets.UTF_8)
                                    host.bundleRepository.storageBrokerFor(bundle.id).reloadFromDisk()
                                }
                            }
                            runCatching { store.setEnabled(bundle.id, bundle.enabled) }
                        }
                    }
                    host?.refreshDiscoveryAndReconcile()
                }

                // Re-apply provider order after registering synced providers so ranks match phone.
                if (snapshot.providerOrder.isNotEmpty()) {
                    applyProviderOrder(app, snapshot.providerOrder)
                }

                val totalExt = ext.orpheon.size + ext.bundles.size
                steps += if (totalExt == 0) {
                    "No extra extensions on phone"
                } else {
                    "Synced $installedCount of $totalExt extension(s)"
                }
            }

            // 5. Phone download index for LAN audio streaming
            if (snapshot.streamDownloadsEnabled) {
                emit("Indexing phone downloads for Wi-Fi playback…")
                PhoneDownloadCatalog.update(app, snapshot.downloads)
                PhoneDownloadCatalog.markPhoneReachable()
                steps += "${snapshot.downloads.size} phone download(s) ready to stream"
            } else {
                PhoneDownloadCatalog.clear(app)
            }

            val updatedPhone = phone.copy(
                phoneName = snapshot.phoneName.ifBlank { phone.phoneName },
                phoneHost = snapshot.phoneHost.ifBlank { phone.phoneHost },
                phonePort = if (snapshot.phonePort in 1..65535) snapshot.phonePort else phone.phonePort,
                lastSyncMs = System.currentTimeMillis(),
                lastSyncRevision = snapshot.revision,
                streamDownloadsEnabled = snapshot.streamDownloadsEnabled,
            )
            TvSyncStore.savePairedPhone(app, updatedPhone)
            TvSyncStore.setPhoneOnline(true)

            // Warm Spotify home & library caches in background if signed in.
            if (SpotifySession.spDc(app).isNotBlank()) {
                Api.HomeCache.clear(app)
            }

            val summary = "Synced with ${updatedPhone.phoneName}"
            onProgress(
                TvSyncProgress(
                    active = false,
                    stage = summary,
                    completedSteps = steps.toList(),
                    finished = true,
                ),
            )
            summary
        }.onFailure { err ->
            Log.w(TAG, "Failed applying sync snapshot", err)
            onProgress(
                TvSyncProgress(
                    active = false,
                    stage = "Sync failed",
                    completedSteps = steps.toList(),
                    error = err.message ?: "Could not apply sync data from phone.",
                    finished = false,
                ),
            )
        }
    }

    /** Pulls a fresh snapshot from the paired phone on demand (for TV "Sync Now"). */
    suspend fun pullFromPairedPhone(context: Context): Result<String> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val phone = TvSyncStore.pairedPhone(app)
            ?: return@withContext Result.failure(IllegalStateException("No phone is paired with this TV."))
        val pairKey = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("Stored pairing key is invalid."))

        TvSyncStore.updateSyncProgress(TvSyncProgress(active = true, stage = "Connecting to ${phone.phoneName}…"))

        val path = "/v1/sync"
        var host = phone.phoneHost
        var port = phone.phonePort
        var resp = runCatching {
            TvLanHttp.execute(
                host = host,
                port = port,
                method = "GET",
                pathAndQuery = path,
                headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "GET", path),
                connectTimeoutMs = 2_000,
                readTimeoutMs = 15_000,
            )
        }.getOrNull()

        if (resp == null) {
            val relocated = TvLanDiscovery.locatePairedPhone(app, phone.pairId, pairKey)
            if (relocated != null) {
                host = relocated.first
                port = relocated.second
                TvSyncStore.updatePairedPhoneEndpoint(app, host, port)
                resp = runCatching {
                    TvLanHttp.execute(
                        host = host,
                        port = port,
                        method = "GET",
                        pathAndQuery = path,
                        headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "GET", path),
                        connectTimeoutMs = 2_000,
                        readTimeoutMs = 15_000,
                    )
                }.getOrNull()
            }
        }

        if (resp == null || !resp.isSuccessful) {
            PhoneDownloadCatalog.markPhoneUnreachable()
            val msg = "Couldn't reach ${phone.phoneName} on Wi-Fi. Open Spotishit on your phone and try again."
            TvSyncStore.updateSyncProgress(TvSyncProgress(active = false, error = msg))
            return@withContext Result.failure(IllegalStateException(msg))
        }

        val snapshot = runCatching {
            val plain = TvSyncCrypto.decryptAesGcm(pairKey, resp.body)
            TvSyncStore.json.decodeFromString<TvSyncSnapshot>(String(plain, StandardCharsets.UTF_8))
        }.getOrElse { err ->
            val msg = "Sync data from ${phone.phoneName} could not be verified: ${err.message}"
            TvSyncStore.updateSyncProgress(TvSyncProgress(active = false, error = msg))
            return@withContext Result.failure(IllegalStateException(msg))
        }

        apply(app, phone.copy(phoneHost = host, phonePort = port), snapshot)
    }

    private fun fetchOrpheonZipFromPhone(phone: PairedPhone, pairKey: ByteArray, extId: String): ByteArray? {
        val path = "/v1/orpheon/${TvLanHttp.encodeUrlComponent(extId)}.zip"
        val resp = runCatching {
            TvLanHttp.execute(
                host = phone.phoneHost,
                port = phone.phonePort,
                method = "GET",
                pathAndQuery = path,
                headers = TvLanHttp.signedHeaders(phone.pairId, pairKey, "GET", path),
                connectTimeoutMs = 2_000,
                readTimeoutMs = 20_000,
            )
        }.getOrNull() ?: return null
        if (!resp.isSuccessful || resp.body.isEmpty()) return null
        return runCatching { TvSyncCrypto.decryptAesGcm(pairKey, resp.body) }.getOrNull()
    }

    private fun applyQualityAndExtraPrefs(
        context: Context,
        qualityPrefs: Map<String, String>,
        extraBoolPrefs: Map<String, Boolean>,
    ) {
        if (qualityPrefs.isNotEmpty()) {
            val settings = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).edit()
            qualityPrefs["settings.stream_quality_wifi"]?.let { settings.putString("stream_quality_wifi", it) }
            qualityPrefs["settings.stream_quality_cellular"]?.let { settings.putString("stream_quality_cellular", it) }
            qualityPrefs["settings.download_quality"]?.let { settings.putString("download_quality", it) }
            settings.commit()
        }
        if (extraBoolPrefs.isNotEmpty()) {
            val settings = context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).edit()
            extraBoolPrefs["settings.preload_enabled"]?.let { settings.putBoolean("preload_enabled", it) }
            extraBoolPrefs["settings.skip_unavailable"]?.let {
                settings.putBoolean(PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE, it)
            }
            extraBoolPrefs["settings.spotify_playback_cache_enabled"]?.let {
                settings.putBoolean("spotify_playback_cache_enabled", it)
            }
            extraBoolPrefs["settings.auto_download_after_play_enabled"]?.let {
                settings.putBoolean("auto_download_after_play_enabled", it)
            }
            settings.commit()
            PlaybackTransitionGuard.refresh(context)
        }
    }

    private fun applyProviderOrder(context: Context, orderMap: Map<String, List<String>>) {
        val prefs = context.getSharedPreferences(
            SharedPreferencesProviderOrderingStorage.DEFAULT_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val edit = prefs.edit().clear()
        for ((key, ids) in orderMap) {
            val arr = JSONArray()
            ids.distinct().forEach { arr.put(it) }
            edit.putString(key, arr.toString())
        }
        edit.commit()
    }
}
