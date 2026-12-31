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
import com.music.spotui.plugin.api.PluginContract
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

    /** Saved order and removed sources read together, so one lineup sees one saved state. */
    data class SavedLineup(val order: List<String>?, val leftOut: Set<String>)

    fun getLineup(capability: ProviderCapability, qualityTier: String? = null): SavedLineup = synchronized(lock) {
        SavedLineup(getSavedOrder(capability, qualityTier), getLeftOut(capability, qualityTier))
    }

    /** Sets the user-preferred provider order for [capability] (and optional [qualityTier]). */
    fun setProviderOrder(
        capability: ProviderCapability,
        providerIds: List<String>,
        qualityTier: String? = null,
    ) {
        synchronized(lock) {
            storage.setOrder(storageKey(capability, orderTier(capability, qualityTier)), providerIds.distinct())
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
        getSavedOrder(capability, qualityTier)?.let { return it }
        ProviderDefaults.seedFor(capability, qualityTier).takeIf { it.isNotEmpty() }
    }

    /**
     * Returns the order the listener saved for [capability] at [qualityTier], falling back to the
     * capability-wide order, or null when neither was saved (the [ProviderDefaults] seed applies).
     */
    fun getSavedOrder(capability: ProviderCapability, qualityTier: String? = null): List<String>? = synchronized(lock) {
        val tier = orderTier(capability, qualityTier)
        if (!tier.isNullOrBlank()) {
            storage.getOrder(storageKey(capability, tier))?.let { return it }
        }
        storage.getOrder(storageKey(capability, null))
    }

    /**
     * Sources the listener removed from the order of [capability] at [qualityTier] (see
     * [ProviderLineup]). They stay installed but are not asked at that tier until added back.
     */
    fun getLeftOut(capability: ProviderCapability, qualityTier: String? = null): Set<String> = synchronized(lock) {
        val tier = orderTier(capability, qualityTier)
        if (!tier.isNullOrBlank()) {
            storage.getOrder(leftOutKey(capability, tier))?.toSet()?.let { return it }
        }
        storage.getOrder(leftOutKey(capability, null))?.toSet().orEmpty()
    }

    /**
     * The tier whose order applies at [qualityTier]. The listener arranges one order for playing
     * compressed audio, that of High; Data saver asks the same sources for their small version.
     */
    private fun orderTier(capability: ProviderCapability, qualityTier: String?): String? =
        if (capability == ProviderCapability.STREAM && qualityTier == PluginContract.Quality.DATA_SAVER) {
            PluginContract.Quality.HIGH
        } else {
            qualityTier
        }

    /**
     * Saves the sources asked at [qualityTier] for [capability] ([order]) together with the
     * installed sources the listener keeps out of it ([leftOut]), as one change.
     */
    fun setLineup(
        capability: ProviderCapability,
        order: List<String>,
        leftOut: Collection<String>,
        qualityTier: String? = null,
    ) {
        synchronized(lock) {
            val tier = orderTier(capability, qualityTier)
            val kept = order.distinct()
            storage.setOrder(storageKey(capability, tier), kept)
            storage.setOrder(leftOutKey(capability, tier), leftOut.distinct().filter { it !in kept })
        }
    }

    /** Forgets the saved order and the removed sources of [capability] at [qualityTier], so the seed applies again. */
    fun resetLineup(capability: ProviderCapability, qualityTier: String? = null) {
        synchronized(lock) {
            val tier = orderTier(capability, qualityTier)
            storage.clearOrder(storageKey(capability, tier))
            storage.clearOrder(leftOutKey(capability, tier))
        }
    }

    /**
     * Places a newly installed [providerId] in every saved order for [capability] that does not
     * list it yet: the capability-wide order and the order of each tier in [qualityTiers]. It goes
     * right before [before] when that provider is listed after [after] (or [after] is absent), else
     * right after [after], else at the end. Saved orders that already list [providerId] are left as
     * the user arranged them, and tiers with no saved order keep using the [ProviderDefaults] seed.
     * An order that lists [providerId] among its removed sources is not changed either.
     *
     * @return the number of saved orders that changed.
     */
    fun placeNewProvider(
        capability: ProviderCapability,
        providerId: String,
        after: String,
        before: String,
        qualityTiers: Collection<String>,
    ): Int = synchronized(lock) {
        var changed = 0
        val seen = HashSet<String>()
        for (requestedTier in listOf<String?>(null) + qualityTiers) {
            val tier = orderTier(capability, requestedTier)
            val key = storageKey(capability, tier)
            if (!seen.add(key)) continue
            val saved = storage.getOrder(key) ?: continue
            if (providerId in saved) continue
            if (providerId in (storage.getOrder(leftOutKey(capability, tier)) ?: emptyList())) continue
            storage.setOrder(key, placed(saved, providerId, after, before))
            changed++
        }
        changed
    }

    private fun leftOutKey(capability: ProviderCapability, qualityTier: String?): String =
        storageKey(capability, qualityTier) + "_left_out"

    private fun storageKey(capability: ProviderCapability, qualityTier: String?): String =
        if (qualityTier.isNullOrBlank()) {
            "cap_${capability.name}"
        } else {
            "cap_${capability.name}_tier_${qualityTier.lowercase()}"
        }

    internal companion object {
        /** Returns [order] with [providerId] inserted by the rule described on [placeNewProvider]. */
        fun placed(order: List<String>, providerId: String, after: String, before: String): List<String> {
            val out = order.filter { it != providerId }.toMutableList()
            val afterAt = out.indexOf(after)
            val beforeAt = out.indexOf(before)
            val at = when {
                beforeAt >= 0 && beforeAt > afterAt -> beforeAt
                afterAt >= 0 -> afterAt + 1
                else -> out.size
            }
            out.add(at, providerId)
            return out
        }
    }
}
