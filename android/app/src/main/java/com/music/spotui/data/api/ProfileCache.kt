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
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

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

    /**
     * True while the displayed values come from the saved copy and not from a live profile
     * request. Like [name] and [imageUrl], it changes only under the account data lock
     * ([Api.HomeCache.underAccountLock]), so a change for the previous account cannot interleave
     * with an account change.
     */
    @Volatile
    private var restoredFromSnapshot = false

    private val fetchLock = Any()

    /** The account data generation the running profile request started under, or [NO_FETCH]. */
    private var fetchingFor = NO_FETCH
    private const val NO_FETCH = -1L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Makes sure the header has a profile. A live request runs when no name is
     * known yet or when the displayed values are only the restored copy, and no
     * other request for the same session is already running. The answer is shown
     * and saved only while the account that started the request is still signed in.
     * Returns the background job, which callers may ignore.
     */
    fun ensure(context: Context): Job {
        val app = context.applicationContext
        // The account key reads stored values (and, the first time, the language table), so it
        // is read on a background thread rather than on the caller's, which is often the main one.
        return scope.launch {
            hydrate()
            if (name != null && !restoredFromSnapshot) return@launch
            // The key is read (and the in-memory data checked against it) before the generation,
            // so the generation already counts a drop caused by a language change.
            val accountKey = Api.HomeCache.scopedAccountKey(app)
            val generation = Api.HomeCache.generation()
            synchronized(fetchLock) {
                if (fetchingFor == generation) return@launch
                fetchingFor = generation
            }
            fetch(app, accountKey, generation)
        }
    }

    /** Reads the profile and shows and saves it only for the account and generation given. */
    private suspend fun fetch(context: Context, accountKey: String, generation: Long) {
        try {
            if (SpotifyTokenProvider.ensureToken(context)) {
                profileSource().onSuccess { user ->
                    val account = user.toAccountModel()
                    android.util.Log.i("SpotishitProfile", "profile picture ${pictureKind(account.imageUrl)}, ${user.images.size} size(s)")
                    Api.HomeCache.saveAccount(context, accountKey, generation, account) {
                        name = account.name
                        imageUrl = account.imageUrl
                        restoredFromSnapshot = false
                    }
                }
            }
        } finally {
            synchronized(fetchLock) {
                if (fetchingFor == generation) fetchingFor = NO_FETCH
            }
        }
    }

    /**
     * Forgets the displayed profile. Called only by [Api.HomeCache.retireAccount], with the
     * account data lock held, whenever the account data is retired (sign-in, sign-out, account
     * switch, language change), so the header never shows the previous account.
     */
    internal fun resetLocked() {
        name = null
        imageUrl = null
        restoredFromSnapshot = false
    }

    /**
     * Copies the saved account record into the displayed values. Nothing changes when a
     * profile is already shown, when no record exists, or when both saved fields are blank.
     * The record is read and copied under the account data lock, so a copy cannot land after
     * the account data was retired.
     */
    fun hydrate() {
        Api.HomeCache.underAccountLock {
            if (name != null) return@underAccountLock
            val account = Api.HomeCache.account ?: return@underAccountLock
            if (account.name.isBlank() && account.imageUrl.isBlank()) return@underAccountLock
            name = account.name
            imageUrl = account.imageUrl
            restoredFromSnapshot = true
        }
    }

    /**
     * Describes a profile picture address for the log without identifying the account: "none",
     * or the host and the first 12 characters of the image name, which name the kind of image
     * (for example "i.scdn.co ab6775700000" for a picture the listener uploaded).
     */
    internal fun pictureKind(url: String): String {
        if (url.isBlank()) return "none"
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return "unparsed"
        val name = uri.path.orEmpty().substringAfterLast('/')
        return "${uri.host.orEmpty()} ${name.take(12)}"
    }

    /** The request that reads the signed-in profile; tests replace it. */
    @Volatile
    internal var profileSource: suspend () -> Result<SpotifyUser> = { Spotify.me() }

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
