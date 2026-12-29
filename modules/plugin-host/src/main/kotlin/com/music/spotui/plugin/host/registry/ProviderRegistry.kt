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
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

    /** Consecutive rate-limit reports per provider without a named wait; see [recordRateLimitCooldown]. */
    private val rateLimitStrikes = HashMap<String, Int>()

    /** When each provider last reported a rate limit, on [clockMs]. */
    private val lastRateLimitAtMs = HashMap<String, Long>()
    @Volatile
    private var cooldownsLoaded = cooldownFile == null
    private val rested = MutableStateFlow(0)

    /** Changes whenever a source has to rest, for pages that show it ([rateLimitRemainingMs]). */
    val rests: StateFlow<Int> get() = rested
    private val extraBuiltIns = linkedMapOf<String, BuiltInProvider>()

    init {
        builtInProviders.forEach { extraBuiltIns[it.providerId] = it }
    }

    /** Registers or replaces a [BuiltInProvider] dynamically after construction. */
    fun registerBuiltInProvider(provider: BuiltInProvider) {
        synchronized(cooldownLock) {
            extraBuiltIns[provider.providerId] = provider
        }
    }

    /** Unregisters a previously registered [BuiltInProvider]. */
    fun unregisterBuiltInProvider(providerId: String) {
        synchronized(cooldownLock) {
            extraBuiltIns.remove(providerId)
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
     *
     * When the provider names no wait, the host chooses one with [escalatedCooldownMs]: it starts
     * at [DEFAULT_RATE_LIMIT_COOLDOWN_MS] and doubles each time the provider reports a rate limit
     * again soon after its previous wait ended, so a service that keeps refusing every request
     * (for example one that refuses the device's current network address) is asked less and less
     * often instead of delaying every lookup. Reports that arrive while a wait is still running,
     * such as several requests that were already in flight, count once.
     */
    fun recordRateLimitCooldown(providerId: String, cooldownMs: Long) {
        synchronized(cooldownLock) {
            loadCooldownsLocked()
            val now = clockMs()
            val stillWaiting = (rateLimitUntilMs[providerId] ?: Long.MIN_VALUE) > now
            val previousAt = lastRateLimitAtMs[providerId]
            val repeated = previousAt != null && now - previousAt in 0..RATE_LIMIT_STRIKE_WINDOW_MS
            val strikes = when {
                !repeated -> 1
                stillWaiting -> rateLimitStrikes[providerId] ?: 1
                else -> (rateLimitStrikes[providerId] ?: 0) + 1
            }
            rateLimitStrikes[providerId] = strikes
            lastRateLimitAtMs[providerId] = now
            val duration = (if (cooldownMs > 0L) cooldownMs else escalatedCooldownMs(strikes))
                .coerceAtMost(MAX_RATE_LIMIT_COOLDOWN_MS)
            val until = if (now > Long.MAX_VALUE - duration) Long.MAX_VALUE else now + duration
            rateLimitUntilMs[providerId] = maxOf(rateLimitUntilMs[providerId] ?: now, until)
            saveCooldownsLocked()
            rested.value++
        }
    }

    /** Returns `true` if [providerId] is currently in a rate-limit cooldown window. */
    fun isCoolingDown(providerId: String): Boolean = rateLimitRemainingMs(providerId) > 0L

    /** True when [providerId] reported a rate limit within the last [windowMs]. */
    fun reportedRateLimitWithin(providerId: String, windowMs: Long): Boolean = synchronized(cooldownLock) {
        val at = lastRateLimitAtMs[providerId] ?: return false
        clockMs() - at in 0..windowMs
    }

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
        val file = cooldownFile
        if (file == null) {
            cooldownsLoaded = true
            return
        }
        val now = clockMs()
        val lines = runCatching {
            if (file.isFile) file.readLines() else emptyList()
        }.getOrNull() ?: return
        cooldownsLoaded = true
        lines.forEach { line ->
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
     * Returns the providers asked for [capability] at [qualityTier], in the order they are asked:
     * the sources of the tier's [lineup] (in the listener's order), less the ones that cannot be
     * asked right now (network type, rate-limit cooldown) and [excludedProviderIds]. Installed
     * sources that are not part of the lineup are not asked, except at Lossless: there the sources
     * of the High order that have no lossless tier follow after all others, so a song that no
     * lossless source delivers still plays or downloads. At High the sources that have lossless
     * audio only follow Direct when no other source is on, because nothing would play otherwise
     * where Direct is not available. At Data saver the sources without a small version of a song
     * follow the ones that have it.
     *
     * When [pinnedProviderId] is non-null, returns only that provider (if registered/enabled),
     * suppressing network and cooldown filters per pinned-track semantics, whether or not the
     * provider is part of the lineup. With [includeCoolingDown], sources in a rate-limit cooldown
     * keep their place too; a tap that follows the order exactly asks them, and one that is still
     * refusing answers at once.
     */
    fun getOrderedProviders(
        capability: ProviderCapability,
        qualityTier: String? = null,
        networkType: Int = PluginContract.NetworkType.UNKNOWN,
        pinnedProviderId: String? = null,
        excludedProviderIds: Set<String> = emptySet(),
        includeCoolingDown: Boolean = false,
    ): List<ProviderCandidate> {
        fun candidates(tier: String?) = collectEligibleCandidates(
            capability = capability,
            qualityTier = tier,
            networkType = networkType,
            pinnedProviderId = pinnedProviderId,
            ignoreTransient = includeCoolingDown,
        ).filter { it.id !in excludedProviderIds }

        fun inOrder(tier: String?): List<ProviderCandidate> {
            val indexById = lineup(capability, tier).active.withIndex().associate { it.value to it.index }
            return candidates(tier).filter { it.id in indexById }.sortedBy { indexById.getValue(it.id) }
        }

        if (pinnedProviderId != null) return candidates(qualityTier).filter { it.id == pinnedProviderId }

        val ordered = inOrder(qualityTier)
        if (capability == ProviderCapability.STREAM && qualityTier == PluginContract.Quality.DATA_SAVER) {
            return ordered.sortedBy { if (servesSmallVersions(it)) 0 else 1 }
        }
        if (qualityTier == PluginContract.Quality.HIGH &&
            lineupCandidates(capability, qualityTier).all { it.id == ProviderDefaults.DIRECT_ID }
        ) {
            val served = ordered.mapTo(HashSet()) { it.id }
            return ordered + inOrder(PluginContract.Quality.LOSSLESS).filter { it.id !in served }
        }
        if (!ProviderDefaults.isLosslessTier(qualityTier)) return ordered
        // At a lossless tier the sources that return lossless audio are asked first, in the
        // listener's order, and the others follow as a fallback in their order.
        val (lossless, compressed) = if (losslessFirst) ordered.partition { returnsLossless(it) } else ordered to emptyList()
        // The tiers above Lossless step down to Lossless first, so only that tier steps down to High.
        if (qualityTier != PluginContract.Quality.LOSSLESS) return lossless + compressed
        val listed = lineupCandidates(capability, qualityTier).mapTo(HashSet()) { it.id }
        val highOnly = getOrderedProviders(
            capability = capability,
            qualityTier = PluginContract.Quality.HIGH,
            networkType = networkType,
            excludedProviderIds = excludedProviderIds + listed,
            includeCoolingDown = includeCoolingDown,
        )
        return lossless + compressed + highOnly
    }

    /**
     * The sources of [capability] at [qualityTier] that take part in its order and the installed
     * ones that do not, by the rule of [ProviderLineup]. Every installed, enabled and approved
     * source that can serve the tier counts, whatever the network or a rate-limit cooldown allows
     * at the moment, so the lineup does not change while a source waits.
     */
    fun lineup(capability: ProviderCapability, qualityTier: String? = null): ProviderLineup.Lineup {
        val available = lineupCandidates(capability, qualityTier).map { it.id }
        return ProviderLineup.arrange(
            saved = orderingStore.getSavedOrder(capability, qualityTier),
            seed = ProviderDefaults.seedFor(capability, qualityTier),
            available = available,
            leftOut = orderingStore.getLeftOut(capability, qualityTier),
        )
    }

    /**
     * Every installed source that can serve [capability] at [qualityTier], in the default order
     * (descending [ProviderCandidate.defaultPriority], then ID), ignoring network type and
     * rate-limit cooldowns. The order screen names the sources of a lineup from this list.
     */
    fun lineupCandidates(capability: ProviderCapability, qualityTier: String? = null): List<ProviderCandidate> =
        collectEligibleCandidates(
            capability = capability,
            qualityTier = qualityTier,
            networkType = PluginContract.NetworkType.UNKNOWN,
            pinnedProviderId = null,
            ignoreTransient = true,
        ).sortedWith(compareByDescending<ProviderCandidate> { it.defaultPriority }.thenBy { it.id })

    /**
     * When true (the default), [getOrderedProviders] puts the sources that return lossless audio
     * ahead of the others at the lossless tiers, so choosing Lossless changes which source plays.
     */
    @Volatile
    var losslessFirst: Boolean = true

    /** Whether [candidate] returns lossless audio, from its manifest or the known list. */
    fun returnsLossless(candidate: ProviderCandidate): Boolean = when (candidate) {
        is ProviderCandidate.External -> ProviderDefaults.returnsLossless(candidate.id, candidate.plugin.declaresLossless)
        else -> ProviderDefaults.returnsLossless(candidate.id)
    }

    /** Whether the provider [providerId] returns lossless audio, from its manifest or the known list. */
    fun returnsLossless(providerId: String): Boolean =
        ProviderDefaults.returnsLossless(providerId, catalog.findById(providerId)?.declaresLossless)

    /** Whether [candidate] has songs in the small version that Data saver asks for. */
    fun servesSmallVersions(candidate: ProviderCandidate): Boolean = when (candidate) {
        is ProviderCandidate.External ->
            serves(qualitiesOf(candidate.plugin, candidate.cachedInfo), PluginContract.Quality.DATA_SAVER)
        else -> true
    }

    /** The quality tiers [plugin] names, or none when it leaves them open. */
    private fun qualitiesOf(plugin: DiscoveredPlugin, info: PluginInfo?): List<String> =
        info?.supportedQualities.orEmpty().ifEmpty {
            val named = info?.extras?.getString(EXTRA_SUPPORTED_QUALITY_TIERS)
            if (named.isNullOrBlank()) {
                plugin.supportedQualities
            } else {
                named.split(',', '|', ';').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { plugin.supportedQualities }
            }
        }

    private fun serves(qualities: List<String>, tier: String): Boolean =
        qualities.isEmpty() || qualities.any { it.equals(tier, ignoreCase = true) }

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
        ignoreTransient: Boolean = false,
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
                if (builtIn.pinnedOnly) continue
                if (qualityTier != null && !builtIn.supportsQuality(qualityTier)) continue
                if (networkType != PluginContract.NetworkType.UNKNOWN && !builtIn.supportsNetwork(networkType)) continue
                if (!ignoreTransient && isCoolingDown(builtIn.providerId)) continue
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
                val qualities = qualitiesOf(plugin, cachedInfo)
                if (capability == ProviderCapability.STREAM &&
                    !ProviderDefaults.supportsPlaybackTier(plugin.pluginId, qualityTier)
                ) continue
                // A source whose smallest version is High still plays a song at Data saver when no other has it.
                val standsIn = capability == ProviderCapability.STREAM &&
                    qualityTier == PluginContract.Quality.DATA_SAVER && serves(qualities, PluginContract.Quality.HIGH)
                if (qualityTier != null && !serves(qualities, qualityTier) && !standsIn) continue
                if (!ignoreTransient && isCoolingDown(plugin.pluginId)) continue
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

        /** Longest wait the host chooses itself for a provider that names none: 30 minutes. */
        const val MAX_ESCALATED_RATE_LIMIT_COOLDOWN_MS: Long = 30L * 60L * 1000L

        /**
         * A rate-limit report counts as a repeat of the previous one when it arrives within this
         * time of it: twice the longest chosen wait, so a provider asked again right after a
         * 30-minute wait is still treated as refusing.
         */
        const val RATE_LIMIT_STRIKE_WINDOW_MS: Long = 2L * MAX_ESCALATED_RATE_LIMIT_COOLDOWN_MS

        /**
         * The wait chosen for the [strikes]-th consecutive rate-limit report without a named
         * wait: 30 s, 1, 2, 4, 8 and 16 minutes, then [MAX_ESCALATED_RATE_LIMIT_COOLDOWN_MS].
         */
        fun escalatedCooldownMs(strikes: Int): Long {
            val doublings = (strikes - 1).coerceIn(0, 16)
            return (DEFAULT_RATE_LIMIT_COOLDOWN_MS shl doublings).coerceAtMost(MAX_ESCALATED_RATE_LIMIT_COOLDOWN_MS)
        }

        /** Longest cooldown the host keeps for one report: 24 hours. */
        const val MAX_RATE_LIMIT_COOLDOWN_MS: Long = 24L * 60L * 60L * 1000L

        /**
         * Optional comma-separated quality tiers inside [PluginInfo.extras] if a plugin
         * chooses to advertise supported tiers (`"128,320,lossless,hires,atmos"`).
         */
        const val EXTRA_SUPPORTED_QUALITY_TIERS: String = "spotishit.plugin.quality_tiers"
    }
}
