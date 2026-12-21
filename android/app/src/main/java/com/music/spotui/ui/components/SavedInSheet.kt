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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPlaylist
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SpotifyGreen = AppPalette

/**
 * The user's playlists, kept while the same account data generation is current (see
 * [com.music.spotui.data.api.Api.HomeCache.generation]), so another account never sees them.
 * The sheet shows this list at once and fetches again only when it is older than
 * [PLAYLIST_CACHE_MS], as the shipped sheet does.
 */
private var playlistCache: List<SpotifyPlaylist>? = null
private var playlistCacheUpdatedAt: Long = 0L
private var playlistCacheGeneration: Long = -1L
private const val PLAYLIST_CACHE_MS = 300_000L

/**
 * Spotify's "Saved in" sheet: Liked Songs plus every user playlist, each row
 * toggling the track in/out of it (mirrored to the real Spotify account), and a
 * "New playlist" action that creates one on Spotify with the track in it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun SavedInSheet(
    song: SongsModel,
    context: Context,
    onDismiss: () -> Unit,
    onLikedChanged: (Boolean) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var liked by remember(song.id) {
        val state = mutableStateOf(LikeBus.expect(context, song.id.toString()))
        LikeBus.bind(state)
        state
    }
    var playlists by remember { mutableStateOf<List<SpotifyPlaylist>?>(null) }
    // playlistId → does it contain this track (filled lazily per row).
    val membership = remember { mutableStateMapOf<String, Boolean>() }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        // Playlists read under an earlier account data generation belong to another account and
        // are neither shown nor kept (M44).
        val generation = com.music.spotui.data.api.Api.HomeCache.generation()
        val cached = playlistCache.takeIf { playlistCacheGeneration == generation }
        if (cached != null) {
            playlists = cached
            if (System.currentTimeMillis() - playlistCacheUpdatedAt < PLAYLIST_CACHE_MS) return@LaunchedEffect
        }
        val fresh = withContext(Dispatchers.IO) {
            Spotify.myPlaylists().getOrNull()?.items?.filter { it.id.isNotBlank() } ?: emptyList()
        }
        if (com.music.spotui.data.api.Api.HomeCache.generation() != generation) return@LaunchedEffect
        playlistCache = fresh
        playlistCacheUpdatedAt = System.currentTimeMillis()
        playlistCacheGeneration = generation
        playlists = fresh
    }

    fun createNow() {
        val name = newName.trim().ifBlank { "My Playlist" }
        creating = false
        newName = ""
        SpotifySync.createPlaylistWithTrack(context, name, song.spotifyTrackId)
        onDismiss()
    }

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZiroSurface,
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp, 4.dp, 20.dp, 12.dp),
            ) {
                Text("Saved in", color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "New playlist",
                    color = SpotifyGreen,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { creating = true },
                )
            }

            if (creating) {
                TextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    placeholder = { Text("Playlist name", color = ZiroTextSecondary) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { createNow() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = ZiroSurfaceRaised,
                        unfocusedContainerColor = ZiroSurfaceRaised,
                        focusedTextColor = ZiroTextPrimary,
                        unfocusedTextColor = ZiroTextPrimary,
                        cursorColor = SpotifyGreen,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp, 0.dp, 20.dp, 8.dp)
                        .clip(LookUi.round(8f)),
                )
                Row(modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp)) {
                    Text(
                        "Create",
                        color = SpotifyGreen,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { createNow() },
                    )
                    Spacer(Modifier.width(24.dp))
                    Text(
                        "Cancel",
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { creating = false; newName = "" },
                    )
                }
            }

            // ── Liked Songs ──
            SavedInRow(
                name = "Liked Songs",
                subtitle = "",
                saved = liked,
                pending = SpotifySync.isLikePending(song.id.toString()),
                cover = {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(LookUi.round(4f))
                            .background(
                                Brush.linearGradient(listOf(Color(0xFF4A39EA), Color(0xFF868AE1)))
                            ),
                    ) {
                        Icon(Icons.Default.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                },
            ) {
                // The heart and the Liked Songs list change only after Spotify confirms the
                // change. The bound heart state is updated by LikeBus when it is applied.
                val target = com.music.spotui.data.preferences.LikeToggle.target(liked)
                SpotifySync.setLiked(context, song.id, song.spotifyTrackId, target) { ok ->
                    if (ok) {
                        LikedSongsViewModel.notifySavedState(song, target)
                        onLikedChanged(target)
                    }
                }
            }

            when (val list = playlists) {
                null -> Text("Loading playlists…", color = ZiroTextSecondary, fontSize = 14.sp, modifier = Modifier.padding(20.dp, 12.dp))
                else -> LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(list.size) { i ->
                        val pl = list[i]
                        // Resolve membership lazily (cached per session in SpotifySync).
                        LaunchedEffect(pl.id, song.spotifyTrackId) {
                            if (membership[pl.id] == null && song.spotifyTrackId.isNotBlank()) {
                                membership[pl.id] = withContext(Dispatchers.IO) {
                                    SpotifySync.playlistTrackIds(context, pl.id).contains(song.spotifyTrackId)
                                }
                            }
                        }
                        val saved = membership[pl.id] == true
                        SavedInRow(
                            name = pl.name,
                            subtitle = pl.tracks?.total?.let { n -> "$n song" + (if (n == 1) "" else "s") } ?: "",
                            saved = saved,
                            cover = {
                                GlideImage(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(LookUi.round(4f)),
                                    model = pl.images.firstOrNull()?.url,
                                    contentScale = ContentScale.Crop,
                                    requestBuilderTransform = LeanArtwork.transform,
                                    failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                                    loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                                    contentDescription = "",
                                )
                            },
                        ) {
                            if (song.spotifyTrackId.isBlank()) return@SavedInRow
                            membership[pl.id] = !saved
                            LikeBus.playlistToggle(pl.id, song.spotifyTrackId, saved)
                            if (saved) SpotifySync.removeTrackFromPlaylist(context, pl.id, song.spotifyTrackId)
                            else SpotifySync.addTrackToPlaylist(context, pl.id, song.spotifyTrackId)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.padding(10.dp))
        }
    }
}

@Composable
private fun SavedInRow(
    name: String,
    subtitle: String,
    saved: Boolean,
    cover: @Composable () -> Unit,
    pending: Boolean = false,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (pending) 0.4f else 1f)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onToggle() }
            .padding(20.dp, 8.dp),
    ) {
        cover()
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp, end = 8.dp),
        ) {
            Text(name, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1)
            }
        }
        if (saved) {
            Icon(MenuGlyphs.Checked, contentDescription = "Saved", tint = SpotifyGreen, modifier = Modifier.size(24.dp))
        } else {
            Icon(MenuGlyphs.PlusCircle, contentDescription = "Add", tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
        }
    }
}
