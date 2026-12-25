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
package com.music.spotui.drive

import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.ReplayPeriod
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Who listens on this phone, as far as it decides which backup belongs here. */
internal object DriveListener {
    private const val WAIT_MS = 4_000L

    /**
     * Stands for the Spotify account in the marks of a backup without naming it, so that a phone
     * with another account is not offered its settings as its own. Empty while no account is known.
     */
    fun mark(context: Context): String = name(context)?.ifBlank { null }?.let { digest(it.toByteArray()).take(16) }.orEmpty()

    /** [mark] for the page that connects Drive: right after the sign-in the account may not be read yet. Blocking. */
    fun markNow(context: Context): String = mark(context).ifEmpty {
        runBlocking { withTimeoutOrNull(WAIT_MS) { ProfileCache.ensure(context).join() } }
        mark(context)
    }

    private fun name(context: Context): String? {
        HomeCache.account?.let { return it.name }
        val key = HomeCache.accountCacheKey(context)
        return if (key.isEmpty()) null else HomeCache.persistent(context).account(key)?.name
    }

    /** Whether songs were played on this phone, so it has a history and settings of its own. Blocking. */
    fun used(): Boolean = runCatching { runBlocking { ListeningStats.summary(ReplayPeriod.ALL_TIME).totalPlays > 0 } }.getOrDefault(false)
}
