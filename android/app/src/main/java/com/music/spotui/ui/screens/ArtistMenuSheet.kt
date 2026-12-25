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

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.extensions.OrpheonMenuEntries
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.update.AppNotice

/**
 * The options of an artist's page: what the Library's menu offers for the same artist
 * ([LibraryItemSheet]), without Unfollow, which is the button beside the dots. An artist can be
 * pinned while [following], because only then the Library has a row for them.
 */
@Composable
internal fun ArtistMenuSheet(artist: ArtistsModel, following: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val row = LibraryUiItem.Artist(artist)
    val options = buildList {
        add(
            MenuOption(MenuGlyphs.Share, Lang.t("Share")) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "https://open.spotify.com/artist/${artist.id}")
                    putExtra(Intent.EXTRA_SUBJECT, artist.name)
                }
                runCatching { context.startActivity(Intent.createChooser(send, Lang.t("Share"))) }
                    .onFailure { AppNotice.error(Lang.t("No app can share this link")) }
            },
        )
        if (following) {
            val pinned = isPinnedItem(row)
            add(
                MenuOption(
                    MenuGlyphs.Pin,
                    Lang.t(if (pinned) "Unpin artist" else "Pin artist"),
                    tint = if (pinned) ZiroRed else null,
                ) { LibraryPins.togglePin(context, row) },
            )
        }
        add(
            MenuOption(MenuGlyphs.Code, Lang.t("Show Spotify Code")) {
                SpotifyCodeState.show("spotify:artist:${artist.id}", artist.name, "", artist.coverUri)
            },
        )
    }
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = { MenuSheetHeader(cover = artist.coverUri, title = artist.name, subtitle = Lang.t("Artist"), round = true) },
    ) {
        MenuOptionRows(options, onDismiss)
        OrpheonMenuEntries(
            kind = "artist",
            uri = "spotify:artist:${artist.id}",
            title = artist.name,
            subtitle = row.subtitle,
            onDone = onDismiss,
        )
    }
}
