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
import com.music.spotui.local.LocalFolder
import com.music.spotui.local.LocalGroup
import com.music.spotui.local.key

/** A page of the app. As a tab of the bar it shows [icon], and [openIcon] while it is the current tab. */
sealed class Routes(
    @DrawableRes val icon : Int = 0,
    val label : String,
    val route : String,
    @DrawableRes val openIcon : Int = icon,
) {
    object Home : Routes(R.drawable.spotishit_tab_home, "Home", "home", R.drawable.spotishit_tab_home_on)
    object Search : Routes(R.drawable.spotishit_tab_search, "Search", "search")
    object Library : Routes(R.drawable.spotishit_tab_library, "Library", "library")
    object Album : Routes(0, "Album", "album")
    object Player : Routes(0, "Player", "player")
    object Artist : Routes(0, "Artist", "artist")
    object LocalMusic : Routes(0, "Local", "local")
    object ArtistReleases : Routes(0, "ArtistReleases", "artistreleases")
    object Playlist : Routes(0, "Playlist", "playlist")
    object Folder : Routes(0, "Folder", "folder")
    object Show : Routes(0, "Show", "show")
    object Episode : Routes(0, "Episode", "episode")
    object Audiobook : Routes(0, "Audiobook", "audiobook")
    object Liked : Routes(R.drawable.spotishit_tab_liked, "Liked", "liked", R.drawable.spotishit_tab_liked_on)
    object Downloads : Routes(R.drawable.spotishit_tab_downloads, "Downloads", "downloads")
    object Cached : Routes(0, "Cached", "cached")
    object Category : Routes(0, "Category", "category")
    object Login : Routes(0, "Login", "login")
    object Onboarding : Routes(0, "Onboarding", "onboarding")
    object Setup : Routes(0, "Setup", "setup")
    object Permissions : Routes(0, "Permissions", "permissions")
    object DriveSetup : Routes(0, "Google Drive", "drive-setup")
    object BedtimeSetup : Routes(0, "Bedtime", "bedtime-setup")
    object Bedtime : Routes(0, "Bedtime", "bedtime")
    object Drive : Routes(0, "Google Drive", "drive")
    object DriveSongs : Routes(0, "Google Drive", "drive-songs")
    object Settings : Routes(R.drawable.spotishit_tab_settings, "Settings", "settings")
    object History : Routes(R.drawable.spotishit_tab_history, "History", "history")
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

/**
 * A name as a part of a page's address. The navigation library throws for an address without a page,
 * and one with an empty part has none, so a missing name is sent as a space.
 */
private fun namePart(name: String): String = android.net.Uri.encode(name.ifEmpty { " " })

/** Builds a Browse-category route carrying the search genre and a display title. */
fun categoryRoute(genre: String, title: String): String =
    "${Routes.Category.route}/${namePart(genre)}?title=${android.net.Uri.encode(title)}"

/** Builds the route of a page of the phone's own music; [key] names the group ([LocalGroup.find]). */
internal fun localGroupRoute(kind: LocalGroup.Kind, key: String): String =
    "${Routes.LocalMusic.route}/${kind.name}?key=${android.net.Uri.encode(key)}"

/** Builds the route of an album of the phone's own music, by its MediaStore [id] and its name. */
fun localAlbumRoute(id: Long, name: String): String = localGroupRoute(LocalGroup.Kind.ALBUM, LocalGroup.albumKey(id, name))

/** Builds the route of an artist of the phone's own music. */
fun localArtistRoute(name: String): String = localGroupRoute(LocalGroup.Kind.ARTIST, name)

/** Builds the route of a folder with music on the phone. */
fun localFolderRoute(folder: LocalFolder): String = localGroupRoute(LocalGroup.Kind.FOLDER, folder.key)

/** Builds a playlist route carrying the Spotify playlist id (and a display name). */
fun playlistRoute(id: String, name: String = ""): String =
    "${Routes.Playlist.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** Builds the route of a Library folder's page. */
fun folderRoute(id: String): String = "${Routes.Folder.route}/${android.net.Uri.encode(id)}"

/** Builds a podcast-show route carrying the Spotify show id (and a display name). */
fun showRoute(id: String, name: String = ""): String =
    "${Routes.Show.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/**
 * Builds the route of an episode's page, carrying the episode id, its title and the moment
 * [startMs] a link asks to start from (0 for none).
 */
fun episodeRoute(id: String, name: String = "", startMs: Long = 0L): String =
    "${Routes.Episode.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}" +
        if (startMs > 0L) "&start=$startMs" else ""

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
    val base = "${Routes.Artist.route}/${namePart(name)}"
    return if (id.isBlank()) base
    else "$base?id=${android.net.Uri.encode(id)}"
}

/** The route of the folder [place] on a server of the listener, as [com.music.spotui.library.ServersViewModel.place] names it. */
fun serverRoute(place: String): String = "${Routes.Servers.route}?place=${android.net.Uri.encode(place)}"

/**
 * Builds the route of an artist's full discography. The Spotify artist id is passed when known,
 * so the list belongs to the artist whose page was open and not to the first name match.
 */
fun artistReleasesRoute(artistName: String, artistId: String = ""): String {
    val base = "${Routes.ArtistReleases.route}/${namePart(artistName)}"
    return if (artistId.isBlank()) base else "$base?id=${android.net.Uri.encode(artistId)}"
}

/**
 * Builds an album route, optionally carrying the artist so same-named albums by
 * different artists resolve to the right one. The artist and release date values are URL-encoded;
 * the release date is passed when the caller knows it, so an album opened from Search shows it.
 * With the catalog [id] the page reads this release directly; without it the album is searched by name.
 * A caller that knows a song of the album and not its id passes [com.music.spotui.data.api.AlbumPageCache.ofSong].
 */
@JvmOverloads
fun albumRoute(name: String, artist: String = "", releaseDate: String = "", id: String = ""): String {
    val base = "${Routes.Album.route}/${namePart(name)}"
    val query = listOfNotNull(
        artist.takeIf { it.isNotBlank() }?.let { "artist=${android.net.Uri.encode(it)}" },
        releaseDate.takeIf { it.isNotBlank() }?.let { "date=${android.net.Uri.encode(it)}" },
        id.takeIf { it.isNotBlank() }?.let { "id=${android.net.Uri.encode(it)}" },
    )
    return if (query.isEmpty()) base else "$base?${query.joinToString("&")}"
}
