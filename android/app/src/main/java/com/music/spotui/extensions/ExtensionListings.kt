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
package com.music.spotui.extensions

import android.content.Context
import com.music.spotui.orpheon.OrpheonPackage
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.InstalledBundle
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.trust.PluginApprovalState

/**
 * The rows of the Extensions screens: the installed extensions, everything that can be installed, and
 * the plugins that are apps of their own. Each call reads the present state and keeps nothing.
 */
internal class ExtensionListings(
    private val context: Context,
    private val catalogs: CatalogStore,
    private val conditions: ExtensionConditions,
    private val accounts: ExtensionAccounts,
    private val chartsEnabled: Boolean,
) {
    /**
     * The three lists for the [plugins] that [host] found, its installed [bundles] and their last
     * [statuses]. The caller fills in the settings and the status of the catalog.
     */
    fun all(
        host: PluginHost,
        plugins: List<DiscoveredPlugin>,
        bundles: List<InstalledBundle>,
        statuses: Map<String, PluginStatus>,
    ): ExtensionsState {
        val catalog = catalogs.current
        val officialKeys = catalogs.officialKeys(catalog)
        val offered = offeredEntries(catalog, officialKeys)
        val entryById = offered.associateBy { it.id }
        val previewById = PREVIEW_CATALOG.associateBy { it.id }
        val bundleById = bundles.associateBy { it.manifest.id }

        val (sandboxed, others) = plugins.partition { it.isSandboxedBundle }
        val bundleListings = sandboxed.map { plugin ->
            val id = plugin.pluginId
            BundleListing(
                host = host,
                plugin = plugin,
                bundle = bundleById[id],
                catalog = catalog,
                entry = entryById[id],
                preview = previewById[id],
                status = statuses[id],
                newerAppCopy = catalogs.preferredAppCopy(id, catalog)
                    ?.takeIf { id in bundleById && isNewerVersion(it.version, plugin.versionName) },
                officialKeys = officialKeys,
            ).create(conditions, accounts, installs(id, entryById[id]?.installs ?: 0L))
        }
        val bundleIds = sandboxed.mapTo(mutableSetOf()) { it.pluginId }
        val apkListings = others.filter { it.pluginId !in bundleIds }.distinctBy { it.pluginId }
            .map { plugin -> ofApk(host, plugin, statuses[plugin.pluginId]) }
        val scriptListings = OrpheonRuntime.installedPackages().map(::ofScriptPackage)

        return ExtensionsState(
            installed = bundleListings + scriptListings + apkListings.filter { it.enabled },
            discover = discover(
                catalog,
                offered,
                (scriptListings + bundleListings).associateBy { it.id },
                host.compatibilityChecker,
            ),
            advanced = apkListings,
        )
    }

    /** What can be installed, while the plugin host is not running and nothing is known to be installed. */
    fun discoverWithoutHost(checker: ApiCompatibilityChecker): List<ExtensionListing> {
        val catalog = catalogs.current
        val offered = offeredEntries(catalog, catalogs.officialKeys(catalog))
        return offeredListings(catalog, offered, emptyMap(), checker)
    }

    /** What can be installed: the copies in the app that the catalog does not list, then the catalog. */
    private fun discover(
        catalog: CatalogIndex?,
        offered: List<CatalogEntry>,
        installed: Map<String, ExtensionListing>,
        checker: ApiCompatibilityChecker,
    ): List<ExtensionListing> {
        val listed = offeredListings(catalog, offered, installed, checker)
        val listedIds = listed.mapTo(mutableSetOf()) { it.id }
        val onlyInApp = BundledExtensions.available(context)
            .filter { it.id !in listedIds }
            .map { spec ->
                installed[spec.id] ?: BundledExtensions.toDiscoverListing(
                    spec = spec,
                    inFlight = conditions.inFlight[spec.id],
                    hostSupportsApi = checker.supports(spec.minHostApi),
                )
            }
        return onlyInApp + listed
    }

    /** The rows of [offered], or the offline list while no catalog was read. An installed one is shown as such. */
    private fun offeredListings(
        catalog: CatalogIndex?,
        offered: List<CatalogEntry>,
        installed: Map<String, ExtensionListing>,
        checker: ApiCompatibilityChecker,
    ): List<ExtensionListing> =
        if (catalog != null && offered.isNotEmpty()) {
            offered.map { entry -> installed[entry.id] ?: ofCatalogEntry(catalog, entry, checker) }
        } else {
            PREVIEW_CATALOG.map { preview -> installed[preview.id] ?: preview }
        }

    private fun offeredEntries(catalog: CatalogIndex?, officialKeys: Set<String>): List<CatalogEntry> =
        catalog?.extensions.orEmpty().filter { catalog?.isEntryValid(it, officialKeys) == true }

    private fun ofCatalogEntry(
        catalog: CatalogIndex,
        entry: CatalogEntry,
        checker: ApiCompatibilityChecker,
    ): ExtensionListing {
        val preview = PREVIEW_CATALOG.firstOrNull { it.id == entry.id }
        // A newer copy carried in the app is what Install uses, so the listing shows its details.
        val appCopy = catalogs.preferredAppCopy(entry.id, catalog)
        val available = if (appCopy != null) {
            checker.supports(appCopy.minHostApi)
        } else {
            entry.isAvailable && checker.supports(entry.minHostApi.coerceAtLeast(1))
        }
        val publisher = catalog.publisherFor(entry)
        val publisherName = publisher?.name ?: entry.author.ifBlank { CatalogIndex.OFFICIAL_PUBLISHER_NAME }
        return ExtensionListing(
            id = entry.id,
            name = entry.name,
            tagline = appCopy?.tagline ?: entry.tagline.ifBlank { preview?.tagline.orEmpty() },
            description = appCopy?.description ?: entry.description.ifBlank { entry.tagline },
            author = publisherName,
            iconUrl = entry.iconUrl,
            brandColor = entry.brandColor ?: preview?.brandColor ?: appCopy?.brandColor,
            version = null,
            latestVersion = appCopy?.version ?: entry.version.ifBlank { null },
            sizeBytes = appCopy?.sizeBytes ?: entry.sizeBytes.takeIf { it > 0L } ?: preview?.sizeBytes,
            features = appCopy?.features ?: featuresOf(entry.features),
            sites = appCopy?.sites ?: entry.sites,
            kind = ExtensionKind.Sandboxed,
            phase = conditions.inFlight[entry.id] ?: ExtensionPhase.NotInstalled(available),
            enabled = false,
            account = ExtensionAccount.NotNeeded,
            statusText = null,
            hasSettings = false,
            publisherName = publisherName,
            publisherKind = publisher?.kind?.shown() ?: ExtensionPublisherKind.Official,
            screenshots = entry.screenshots,
            updatedAt = entry.updatedAt,
            installs = installs(entry.id, entry.installs),
            hostAccounts = entry.hostAccounts.ifEmpty { preview?.hostAccounts.orEmpty() },
            origin = entry.origin,
            category = entry.category,
            lossless = ProviderDefaults.returnsLossless(entry.id, entry.lossless),
            setup = ExtensionSetups.resolve(entry.id, null, entry.setup),
        )
    }

    private fun ofApk(host: PluginHost, plugin: DiscoveredPlugin, status: PluginStatus?): ExtensionListing {
        val approval = host.trustStore.approvalStateFor(plugin)
        val enabled = host.trustStore.isPluginEnabled(plugin)
        val account = accounts.shown(host, plugin, status)
        val publisherName = plugin.author.ifBlank { "Developer" }
        return ExtensionListing(
            id = plugin.pluginId,
            name = plugin.displayName,
            tagline = plugin.description.ifBlank { plugin.author },
            description = plugin.description,
            author = publisherName,
            iconUrl = null,
            brandColor = null,
            version = plugin.versionName.ifBlank { plugin.versionCode.toString() },
            latestVersion = null,
            sizeBytes = null,
            features = featuresOf(plugin.capabilities),
            sites = emptyList(),
            kind = if (plugin.dangerousModeRequested && host.trustStore.isDangerousModeApproved(plugin)) {
                ExtensionKind.Dangerous
            } else {
                ExtensionKind.Apk
            },
            phase = when {
                !plugin.compatibility.isCompatible -> ExtensionPhase.Broken("Incompatible API version")
                !plugin.isValid -> ExtensionPhase.Broken("Couldn't start")
                approval == PluginApprovalState.REVOKED_CERT_CHANGED -> ExtensionPhase.Broken("Signature changed")
                else -> ExtensionPhase.Installed
            },
            enabled = enabled,
            account = account,
            statusText = when {
                approval == PluginApprovalState.PENDING_APPROVAL -> "Needs approval"
                approval == PluginApprovalState.REVOKED_CERT_CHANGED -> "Signature changed"
                !plugin.compatibility.isCompatible || !plugin.isValid -> "Couldn't start"
                !enabled -> "Off"
                account is ExtensionAccount.SignedOut -> "Sign in needed"
                else -> status?.statusText?.ifBlank { null } ?: "Ready"
            },
            hasSettings = plugin.hasCapability(PluginContract.Capability.CAP_SETTINGS_SCHEMA),
            publisherName = publisherName,
            publisherKind = ExtensionPublisherKind.Unverified,
            lossless = ProviderDefaults.returnsLossless(plugin.pluginId, plugin.declaresLossless),
        )
    }

    private fun ofScriptPackage(pkg: OrpheonPackage): ExtensionListing {
        val manifest = pkg.manifest
        val providerId = "${OrpheonRuntime.PROVIDER_PREFIX}${manifest.id}"
        val enabled = OrpheonRuntime.isEnabled(providerId)
        val loadError = OrpheonRuntime.engineFor(providerId)?.loadError()
        val author = manifest.author.ifBlank { "Orpheon" }
        val tagline = manifest.description.lineSequence().firstOrNull()?.take(90)
            ?.takeIf { it.isNotBlank() }
            ?: "Orpheon extension"
        return ExtensionListing(
            id = providerId,
            name = manifest.name,
            tagline = tagline,
            description = manifest.description.ifBlank { tagline },
            author = author,
            iconUrl = OrpheonRuntime.iconFile(pkg)?.toURI()?.toString(),
            brandColor = 0xFF2BB3A3L,
            version = manifest.version,
            latestVersion = manifest.version,
            sizeBytes = null,
            features = buildSet {
                if (manifest.hasAction("audio.source")) add(ExtensionFeature.Play)
                if (manifest.hasAction("download.source")) add(ExtensionFeature.Download)
                if (manifest.hasAction("lyrics.provide") || manifest.hasAction("lyrics.romanize")) {
                    add(ExtensionFeature.Lyrics)
                }
                if (BLOCK_ACTIONS.any(manifest::hasAction)) add(ExtensionFeature.Blocks)
                if (manifest.hasAction("ui.style")) add(ExtensionFeature.Look)
            },
            sites = manifest.networkHosts,
            kind = ExtensionKind.Sandboxed,
            phase = if (loadError != null) ExtensionPhase.Broken(loadError) else ExtensionPhase.Installed,
            enabled = enabled,
            account = ExtensionAccount.NotNeeded,
            statusText = loadError ?: if (enabled) "Ready" else "Off",
            hasSettings = manifest.settings.isNotEmpty(),
            publisherName = author,
            // Only packages from the signed catalog have been reviewed; one installed from an
            // address is shown as unverified.
            publisherKind = if (OrpheonRuntime.installedFromCatalog(pkg)) {
                ExtensionPublisherKind.Community
            } else {
                ExtensionPublisherKind.Unverified
            },
            origin = "Orpheon extension (${manifest.id})",
            lossless = ProviderDefaults.returnsLossless(providerId),
        )
    }

    /** The Top charts count of [id], or the catalog's figure while the charts are unknown or off. */
    private fun installs(id: String, catalogCount: Long): Long =
        if (chartsEnabled) ExtensionCharts.installs(context, id, catalogCount) else catalogCount

    /** Whether this app runs extensions that need the host API [minHostApi]. */
    private fun ApiCompatibilityChecker.supports(minHostApi: Int): Boolean = check(
        pluginApiVersion = maxOf(hostApiVersion, minHostApi),
        pluginMinHostApiVersion = minHostApi,
    ) is CompatibilityResult.Compatible

    private companion object {
        /** The actions of script packages that add something to the app's own pages. */
        val BLOCK_ACTIONS = listOf(
            "home.sections", "search.provide", "menu.items", "player.buttons", "trackinfo.provide", "webview.page",
        )
    }
}

