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

/**
 * Single pinned location for the Ed25519 public verification keys trusted by the extension store.
 *
 * Only public verification keys appear here; signing private keys are kept outside the
 * repository. The release keys below are the ones the obeliskbots.us store signs its catalog and
 * its Official bundles with. The development key is kept for local testing and is only added to
 * the trusted set by debug builds or when Developer mode is on.
 */
object TrustedExtensionKeys {

    /** Catalog signing key pinned for `extensions.json.sig` (obeliskbots.us store). */
    const val CATALOG_KEY: String = "ad64eb1c7e22be971e7b264f5daf1ea1662e9fbcafb35830d2bca05d9db77aee"

    /** Official bundle signing key (Obelisk Bots). */
    const val OFFICIAL_KEY: String = "7d7c43848b96a12097a1d08cefd1dc7cc5b4942719ab79fa345dfbf7341d8b0b"

    /**
     * Development key used by the local test store and by `.sxt` bundles built from this tree.
     * It is never trusted by a release build unless Developer mode is switched on.
     */
    const val DEVELOPMENT_KEY: String = "c6d4fa4544cc2b8ead980657be6c2e92b95b24be8636935bcb47f99d2eeedaeb"

    /**
     * Pinned Ed25519 public key(s) (64 lowercase hex characters) used to verify
     * `extensions.json.sig` before trusting any catalog or community developer keys inside it.
     */
    val CATALOG_KEYS: Set<String> = setOf(CATALOG_KEY)

    /**
     * Pinned Ed25519 public key(s) (64 lowercase hex characters) trusted to sign Official
     * Obelisk Bots `.sxt` extension bundles directly.
     */
    val OFFICIAL_KEYS: Set<String> = setOf(OFFICIAL_KEY)

    /** The development key on its own, for callers that need to name it explicitly. */
    val DEVELOPMENT_KEYS: Set<String> = setOf(DEVELOPMENT_KEY)

    /**
     * Backwards-compatible alias for [OFFICIAL_KEYS].
     */
    val PINNED_KEYS: Set<String>
        get() = OFFICIAL_KEYS

    /**
     * Returns the catalog keys trusted in this run. [DEVELOPMENT_KEY] is added for debug builds
     * and when Developer mode is enabled, and only then.
     */
    fun catalogKeys(developerMode: Boolean, debugBuild: Boolean): Set<String> =
        if (developerMode || debugBuild) CATALOG_KEYS + DEVELOPMENT_KEY else CATALOG_KEYS

    /**
     * Returns the Official bundle keys trusted in this run. [DEVELOPMENT_KEY] is added for debug
     * builds and when Developer mode is enabled, and only then.
     */
    fun officialKeys(developerMode: Boolean, debugBuild: Boolean): Set<String> =
        if (developerMode || debugBuild) OFFICIAL_KEYS + DEVELOPMENT_KEY else OFFICIAL_KEYS
}
