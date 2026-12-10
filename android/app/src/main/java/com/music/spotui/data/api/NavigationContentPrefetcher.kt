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
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Warms the screens that are not the first destination so that switching tabs
 * shows content immediately.
 *
 * The work runs once per signed-in session, after a short delay, and each
 * request is isolated so one failure cannot cancel the others.
 */
@Singleton
class NavigationContentPrefetcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: AppRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val warmedSession = AtomicReference<Int?>(null)

    /** Starts a background warm-up for the library, account, artists and search tiles. */
    fun warmSecondaryDestinations() {
        val session = SpotifySession.spDc(context).takeIf { it.isNotBlank() } ?: return
        val fingerprint = session.hashCode()
        if (warmedSession.getAndSet(fingerprint) == fingerprint) return
        scope.launch {
            delay(350)
            supervisorScope {
                launch { repository.provideLibrary().collect { } }
                launch { repository.provideAccount().collect { } }
                launch { repository.provideFollowedArtists().collect { } }
                launch { BrowseTileImages.prefetchSearchSection(context) }
            }
        }
    }
}
