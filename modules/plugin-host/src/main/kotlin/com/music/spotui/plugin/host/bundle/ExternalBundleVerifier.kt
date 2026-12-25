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
package com.music.spotui.plugin.host.bundle

import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import java.io.File
import java.util.Locale

/**
 * Publisher trust classification resolved for an external bundle or catalog entry.
 */
enum class ResolvedPublisherKind {
    OFFICIAL,
    COMMUNITY,
    UNVERIFIED,
}

/**
 * Outcome of verifying an external `.sxt` bundle file against official keys, a verified catalog's
 * publishers and revocation lists, and the Developer mode setting.
 */
sealed class ExternalBundleDecision {
    data class Allowed(
        val inspection: BundleInspectionResult.Ready,
        val verified: BundleVerificationResult.Valid,
        val publisherId: String?,
        val publisherName: String,
        val publisherKind: ResolvedPublisherKind,
        val catalogEntry: CatalogEntry?,
    ) : ExternalBundleDecision()

    data class Refused(
        val name: String?,
        val reason: String,
        val iconBytes: ByteArray? = null,
        val catalogEntry: CatalogEntry? = null,
    ) : ExternalBundleDecision()
}

/**
 * Outcome of verifying a `spotishit://extension/<id>` catalog install request.
 */
sealed class ExternalLinkDecision {
    data class Allowed(
        val entry: CatalogEntry,
        val publisherId: String?,
        val publisherName: String,
        val publisherKind: ResolvedPublisherKind,
    ) : ExternalLinkDecision()

    data class Refused(
        val name: String?,
        val reason: String,
        val catalogEntry: CatalogEntry? = null,
    ) : ExternalLinkDecision()
}

/**
 * Shared verification rules for external `.sxt` files and `spotishit://extension/<id>` deep links,
 * enforcing the exact same signature, publisher, and revocation checks as Discover.
 */
object ExternalBundleVerifier {

    const val REFUSED_UNTRUSTED_MESSAGE = "This extension isn't from obeliskbots.us"
    const val REFUSED_REVOKED_VERSION_MESSAGE = "This extension version was revoked."
    const val REFUSED_REVOKED_KEY_MESSAGE = "This extension's signing key was revoked."
    const val REFUSED_NOT_IN_CATALOG_MESSAGE = "This extension isn't in the obeliskbots.us catalog."
    const val REFUSED_UNAVAILABLE_MESSAGE = "This extension is not available yet."

    /** What a listener reads about a bundle that [BundleVerifier] refused for [reasonCode]. */
    internal fun refusalFor(reasonCode: String): String = when (reasonCode) {
        "incompatible_api" -> "Needs a newer Spotishit"
        "missing_signature", "invalid_signer", "untrusted_signer" -> REFUSED_UNTRUSTED_MESSAGE
        "missing_file" -> "Extension file could not be read."
        else -> "This extension file is damaged"
    }

