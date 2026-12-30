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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Persistent storage and observable state for Spotishit Mobile ↔ Spotishit TV pairing.
 *
 * Keeps the paired phone record on TV, the list of paired TVs and sync toggles on Mobile, and a
 * reactive [themeRevision] counter so the TV Compose shell immediately repaints when a theme or
 * look update arrives from the phone.
 */
object TvSyncStore {

    private const val PREFS = "spotishit_tv_sync"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_PAIRED_PHONE = "paired_phone"
    private const val KEY_PAIRED_TVS = "paired_tvs"
    private const val KEY_MOBILE_OPTIONS = "mobile_options"
    private const val KEY_SYNC_REVISION = "sync_revision"
    private const val KEY_TV_DARK_MODE_DEFAULT = "tv_dark_mode_default"
    private const val KEY_TV_STREAM_FROM_PHONE = "tv_stream_from_phone"
    private const val KEY_OWN_ORDER = "tv_own_order"
    private const val KEY_PHONE_DOWNLOADS = "phone_downloads_cache"

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val _themeRevision = MutableStateFlow(0)

    /** Increments whenever synced theme or look preferences change on TV. */
    val themeRevision: StateFlow<Int> = _themeRevision.asStateFlow()

    private val _pairedPhone = MutableStateFlow<PairedPhone?>(null)

    /** Currently paired phone on TV, or null when unpaired. */
    val pairedPhoneFlow: StateFlow<PairedPhone?> = _pairedPhone.asStateFlow()

    private val _pairedTvs = MutableStateFlow<List<PairedTv>>(emptyList())

    /** Paired TVs stored on the mobile device. */
    val pairedTvsFlow: StateFlow<List<PairedTv>> = _pairedTvs.asStateFlow()

    private val _syncProgress = MutableStateFlow(TvSyncProgress())

    /** Live progress while TV applies a pairing or sync snapshot. */
    val syncProgress: StateFlow<TvSyncProgress> = _syncProgress.asStateFlow()

    private val _phoneOnline = MutableStateFlow(false)

    /** Whether the paired phone answered a recent LAN health check. */
    val phoneOnline: StateFlow<Boolean> = _phoneOnline.asStateFlow()

    fun bumpThemeRevision() {
        _themeRevision.update { it + 1 }
    }

    fun updateSyncProgress(progress: TvSyncProgress) {
        _syncProgress.value = progress
    }

    private val _phoneChecked = MutableStateFlow(false)

    /** True once the paired phone's reachability was checked in this process. */
    val phoneChecked: StateFlow<Boolean> = _phoneChecked.asStateFlow()

    private val _phoneCommands = MutableStateFlow(0)

    /** Grows with each command or question the paired phone sends to this TV. */
    val phoneCommands: StateFlow<Int> = _phoneCommands.asStateFlow()

    /** Records a command of the paired phone, which is reachable then. */
    fun phoneCommandArrived() {
        setPhoneOnline(true)
        _phoneCommands.update { it + 1 }
    }

