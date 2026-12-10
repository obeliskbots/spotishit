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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Entry in an ordered capability chain, representing either an external plugin or an
 * opaque [BuiltInProvider].
 */
sealed class ProviderCandidate {
    abstract val id: String
    abstract val displayName: String
    abstract val defaultPriority: Int

    data class External(
        val plugin: DiscoveredPlugin,
        val cachedInfo: PluginInfo?,
        val approvedCapabilities: Int,
    ) : ProviderCandidate() {
        override val id: String get() = plugin.pluginId
        override val displayName: String get() = cachedInfo?.displayName?.ifBlank { plugin.displayName } ?: plugin.displayName
        override val defaultPriority: Int get() = cachedInfo?.defaultPriority ?: plugin.defaultPriority
    }

    data class BuiltIn(
        val provider: BuiltInProvider,
    ) : ProviderCandidate() {
        override val id: String get() = provider.providerId
        override val displayName: String get() = provider.displayName
        override val defaultPriority: Int get() = provider.defaultPriority
    }

    companion object {
        const val DEFAULT_PLUGIN_PRIORITY: Int = 100
    }
}

/**
 * Resolves ordered provider lists per [ProviderCapability] and optional quality tier,
 * applying user ordering, capability flags, default priorities, network compatibility,
 * and rate-limit cooldowns.
 */
