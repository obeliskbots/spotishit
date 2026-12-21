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

package com.music.spotui.ui.navigation

import androidx.annotation.DrawableRes
import androidx.navigation.NavController
import com.music.spotui.R

sealed class Routes(
    @DrawableRes val icon : Int = 0,
    val label : String,
    val route : String
) {
    object Home : Routes(icon = R.drawable.ic_home_filled, label = "Home", route = "home")
    object Search : Routes(icon = R.drawable.ic_search_big, label = "Search", route = "search")
    object Library : Routes(icon = R.drawable.ic_library_big, label = "Library", route = "library")
    object Album : Routes(0, "Album", "album")
    object Player : Routes(0, "Player", "player")
    object Artist : Routes(0, "Artist", "artist")
    object ArtistReleases : Routes(0, "ArtistReleases", "artistreleases")
    object Playlist : Routes(0, "Playlist", "playlist")
    object Show : Routes(0, "Show", "show")
    object Audiobook : Routes(0, "Audiobook", "audiobook")
    object Queue : Routes(0, "Queue", "queue")
    object Liked : Routes(0, "Liked", "liked")
    object Downloads : Routes(0, "Downloads", "downloads")
    object Cached : Routes(0, "Cached", "cached")
    object Category : Routes(0, "Category", "category")
    object Login : Routes(0, "Login", "login")
    object Onboarding : Routes(0, "Onboarding", "onboarding")
    object Setup : Routes(0, "Setup", "setup")
    object Permissions : Routes(0, "Permissions", "permissions")
    object Settings : Routes(0, "Settings", "settings")
    object History : Routes(0, "History", "history")
    object Replay : Routes(0, "Replay", "replay")
    object Catchup : Routes(0, "Spotify Catchup", com.music.spotui.playcount.SpotifyCatchup.CATCHUP_ROUTE)
    object Radio : Routes(0, "Radio", "radio")
    object Servers : Routes(0, "Your servers", "servers")
    object Previews : Routes(0, "Previews", "previews")
    object Extensions : Routes(0, "Extensions", "extensions")
    object TvCompanion : Routes(0, "Spotishit TV", "tv_companion")
}

/** Builds a Spotishit TV companion route, optionally carrying a scanned `spotishit://tv-pair` URI. */
fun tvCompanionRoute(pairUri: String = ""): String =
    if (pairUri.isBlank()) Routes.TvCompanion.route
    else "${Routes.TvCompanion.route}?pairUri=${android.net.Uri.encode(pairUri)}"

/** Builds an Extension detail route. */
fun extensionDetailRoute(id: String): String =
    "${Routes.Extensions.route}/${android.net.Uri.encode(id)}"

/** The route pattern of the extension store screen, as registered in the navigation graph. */
const val EXTENSION_STORE_PATTERN = "extensions?filter={filter}"

/**
 * Opens the page of extension [id] with the extension store beneath it, so Back from the page
 * returns to the store instead of the screen the listener came from. When the store is already
 * on the back stack (the page was opened from the store), only the page is added.
 */
fun NavController.openExtensionPage(id: String) {
    val storeOpen = runCatching { getBackStackEntry(EXTENSION_STORE_PATTERN) }.isSuccess
    if (!storeOpen) navigate(Routes.Extensions.route)
    navigate(extensionDetailRoute(id))
}

/** The extension id when [route] is an extension page built by [extensionDetailRoute], else null. */
fun extensionPageId(route: String): String? {
    val rest = route.removePrefix("${Routes.Extensions.route}/")
    if (rest == route || rest.isEmpty() || '/' in rest || '?' in rest) return null
    return android.net.Uri.decode(rest)
}

/** Builds an extension debug console route. */
fun extensionDebugRoute(id: String): String =
    "${Routes.Extensions.route}/${android.net.Uri.encode(id)}/debug"

/** Builds an APK extension approval route. */
fun extensionApproveRoute(id: String): String =
    "${Routes.Extensions.route}/${android.net.Uri.encode(id)}/approve"

/** Builds a Dangerous Mode consent route. */
fun extensionDangerousRoute(id: String): String =
    "${Routes.Extensions.route}/${android.net.Uri.encode(id)}/dangerous"

/** Builds a Browse-category route carrying the search genre and a display title. */
fun categoryRoute(genre: String, title: String): String =
    "${Routes.Category.route}/${android.net.Uri.encode(genre)}?title=${android.net.Uri.encode(title)}"

/** Builds a playlist route carrying the Spotify playlist id (and a display name). */
fun playlistRoute(id: String, name: String = ""): String =
    "${Routes.Playlist.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** Builds a podcast-show route carrying the Spotify show id (and a display name). */
fun showRoute(id: String, name: String = ""): String =
    "${Routes.Show.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/**
 * Builds an audiobook route carrying the catalog audiobook id (or `lv:<recording id>`) and the
 * title, author and cover the page shows while it loads.
 */
fun audiobookRoute(id: String, name: String = "", author: String = "", cover: String = ""): String =
    "${Routes.Audiobook.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}" +
        "&author=${android.net.Uri.encode(author)}&cover=${android.net.Uri.encode(cover)}"

/**
 * Builds an artist route. When the exact Spotify artist id is known it is
 * carried along so the artist page opens the exact artist instead of
 * re-resolving the name via a fuzzy search ("RAM" must not open "Rammstein").
 */
fun artistRoute(name: String, id: String = ""): String {
    val base = "${Routes.Artist.route}/${android.net.Uri.encode(name)}"
    return if (id.isBlank()) base
    else "$base?id=${android.net.Uri.encode(id)}"
}

/**
 * Builds the route of an artist's full discography. The Spotify artist id is passed when known,
 * so the list belongs to the artist whose page was open and not to the first name match.
 */
fun artistReleasesRoute(artistName: String, artistId: String = ""): String {
    val base = "${Routes.ArtistReleases.route}/$artistName"
    return if (artistId.isBlank()) base else "$base?id=${android.net.Uri.encode(artistId)}"
}

/**
 * Builds an album route, optionally carrying the artist so same-named albums by
 * different artists resolve to the right one. The artist and release date values are URL-encoded;
 * the release date is passed when the caller knows it, so an album opened from Search shows it.
 */
@JvmOverloads
fun albumRoute(name: String, artist: String = "", releaseDate: String = ""): String {
    val base = "${Routes.Album.route}/$name"
    val query = listOfNotNull(
        artist.takeIf { it.isNotBlank() }?.let { "artist=${android.net.Uri.encode(it)}" },
        releaseDate.takeIf { it.isNotBlank() }?.let { "date=${android.net.Uri.encode(it)}" },
    )
    return if (query.isEmpty()) base else "$base?${query.joinToString("&")}"
}
