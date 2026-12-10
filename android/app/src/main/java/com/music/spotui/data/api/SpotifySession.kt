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

package com.music.spotui.data.api

import android.content.Context

/**
 * Stores the Spotify session values used to mint web access tokens: the `sp_dc`
 * cookie and the optional `sp_key` cookie. Both are kept in the private
 * `spotify_session` preferences file.
 *
 * Set `sp_dc` with [setSpDc]. To obtain it, log in at open.spotify.com, open the
 * browser developer tools, and copy the `sp_dc` value from the cookie storage.
 */
object SpotifySession {
    private const val PREFS = "spotify_session"
    private const val KEY_SP_DC = "sp_dc"
    private const val KEY_SP_KEY = "sp_key"

    /** Returns the stored `sp_dc` cookie value, or an empty string when none is set. */
    fun spDc(context: Context): String = readValue(context, KEY_SP_DC)

    /**
     * Stores the `sp_dc` cookie value after trimming whitespace. When the value
     * changes, the cached Spotify home and library data is cleared so that the
     * next load comes from the new account.
     */
    fun setSpDc(context: Context, value: String) {
        val normalized = value.trim()
        if (spDc(context) != normalized) {
            Api.HomeCache.clear(context)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SP_DC, normalized)
            .apply()
        com.music.spotui.connect.ConnectManager.onAuthChanged(context)
    }

    /** Returns the stored `sp_key` cookie value, or an empty string when none is set. */
    fun spKey(context: Context): String = readValue(context, KEY_SP_KEY)

    /** Stores the `sp_key` cookie value after trimming whitespace. */
    fun setSpKey(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SP_KEY, value.trim())
            .apply()
    }

    private fun readValue(context: Context, key: String): String {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key, null)
        if (stored == null || stored.isBlank()) return ""
        return stored
    }
}
