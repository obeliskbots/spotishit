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

import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.library.LibraryFolder
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.folderCountText

/**
 * One row of the "Your Library" list. [stableKey] identifies the row across
 * recompositions and list updates; [title] and [subtitle] are the visible text.
 */
sealed interface LibraryUiItem {
    val stableKey: String
    val title: String
    val subtitle: String

    /** A saved album or playlist, or one of the built-in shortcuts such as Liked Songs. */
    data class Entry(val value: LibraryEntry) : LibraryUiItem {
        override val stableKey: String = "entry:${value.spotifyId}"
        override val title: String = value.name
        override val subtitle: String = value.subtitle
    }

    /** A followed artist. The key uses the Spotify artist id, or the name when the id is blank. */
    data class Artist(val value: ArtistsModel) : LibraryUiItem {
        override val stableKey: String = "artist:" + value.id.ifBlank { value.name }
        override val title: String = value.name
        override val subtitle: String get() = Lang.t("Artist")
    }

    /** A folder of playlists. */
    data class Folder(val value: LibraryFolder) : LibraryUiItem {
        override val stableKey: String = "folder:${value.id}"
        override val title: String = value.name
        override val subtitle: String get() = folderCountText(value)
    }

    /** A playlist that a folder still names but that the account's library no longer has. */
    data class Missing(val id: String) : LibraryUiItem {
        override val stableKey: String = "missing:$id"
        override val title: String get() = Lang.t("This playlist is no longer available")
        override val subtitle: String get() = Lang.t("Playlist")
    }
}
