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

/** What the listener chose for extensions, and what the store remembers from one start to the next. */
internal class ExtensionPreferences(context: Context) {

    private val prefs = context.getSharedPreferences("spotishit_extensions", Context.MODE_PRIVATE)

    /** Whether installed extensions are updated on their own; on unless the listener turned it off. */
    var autoUpdate: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()

    /** Whether bundles signed with an unregistered key may be installed. */
    var developerMode: Boolean
        get() = prefs.getBoolean(KEY_DEVELOPER_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_DEVELOPER_MODE, value).apply()

    /** Whether extensions that ask for it may read the app's own sessions. */
    var allowHostAccounts: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_HOST_ACCOUNTS, false)
        set(value) = prefs.edit().putBoolean(KEY_ALLOW_HOST_ACCOUNTS, value).apply()

    /** The address of another catalog than the default one, or null. */
    val catalogAddress: String?
        get() = prefs.getString(KEY_INDEX_URL, null)?.trim()?.takeIf { it.isNotEmpty() }

    /** When the catalog was last fetched, in milliseconds since 1970, or 0. */
    var lastFetchMs: Long
        get() = prefs.getLong(KEY_LAST_FETCH_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_FETCH_MS, value).apply()

    /** The digest of the kept catalog whose signature was last found to be right, or null. */
    var verifiedCatalogDigest: String?
        get() = prefs.getString(KEY_VERIFIED_CATALOG_DIGEST, null)
        set(value) = prefs.edit().putString(KEY_VERIFIED_CATALOG_DIGEST, value).apply()

    /** When the installed extensions were last compared with the catalog for an update, or 0. */
    var lastAutoUpdateMs: Long
        get() = prefs.getLong(KEY_LAST_AUTO_UPDATE_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_AUTO_UPDATE_MS, value).apply()

    /** Whether [id] was already put first in the lossless download orders. */
    fun wasPlacedFirst(id: String): Boolean = prefs.getBoolean("$KEY_PLACED_FIRST$id", false)

    /** Remembers that [id] was put first in the lossless download orders, which happens once. */
    fun notePlacedFirst(id: String) = prefs.edit().putBoolean("$KEY_PLACED_FIRST$id", true).apply()

    private companion object {
        const val KEY_AUTO_UPDATE = "auto_update"
        const val KEY_DEVELOPER_MODE = "developer_mode"
        const val KEY_ALLOW_HOST_ACCOUNTS = "allow_host_accounts"
        const val KEY_INDEX_URL = "extensions_index_url"
        const val KEY_LAST_FETCH_MS = "extensions_last_fetch_ms"
        const val KEY_VERIFIED_CATALOG_DIGEST = "extensions_verified_catalog_digest"
        const val KEY_LAST_AUTO_UPDATE_MS = "extensions_last_auto_update_ms"
        const val KEY_PLACED_FIRST = "download_first_"
    }
}
