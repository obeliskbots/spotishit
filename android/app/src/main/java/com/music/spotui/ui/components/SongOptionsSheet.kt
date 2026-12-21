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
import android.content.Intent
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.launch

/**
 * Long-press context menu for a single track, in the shared option sheet ([OptionsMenuSheet]):
 * play next, add to queue, add to a playlist, like or unlike, download, sources, go to the
 * artist or album, Spotify Code and share.
 *
 * Queue operations go through [PlayerViewModel], which mutates the shared
 * (singleton) playback queue. The like toggle persists to local prefs.
 */
@Composable
fun SongOptionsSheet(
    song: SongsModel,
    navController: NavController,
    context: Context,
    onDismiss: () -> Unit,
) {
    val playerViewModel: com.music.spotui.ui.viewmodel.PlayerViewModel =
        androidx.hilt.navigation.compose.hiltViewModel()
    var liked by remember(song.id) {
        val state = mutableStateOf(LikeBus.expect(context, song.id.toString()))
        LikeBus.bind(state)
        state
    }
    val recognitionRev = com.music.spotui.data.preferences.recognitionRevision().collectAsState().value
    var downloaded by remember(song.id, recognitionRev) {
        mutableStateOf(com.music.spotui.data.preferences.isDownloaded(context, song))
    }
    var downloadingNow by remember { mutableStateOf(com.music.spotui.di.SongPlayer.isDownloading(song.url)) }
    var downloadPct by remember { mutableStateOf(com.music.spotui.di.SongPlayer.downloadProgress(song.url)) }
    var failedReason by remember { mutableStateOf<String?>(null) }
    // Poll the download state while the sheet is open, as the shipped sheet does every 300 ms:
    // the active flag and the progress are read from SongPlayer, and the saved state is read again
    // while no download is active. A download started or finished outside this sheet is therefore
    // shown here, and the menu row shows live "Downloading… NN%" while a download runs. A row whose
    // last request failed shows the short reason until the next request starts.
    androidx.compose.runtime.LaunchedEffect(song.url, recognitionRev) {
        while (true) {
            downloadingNow = com.music.spotui.di.SongPlayer.isDownloading(song.url)
            downloadPct = com.music.spotui.di.SongPlayer.downloadProgress(song.url)
            if (!downloadingNow) {
                downloaded = com.music.spotui.data.preferences.isDownloaded(context, song)
            }
            failedReason = if (downloadingNow || downloaded) null else com.music.spotui.di.SongPlayer.downloadFailure(song.url)
            visibleDelay(300)
        }
    }

    var showSources by remember { mutableStateOf(false) }
    if (showSources) {
        com.music.spotui.stream.SongSourcesSheet(song = song, context = context, onDismiss = { showSources = false; onDismiss() })
        return
    }

    // Spotify-style "Saved in" sheet (Liked Songs + playlists, add/remove/create).
    var showSavedIn by remember { mutableStateOf(false) }
    if (showSavedIn) {
        SavedInSheet(
            song = song,
            context = context,
            onDismiss = { showSavedIn = false; onDismiss() },
            onLikedChanged = { liked = it },
        )
        return
    }

    val likePending = com.music.spotui.data.api.SpotifySync.isLikePending(song.id.toString())
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = song.coverUri,
                title = song.title,
                subtitle = song.singer,
                subtitleModifier = PlaybackArtists.singer(song, Modifier) as Modifier,
            )
        },
    ) {
        SongMenuRow(MenuGlyphs.PlayNext, "Play next") {
            playerViewModel.playNext(song)
            onDismiss()
        }
        SongMenuRow(MenuGlyphs.AddToQueue, "Add to queue") {
            playerViewModel.addToQueue(song)
            onDismiss()
        }
        SongMenuRow(
            MenuGlyphs.PlusCircle, "Add to playlist",
            enabled = song.spotifyTrackId.isNotBlank(), trailingArrow = true,
        ) {
            showSavedIn = true
        }
        SongMenuRow(
            icon = if (liked) MenuGlyphs.Checked else MenuGlyphs.PlusCircle,
            label = if (liked) "Remove from Liked Songs" else "Add to Liked Songs",
            iconTint = if (liked) ZiroRed else null,
            enabled = !likePending,
        ) {
            // The mark changes only after the service confirms the change. The
            // bound state is updated by LikeBus when the change is applied.
            val target = com.music.spotui.data.preferences.LikeToggle.target(liked)
            com.music.spotui.data.api.SpotifySync.setLiked(context, song.id, song.spotifyTrackId, target)
        }
        SongMenuRow(
            icon = if (downloaded) MenuGlyphs.Downloaded else MenuGlyphs.Download,
            label = when {
                downloaded -> "Downloaded — remove"
                downloadingNow -> if (downloadPct in 1..99) "Downloading… $downloadPct%" else "Downloading…"
                failedReason != null -> failedReason.orEmpty()
                else -> "Download"
            },
            iconTint = if (downloaded) ZiroRed else null,
            enabled = !downloadingNow,
        ) {
            if (downloaded) {
                // Removes the file, its index entry, its source record and its media
                // library row; Android asks first for a file an earlier install saved.
                com.music.spotui.downloads.DownloadDeletion.remove(
                    context,
                    { com.music.spotui.downloads.DownloadDeletion.targetsFor(context, listOf(song)) },
                ) { removed ->
                    if (removed > 0) {
                        downloaded = false
                        com.music.spotui.update.AppNotice.success(com.music.spotui.stream.Lang.t("Download removed"))
                    }
                }
            } else {
                downloadingNow = true
                com.music.spotui.di.SongPlayer.downloadSong(song, context) { ok ->
                    downloadingNow = false
                    downloaded = ok
                }
            }
        }
        if (downloaded) {
            // Downloads the song again in the usual Downloads order; the saved file stays until the new one replaces it.
            SongMenuRow(
                icon = MenuGlyphs.Download,
                label = "Download again",
                enabled = !downloadingNow,
            ) {
                downloadingNow = true
                com.music.spotui.stream.SongSources.redownload(context, song, null) { ok ->
                    downloadingNow = false
                    downloaded = ok
                    if (!ok) com.music.spotui.update.AppNotice.error(
                        com.music.spotui.di.SongPlayer.lastDownloadError
                            ?: com.music.spotui.stream.Lang.t("The download didn't finish."),
                    )
                }
            }
        }
        // Asks every source for this song and shows each answer; a source can be chosen here
        // before the song plays, or the song downloaded from one source.
        SongMenuRow(MenuGlyphs.Info, "Sources and quality", trailingArrow = true) {
            showSources = true
        }
        if (downloaded) {
            SongMenuRow(
                icon = MenuGlyphs.Share,
                label = "Export to Music",
            ) {
                onDismiss()
                // Detached scope + app context so the copy + toast survive the
                // sheet closing (a rememberCoroutineScope would be cancelled).
                val app = context.applicationContext
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    val ok = com.music.spotui.data.preferences.exportDownload(app, song)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        // Lang.toast localises the message like the other app toasts.
                        com.music.spotui.stream.Lang.toast(
                            app,
                            if (ok) "Saved to Music/spotui" else "Export failed",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
        val artist = song.singer.substringBefore(",").trim()
        SongMenuRow(MenuGlyphs.Artist, "Go to artist", enabled = artist.isNotBlank(), trailingArrow = true) {
            // Resolve the exact artist (id) from the track so the name can't
            // fuzzy-match to a different artist.
            playerViewModel.goToArtist(song.spotifyTrackId, song.singer) { route ->
                navController.navigate(route)
            }
            onDismiss()
        }
        SongMenuRow(MenuGlyphs.Album, "Go to album", enabled = song.album.isNotBlank(), trailingArrow = true) {
            navController.navigate(albumRoute(song.album, song.singer))
            onDismiss()
        }
        val overlayState by com.music.spotui.extensions.ExtensionOverlays.state.collectAsState()
        overlayState.songMenuActions.forEach { menuAction ->
            SongMenuRow(MenuGlyphs.PlusCircle, menuAction.label) {
                val uri = song.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } ?: song.url
                com.music.spotui.extensions.ExtensionOverlays.recordPlay(
                    context = context,
                    extensionId = menuAction.extensionId,
                    uri = uri,
                    title = song.title,
                ) { count ->
                    com.music.spotui.stream.Lang.toast(
                        context.applicationContext,
                        "Counted: ${song.title} ($count)",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                onDismiss()
            }
        }
        com.music.spotui.ui.extensions.OrpheonMenuEntries(
            kind = "track",
            uri = song.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } ?: song.url,
            title = song.title,
            subtitle = song.singer,
            onDone = onDismiss,
        )
        SongMenuRow(
            MenuGlyphs.Code,
            "Show Spotify Code",
            enabled = song.spotifyTrackId.isNotBlank(),
        ) {
            com.music.spotui.codes.SpotifyCodeState.show(
                "spotify:track:" + song.spotifyTrackId,
                song.title,
                song.singer,
                song.coverUri,
            )
            onDismiss()
        }
        SongMenuRow(MenuGlyphs.Share, "Share") {
            // Share the track link when the id is known.
            val shareText = song.spotifyTrackId.takeIf { it.isNotBlank() }
                ?.let { "https://open.spotify.com/track/$it" }
                ?: "Listening to ${song.title} by ${song.singer}"
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            context.startActivity(Intent.createChooser(send, "Share"))
            onDismiss()
        }
    }
}

/** One row of the song menu, in the shared option-row layout, with an optional arrow for rows that open another sheet. */
@Composable
private fun SongMenuRow(
    icon: ImageVector,
    label: String,
    iconTint: Color? = null,
    enabled: Boolean = true,
    trailingArrow: Boolean = false,
    onClick: () -> Unit,
) {
    MenuOptionRow(
        icon = icon,
        label = label,
        tint = iconTint,
        enabled = enabled,
        trailing = if (trailingArrow) {
            {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = ZiroTextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            null
        },
        onClick = onClick,
    )
}
