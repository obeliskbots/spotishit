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
package com.music.spotui.plugin.host.trust

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * Persistence backend for [PluginTrustRecord] entries.
 */
interface PluginTrustStorage {
    fun loadAll(): Map<String, PluginTrustRecord>
    fun saveRecord(record: PluginTrustRecord)
    fun deleteRecord(packageName: String)
}

/**
 * In-memory [PluginTrustStorage] suitable for unit tests.
 */
class InMemoryPluginTrustStorage : PluginTrustStorage {
    private val map = linkedMapOf<String, PluginTrustRecord>()

    override fun loadAll(): Map<String, PluginTrustRecord> = map.toMap()

    override fun saveRecord(record: PluginTrustRecord) {
        map[record.packageName] = record
    }

    override fun deleteRecord(packageName: String) {
        map.remove(packageName)
    }
}

/**
 * Private [SharedPreferences]-backed [PluginTrustStorage]. Holds no static Context reference.
 */
class SharedPreferencesTrustStorage(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : PluginTrustStorage {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun loadAll(): Map<String, PluginTrustRecord> {
        val out = linkedMapOf<String, PluginTrustRecord>()
        for ((key, raw) in prefs.all) {
            if (!key.startsWith(KEY_PREFIX) || raw !is String) continue
            val packageName = key.removePrefix(KEY_PREFIX)
            val parsed = decode(packageName, raw) ?: continue
            out[packageName] = parsed
        }
        return out
    }

    override fun saveRecord(record: PluginTrustRecord) {
        prefs.edit()
            .putString(KEY_PREFIX + record.packageName, encode(record))
            .apply()
    }

    override fun deleteRecord(packageName: String) {
        prefs.edit()
            .remove(KEY_PREFIX + packageName)
            .apply()
    }

    private fun encode(record: PluginTrustRecord): String {
        val json = JSONObject().apply {
            put("packageName", record.packageName)
            put("signingCertSha256", record.signingCertSha256)
            put("approvedCapabilities", record.approvedCapabilities)
            put("approvedAtEpochMs", record.approvedAtEpochMs)
            put("enabled", record.enabled)
            put("dangerousApproved", record.dangerousApproved)
            if (record.dangerousGrantedAtEpochMs != null) {
                put("dangerousGrantedAtEpochMs", record.dangerousGrantedAtEpochMs)
            }
            put("revokedDueToCertChange", record.revokedDueToCertChange)
        }
        return json.toString()
    }

    private fun decode(packageName: String, raw: String): PluginTrustRecord? {
        return try {
            val json = JSONObject(raw)
            PluginTrustRecord(
                packageName = json.optString("packageName", packageName).ifBlank { packageName },
                signingCertSha256 = json.optString("signingCertSha256", ""),
                approvedCapabilities = json.optInt("approvedCapabilities", 0),
                approvedAtEpochMs = json.optLong("approvedAtEpochMs", 0L),
                enabled = json.optBoolean("enabled", false),
                dangerousApproved = json.optBoolean("dangerousApproved", false),
                dangerousGrantedAtEpochMs = if (json.has("dangerousGrantedAtEpochMs") && !json.isNull("dangerousGrantedAtEpochMs")) {
                    json.optLong("dangerousGrantedAtEpochMs")
                } else {
                    null
                },
                revokedDueToCertChange = json.optBoolean("revokedDueToCertChange", false),
            )
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        const val DEFAULT_PREFS_NAME: String = "spotishit_plugin_trust"
        private const val KEY_PREFIX: String = "trust_"
    }
}
