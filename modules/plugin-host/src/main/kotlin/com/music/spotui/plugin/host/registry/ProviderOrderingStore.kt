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
package com.music.spotui.plugin.host.registry

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * Storage abstraction for user-defined provider priority lists per capability and per quality tier.
 */
interface ProviderOrderingStorage {
    fun getOrder(key: String): List<String>?
    fun setOrder(key: String, providerIds: List<String>)
    fun clearOrder(key: String)
}

/**
 * In-memory [ProviderOrderingStorage] for unit tests.
 */
class InMemoryProviderOrderingStorage : ProviderOrderingStorage {
    private val map = linkedMapOf<String, List<String>>()

    override fun getOrder(key: String): List<String>? = map[key]

    override fun setOrder(key: String, providerIds: List<String>) {
        map[key] = providerIds.toList()
    }

    override fun clearOrder(key: String) {
        map.remove(key)
    }
}

/**
 * Private [SharedPreferences]-backed [ProviderOrderingStorage].
 */
class SharedPreferencesProviderOrderingStorage(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : ProviderOrderingStorage {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getOrder(key: String): List<String>? {
        val raw = prefs.getString(key, null) ?: return null
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i)
                    if (item.isNotBlank()) add(item)
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun setOrder(key: String, providerIds: List<String>) {
        val arr = JSONArray().apply {
            providerIds.forEach(::put)
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    override fun clearOrder(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        const val DEFAULT_PREFS_NAME: String = "spotishit_provider_ordering"
    }
}

/**
 * Manages persisted user provider ordering per [ProviderCapability] and optional per-quality-tier
 * overrides.
 */
class ProviderOrderingStore(
    private val storage: ProviderOrderingStorage = InMemoryProviderOrderingStorage(),
) {
    constructor(context: Context) : this(SharedPreferencesProviderOrderingStorage(context.applicationContext))

    private val lock = Any()

    /** Sets the user-preferred provider order for [capability] (and optional [qualityTier]). */
    fun setProviderOrder(
        capability: ProviderCapability,
        providerIds: List<String>,
        qualityTier: String? = null,
    ) {
        synchronized(lock) {
            storage.setOrder(storageKey(capability, qualityTier), providerIds.distinct())
        }
    }

    /** Clears any user override for [capability] (and optional [qualityTier]), reverting to defaults. */
    fun clearProviderOrder(capability: ProviderCapability, qualityTier: String? = null) {
        synchronized(lock) {
            storage.clearOrder(storageKey(capability, qualityTier))
        }
    }

    /**
     * Returns the configured order for [capability] and [qualityTier]. If a quality-specific
     * override is absent, falls back to the capability-wide order. When the user has saved neither,
     * returns the [ProviderDefaults] seed for the capability and tier, or `null` if there is no seed.
     */
    fun getPreferredOrder(
        capability: ProviderCapability,
        qualityTier: String? = null,
    ): List<String>? = synchronized(lock) {
        if (!qualityTier.isNullOrBlank()) {
            storage.getOrder(storageKey(capability, qualityTier))?.let { return it }
        }
        storage.getOrder(storageKey(capability, null))?.let { return it }
        ProviderDefaults.seedFor(capability, qualityTier).takeIf { it.isNotEmpty() }
    }

    private fun storageKey(capability: ProviderCapability, qualityTier: String?): String =
        if (qualityTier.isNullOrBlank()) {
            "cap_${capability.name}"
        } else {
            "cap_${capability.name}_tier_${qualityTier.lowercase()}"
        }
}