class ProviderRegistry(
    private val catalog: PluginCatalog,
    private val trustStore: PluginTrustStore,
    private val orderingStore: ProviderOrderingStore = ProviderOrderingStore(),
    private val builtInProviders: List<BuiltInProvider> = emptyList(),
    private val cachedInfoProvider: (String) -> PluginInfo? = { null },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val dangerousModeLoadedProvider: (String) -> Boolean = { false },
    /**
     * Optional file that keeps rate-limit cooldowns across process restarts, so a provider
     * that asked the host to wait is not asked again as soon as the app starts. One line per
     * provider: `<providerId>` and `<untilEpochMs>` separated by a tab.
     */
    private val cooldownFile: File? = null,
) {
    private val cooldownLock = Any()
    private val rateLimitUntilMs = linkedMapOf<String, Long>()
    @Volatile
    private var cooldownsLoaded = cooldownFile == null
    private val extraBuiltIns = linkedMapOf<String, BuiltInProvider>()
    private val mutableProviderRevision = MutableStateFlow(0L)

    /** Changes whenever a built-in provider is registered or removed. */
    val providerRevision: StateFlow<Long> = mutableProviderRevision.asStateFlow()

    init {
        builtInProviders.forEach { extraBuiltIns[it.providerId] = it }
    }

    /** Registers or replaces a [BuiltInProvider] dynamically after construction. */
    fun registerBuiltInProvider(provider: BuiltInProvider) {
        synchronized(cooldownLock) {
            extraBuiltIns[provider.providerId] = provider
            mutableProviderRevision.value++
        }
    }

    /** Unregisters a previously registered [BuiltInProvider]. */
    fun unregisterBuiltInProvider(providerId: String) {
        synchronized(cooldownLock) {
            if (extraBuiltIns.remove(providerId) != null) mutableProviderRevision.value++
        }
    }

    /** Returns a snapshot of all currently registered built-in providers. */
    fun listBuiltInProviders(): List<BuiltInProvider> = synchronized(cooldownLock) {
        extraBuiltIns.values.toList()
    }

    /**
     * Marks [providerId] as rate-limited until `now + cooldownMs`. The wait the provider asked
     * for is kept as given, up to [MAX_RATE_LIMIT_COOLDOWN_MS]; a shorter later report never
     * shortens a longer wait that is still running.
     */
    fun recordRateLimitCooldown(providerId: String, cooldownMs: Long) {
        val duration = (if (cooldownMs > 0L) cooldownMs else DEFAULT_RATE_LIMIT_COOLDOWN_MS)
            .coerceAtMost(MAX_RATE_LIMIT_COOLDOWN_MS)
        synchronized(cooldownLock) {
            loadCooldownsLocked()
            val now = clockMs()
            val until = if (now > Long.MAX_VALUE - duration) Long.MAX_VALUE else now + duration
            rateLimitUntilMs[providerId] = maxOf(rateLimitUntilMs[providerId] ?: now, until)
            saveCooldownsLocked()
        }
    }

    /** Clears any active cooldown for [providerId]. */
    fun clearCooldown(providerId: String) {
        synchronized(cooldownLock) {
            loadCooldownsLocked()
            if (rateLimitUntilMs.remove(providerId) != null) saveCooldownsLocked()
        }
    }

    /** Returns `true` if [providerId] is currently in a rate-limit cooldown window. */
    fun isCoolingDown(providerId: String): Boolean = rateLimitRemainingMs(providerId) > 0L

    /** Milliseconds left in the rate-limit cooldown of [providerId], or 0 when none is active. */
    fun rateLimitRemainingMs(providerId: String): Long = synchronized(cooldownLock) {
        loadCooldownsLocked()
        val until = rateLimitUntilMs[providerId] ?: return 0L
        val now = clockMs()
        if (now >= until) {
            rateLimitUntilMs.remove(providerId)
            saveCooldownsLocked()
            0L
        } else {
            until - now
        }
    }

    private fun loadCooldownsLocked() {
        if (cooldownsLoaded) return
        cooldownsLoaded = true
        val file = cooldownFile ?: return
        val now = clockMs()
        runCatching {
            if (!file.isFile) return
            file.readLines().forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 2) return@forEach
                val id = parts[0].trim()
                val until = parts[1].trim().toLongOrNull() ?: return@forEach
                if (id.isEmpty() || until <= now) return@forEach
                // A value further ahead than the cap (for example after a clock change) is
                // clamped rather than trusted.
                val bounded = minOf(until, now + MAX_RATE_LIMIT_COOLDOWN_MS)
                rateLimitUntilMs[id] = maxOf(rateLimitUntilMs[id] ?: 0L, bounded)
            }
        }
    }

    private fun saveCooldownsLocked() {
        val file = cooldownFile ?: return
        val now = clockMs()
        val live = rateLimitUntilMs.filterValues { it > now }
        runCatching {
            if (live.isEmpty()) {
                file.delete()
            } else {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(live.entries.joinToString("\n") { "${it.key}\t${it.value}" })
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
    }

    /**
     * Returns all eligible providers for [capability], ordered by:
     * 1. User ordering for `(capability, qualityTier)` or `(capability, null)` if configured.
     * 2. Remaining eligible providers sorted by descending [ProviderCandidate.defaultPriority],
     *    then ascending [ProviderCandidate.id] for deterministic tie-breaking.
     *
     * When [pinnedProviderId] is non-null, returns only that provider (if registered/enabled),
     * suppressing network and cooldown filters per pinned-track semantics.
     */
    fun getOrderedProviders(
        capability: ProviderCapability,
        qualityTier: String? = null,
        networkType: Int = PluginContract.NetworkType.UNKNOWN,
        pinnedProviderId: String? = null,
        excludedProviderIds: Set<String> = emptySet(),
    ): List<ProviderCandidate> {
        val allCandidates = collectEligibleCandidates(
            capability = capability,
            qualityTier = qualityTier,
            networkType = networkType,
            pinnedProviderId = pinnedProviderId,
        ).filter { it.id !in excludedProviderIds }
        if (pinnedProviderId != null) {
            return allCandidates.filter { it.id == pinnedProviderId }
        }

        val preferredIds = orderingStore.getPreferredOrder(capability, qualityTier).orEmpty()
        val indexById = preferredIds.withIndex().associate { it.value to it.index }

        return allCandidates.sortedWith { a, b ->
            val aIdx = indexById[a.id]
            val bIdx = indexById[b.id]
            when {
                aIdx != null && bIdx != null -> aIdx.compareTo(bIdx)
                aIdx != null -> -1
                bIdx != null -> 1
                else -> {
                    val prioCmp = b.defaultPriority.compareTo(a.defaultPriority)
                    if (prioCmp != 0) prioCmp else a.id.compareTo(b.id)
                }
            }
        }
    }

    /** Looks up a specific eligible candidate by [providerId], regardless of ordering. */
    fun findCandidate(providerId: String): ProviderCandidate? {
        val catalogPlugin = catalog.findById(providerId)
        if (catalogPlugin != null) {
            if (!isCatalogPluginEligible(catalogPlugin)) return null
            synchronized(cooldownLock) {
                extraBuiltIns[providerId]?.let { return ProviderCandidate.BuiltIn(it) }
            }
            return ProviderCandidate.External(
                plugin = catalogPlugin,
                cachedInfo = cachedInfoProvider(catalogPlugin.pluginId),
                approvedCapabilities = trustStore.approvedCapabilitiesFor(catalogPlugin),
            )
        }
        synchronized(cooldownLock) {
            extraBuiltIns[providerId]?.let { return ProviderCandidate.BuiltIn(it) }
        }
        return null
    }

    private fun isCatalogPluginEligible(
        plugin: DiscoveredPlugin,
        capability: ProviderCapability? = null,
    ): Boolean {
        if (!trustStore.isPluginEnabled(plugin)) return false
        val approved = trustStore.approvedCapabilitiesFor(plugin)
        if (capability != null) {
            if ((approved and capability.contractFlag) == 0) return false
        } else if (approved == 0) {
            return false
        }
        if (plugin.requestsInProcessExecution &&
            (!trustStore.isDangerousModeApproved(plugin) || !dangerousModeLoadedProvider(plugin.pluginId))
        ) {
            return false
        }
        return true
    }

    private fun collectEligibleCandidates(
        capability: ProviderCapability,
        qualityTier: String?,
        networkType: Int,
        pinnedProviderId: String?,
    ): List<ProviderCandidate> {
        val isPinnedMode = pinnedProviderId != null
        val out = mutableListOf<ProviderCandidate>()

        val builtIns = synchronized(cooldownLock) { extraBuiltIns.values.toList() }
        val eligibleBuiltIns = builtIns.filter { builtIn ->
            if (capability !in builtIn.capabilities) return@filter false
            val catalogPlugin = catalog.findById(builtIn.providerId)
            catalogPlugin == null || isCatalogPluginEligible(catalogPlugin, capability)
        }
        val dangerousEngineIds = eligibleBuiltIns.mapTo(mutableSetOf()) { it.providerId }
        for (builtIn in eligibleBuiltIns) {
            if (!isPinnedMode) {
                if (qualityTier != null && !builtIn.supportsQuality(qualityTier)) continue
                if (networkType != PluginContract.NetworkType.UNKNOWN && !builtIn.supportsNetwork(networkType)) continue
                if (isCoolingDown(builtIn.providerId)) continue
            }
            out += ProviderCandidate.BuiltIn(builtIn)
        }

        val seenPluginIds = mutableSetOf<String>()
        val orderedCatalog = catalog.plugins.value.sortedBy { if (it.isSandboxedBundle) 0 else 1 }
        for (plugin in orderedCatalog) {
            if (!isCatalogPluginEligible(plugin, capability)) continue
            if (plugin.pluginId in dangerousEngineIds) continue
            if (!seenPluginIds.add(plugin.pluginId)) continue
            val approved = trustStore.approvedCapabilitiesFor(plugin)

            val cachedInfo = cachedInfoProvider(plugin.pluginId)
            if (!isPinnedMode) {
                if (networkType == PluginContract.NetworkType.WIFI && !(cachedInfo?.supportsWifi ?: plugin.supportsWifi)) continue
                if (networkType == PluginContract.NetworkType.CELLULAR && !(cachedInfo?.supportsCellular ?: plugin.supportsCellular)) continue
                val qualities = cachedInfo?.supportedQualities.orEmpty().ifEmpty {
                    cachedInfo?.extras?.getString(EXTRA_SUPPORTED_QUALITY_TIERS)
                        .orEmpty().split(',', '|', ';').map { it.trim() }.filter { it.isNotEmpty() }
                        .ifEmpty { plugin.supportedQualities }
                }
                if (capability == ProviderCapability.STREAM &&
                    !ProviderDefaults.supportsPlaybackTier(plugin.pluginId, qualityTier)
                ) continue
                if (qualityTier != null && qualities.isNotEmpty() && qualities.none { it.equals(qualityTier, true) }) continue
                if (isCoolingDown(plugin.pluginId)) continue
            }

            out += ProviderCandidate.External(
                plugin = plugin,
                cachedInfo = cachedInfo,
                approvedCapabilities = approved,
            )
        }
        return out
    }

    companion object {
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS: Long = 30_000L

        /** Longest cooldown the host keeps for one report: 24 hours. */
        const val MAX_RATE_LIMIT_COOLDOWN_MS: Long = 24L * 60L * 60L * 1000L

        /**
         * Optional comma-separated quality tiers inside [PluginInfo.extras] if a plugin
         * chooses to advertise supported tiers (`"128,320,lossless,hires,atmos"`).
         */
        const val EXTRA_SUPPORTED_QUALITY_TIERS: String = "spotishit.plugin.quality_tiers"
    }
}
