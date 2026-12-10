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

package com.music.spotui.modes

import android.content.Context
import com.music.spotui.data.api.SpotifySession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Snapshot of the active app source modes.
 *
 * At least one of [spotify] or [local] is always enabled once [chosen] is true.
 */
data class Modes(
    val spotify: Boolean = true,
    val local: Boolean = false,
    val chosen: Boolean = false,
)

/**
 * Persistent store for the Spotify and Local mode switches (`spotishit_modes`).
 *
 * Existing installs that already have a Spotify session are migrated silently to
 * `spotify = true, local = false, chosen = true` so the first-start chooser is
 * never shown to them.
 */
object AppModes {
    private const val PREFS_NAME = "spotishit_modes"
    private const val KEY_SPOTIFY = "spotify"
    private const val KEY_LOCAL = "local"
    private const val KEY_CHOSEN = "chosen"

    private val _state = MutableStateFlow(Modes())
    val state: StateFlow<Modes> = _state.asStateFlow()

    private val _spotifyFlow = MutableStateFlow(true)
    val spotifyFlow: StateFlow<Boolean> = _spotifyFlow.asStateFlow()

    @Volatile
    private var loaded = false

    @JvmStatic
    fun ensure(context: Context): Modes {
        if (loaded) return _state.value
        synchronized(this) {
            if (loaded) return _state.value
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var chosen = prefs.getBoolean(KEY_CHOSEN, false)
            var spotify = prefs.getBoolean(KEY_SPOTIFY, true)
            var local = prefs.getBoolean(KEY_LOCAL, false)

            if (!chosen && SpotifySession.spDc(appCtx).isNotBlank()) {
                spotify = true
                local = false
                chosen = true
                prefs.edit()
                    .putBoolean(KEY_SPOTIFY, true)
                    .putBoolean(KEY_LOCAL, false)
                    .putBoolean(KEY_CHOSEN, true)
                    .apply()
            } else if (chosen && !spotify && !local) {
                spotify = true
                prefs.edit().putBoolean(KEY_SPOTIFY, true).apply()
            }

            val resolved = Modes(spotify = spotify, local = local, chosen = chosen)
            _state.value = resolved
            _spotifyFlow.value = resolved.spotify
            loaded = true
            return resolved
        }
    }

    @JvmStatic
    fun spotifyEnabled(context: Context): Boolean = ensure(context).spotify

    @JvmStatic
    fun localEnabled(context: Context): Boolean = ensure(context).local

    @JvmStatic
    fun isChosen(context: Context): Boolean = ensure(context).chosen

    @JvmStatic
    fun setModes(context: Context, spotify: Boolean, local: Boolean, chosen: Boolean = true): Boolean {
        if (!spotify && !local) return false
        val appCtx = context.applicationContext
        synchronized(this) {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SPOTIFY, spotify)
                .putBoolean(KEY_LOCAL, local)
                .putBoolean(KEY_CHOSEN, chosen)
                .apply()
            val updated = Modes(spotify = spotify, local = local, chosen = chosen)
            _state.value = updated
            _spotifyFlow.value = updated.spotify
            loaded = true
        }
        // Connect follows the Spotify mode: it registers when the mode turns on with a
        // session present and unregisters when the mode turns off.
        com.music.spotui.connect.ConnectManager.onAuthChanged(appCtx)
        return true
    }

    @JvmStatic
    fun setSpotify(context: Context, enabled: Boolean): Boolean {
        val current = ensure(context)
        if (!enabled && !current.local) return false
        return setModes(context, spotify = enabled, local = current.local, chosen = true)
    }

    @JvmStatic
    fun setLocal(context: Context, enabled: Boolean): Boolean {
        val current = ensure(context)
        if (!enabled && !current.spotify) return false
        return setModes(context, spotify = current.spotify, local = enabled, chosen = true)
    }
}

/**
 * Convenience accessor for Spotify mode state.
 */
object SpotifyMode {
    @JvmStatic
    fun enabled(context: Context): Boolean = AppModes.spotifyEnabled(context)

    @JvmStatic
    fun flow(): StateFlow<Boolean> = AppModes.spotifyFlow
}
