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

package com.music.spotui.data.preferences

import android.content.Context

// Local record of artists followed from the app (keyed by Spotify artist id), read for the
// announcements of new releases, and as the only record while nobody is signed in. What the
// Follow buttons show is held by [com.music.spotui.library.FollowedArtists].

fun addFollowedArtist(context: Context, artistId: String, name: String, owner: String = "") {
    if (artistId.isBlank()) return
    // The logins that followed the artist, so that another account does not get its announcements.
    val owners = followedOwners(context, artistId).toMutableSet()
    if (owner.isNotEmpty()) owners.add(owner)
    context.getSharedPreferences("FollowedArtistOwners", Context.MODE_PRIVATE)
        .edit().putStringSet(artistId, owners).apply()
    context.getSharedPreferences("FollowedArtists", Context.MODE_PRIVATE)
        .edit().putString(artistId, name).apply()
}

fun removeFollowedArtist(context: Context, artistId: String) {
    if (artistId.isBlank()) return
    context.getSharedPreferences("FollowedArtistOwners", Context.MODE_PRIVATE)
        .edit().remove(artistId).apply()
    context.getSharedPreferences("FollowedArtists", Context.MODE_PRIVATE)
        .edit().remove(artistId).apply()
}

private fun followedOwners(context: Context, artistId: String): Set<String> {
    val value = context.getSharedPreferences("FollowedArtistOwners", Context.MODE_PRIVATE).all[artistId]
    return when (value) {
        is Set<*> -> value.mapNotNull { it as? String }.toSet()
        is String -> if (value.isEmpty()) emptySet() else setOf(value)
        else -> emptySet()
    }
}

/** Whether the artist was followed by another login than [owner]. */
fun followedByOther(context: Context, artistId: String, owner: String): Boolean =
    followedOwners(context, artistId).any { it.isNotEmpty() && it != owner }

fun followedArtistIds(context: Context): Set<String> =
    context.getSharedPreferences("FollowedArtists", Context.MODE_PRIVATE).all.keys.toSet()
