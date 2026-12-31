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
import androidx.compose.material.icons.filled.Search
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
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.play.LikeBus
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.stream.Lang
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.drive.rememberDriveRow
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.launch

/**
 * Long-press context menu for a single track, in the shared option sheet ([OptionsMenuSheet]):
 * play next, add to queue, add to a playlist, like or unlike, songs like this one, download, sources,
 * go to the artist or album, Spotify Code and share. A podcast episode has "Your Episodes", its played mark
 * and its show in place of the rows that only a song has.
 *
 * Queue operations go through [PlayerViewModel], which mutates the shared
 * (singleton) playback queue. The like toggle persists to local prefs.
 * [onRemove] takes the song out of the playlist it is shown in, and [onFind] looks for a song that
 * Spotify no longer plays in the other engines; each row is left out when its action is null.
 * With [artistId], the catalog id of the first artist, "Go to artist" opens that page without a lookup.
 */
@Composable
fun SongOptionsSheet(
    song: SongsModel,
    navController: NavController,
    context: Context,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)? = null,
    onFind: (() -> Unit)? = null,
    artistId: String = "",
) {
    val view = androidx.compose.ui.platform.LocalView.current
    val playerViewModel: com.music.spotui.ui.viewmodel.PlayerViewModel =
        androidx.hilt.navigation.compose.hiltViewModel()
    var liked by remember(song.id) {
        val state = mutableStateOf(LikeBus.expect(context, song.id.toString()))
        LikeBus.bind(state)
        state
    }
    val recognitionRev = com.music.spotui.data.preferences.recognitionRevision().collectAsState().value
    var downloaded by remember(song.url, song.spotifyTrackId, recognitionRev) {
        mutableStateOf(com.music.spotui.data.preferences.isDownloaded(context, song))
    }
    // A file on the phone, also one that a playlist names, is there without a download.
    val phoneFile = song.url.startsWith("content://")
    val ownCopy = phoneFile || remember(song.url, recognitionRev) { com.music.spotui.local.PlaylistFiles.find(context, song.url) != null }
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
        SongSourcesSheet(song = song, context = context, onDismiss = { showSources = false; onDismiss() })
        return
    }

    // A podcast episode, a file on the phone and a song of another engine are not songs of the
    // catalog: they have no album page and no choice of sources.
    val episodeId = com.music.spotui.podcast.npv.EpisodeNow.episodeId(song.url)
    val engine = com.music.spotui.additions.EngineSongs.engineOf(song.url)
    val inCatalog = episodeId == null && !phoneFile && engine == null
    val likePending = com.music.spotui.data.api.SpotifySync.isLikePending(song.id.toString())
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = song.coverUri,
                title = song.title,
                subtitle = Lang.name(song.singer),
                subtitleModifier = Modifier.opensArtistsOf(song),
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
        if (episodeId != null) EpisodeSaveRow(episodeId, onDismiss)
        if (inCatalog) SongMenuRow(
            MenuGlyphs.PlusCircle, "Add to playlist",
            enabled = song.spotifyTrackId.isNotBlank(), trailingArrow = true,
        ) {
            onDismiss()
            SaveSheet.open(song)
        }
        if (onFind != null) {
            SongMenuRow(Icons.Filled.Search, "Find", trailingArrow = true) {
                onDismiss()
                onFind()
            }
        }
        if (onRemove != null) {
            SongMenuRow(MenuGlyphs.MinusCircle, "Remove from this playlist") {
                SaveHaptics.removed(view)
                onDismiss()
                onRemove()
            }
        }
        if (SaveSheet.canSave(song.url)) SongMenuRow(
            icon = if (liked) MenuGlyphs.Checked else MenuGlyphs.PlusCircle,
            label = if (liked) "Remove from Liked Songs" else "Add to Liked Songs",
            iconTint = if (liked) ZiroRed else null,
            enabled = !likePending,
        ) {
            // The mark follows at once through LikeBus, and goes back if the change is refused.
            val target = com.music.spotui.data.preferences.LikeToggle.target(liked)
            if (SaveSheet.like(context, song, target)) {
                if (target) SaveHaptics.saved(view) else SaveHaptics.removed(view)
            }
        }
        if (inCatalog && song.spotifyTrackId.isNotBlank()) SongMenuRow(MenuGlyphs.Alike, "More like this", trailingArrow = true) {
            PlaylistPreviews.openLike(navController, song.spotifyTrackId, song.title, song.singer)
            onDismiss()
        }
        // The download of an episode takes minutes, or waits for a connection, and can be called off.
        val underWay = episodeId != null && !downloaded && (downloadingNow || com.music.spotui.podcast.EpisodeDownloads.isPending(song.url))
        if (underWay) SongMenuRow(MenuGlyphs.Download, "Remove download", iconTint = ZiroRed) {
            com.music.spotui.podcast.EpisodeDownloads.cancel(song.url)
            onDismiss()
        } else if (!ownCopy) SongMenuRow(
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
                com.music.spotui.downloads.DownloadDeletion.remove(context, song) { downloaded = false }
            } else {
                downloadingNow = true
                com.music.spotui.di.SongPlayer.downloadSong(song, context) { ok ->
                    downloadingNow = false
                    downloaded = ok
                }
            }
        }
        if (downloaded && !ownCopy && episodeId == null) {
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
        val inDrive = if (inCatalog) rememberDriveRow(song) else null
        if (inDrive != null) {
            SongMenuRow(DriveMenuGlyph, inDrive.label, iconTint = if (inDrive.held) ZiroRed else null, enabled = inDrive.enabled, onClick = inDrive.onClick)
        }
        // Asks every source for this song and shows each answer; a source can be chosen here
        // before the song plays, or the song downloaded from one source.
        val describedOnly = com.music.spotui.additions.EngineSongs.isDescribed(song.url)
        if (inCatalog || describedOnly) SongMenuRow(MenuGlyphs.Info, "Sources and quality", trailingArrow = true) {
            showSources = true
        }
        if (downloaded && !ownCopy) {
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
        if (episodeId != null) EpisodeRows(episodeId, song, navController, playerViewModel, onDismiss)
        val artist = song.singer.substringBefore(",").trim()
        val hasArtist = inCatalog || engine == ProviderDefaults.YOUTUBE_ID || com.music.spotui.additions.EngineSongs.catalogOf(song.url) != null
        if (hasArtist) SongMenuRow(MenuGlyphs.Artist, "Go to artist", enabled = artist.isNotBlank(), trailingArrow = true) {
            if (artistId.isNotEmpty()) {
                navController.navigate(artistRoute(artist, artistId))
            } else {
                // Resolve the exact artist (id) from the track so the name can't
                // fuzzy-match to a different artist.
                playerViewModel.goToArtist(song.spotifyTrackId, song.singer) { route ->
                    navController.navigate(route)
                }
            }
            onDismiss()
        }
        if (inCatalog) SongMenuRow(MenuGlyphs.Album, "Go to album", enabled = song.album.isNotBlank(), trailingArrow = true) {
            navController.navigate(albumRoute(song.album, song.singer, id = com.music.spotui.data.api.AlbumPageCache.ofSong(song.spotifyTrackId)))
            onDismiss()
        }
        // A file on the phone leads to the pages of the phone's own music.
        val localSong = if (phoneFile) remember(song.url) { LocalLibraryStore.find(song.url) } else null
        if (localSong != null) {
            SongMenuRow(MenuGlyphs.Artist, "Go to artist", trailingArrow = true) {
                navController.navigate(localArtistRoute(localSong.artist))
                onDismiss()
            }
            SongMenuRow(MenuGlyphs.Album, "Go to album", trailingArrow = true) {
                navController.navigate(localAlbumRoute(localSong.albumId, localSong.album))
                onDismiss()
            }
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
                        Lang.format("Counted ({})", count),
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
        if (inCatalog) SongMenuRow(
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
                ?: episodeId?.let { com.music.spotui.podcast.EpisodePages.link(it) }
                ?: song.url.takeIf { engine == ProviderDefaults.YOUTUBE_ID }
                ?: Lang.format("Listening to {} by {}", song.title, song.singer)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            context.startActivity(Intent.createChooser(send, "Share"))
            onDismiss()
        }
    }
}

/** Saves a podcast episode in the account's "Your Episodes" or takes it out. */
@Composable
internal fun EpisodeSaveRow(episodeId: String, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val saved = com.music.spotui.podcast.rememberEpisodeSaved(episodeId)
    SongMenuRow(
        icon = if (saved) MenuGlyphs.Checked else MenuGlyphs.PlusCircle,
        label = if (saved) "Remove from Your Episodes" else "Add to Your Episodes",
        iconTint = if (saved) ZiroRed else null,
    ) {
        com.music.spotui.podcast.YourEpisodes.change(context, episodeId, !saved)
        onDismiss()
    }
}

/** The played mark of a podcast episode, its page and its show, each left out on that page itself. */
@Composable
internal fun EpisodeRows(
    episodeId: String,
    song: SongsModel,
    navController: NavController,
    vm: com.music.spotui.ui.viewmodel.PlayerViewModel,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val revision by com.music.spotui.podcast.PodcastProgress.revision.collectAsState()
    val played = remember(episodeId, revision) {
        com.music.spotui.podcast.PodcastProgress.entry(context, episodeId)?.played == true
    }
    SongMenuRow(
        icon = if (played) MenuGlyphs.CrossCircle else MenuGlyphs.Checked,
        label = if (played) "Mark as unplayed" else "Mark as played",
    ) {
        com.music.spotui.podcast.PodcastProgress.setPlayed(context, episodeId, !played, song.durationMs.toLong())
        onDismiss()
    }
    val page = navController.currentDestination?.route.orEmpty()
    if (!page.startsWith(com.music.spotui.ui.navigation.Routes.Episode.route + "/")) {
        SongMenuRow(MenuGlyphs.Info, "Go to episode", trailingArrow = true) {
            com.music.spotui.podcast.EpisodePages.open(navController, song)
            onDismiss()
        }
    }
    if (!page.startsWith(com.music.spotui.ui.navigation.Routes.Show.route + "/")) {
        SongMenuRow(MenuGlyphs.Album, "Go to podcast", trailingArrow = true) {
            vm.goToShow(episodeId) { route -> navController.navigate(route) }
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
