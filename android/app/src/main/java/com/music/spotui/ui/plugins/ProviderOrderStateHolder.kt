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
package com.music.spotui.ui.plugins

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/** The two independent provider chains shown on the order screen. */
enum class ProviderOrderScope(
    val capability: ProviderCapability,
    val titleKey: String,
) {
    PLAYBACK(ProviderCapability.STREAM, "Playback"),
    DOWNLOADS(ProviderCapability.DOWNLOAD, "Downloads"),
}

/** One quality tier accepted by [com.music.spotui.plugin.api.PluginContract.Quality]. */
data class ProviderQualityTier(val value: String, val labelKey: String)

/** Quality tiers offered by the provider order screen. */
object ProviderQualityTiers {
    val all: List<ProviderQualityTier> = listOf(
        ProviderQualityTier(PluginContract.Quality.DATA_SAVER, "Data saver (128 kbps)"),
        ProviderQualityTier(PluginContract.Quality.HIGH, "High (320 kbps)"),
        ProviderQualityTier(PluginContract.Quality.LOSSLESS, "Lossless"),
        ProviderQualityTier(PluginContract.Quality.HIRES, "Hi-Res"),
        ProviderQualityTier(PluginContract.Quality.ATMOS, "Dolby Atmos"),
    )

    /** Default tier shown when the screen opens. */
    val default: ProviderQualityTier = all.first { it.value == PluginContract.Quality.HIGH }

    /** Returns the display label key for [value]. */
    fun labelKey(value: String): String =
        all.firstOrNull { it.value == value }?.labelKey ?: value
}

/** One provider in a playback or download chain. */
data class ProviderOrderEntry(
    val providerId: String,
    val displayName: String,
    val isBuiltIn: Boolean,
    val enabled: Boolean,
    val approved: Boolean,
) {
    /** Installed plugins can be removed from a chain; the built-in Direct entry cannot. */
    val removable: Boolean get() = !isBuiltIn
}

/** One chain and its selected quality tier. */
data class ProviderOrderListState(
    val scope: ProviderOrderScope,
    val selectedTier: String,
    val entries: List<ProviderOrderEntry> = emptyList(),
) {
    /** The provider that is tried first, or `null` for an empty list. */
    val firstProviderId: String? get() = entries.firstOrNull()?.providerId
}

/** Snapshot rendered by the provider order screen. */
data class ProviderOrderState(
    val tiers: List<ProviderQualityTier> = ProviderQualityTiers.all,
    val playback: ProviderOrderListState = ProviderOrderListState(
        ProviderOrderScope.PLAYBACK,
        ProviderQualityTiers.default.value,
    ),
    val downloads: ProviderOrderListState = ProviderOrderListState(
        ProviderOrderScope.DOWNLOADS,
        ProviderQualityTiers.default.value,
    ),
)

/**
 * State holder for the Playback and Downloads provider chains.
 *
 * Direct is represented by the opaque [DIRECT_PROVIDER_ID] entry. The state holder never
 * references a Direct class; Phase 5 registers the built-in provider under that ID.
 */