    fun setPhoneOnline(online: Boolean) {
        _phoneOnline.value = online
        _phoneChecked.value = true
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Stable per-install identifier for this phone or TV. */
    fun deviceId(context: Context): String {
        val p = prefs(context)
        val existing = p.getString(KEY_DEVICE_ID, null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val created = UUID.randomUUID().toString()
        p.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    fun pairedPhone(context: Context): PairedPhone? {
        val raw = prefs(context).getString(KEY_PAIRED_PHONE, null)
        val parsed = raw?.let { runCatching { json.decodeFromString<PairedPhone>(it) }.getOrNull() }
        if (_pairedPhone.value != parsed) _pairedPhone.value = parsed
        return parsed
    }

    fun savePairedPhone(context: Context, phone: PairedPhone?) {
        val editor = prefs(context).edit()
        if (phone == null) {
            editor.remove(KEY_PAIRED_PHONE)
            editor.remove(KEY_PHONE_DOWNLOADS)
        } else {
            editor.putString(KEY_PAIRED_PHONE, json.encodeToString(phone))
        }
        editor.apply()
        _pairedPhone.value = phone
        if (phone == null) _phoneOnline.value = false
    }

    fun updatePairedPhoneEndpoint(context: Context, host: String, port: Int) {
        val existing = pairedPhone(context) ?: return
        if (existing.phoneHost == host && existing.phonePort == port) return
        savePairedPhone(context, existing.copy(phoneHost = host, phonePort = port))
    }

    fun pairedTvs(context: Context): List<PairedTv> {
        val raw = prefs(context).getString(KEY_PAIRED_TVS, null)
        val parsed = raw?.let { runCatching { json.decodeFromString<List<PairedTv>>(it) }.getOrNull() }
            .orEmpty()
        if (_pairedTvs.value != parsed) _pairedTvs.value = parsed
        return parsed
    }

    fun upsertPairedTv(context: Context, tv: PairedTv) {
        val updated = pairedTvs(context)
            .filterNot { it.pairId == tv.pairId || (tv.tvDeviceId.isNotBlank() && it.tvDeviceId == tv.tvDeviceId) } + tv
        prefs(context).edit().putString(KEY_PAIRED_TVS, json.encodeToString(updated)).apply()
        _pairedTvs.value = updated
    }

    fun removePairedTv(context: Context, pairId: String) {
        val updated = pairedTvs(context).filterNot { it.pairId == pairId }
        prefs(context).edit().putString(KEY_PAIRED_TVS, json.encodeToString(updated)).apply()
        _pairedTvs.value = updated
    }

    fun findPairedTvByPairId(context: Context, pairId: String): PairedTv? =
        pairedTvs(context).firstOrNull { it.pairId == pairId }

    fun mobileSyncOptions(context: Context): MobileSyncOptions {
        val raw = prefs(context).getString(KEY_MOBILE_OPTIONS, null)
        return raw?.let { runCatching { json.decodeFromString<MobileSyncOptions>(it) }.getOrNull() }
            ?: MobileSyncOptions()
    }

    fun saveMobileSyncOptions(context: Context, options: MobileSyncOptions) {
        prefs(context).edit().putString(KEY_MOBILE_OPTIONS, json.encodeToString(options)).apply()
    }

    @Synchronized
    fun nextSyncRevision(context: Context): Long {
        val p = prefs(context)
        val next = p.getLong(KEY_SYNC_REVISION, 0L) + 1L
        p.edit().putLong(KEY_SYNC_REVISION, next).apply()
        return next
    }

    fun currentSyncRevision(context: Context): Long =
        prefs(context).getLong(KEY_SYNC_REVISION, 0L)

    fun isTvDarkModeDefault(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TV_DARK_MODE_DEFAULT, false)

    fun setTvDarkModeDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TV_DARK_MODE_DEFAULT, enabled).apply()
    }

    /** Whether the source order was changed on this TV; a sync then leaves it as it is. */
    fun hasOwnOrder(context: Context): Boolean = prefs(context).getBoolean(KEY_OWN_ORDER, false)

    fun setOwnOrder(context: Context, own: Boolean) {
        prefs(context).edit().putBoolean(KEY_OWN_ORDER, own).apply()
    }

    fun isTvStreamFromPhoneEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TV_STREAM_FROM_PHONE, true)

    fun setTvStreamFromPhoneEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TV_STREAM_FROM_PHONE, enabled).apply()
    }

    fun saveCachedPhoneDownloads(context: Context, entries: List<RemoteDownloadEntry>) {
        prefs(context).edit().putString(KEY_PHONE_DOWNLOADS, json.encodeToString(entries)).apply()
    }

    fun loadCachedPhoneDownloads(context: Context): List<RemoteDownloadEntry> {
        val raw = prefs(context).getString(KEY_PHONE_DOWNLOADS, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<RemoteDownloadEntry>>(raw) }.getOrDefault(emptyList())
    }
}
