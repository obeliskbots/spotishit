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
import com.music.spotui.data.cache.FeedSnapshotCache

/**
 * The account that one request was started for. The request shows and keeps what it reads only
 * while the data of this account is still the current one (see [HomeCache.isCurrent]).
 */
internal class AccountRequest(val context: Context) {
    val key: String = HomeCache.scopedAccountKey(context)
    val generation: Long = HomeCache.generation()
    val catalog: FeedSnapshotCache get() = HomeCache.persistent(context)

    /** Whether this account is still signed in and its data was not cleared since. */
    fun isCurrent(): Boolean = HomeCache.isCurrent(context, key, generation)

    /** Like [isCurrent], and also true while nobody was signed in and nobody signed in since. */
    fun isUnchanged(): Boolean = HomeCache.isUnchanged(context, key, generation)

    /** Whether the signed-in key is still this one, also when its data was cleared meanwhile. */
    fun isSameKey(): Boolean = key == HomeCache.scopedAccountKey(context)

    /** Runs [change], an in-memory change, only while [isCurrent] holds. */
    fun publish(change: () -> Unit): Boolean = HomeCache.publish(context, key, generation, block = change)

    /** See [HomeCache.readCurrent]. */
    fun <T : Any> read(read: () -> T?, keep: (T) -> Unit = {}): T? =
        HomeCache.readCurrent(context, key, generation, read, keep)

    /**
     * Whether an answer for [list] can be shown and stored although it may be [empty] while the
     * copy on the phone, [stored], has entries; see [EmptyAnswers.believed].
     */
    fun believesEmpty(list: String, empty: Boolean, stored: Boolean): Boolean =
        EmptyAnswers.believed("$key:$list", empty, stored).also {
            if (!it) Log.w("Api", "$list: an empty answer is not kept yet")
        }

    /** The server still has [list] as it is stored: an empty answer before this one no longer counts. */
    fun listUnchanged(list: String) {
        EmptyAnswers.believed("$key:$list", empty = false, stored = true)
    }
}