/** The features that the capabilities in [mask] stand for. */
internal fun featuresOf(mask: Int): Set<ExtensionFeature> = buildSet {
    if ((mask and (PluginContract.Capability.CAP_MEDIA_MATCH or PluginContract.Capability.CAP_MEDIA_STREAM)) != 0) {
        add(ExtensionFeature.Play)
    }
    if ((mask and PluginContract.Capability.CAP_DOWNLOAD) != 0) {
        add(ExtensionFeature.Download)
    }
    if ((mask and PluginContract.Capability.CAP_LYRICS) != 0) {
        add(ExtensionFeature.Lyrics)
    }
    if ((mask and PluginContract.Capability.CAP_CONNECT_DEVICES) != 0) {
        add(ExtensionFeature.Devices)
    }
}

/** The features that a catalog entry or a manifest names. Names this version does not know are left out. */
internal fun featuresOf(tokens: List<String>): Set<ExtensionFeature> =
    tokens.mapNotNullTo(LinkedHashSet()) { token ->
        when (token.lowercase()) {
            "play" -> ExtensionFeature.Play
            "download" -> ExtensionFeature.Download
            "lyrics" -> ExtensionFeature.Lyrics
            "devices" -> ExtensionFeature.Devices
            "look" -> ExtensionFeature.Look
            "blocks" -> ExtensionFeature.Blocks
            else -> null
        }
    }