    /**
     * Verifies an external `.sxt` [bundleFile] against [officialKeys], [catalog] (if loaded),
     * and [developerMode], in which a refusal names what is wrong with the file.
     */
    fun verifyBundleFile(
        bundleFile: File,
        displayName: String? = null,
        catalog: CatalogIndex? = null,
        officialKeys: Set<String> = TrustedExtensionKeys.OFFICIAL_KEYS,
        developerMode: Boolean = false,
        compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
    ): ExternalBundleDecision {
        val verifier = BundleVerifier(compatibilityChecker = compatibilityChecker)
        val inspected = verifier.inspect(bundleFile)
        if (inspected is BundleInspectionResult.Invalid) {
            return ExternalBundleDecision.Refused(
                name = displayName?.removeSuffix(".sxt")?.takeIf { it.isNotBlank() },
                reason = if (developerMode) inspected.detail else inspected.plainMessage,
            )
        }
        inspected as BundleInspectionResult.Ready
        val manifest = inspected.manifest
        val catalogEntry = catalog?.extensions?.firstOrNull { it.id == manifest.id }

        if (catalog != null && catalog.revoked.bundles.contains(inspected.bundleSha256.lowercase(Locale.ROOT))) {
            return ExternalBundleDecision.Refused(
                name = manifest.name,
                reason = REFUSED_REVOKED_VERSION_MESSAGE,
                iconBytes = inspected.iconBytes,
                catalogEntry = catalogEntry,
            )
        }

        if (catalog != null) {
            val matchedRevoked = catalog.revoked.keys.firstOrNull { inspected.matchesKey(it) }
            if (matchedRevoked != null) {
                return ExternalBundleDecision.Refused(
                    name = manifest.name,
                    reason = REFUSED_REVOKED_KEY_MESSAGE,
                    iconBytes = inspected.iconBytes,
                    catalogEntry = catalogEntry,
                )
            }
        }

        val activeOfficial = catalog?.activeOfficialKeys(officialKeys)
            ?: officialKeys.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
        val matchedOfficial = activeOfficial.firstOrNull { inspected.matchesKey(it) }
        if (matchedOfficial != null) {
            return ExternalBundleDecision.Allowed(
                inspection = inspected,
                verified = inspected.toValid(matchedOfficial),
                publisherId = CatalogIndex.OFFICIAL_PUBLISHER_ID,
                publisherName = CatalogIndex.OFFICIAL_PUBLISHER_NAME,
                publisherKind = ResolvedPublisherKind.OFFICIAL,
                catalogEntry = catalogEntry,
            )
        }

        if (catalog != null) {
            for (pub in catalog.publishers) {
                if (pub.kind != PublisherKind.COMMUNITY) continue
                val key = pub.keys.firstOrNull { k -> k !in catalog.revoked.keys && inspected.matchesKey(k) }
                if (key != null) {
                    if (catalogEntry?.publisherId != null && catalogEntry.publisherId != pub.id) {
                        return ExternalBundleDecision.Refused(
                            name = manifest.name,
                            reason = REFUSED_UNTRUSTED_MESSAGE,
                            iconBytes = inspected.iconBytes,
                            catalogEntry = catalogEntry,
                        )
                    }
                    if (manifest.id.startsWith("com.music.spotui.") || manifest.id.startsWith("us.obeliskbots.")) {
                        return ExternalBundleDecision.Refused(
                            name = manifest.name,
                            reason = REFUSED_UNTRUSTED_MESSAGE,
                            iconBytes = inspected.iconBytes,
                            catalogEntry = catalogEntry,
                        )
                    }
                    return ExternalBundleDecision.Allowed(
                        inspection = inspected,
                        verified = inspected.toValid(key),
                        publisherId = pub.id,
                        publisherName = pub.name,
                        publisherKind = ResolvedPublisherKind.COMMUNITY,
                        catalogEntry = catalogEntry,
                    )
                }
            }
        }

        if (!developerMode) {
            return ExternalBundleDecision.Refused(
                name = manifest.name,
                reason = REFUSED_UNTRUSTED_MESSAGE,
                iconBytes = inspected.iconBytes,
                catalogEntry = catalogEntry,
            )
        }

        val unverifiedKey = "unverified:${inspected.bundleSha256.take(40)}"
        return ExternalBundleDecision.Allowed(
            inspection = inspected,
            verified = inspected.toValid(unverifiedKey),
            publisherId = null,
            publisherName = manifest.author.ifBlank { "Unverified" },
            publisherKind = ResolvedPublisherKind.UNVERIFIED,
            catalogEntry = catalogEntry,
        )
    }

    /**
     * Verifies a `spotishit://extension/<id>` deep link against [catalog] and [officialKeys].
     */
    fun verifyCatalogLink(
        extensionId: String,
        catalog: CatalogIndex?,
        officialKeys: Set<String> = TrustedExtensionKeys.OFFICIAL_KEYS,
    ): ExternalLinkDecision {
        val cleanId = extensionId.trim()
        if (cleanId.isEmpty()) {
            return ExternalLinkDecision.Refused(name = null, reason = "This extension link is invalid.")
        }
        if (catalog == null) {
            return ExternalLinkDecision.Refused(
                name = cleanId,
                reason = "Couldn't load the extension list from obeliskbots.us.",
            )
        }
        val entry = catalog.extensions.firstOrNull { it.id == cleanId }
            ?: return ExternalLinkDecision.Refused(name = cleanId, reason = REFUSED_NOT_IN_CATALOG_MESSAGE)

        if (entry.sha256.isNotBlank() && entry.sha256 in catalog.revoked.bundles) {
            return ExternalLinkDecision.Refused(
                name = entry.name,
                reason = REFUSED_REVOKED_VERSION_MESSAGE,
                catalogEntry = entry,
            )
        }
        if (entry.signerKey.isNotBlank() && entry.signerKey in catalog.revoked.keys) {
            return ExternalLinkDecision.Refused(
                name = entry.name,
                reason = REFUSED_REVOKED_KEY_MESSAGE,
                catalogEntry = entry,
            )
        }
        if (!catalog.isEntryValid(entry, officialKeys)) {
            return ExternalLinkDecision.Refused(
                name = entry.name,
                reason = REFUSED_UNTRUSTED_MESSAGE,
                catalogEntry = entry,
            )
        }
        if (!entry.isAvailable) {
            return ExternalLinkDecision.Refused(
                name = entry.name,
                reason = REFUSED_UNAVAILABLE_MESSAGE,
                catalogEntry = entry,
            )
        }

        val pub = catalog.publisherFor(entry)
        val kind = when (pub?.kind) {
            PublisherKind.COMMUNITY -> ResolvedPublisherKind.COMMUNITY
            PublisherKind.OFFICIAL, null -> ResolvedPublisherKind.OFFICIAL
        }
        return ExternalLinkDecision.Allowed(
            entry = entry,
            publisherId = pub?.id ?: entry.publisherId,
            publisherName = pub?.name ?: CatalogIndex.OFFICIAL_PUBLISHER_NAME,
            publisherKind = kind,
        )
    }
}
