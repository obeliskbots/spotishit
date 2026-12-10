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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyUser
import com.music.spotui.data.entity.AccountModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Display name and avatar of the signed-in Spotify account, shown in the Home
 * header.
 *
 * [hydrate] restores the values saved by the previous session from the
 * [Api.HomeCache] account record, so the header is populated before the network
 * call finishes. [ensure] then fetches the current profile through the `me`
 * request once per process (or again when only the saved copy was restored)
 * and writes the result back to the account record. The properties are Compose
 * state, so the header recomposes when either value changes.
 */
object ProfileCache {
    /** Display name of the signed-in account, or null until a value is known. */
    var name by mutableStateOf<String?>(null)
        private set

    /** Avatar URL of the signed-in account, or null until a value is known. */
    var imageUrl by mutableStateOf<String?>(null)
        private set

    /** True while the displayed values come from the saved copy and not from a live profile request. */
    @Volatile
    private var restoredFromSnapshot = false

    private val fetching = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Makes sure the header has a profile. A live request runs when no name is
     * known yet or when the displayed values are only the restored copy, and no
     * other request is already running.
     */
    fun ensure(context: Context) {
        hydrate()
        if ((name == null || restoredFromSnapshot) && fetching.compareAndSet(false, true)) {
            scope.launch {
                try {
                    if (SpotifyTokenProvider.ensureToken(context)) {
                        Spotify.me().onSuccess { user ->
                            val account = user.toAccountModel()
                            name = account.name
                            imageUrl = account.imageUrl
                            restoredFromSnapshot = false
                            Api.HomeCache.saveAccount(context, account)
                        }
                    }
                } finally {
                    fetching.set(false)
                }
            }
        }
    }

    /**
     * Copies the saved account record into the displayed values. Nothing changes
     * when no record exists or when both saved fields are blank.
     */
    fun hydrate() {
        val account = Api.HomeCache.account ?: return
        if (account.name.isBlank() && account.imageUrl.isBlank()) return
        name = account.name
        imageUrl = account.imageUrl
        restoredFromSnapshot = true
    }

    /**
     * Maps a profile response to the saved account record. The name falls back
     * to the account id, and the plan label capitalises the first letter of the
     * product value reported by the service.
     */
    private fun SpotifyUser.toAccountModel(): AccountModel {
        val plan = product?.let { raw ->
            if (raw.isEmpty()) raw else raw.substring(0, 1).uppercase(Locale.ROOT) + raw.substring(1)
        }
        return AccountModel(
            name = displayName ?: id,
            email = email.orEmpty(),
            imageUrl = images.firstOrNull()?.url.orEmpty(),
            plan = plan.orEmpty(),
        )
    }
}
