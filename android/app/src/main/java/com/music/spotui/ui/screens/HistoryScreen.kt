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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.clearListeningHistory
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.data.preferences.removeListeningHistory
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.playcount.SpotifyCatchup
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.playSongs
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.toSongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.rememberSecondTap
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import java.text.DateFormat
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.launch

/**
 * Listening history + simple stats (plays, top artists, top tracks), all local.
 * Entries can be removed one by one (x), or the whole log with two taps.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HistoryScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var history by remember { mutableStateOf(getListeningHistory(context)) }

    val topArtists = remember(history) {
        history.groupingBy { it.singer.substringBefore(",").trim() }
            .eachCount().entries
            .filter { it.key.isNotBlank() }
            .sortedByDescending { it.value }
            .take(5)
    }
    val topTracks = remember(history) {
        history.groupingBy { "${apart(it.title)} — ${apart(it.singer)}" }
            .eachCount().entries
            .sortedByDescending { it.value }
            .take(5)
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
        contentPadding = pagePadding(bottom = bottomChromeInset()),
            modifier = Modifier.fillMaxSize().themedBackground(AppBackground).statusBarsPadding()
        ) {
            item {
                // With large text the action stands beneath the title.
                FlowRow(
                    itemVerticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .acrossPage()
                        .fillMaxWidth()
                        .padding(16.dp, 16.dp, 16.dp, 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = Lang.t("Back"),
                            tint = ZiroTextPrimary,
                            modifier = Modifier
                                .size(26.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { navController.navigateUp() },
                        )
                        Spacer(Modifier.width(16.dp))
                        Text(Lang.t("Listening history"), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    if (history.isNotEmpty()) {
                        val taps = rememberSecondTap()
                        Text(
                            Lang.t(if (taps.asked) "Tap again to remove" else "Clear all"),
                            color = if (taps.asked) DownloadColors.Danger else PageGrey,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                taps.tap {
                                    clearListeningHistory(context)
                                    history = emptyList()
                                }
                            },
                        )
                    }
                }
            }

            if (history.isEmpty()) {
                item {
                    Text(
                        Lang.t("Nothing here yet — play something!"),
                        color = Color.Gray,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp, 32.dp),
                    )
                }
            } else {
                // ── Stats ──
                item {
                    Column(modifier = Modifier.padding(16.dp, 8.dp)) {
                        Text(Lang.t("Stats"), color = ZiroTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(playsLogged(history.size), color = Color.Gray, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        if (topArtists.isNotEmpty()) {
                            Text(Lang.t("Top artists"), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            topArtists.forEachIndexed { i, e ->
                                Text(
                                    Lang.name("${i + 1}. ${apart(e.key)} — ${Lang.t(SpotifyCatchup.plays(e.value))}"),
                                    color = PageGrey, fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        if (topTracks.isNotEmpty()) {
                            Text(Lang.t("Top tracks"), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            topTracks.forEachIndexed { i, e ->
                                Text(
                                    Lang.name("${i + 1}. ${e.key} — ${Lang.t(SpotifyCatchup.plays(e.value))}"),
                                    color = PageGrey, fontSize = 13.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                            }
                        }
                    }
                }
                item {
                    Text(
                        Lang.t("History"),
                        color = ZiroTextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp),
                    )
                }
                items(history.size) { i ->
                    val entry = history[i]
                    HistoryRow(
                        entry,
                        onPlay = {
                            scope.launch {
                                val song = songOf(entry)
                                if (song != null) {
                                    playSongs(context, listOf(song))
                                } else {
                                    AppNotice.error(Lang.t("Couldn't play this track"))
                                }
                            }
                        },
                        onRemove = {
                            removeListeningHistory(context, entry)
                            history = getListeningHistory(context)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HistoryRow(entry: HistoryEntry, onPlay: () -> Unit, onRemove: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .padding(16.dp, 6.dp),
    ) {
        GlideImage(
            modifier = Modifier
                .size(44.dp)
                .clip(LookUi.round(4f)),
            model = entry.image,
            contentScale = ContentScale.Crop,
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        ) {
            Text(Lang.name(entry.title), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                Lang.name("${apart(entry.singer)} • ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.ts))}"),
                color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = Lang.t("Remove"),
            tint = PageGrey,
            modifier = Modifier
                .size(18.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onRemove() },
        )
    }
}

/** [name] with Unicode's isolating marks around it, so that a name in Arabic leaves the numbers next to it in their order. */
private fun apart(name: String) = "\u2068$name\u2069"

/**
 * The song of [entry] as the player takes it, or null when nothing tells which song it was. Entries
 * of earlier versions name only title and artist, so their song is looked up in the counted plays.
 */
internal suspend fun songOf(entry: HistoryEntry): SongsModel? {
    if (entry.url.isNotEmpty()) {
        return SongsModel(entry.songId, entry.title, entry.album, entry.singer, entry.image, entry.url, entry.trackId)
    }
    val month = YearMonth.from(Instant.ofEpochMilli(entry.ts).atZone(ZoneId.systemDefault()))
    val id = ListeningStats.idOf(entry.title, entry.singer, month) ?: return null
    return Song(videoId = id, title = entry.title, artist = entry.singer, albumName = entry.album, thumbnailUrl = entry.image)
        .toSongsModel()
}

/** "1 play logged" or "12 plays logged". */
internal fun playsLogged(count: Int): String =
    if (count == 1) Lang.t("1 play logged") else Lang.format("{} plays logged", count)
