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
package com.music.spotui.replay

import android.content.Context
import com.music.spotui.replay.compat.ReplayIcons
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.additions.EngineSongs
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.replay.compat.ReplayMotion
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.ui.ReplayScreen
import com.music.spotui.replay.ui.ReplayShareSheet
import com.music.spotui.replay.ui.ReplayStories
import com.music.spotui.replay.ui.ReplayStoryPage
import com.music.spotui.replay.ui.rememberReplayState
import com.music.spotui.replay.ui.year.ReplayYearHost
import com.music.spotui.replay.ui.year.rememberReplayYear
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.window.pagePadding

/** The Replay page with the year story of [year] opened at once (from Wrapped). */
fun replayYearRoute(year: Int): String = "replay?year=$year"

/**
 * The Replay destination: the charts page, its story cards, the share sheet and, in
 * December, the year story. The pieces are the ones adapted from BitChord; this route
 * connects them to Spotishit's navigation and player. With [openYear] the year story of that
 * year opens at once, in any month, and closing it returns to the page that asked for it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplayRoute(navController: NavController, onImmersive: (Boolean) -> Unit = {}, openYear: Int? = null) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ReplayMotion.refresh(context) }

    var story by rememberSaveable { mutableStateOf<ReplayStoryPage?>(null) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    var sharePage by rememberSaveable { mutableStateOf<ReplayStoryPage?>(null) }
    var yearOpen by rememberSaveable { mutableStateOf(openYear != null) }
    // The open stories keep their slide, progress and clip player in memory, and the year story
    // pauses the music when it opens, so the hidden main screen is kept while one is open.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(yearOpen, "Replay year story")
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(story != null, "Replay story")

    val (replay, setPeriod) = rememberReplayState(active = true, pageOpen = true)
    // Without any listening in that year there is no story, and the page itself is shown.
    val year = rememberReplayYear(active = true, forYear = openYear, onEmpty = { yearOpen = false })
    val holder = remember { ProfileCache.name?.takeIf { it.isNotBlank() }.orEmpty() }

    // The year story plays its own clips, so the music pauses while it is open and goes on afterwards.
    val yearShown = yearOpen && year != null
    var musicWaits by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(yearShown) {
        if (yearShown && SongPlayer.playsOrWaits()) {
            musicWaits = true
            runCatching { SongPlayer.pause() }
        }
    }

    LaunchedEffect(story, sharing, yearOpen) { onImmersive(story != null || sharing || yearOpen) }
    DisposableEffect(Unit) { onDispose { onImmersive(false) } }

    BackHandler(enabled = story != null && !sharing) { story = null }
    BackHandler(enabled = sharing) { sharing = false }

    MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF0E0E10), surface = Color(0xFF17171A))) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            ReplayScreen(
                state = replay,
                holder = holder,
                onPeriodChange = setPeriod,
                onOpenStory = { story = it },
                onPlaySong = { song -> playTopSongs(context, replay.summary?.songs?.map { it.song }.orEmpty(), song) },
                onOpenArtist = { id, name -> navController.navigate(artistRoute(name, id.orEmpty())) },
                onOpenAlbum = { _, title, artist, _ ->
                    navController.navigate(albumRoute(title, artist.orEmpty()))
                },
                onShare = {
                    sharePage = null
                    sharing = true
                },
                contentPadding = pagePadding(top = top + TOP_BAR_HEIGHT, bottom = bottom + BOTTOM_SPACE),
                onPlaySpotifySong = { chart, song -> playTopSongs(context, chart, song) },
            )

            TopBar(
                yearLabel = year?.let { Lang.t("Your ${it.year}") },
                onBack = { navController.popBackStack() },
                onYear = { yearOpen = true },
            )

            story?.let { start ->
                replay.summary?.takeUnless { it.isEmpty }?.let { summary ->
                    ReplayStories(
                        summary = summary,
                        start = start,
                        onClose = { story = null },
                        onShare = { card ->
                            sharePage = card
                            sharing = true
                        },
                        paused = sharing,
                    )
                }
            }

            if (sharing) {
                replay.summary?.let { summary ->
                    com.music.spotui.ui.components.AppModalBottomSheet(
                        onDismissRequest = { sharing = false },
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        containerColor = MaterialTheme.colorScheme.background,
                    ) {
                        ReplayShareSheet(
                            summary = summary,
                            holder = holder,
                            memberSince = replay.memberSince,
                            page = sharePage,
                            onDismiss = { sharing = false },
                        )
                    }
                }
            }

            ReplayYearHost(
                year = year,
                open = yearOpen,
                onClose = {
                    yearOpen = false
                    if (musicWaits) {
                        musicWaits = false
                        runCatching { SongPlayer.play() }
                    }
                    if (openYear != null) navController.popBackStack()
                },
            )
        }
    }
}

@Composable
private fun TopBar(yearLabel: String?, onBack: () -> Unit, onYear: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)))
            .statusBarsPadding()
            .height(TOP_BAR_HEIGHT)
            .padding(horizontal = 6.dp),
    ) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = Lang.t("Back"),
                tint = Color.White,
            )
        }
        AnimatedVisibility(visible = yearLabel != null, enter = fadeIn(), exit = fadeOut()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(end = 10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(listOf(Color(0xFFFA2D48), Color(0xFF7B2FF7))))
                    .clickable(onClick = onYear)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(ReplayIcons.Sparkle, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = yearLabel.orEmpty(),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * Queues the chart's songs and starts at [start]. Does nothing when [start] itself cannot be
 * played again (a file that is no longer on the device, for example), rather than starting a
 * different song from the chart.
 */
