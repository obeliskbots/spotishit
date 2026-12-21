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
import android.util.Log

/**
 * Stores the Spotify session values used to mint web access tokens: the `sp_dc`
 * cookie and the optional `sp_key` cookie. Both are kept in the private
 * `spotify_session` preferences file.
 *
 * Set `sp_dc` with [setSpDc]. To obtain it, log in at open.spotify.com, open the
 * browser developer tools, and copy the `sp_dc` value from the cookie storage.
 */
object SpotifySession {
    private const val TAG = "SpotifySession"
    private const val PREFS = "spotify_session"
    private const val KEY_SP_DC = "sp_dc"
    private const val KEY_SP_KEY = "sp_key"

    /** Returns the stored `sp_dc` cookie value, or an empty string when none is set. */
    fun spDc(context: Context): String = readValue(context, KEY_SP_DC)

    /** Serialises session changes, so two changes never run at the same time. */
    private val changeLock = Any()

    /**
     * Stores the `sp_dc` cookie value after trimming whitespace. When the value
     * changes, the cached Spotify home and library data is cleared so that the
     * next load comes from the new account.
     */
    fun setSpDc(context: Context, value: String) {
        replaceSession(context, value)
        com.music.spotui.connect.ConnectManager.onAuthChanged(context)
    }

    /**
     * Stores both session cookies as one change, so no request can pair the new `sp_dc` with
     * the previous `sp_key`. Used by sign-in and sign-out.
     */
    fun setSession(context: Context, spDc: String, spKey: String) {
        changeSession(context, spDc, spKey)
        com.music.spotui.connect.ConnectManager.onAuthChanged(context)
    }

    /**
     * Logs the signed-in account out and returns the login that was retired (see
     * [Api.HomeCache.accountOwner]), an empty string when nobody was signed in, or null when the
     * Log out was not made. Everything that decides which login is retired runs under the
     * session change lock, in this order:
     *
     * - The login is read, so a sign-in that finished just before is the one retired, never the
     *   login before it (H34). When [expected] is given (the account a screen showed when the
     *   Log out was chosen) and the session was replaced or signed in again since it was read,
     *   nothing is done and null is returned (H37).
     * - The login's queued like changes are removed and written before the session is cleared
     *   ([LikeQueue.forgetAccount]); when they cannot be written, nothing else is done and null
     *   is returned, so a discarded change can never be sent after the login returns (M49).
     * - The removal of the login's offline catalog is recorded, then the session is cleared.
     *
     * The catalog itself is removed afterwards on a background thread
     * ([Api.HomeCache.removeSignedOutCatalog]); a sign-in of the same login before that cancels
     * it (see [changeSession]). Other logins keep their catalog and changes. [spKey] is the
     * `sp_key` to store with the cleared session, or null to clear it with `sp_dc`.
     */
    internal fun logOut(context: Context, spKey: String? = null, expected: Api.HomeCache.Scope? = null): String? {
        val owner: String
        synchronized(changeLock) {
            owner = Api.HomeCache.accountOwner(context)
            val generation = Api.HomeCache.generation()
            if (expected != null && (expected.owner != owner || expected.generation != generation)) {
                Log.i(TAG, "Log out not made: the account changed after it was chosen")
                return null
            }
            if (owner.isNotBlank()) {
                if (!LikeQueue.forgetAccount(context, owner, generation)) {
                    Log.w(TAG, "Log out not made: the queued like changes of the account could not be removed")
                    return null
                }
                Api.HomeCache.markCatalogRemoval(context, owner)
            }
            changeSession(context, "", spKey)
        }
        authChanged(context)
        if (owner.isNotBlank()) Api.HomeCache.removeSignedOutCatalog(context, owner)
        return owner
    }

    /** Tells Spotify Connect that the sign-in changed, after a Log out; tests replace it. */
    @Volatile internal var authChanged: (Context) -> Unit = { com.music.spotui.connect.ConnectManager.onAuthChanged(it) }

    /** The part of [setSpDc] that stores the value; returns true when it changed. */
    internal fun replaceSession(context: Context, value: String): Boolean = changeSession(context, value, null)

    /**
     * Stores the session cookies. When [spKey] is null it is left as it is if `sp_dc` is
     * unchanged, and cleared if `sp_dc` changes, so a new `sp_dc` is never paired with the
     * previous session's `sp_key`. When `sp_dc` changes,
     * the whole change runs in this order: the previous session's token is dropped and token
     * requests wait ([SpotifyTokenProvider.beginSessionChange]); every account-scoped cache is
     * retired and the new cookies are stored under the same lock ([Api.HomeCache.retireAccount]);
     * and token requests resume for the new session ([SpotifyTokenProvider.endSessionChange]).
     * The offline catalog on disk keeps a folder per account, so nothing there is removed; a
     * removal recorded at an earlier Log out of the login signing in is cancelled.
     * Nothing of the new session is cleared after it became visible. Returns true when `sp_dc`
     * changed.
     */
    internal fun changeSession(context: Context, spDc: String, spKey: String?): Boolean {
        val normalized = spDc.trim()
        synchronized(changeLock) {
            val changed = spDc(context) != normalized
            if (!changed) {
                if (spKey != null) store(context, null, spKey)
                return false
            }
            SpotifyTokenProvider.beginSessionChange()
            try {
                Api.HomeCache.retireAccount(context) {
                    store(context, normalized, spKey ?: "")
                    // A login that signs in again keeps its offline catalog: a removal recorded at
                    // its Log out is cancelled here, under the lock that removal checks (H38).
                    if (normalized.isNotEmpty()) Api.HomeCache.cancelCatalogRemoval(context, Api.HomeCache.accountOwner(context))
                }
            } finally {
                SpotifyTokenProvider.endSessionChange()
            }
            return true
        }
    }

    /** Writes the given cookie values; a null value is left as it is. */
    private fun store(context: Context, spDc: String?, spKey: String?) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (spDc != null) editor.putString(KEY_SP_DC, spDc)
        if (spKey != null) editor.putString(KEY_SP_KEY, spKey.trim())
        editor.apply()
    }

    /** Returns the stored `sp_key` cookie value, or an empty string when none is set. */
    fun spKey(context: Context): String = readValue(context, KEY_SP_KEY)

    private fun readValue(context: Context, key: String): String {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key, null)
        if (stored == null || stored.isBlank()) return ""
        return stored
    }
}
