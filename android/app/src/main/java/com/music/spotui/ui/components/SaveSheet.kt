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

package com.music.spotui.ui.components

import android.content.Context
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.screens.AddToPlaylistSheet
import com.music.spotui.ui.screens.SaveSheetStart
import com.music.spotui.ui.viewmodel.LikedSongsViewModel

/**
 * Saving a song, the same way everywhere in the app.
 *
 * The plus of a song puts it in Liked Songs at once, with the phone's confirming touch feedback,
 * and opens a low sheet that shows where the song is saved; the listener can add it to playlists
 * there, or ignore the sheet and go on. The check of a saved song opens the same sheet. "Add to
 * playlist" in a menu opens the sheet at its full height and likes nothing by itself.
 *
 * The sheet is drawn by [SaveSheetHost] in the App shell, so it stays open when the page or menu
 * it was opened from goes away.
 */
object SaveSheet {
    internal class Request(val id: Long, val song: SongsModel, val start: SaveSheetStart)

    private var nextId = 0L

    /** The open sheet, or null. */
    internal var request by mutableStateOf<Request?>(null)
        private set

    /**
     * Whether the playing entry with address [url] has a save button. A public-domain audiobook
     * chapter, a podcast episode and a file on the phone are not songs of a catalog, so they
     * cannot be saved to Liked Songs. A song of another engine is saved on this phone.
     */
    fun canSave(url: String?): Boolean =
        !com.music.spotui.audiobook.FreeAudiobooks.isChapter(url) &&
            com.music.spotui.podcast.npv.EpisodeNow.episodeId(url) == null &&
            !com.metrolist.spotify.SpotifyLocalFile.isAddress(url) &&
            url?.startsWith("content://") != true

    /** Handles a tap on the save button of [song]; [view] gives the touch feedback. */
    @JvmStatic
    fun tap(context: Context, view: View?, song: SongsModel?) {
        song ?: return
        if (song.spotifyTrackId.isBlank() && isSongLiked(context, song.id.toString())) {
            // The sheet lists the playlists of the account, which cannot hold this song.
            if (like(context, song, false)) SaveHaptics.removed(view)
            return
        }
        if (!isSongLiked(context, song.id.toString())) {
            // A song that cannot be liked (no catalog id, signed out) is reported by SpotifySync.
            if (!like(context, song, true)) return
            SaveHaptics.saved(view)
        }
        if (LikeBus.usable(song.spotifyTrackId)) show(song, SaveSheetStart.LOW)
    }

    /** Opens the sheet at its full height for [song], as "Add to playlist" does. */
    @JvmStatic
    fun open(song: SongsModel?) {
        song ?: return
        if (!LikeBus.usable(song.spotifyTrackId)) {
            LikeBus.failed("This song can't be saved")
            return
        }
        show(song, SaveSheetStart.FULL)
    }

    /** Likes or unlikes [song] and shows it in, or takes it out of, an open Liked Songs page. */
    fun like(context: Context, song: SongsModel, liked: Boolean): Boolean =
        SpotifySync.setLiked(context, song.id, song.spotifyTrackId, liked, song) { ok ->
            if (ok) LikedSongsViewModel.notifySavedState(song, liked)
        }

    private fun show(song: SongsModel, start: SaveSheetStart) {
        // The sheet covers the page, so the page's keyboard goes with it.
        com.music.spotui.play.SearchOverlay.sheetOpening()
        request = Request(nextId++, song, start)
    }

    internal fun closed(id: Long) {
        if (request?.id == id) request = null
    }
}

/** Draws the sheet opened through [SaveSheet]. Placed once in the App shell. */
@Composable
fun SaveSheetHost() {
    val open = SaveSheet.request ?: return
    key(open.id) {
        AddToPlaylistSheet(
            songs = androidx.compose.runtime.remember { listOf(open.song) },
            fromId = null,
            fromRows = emptyList(),
            onDismiss = { SaveSheet.closed(open.id) },
            start = open.start,
        )
    }
}