internal fun playTopSongs(context: Context, chart: List<Song>, start: Song) {
    val target = start.toSongsModel() ?: return
    val songs = chart.ifEmpty { listOf(start) }.mapNotNull { it.toSongsModel() }
    val list = PhoneList(Lang.t("Replay"), Routes.Replay.route)
    playSongs(context, songs, songs.indexOfFirst { it.url == target.url }.coerceAtLeast(0), list)
}

/** Queues [songs], those of [list] when they come from one, and starts at [index]. */
internal fun playSongs(context: Context, songs: List<SongsModel>, index: Int = 0, list: PhoneList? = null) {
    val first = songs.getOrNull(index) ?: return
    val state = SongPlayer.currentState() ?: return
    state.replaceQueueByUser(songs)
    list?.let(state::nameStartedList)
    SongPlayer.markNextPlayOrigin("user")
    SongPlayer.playSong(first.url, context)
    runCatching { NativePrefetch.row(first) }
    state.updateSongState(first.coverUri, first.title, first.singer, true, first.id, index, first.album)
}

/** The player queue entry for a Replay track, or null when it cannot be played again. */
internal fun Song.toSongsModel(): SongsModel? {
    PlaylistFiles.songOf(videoId, thumbnailUrl.orEmpty())?.let { return it }
    val spotifyId = videoId.takeIf { SPOTIFY_ID.matches(it) }
    val url = when {
        localUri != null -> localUri
        spotifyId != null -> SongPlayer.buildSpotifyPlayQuery(spotifyId, title, artist)
        videoId.startsWith("content://") || videoId.startsWith("file://") -> videoId
        EngineSongs.engineOf(videoId) != null -> videoId
        else -> return null
    }
    return SongsModel(
        id = ("replay:$videoId").hashCode() and Int.MAX_VALUE,
        title = title,
        album = albumName.orEmpty(),
        singer = artist,
        coverUri = thumbnailUrl.orEmpty(),
        url = url,
        spotifyTrackId = spotifyId.orEmpty(),
        durationMs = durationMs.toInt(),
    )
}

private val SPOTIFY_ID = Regex("[0-9A-Za-z]{22}")
private val TOP_BAR_HEIGHT = 56.dp
private val BOTTOM_SPACE = 140.dp