class ProviderOrderStateHolder(
    private val catalog: PluginCatalog,
    private val trustStore: PluginTrustStore,
    private val orderingStore: ProviderOrderingStore,
    private val providerRegistry: ProviderRegistry? = null,
) {
    private val _state = MutableStateFlow(ProviderOrderState())
    val state: StateFlow<ProviderOrderState> = _state.asStateFlow()

    init {
        refresh()
    }

    /**
     * Rebuilds both chains whenever an installed plugin, its approval or its enabled state changes,
     * so the screen reflects an approval or an enable made on another screen without a relaunch.
     * Runs until the collecting scope is cancelled.
     */
    suspend fun observeChanges() {
        combine(catalog.plugins, trustStore.records, providerRegistry?.providerRevision ?: flowOf(0L)) { _, _, _ -> }
            .collect { refresh() }
    }

    /** Rebuilds both chains from the current provider order and installed plugins. */
    fun refresh() {
        _state.value = _state.value.copy(
            playback = buildList(ProviderOrderScope.PLAYBACK, _state.value.playback.selectedTier),
            downloads = buildList(ProviderOrderScope.DOWNLOADS, _state.value.downloads.selectedTier),
        )
    }

    /** Selects the quality tier used by [scope]. */
    fun setTier(scope: ProviderOrderScope, qualityTier: String) {
        if (ProviderQualityTiers.all.none { it.value == qualityTier }) return
        _state.value = when (scope) {
            ProviderOrderScope.PLAYBACK -> _state.value.copy(
                playback = buildList(scope, qualityTier),
            )
            ProviderOrderScope.DOWNLOADS -> _state.value.copy(
                downloads = buildList(scope, qualityTier),
            )
        }
    }

    /**
     * Opens the Downloads list on [qualityTier], the tier that download requests dispatch on
     * (the Download quality setting). The Playback list keeps its own selection. The screen
     * calls this when it opens, so the list follows the setting each time the screen is shown.
     */
    fun openDownloadsOn(qualityTier: String) {
        if (ProviderQualityTiers.all.none { it.value == qualityTier }) return
        if (_state.value.downloads.selectedTier == qualityTier) return
        _state.value = _state.value.copy(downloads = buildList(ProviderOrderScope.DOWNLOADS, qualityTier))
    }

    /** Moves the provider at [from] to [to] and persists the order for the selected tier. */
    fun move(scope: ProviderOrderScope, from: Int, to: Int): Boolean {
        val current = list(scope).entries.toMutableList()
        if (from !in current.indices) return false
        if (to !in current.indices) return false
        if (from == to) return true
        val moved = current.removeAt(from)
        current.add(to, moved)
        orderingStore.setProviderOrder(
            capability = scope.capability,
            providerIds = current.map { it.providerId },
            qualityTier = list(scope).selectedTier,
        )
        publish(scope, list(scope).selectedTier, current)
        return true
    }

    /** Returns the current order for [scope]. */
    fun list(scope: ProviderOrderScope): ProviderOrderListState = when (scope) {
        ProviderOrderScope.PLAYBACK -> _state.value.playback
        ProviderOrderScope.DOWNLOADS -> _state.value.downloads
    }

    private fun publish(
        scope: ProviderOrderScope,
        qualityTier: String,
        entries: List<ProviderOrderEntry>,
    ) {
        val updated = ProviderOrderListState(scope, qualityTier, entries)
        _state.value = when (scope) {
            ProviderOrderScope.PLAYBACK -> _state.value.copy(playback = updated)
            ProviderOrderScope.DOWNLOADS -> _state.value.copy(downloads = updated)
        }
    }

    private fun buildList(
        scope: ProviderOrderScope,
        qualityTier: String,
    ): ProviderOrderListState {
        val saved = orderingStore.getPreferredOrder(scope.capability, qualityTier).orEmpty()
        val preferred = saved.toMutableList()
        // Direct is part of every chain. If an older saved order omitted it, restore it first.
        if (DIRECT_PROVIDER_ID !in preferred) preferred.add(0, DIRECT_PROVIDER_ID)

        val plugins = catalog.plugins.value
            .distinctBy { it.pluginId }
            .filter { plugin ->
                plugin.hasCapability(scope.capability.contractFlag) &&
                    (scope.capability != ProviderCapability.STREAM ||
                        com.music.spotui.plugin.host.registry.ProviderDefaults.supportsPlaybackTier(plugin.pluginId, qualityTier)) &&
                    trustStore.isPluginEnabled(plugin) &&
                    (trustStore.approvedCapabilitiesFor(plugin) and scope.capability.contractFlag) != 0 &&
                    (!plugin.requestsInProcessExecution || trustStore.isDangerousModeApproved(plugin)) &&
                    (providerRegistry == null || providerRegistry.findCandidate(plugin.pluginId) != null)
            }
        val external = plugins.associateBy { it.pluginId }
        val direct = ProviderOrderEntry(
            providerId = DIRECT_PROVIDER_ID,
            displayName = DIRECT_DISPLAY_NAME,
            isBuiltIn = true,
            enabled = true,
            approved = true,
        )
        val byId = linkedMapOf(DIRECT_PROVIDER_ID to direct)
        for (plugin in plugins) byId[plugin.pluginId] = externalEntry(plugin, scope)
        val catalogIds = catalog.plugins.value.map { it.pluginId }.toSet()
        val extraBuiltIns = providerRegistry?.listBuiltInProviders().orEmpty()
            .filter { builtIn ->
                builtIn.providerId != DIRECT_PROVIDER_ID &&
                    builtIn.providerId !in byId &&
                    builtIn.providerId !in catalogIds &&
                    scope.capability in builtIn.capabilities &&
                    builtIn.supportsQuality(qualityTier)
            }
        val builtInPriorities = extraBuiltIns.associate { it.providerId to it.defaultPriority }
        for (builtIn in extraBuiltIns) {
            byId[builtIn.providerId] = ProviderOrderEntry(
                providerId = builtIn.providerId,
                displayName = builtIn.displayName,
                isBuiltIn = false,
                enabled = true,
                approved = true,
            )
        }

        val rank = preferred.withIndex().associate { it.value to it.index }
        val ordered = byId.values.sortedWith { a, b ->
            val aRank = rank[a.providerId]
            val bRank = rank[b.providerId]
            when {
                aRank != null && bRank != null -> aRank.compareTo(bRank)
                aRank != null -> -1
                bRank != null -> 1
                a.isBuiltIn -> -1
                b.isBuiltIn -> 1
                else -> {
                    val aPriority = external[a.providerId]?.defaultPriority ?: builtInPriorities[a.providerId] ?: 0
                    val bPriority = external[b.providerId]?.defaultPriority ?: builtInPriorities[b.providerId] ?: 0
                    val byPriority = bPriority.compareTo(aPriority)
                    if (byPriority != 0) byPriority else a.providerId.compareTo(b.providerId)
                }
            }
        }
        return ProviderOrderListState(scope, qualityTier, ordered)
    }

    private fun externalEntry(
        plugin: DiscoveredPlugin,
        scope: ProviderOrderScope,
    ): ProviderOrderEntry {
        val approvedMask = trustStore.approvedCapabilitiesFor(plugin)
        val dangerousBuiltIn = providerRegistry?.findCandidate(plugin.pluginId) as? ProviderCandidate.BuiltIn
        val isDangerousProvider = dangerousBuiltIn?.provider?.capabilities?.contains(scope.capability) == true
        return ProviderOrderEntry(
            providerId = plugin.pluginId,
            displayName = dangerousBuiltIn?.displayName ?: plugin.displayName,
            isBuiltIn = isDangerousProvider,
            enabled = if (plugin.requestsInProcessExecution) isDangerousProvider else trustStore.isPluginEnabled(plugin),
            approved = (approvedMask and scope.capability.contractFlag) != 0,
        )
    }

    companion object {
        /** Stable provider ID for the framework's built-in Direct source. */
        const val DIRECT_PROVIDER_ID: String = "direct"

        /** Exact label required for the built-in entry. */
        const val DIRECT_DISPLAY_NAME: String = "Direct (built in)"
    }
}
