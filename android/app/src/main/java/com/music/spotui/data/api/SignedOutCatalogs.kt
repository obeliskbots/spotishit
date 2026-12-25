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
import com.music.spotui.data.cache.AccountLists
import com.music.spotui.data.cache.FeedSnapshotCache

/**
 * Removes the offline catalog of a login after its Log out, in every language, and the older
 * builds' catalog file when it belongs to that login. An account switch or a language change keeps
 * every catalog. [SpotifySession.logOut] records the removal before the session is cleared
 * ([mark]) and runs it after that ([remove]).
 */
internal object SignedOutCatalogs {
    /**
     * Records that the offline catalog of [owner] is to be removed. [SpotifySession.logOut]
     * calls it under the session change lock before it clears the session, so the record
     * always belongs to the Log out of the login it names; a removal that does not finish (a
     * step fails, or the process stops) runs again the next time the catalog is opened. The
     * record is dropped when [owner] signs in again ([cancel]).
     */
    fun mark(context: Context, owner: String) {
        if (owner.isBlank()) return
        val app = context.applicationContext
        if (!FeedSnapshotCache.markRemoval(HomeCache.catalogFolder(app), owner)) {
            Log.w("Api", "record of the offline catalog removal was not written; the catalog of the signed-out login is kept")
        }
    }

    /**
     * Drops the record of a pending removal of [owner]'s offline catalog, for a sign-in of that
     * login (H38). Called by [SpotifySession.changeSession] under the account lock together with
     * storing the new session, and the removal checks the record under the same lock before it
     * moves the folder aside, so a removal that starts late never removes the catalog of a
     * login that signed in again, whichever catalog instance or folder selection is in use.
     */
    fun cancel(context: Context, owner: String) {
        if (owner.isBlank()) return
        val app = context.applicationContext
        FeedSnapshotCache.cancelRemoval(HomeCache.catalogFolder(app), owner)
    }

    /**
     * Runs the recorded removal of [owner]'s offline catalog on a background thread. Nothing
     * is removed when the record was dropped meanwhile ([cancel]) or [owner] is
     * signed in by then. The login's queued like changes are removed by
     * [SpotifySession.logOut] before the session is cleared ([LikeQueue.forgetAccount]).
     */
    fun remove(context: Context, owner: String) {
        if (owner.isBlank()) return
        val app = context.applicationContext
        Thread({
            AccountLists.clear(app)
            if (!HomeCache.persistent(app).removeLogin(owner)) {
                Log.w("Api", "offline catalog of the signed-out login was not fully removed; it is tried again at the next start")
            }
        }, "spotishit-catalog-signout").apply {
            isDaemon = true
            start()
        }
    }
}
