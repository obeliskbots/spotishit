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

package com.music.spotui.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/** One album as its page shows it. */
internal class ShownAlbum(
    /** The album's Spotify id, empty until the album request has answered. */
    val id: String,
    val name: String,
    /** The rows of the page in their order. */
    val songs: List<SongsModel>,
    val cover: String,
    val artists: List<AlbumArtist>,
    /** The kind and date of the release. */
    val facts: String,
    val details: AlbumDetails?,
) {
    val artistLine: String = artists.joinToString(", ") { it.name }
}

/**
 * The album [name] with the [songs] of its page, which are those of [read] in the chosen order, and the [details] that
 * the album request brings. [albums] is the cached new-releases list. When the album is missing from it (for example
 * when it was opened from search), the first song stands in.
 */
@Composable
internal fun rememberShownAlbum(
    name: String,
    albums: List<AlbumsModel>,
    read: List<SongsModel>,
    songs: List<SongsModel>,
    details: AlbumDetails?,
    releaseDate: String,
): ShownAlbum {
    val cached = remember(albums, name, details?.id, read) {
        val sameName = albums.filter { it.name == name }
        val id = details?.id.orEmpty()
        val singer = read.firstOrNull()?.singer.orEmpty().trim()
        sameName.firstOrNull { id.isNotEmpty() && it.spotifyId == id }
            ?: sameName.firstOrNull { album ->
                singer.isNotEmpty() && album.artists.split(",").any { it.trim().equals(singer, ignoreCase = true) }
            }
            ?: sameName.firstOrNull()
    }
    val cover = cached?.coverUri?.ifBlank { null } ?: songs.firstOrNull()?.coverUri.orEmpty()
    // The album request names its artists with their pictures. Until it has answered, or when it
    // names none, the names come from the list the album was opened from or from its first song.
    val artists: List<AlbumArtist> = remember(details, cached, read) {
        details?.artists?.ifEmpty { null }
            ?: (cached?.artists?.ifBlank { null } ?: read.firstOrNull()?.singer.orEmpty())
                .split(", ").filter { it.isNotBlank() }.map { AlbumArtist(it) }
    }
    val type = details?.type?.ifEmpty { null } ?: cached?.type.orEmpty()
    val facts = remember(details, type) {
        albumMetaText(
            type = type,
            date = details?.releaseDate?.ifEmpty { null } ?: cached?.time?.ifEmpty { null } ?: releaseDate,
            precision = details?.precision.orEmpty(),
        )
    }
    return remember(name, songs, cover, artists, facts, details) {
        ShownAlbum(details?.id.orEmpty(), name, songs, cover, artists, facts, details)
    }
}

/** Whether an album is in the listener's library. The mark changes only after Spotify confirms the change. */
@Stable
internal class AlbumInLibrary(saved: Boolean) {
    var saved by mutableStateOf(saved)

    /** A change is on its way. */
    var changing by mutableStateOf(false)
        private set

    /** Adds [album] to the library, or takes it out. */
    fun toggle(context: Context, album: ShownAlbum) {
        if (changing) return
        if (album.id.isBlank()) {
            AppNotice.show(Lang.t("This album is still loading"), AppNoticeKind.WARNING)
            return
        }
        val target = !saved
        changing = true
        val entry = LibraryEntry(
            spotifyId = album.id,
            name = album.name,
            subtitle = Lang.format("Album • {}", album.artistLine),
            coverUri = album.cover,
            isPlaylist = false,
            artists = album.artistLine,
            firstArtist = album.artists.firstOrNull()?.name.orEmpty(),
            firstArtistId = album.artists.firstOrNull()?.id.orEmpty(),
        )
        SpotifySync.setAlbumSaved(context, entry, target) { ok ->
            changing = false
            if (ok) {
                saved = target
            } else {
                AppNotice.show(Lang.t("Couldn't update your library"), AppNoticeKind.ERROR)
            }
        }
    }
}

/**
 * The library state of the album [id]. It comes from the account: the id is known once the album page has loaded, and
 * the state is read from this session's confirmed changes or the Library list.
 */
@Composable
internal fun rememberAlbumInLibrary(id: String): AlbumInLibrary {
    val context = LocalContext.current
    val library = remember(id) { AlbumInLibrary(SpotifySync.isAlbumSaved(id) == true) }
    LaunchedEffect(id) { SpotifySync.lookUpAlbum(context, id) { library.saved = it } }
    return library
}
