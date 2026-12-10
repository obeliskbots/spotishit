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
package com.music.spotui.plugins

import android.content.Context

/** Reads and changes a per-plugin Spotify account credential grant. */
interface PluginCredentialGrants {
    fun isGranted(packageName: String, signingCertSha256: String): Boolean
    fun setGranted(packageName: String, signingCertSha256: String, granted: Boolean)
}

/** Stores each plugin's Spotify account credential grant separately from plugin approval. */
class PluginCredentialGrantStore(context: Context) : PluginCredentialGrants {
    private val preferences = context.applicationContext.getSharedPreferences("plugin_credentials", Context.MODE_PRIVATE)

    override fun isGranted(packageName: String, signingCertSha256: String): Boolean =
        preferences.getString(packageName, null)?.equals(signingCertSha256, ignoreCase = true) == true

    override fun setGranted(packageName: String, signingCertSha256: String, granted: Boolean) {
        preferences.edit().apply {
            if (granted) putString(packageName, signingCertSha256.lowercase()) else remove(packageName)
        }.apply()
    }
}
