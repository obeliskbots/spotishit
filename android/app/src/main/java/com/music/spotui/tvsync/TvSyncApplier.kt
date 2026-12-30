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
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.extensions.BundleExtensionStore
import com.music.spotui.modes.AppModes
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.TvSyncStreamBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

    /** One snapshot is applied at a time, so an older one cannot overwrite a newer one. */
    private val applyLock = Mutex()

    suspend fun apply(
        context: Context,
        phone: PairedPhone,
        snapshot: TvSyncSnapshot,
        onProgress: (TvSyncProgress) -> Unit = { TvSyncStore.updateSyncProgress(it) },
    ): Result<String> = applyLock.withLock {
        val stored = TvSyncStore.pairedPhone(context.applicationContext) ?: phone
        if (snapshot.revision > 0L && snapshot.revision <= stored.lastSyncRevision) {
            // This snapshot was already applied, or a newer one came first.
            return@withLock Result.success(Lang.format("Synced with {}", phone.phoneName))
        }
        applySnapshot(context, phone, snapshot, onProgress)
    }

    private suspend fun applySnapshot(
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
                    SpotifySession.setSession(app, acc.spDc, acc.spKey)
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
                steps += Lang.format("Theme & choices applied ({})", themeLabel)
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
                    emit(Lang.format("Downloading {} Orpheon extension(s) from phone…", ext.orpheon.size))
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
                        ExtensionSetup.applySettings(app, item)
                    }
                    OrpheonRuntime.refresh()
                }

                // 4b. Sandboxed .sxt bundles installed via verified catalog + settings sync
                if (ext.bundles.isNotEmpty()) {
                    emit(Lang.format("Installing {} extension bundle(s)…", ext.bundles.size))
                    installedCount += ExtensionSetup.installBundles(app, ext.bundles)
                }

                // Re-apply provider order after registering synced providers so ranks match phone.
                if (snapshot.providerOrder.isNotEmpty()) {
                    applyProviderOrder(app, snapshot.providerOrder)
                }

                val totalExt = ext.orpheon.size + ext.bundles.size
                steps += if (totalExt == 0) {
                    "No extra extensions on phone"
                } else {
                    Lang.format("Synced {} of {} extension(s)", installedCount, totalExt)
                }
            }

            // 5. Phone download index for LAN audio streaming
            if (snapshot.streamDownloadsEnabled) {
                emit("Indexing phone downloads for Wi-Fi playback…")
                PhoneDownloadCatalog.update(app, snapshot.downloads)
                PhoneDownloadCatalog.markPhoneReachable()
                steps += Lang.format("{} phone download(s) ready to stream", snapshot.downloads.size)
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
            // A changed session was already retired when it was stored above; an unchanged one
            // keeps its account data.

            val summary = Lang.format("Synced with {}", updatedPhone.phoneName)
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

        TvSyncStore.updateSyncProgress(TvSyncProgress(active = true, stage = Lang.format("Connecting to {}…", phone.phoneName)))

        val path = "/v1/sync"
        var host = phone.phoneHost
        var port = phone.phonePort
        var resp = runCatching {
            TvLanHttp.askPhone(phone, pairKey, "GET", path, connectTimeoutMs = 2_000, readTimeoutMs = 15_000)
        }.getOrNull()

        if (resp == null) {
            val relocated = TvLanDiscovery.locatePairedPhone(app, phone.pairId, pairKey)
            if (relocated != null) {
                host = relocated.first
                port = relocated.second
                TvSyncStore.updatePairedPhoneEndpoint(app, host, port)
                resp = runCatching {
                    TvLanHttp.askPhone(phone, pairKey, "GET", path, 2_000, 15_000, host, port)
                }.getOrNull()
            }
        }

        if (resp == null || !resp.isSuccessful) {
            PhoneDownloadCatalog.markPhoneUnreachable()
            val msg = Lang.format("Couldn't reach {} on Wi-Fi. Open Spotishit on your phone and try again.", phone.phoneName)
            TvSyncStore.updateSyncProgress(TvSyncProgress(active = false, error = msg))
            return@withContext Result.failure(IllegalStateException(msg))
        }

        val snapshot = runCatching {
            val plain = TvSyncCrypto.decryptAesGcm(pairKey, resp.body)
            TvSyncStore.json.decodeFromString<TvSyncSnapshot>(String(plain, StandardCharsets.UTF_8))
        }.getOrElse { err ->
            val msg = Lang.format("Sync data from {} could not be verified: {}", phone.phoneName, err.message)
            TvSyncStore.updateSyncProgress(TvSyncProgress(active = false, error = msg))
            return@withContext Result.failure(IllegalStateException(msg))
        }

        apply(app, phone.copy(phoneHost = host, phonePort = port), snapshot)
    }

    private fun fetchOrpheonZipFromPhone(phone: PairedPhone, pairKey: ByteArray, extId: String): ByteArray? {
        val path = "/v1/orpheon/${TvLanHttp.encodeUrlComponent(extId)}.zip"
        val resp = runCatching {
            TvLanHttp.askPhone(phone, pairKey, "GET", path, connectTimeoutMs = 2_000, readTimeoutMs = 20_000)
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

    /** Takes over the phone's source orders, unless the listener arranged the sources on this TV. */
    internal fun applyProviderOrder(context: Context, orderMap: Map<String, List<String>>) {
        if (!TvSyncStore.hasOwnOrder(context)) ExtensionSetup.setOrder(context, orderMap)
    }
}
