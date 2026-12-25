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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.plugin.host.bundle.InstalledBundle
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.util.Locale

/**
 * How the screens show one installed bundle, put together from its files ([plugin] and [bundle]),
 * its [entry] in the [catalog], its row of the offline list ([preview]) and the [status] it reported
 * last. [newerAppCopy] is the copy in the app when it is newer than the installed one.
 */
internal class BundleListing(
    private val host: PluginHost,
    private val plugin: DiscoveredPlugin,
    private val bundle: InstalledBundle?,
    private val catalog: CatalogIndex?,
    private val entry: CatalogEntry?,
    private val preview: ExtensionListing?,
    private val status: PluginStatus?,
    private val newerAppCopy: BundledExtensions.Spec?,
    private val officialKeys: Set<String>,
) {
    private val storage = host.bundleRepository.storageBrokerFor(plugin.pluginId)

    fun create(conditions: ExtensionConditions, accounts: ExtensionAccounts, installs: Long): ExtensionListing {
        val revoked = conditions.revoked[plugin.pluginId]
        val enabled = revoked == null && host.trustStore.isPluginEnabled(plugin)
        val latestVersion = newerAppCopy?.version ?: entry?.version?.takeIf { it.isNotBlank() }
        val phase = phase(conditions, revoked, latestVersion)
        val setup = ExtensionSetups.resolve(plugin.pluginId, plugin.setup ?: bundle?.manifest?.setup, entry?.setup)
        val account = account(accounts.shown(host, plugin, status), setup)
        val setupNeeded = setup != null &&
            !ExtensionSetups.isDone(setup, status, account) { key -> storage.getString(key, null) }
        val (publisherName, publisherKind) = publisher()
        // When the installed copy is newer than the catalog's (a copy carried in the app), its own
        // texts and size describe it; the catalog's describe the older version.
        val catalogBehind = bundle != null && entry != null && isNewerVersion(plugin.versionName, entry.version)
        return ExtensionListing(
            id = plugin.pluginId,
            name = entry?.name ?: plugin.displayName,
            tagline = tagline(catalogBehind),
            description = description(catalogBehind),
            author = publisherName,
            iconUrl = entry?.iconUrl ?: bundle?.iconFile?.toURI()?.toString(),
            brandColor = entry?.brandColor ?: preview?.brandColor,
            version = plugin.versionName.ifBlank { null },
            latestVersion = latestVersion?.takeIf { !isNewerVersion(plugin.versionName, it) },
            sizeBytes = sizeBytes(catalogBehind),
            features = features(),
            sites = plugin.allowedSites,
            kind = ExtensionKind.Sandboxed,
            phase = phase,
            enabled = enabled,
            account = account,
            statusText = when {
                phase is ExtensionPhase.Broken -> phase.message
                !enabled -> "Off"
                account is ExtensionAccount.SignedOut -> "Sign in needed"
                setupNeeded && status?.statusText.isNullOrBlank() -> setupNeededPhrase(setup!!)
                else -> status?.statusText?.ifBlank { null } ?: "Ready"
            },
            hasSettings = plugin.hasCapability(PluginContract.Capability.CAP_SETTINGS_SCHEMA),
            publisherName = publisherName,
            publisherKind = publisherKind,
            screenshots = entry?.screenshots.orEmpty(),
            updatedAt = entry?.updatedAt,
            installs = installs,
            hostAccounts = plugin.hostAccounts.ifEmpty { entry?.hostAccounts.orEmpty() },
            origin = entry?.origin ?: bundle?.manifest?.origin,
            category = entry?.category ?: bundle?.manifest?.category,
            lossless = ProviderDefaults.returnsLossless(
                plugin.pluginId,
                bundle?.manifest?.lossless ?: plugin.declaresLossless ?: entry?.lossless,
            ),
            browserCheck = AutomaticChecks.applies(plugin),
            setup = setup,
            setupNeeded = setupNeeded,
            // Only a browser check that was not accepted needs the listener; an extension whose
            // sign-in is optional (YouTube) also reports "not authenticated" while it plays fine.
            needsAction = AutomaticChecks.applies(plugin) && host.reportsSignedIn(plugin.pluginId) == false,
        )
    }

    private fun phase(conditions: ExtensionConditions, revoked: String?, latestVersion: String?): ExtensionPhase {
        val inFlight = conditions.inFlight[plugin.pluginId]
        return when {
            inFlight != null -> inFlight
            revoked != null -> ExtensionPhase.Broken(revoked)
            !plugin.compatibility.isCompatible -> ExtensionPhase.Broken("Incompatible API version")
            !plugin.isValid -> ExtensionPhase.Broken("Couldn't start")
            latestVersion != null && isUpdate(latestVersion) -> ExtensionPhase.UpdateAvailable(latestVersion)
            else -> ExtensionPhase.Installed
        }
    }

    /**
     * Whether [latestVersion] can be installed over the present one. A catalog version older than the
     * installed one (for example a newer copy from the app) is not offered as an update.
     */
    private fun isUpdate(latestVersion: String): Boolean =
        (newerAppCopy != null || entry?.isAvailable == true) &&
            latestVersion != plugin.versionName &&
            !isNewerVersion(plugin.versionName, latestVersion)

    /**
     * Before the extension has reported a status (it is started when first used), a sign-in it keeps
     * under its setup's ready key, such as ARCOD's token, counts as signed in, so a fresh start does
     * not report it as signed out. So does a sign-in result the extension has not taken yet: right
     * after the sign-in window closes, the extension is still starting.
     */
    private fun account(shown: ExtensionAccount, setup: ExtensionSetup?): ExtensionAccount {
        val readyKey = setup?.readyKey
        if (shown !is ExtensionAccount.SignedOut || status != null || readyKey == null) return shown
        if (storage.getString(readyKey, null).isNullOrBlank() &&
            storage.getString(ExtensionStorage.KEY_AUTH_DONE_URL, null).isNullOrBlank()
        ) {
            return shown
        }
        return ExtensionAccount.SignedIn(
            storage.getString(ExtensionStorage.KEY_AUTH_ACCOUNT_NAME, null)?.takeIf { it.isNotBlank() },
        )
    }

    private fun tagline(catalogBehind: Boolean): String =
        bundle?.manifest?.tagline?.ifBlank { null }?.takeIf { catalogBehind }
            ?: entry?.tagline?.ifBlank { null }
            ?: preview?.tagline
            ?: plugin.description.ifBlank { plugin.author }

    private fun description(catalogBehind: Boolean): String =
        plugin.description.ifBlank { null }?.takeIf { catalogBehind }
            ?: entry?.description?.ifBlank { null }
            ?: plugin.description.ifBlank { preview?.description.orEmpty() }

    private fun sizeBytes(catalogBehind: Boolean): Long? {
        val ownSize = bundle?.dexFiles?.sumOf { it.length() }?.takeIf { it > 0L }
        return ownSize.takeIf { catalogBehind }
            ?: entry?.sizeBytes?.takeIf { it > 0L }
            ?: preview?.sizeBytes
            ?: ownSize
    }

    private fun features(): Set<ExtensionFeature> {
        val manifest = bundle?.manifest
        val declared = entry?.features?.let(::featuresOf) ?: featuresOf(plugin.capabilities)
        return (declared + manifest?.features?.let(::featuresOf).orEmpty()).ifEmpty {
            when {
                manifest?.uiStyle != null -> setOf(ExtensionFeature.Look)
                manifest?.declarativeBlocks != null -> setOf(ExtensionFeature.Blocks)
                else -> emptySet()
            }
        }
    }

    /** Name and kind of the publisher: by the key of the bundle, else by the catalog, else as recorded. */
    private fun publisher(): Pair<String, ExtensionPublisherKind> {
        val signerKey = (bundle?.signerKeyHex ?: plugin.signingCertSha256).trim().lowercase(Locale.ROOT)
        if (signerKey.startsWith("unverified:") || bundle?.publisherKind == ExtensionPublisherKind.Unverified.recorded) {
            val name = bundle?.publisherName?.takeIf { it.isNotBlank() } ?: plugin.author.ifBlank { "Unverified" }
            return name to ExtensionPublisherKind.Unverified
        }
        val activeOfficial = catalog?.activeOfficialKeys(officialKeys) ?: officialKeys
        if (signerKey.isNotEmpty() && signerKey in activeOfficial) {
            return CatalogIndex.OFFICIAL_PUBLISHER_NAME to ExtensionPublisherKind.Official
        }
        val listed = catalog?.findPublisherByKey(signerKey) ?: entry?.let { catalog?.publisherFor(it) }
        if (listed != null) return listed.name to listed.kind.shown()
        return when (bundle?.publisherKind) {
            ExtensionPublisherKind.Official.recorded ->
                (bundle.publisherName ?: CatalogIndex.OFFICIAL_PUBLISHER_NAME) to ExtensionPublisherKind.Official
            ExtensionPublisherKind.Community.recorded ->
                (bundle.publisherName ?: plugin.author.ifBlank { "Community" }) to ExtensionPublisherKind.Community
            else -> plugin.author.ifBlank { "Unverified" } to ExtensionPublisherKind.Unverified
        }
    }
}
