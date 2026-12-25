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

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class,
)

package com.music.spotui.local

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.rememberPermissionQuestion
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlin.math.ceil

/** Starts playback of [songs] from [startIndex] using the native local-file path. */
fun playLocalSongs(
    songs: List<LocalSong>,
    startIndex: Int,
    playerViewModel: PlayerViewModel,
    context: Context,
) {
    if (songs.isEmpty()) return
    val index = startIndex.coerceIn(0, songs.lastIndex)
    val models = songs.map { it.toSongsModel() }
    val selected = models[index]
    SongPlayer.registerSongs(models)
    // Starting local files is a new list the listener chose, so a pick that is still loading its
    // list does not replace it; the queue keeps the shuffle and repeat settings.
    SongPlayer.currentState()?.noteUserChoice()
    playerViewModel.restoreQueue(models, null, playerViewModel.shuffleState.value, playerViewModel.trackRepeat.value)
    playerViewModel.nameStartedList(PhoneList("Local Files", Routes.Library.route))
    playerViewModel.updateSongState(
        selected.coverUri,
        selected.title,
        selected.singer,
        true,
        selected.id,
        index,
        selected.album,
    )
    SongPlayer.playChosen(selected.url, context)
}

/** The filters at the top of a Local page, named by [labels]. */
@Composable
internal fun LocalChips(labels: List<String>, selected: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        items(labels) { label ->
            val chosen = label == selected
            Box(
                modifier = Modifier.clip(CircleShape)
                    .themedBackground(if (chosen) AppPalette else GridBackground, CircleShape)
                    .choice(chosen)
                    .clickable { onSelect(label) }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = Lang.t(label),
                    color = if (chosen) ZiroBackground else ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

/** Card shown on Local screens when audio storage permission has not been granted. */
@Composable
fun LocalPermissionCard(
    modifier: Modifier = Modifier,
    onPermissionResult: () -> Unit = {},
) {
    val context = LocalContext.current
    val question = rememberPermissionQuestion(LocalLibraryStore.audioPermission()) {
        LocalLibraryStore.refresh(context)
        onPermissionResult()
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .border(1.dp, ZiroOutline.copy(alpha = 0.7f), LookUi.round(16f))
            .themedBackground(ZiroSurface, LookUi.round(16f))
            .padding(18.dp),
    ) {
        Text(
            text = Lang.t("Allow access to music files"),
            color = ZiroTextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = Lang.t("Grant audio permission to show and play songs stored on this phone."),
            color = ZiroTextSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = { question.ask() },
            shape = LookUi.round(22f),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppPalette,
                contentColor = AppBackground,
            ),
        ) {
            Text(
                text = Lang.t("Allow access"),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Rounded artwork tile that always shows a themed icon behind optional album art. */
@Composable
fun LocalArtworkThumb(
    artUri: Uri?,
    size: Dp = 52.dp,
    circleArt: Boolean = false,
) {
    val shape: Shape = if (circleArt) CircleShape else LookUi.round(10f)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .border(1.dp, ZiroOutline.copy(alpha = 0.45f), shape)
            .themedBackground(ZiroSurfaceRaised, shape),
    ) {
        if (circleArt) {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = null,
                tint = ZiroTextSecondary,
                modifier = Modifier.size(size * 0.5f),
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_library_big),
                contentDescription = null,
                tint = ZiroTextSecondary,
                modifier = Modifier.size(size * 0.46f),
            )
        }
        if (artUri != null) {
            GlideImage(
                model = artUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Themed rounded container grouping a category of local library rows. */
@Composable
fun LocalGroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = LookUi.round(16f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .border(1.dp, ZiroOutline.copy(alpha = 0.45f), shape)
            .themedBackground(ZiroSurface.copy(alpha = 0.85f), shape),
        content = content,
    )
}

/**
 * A part of a [LocalGroupedCard] whose rows are separate items of a list, so a long list builds
 * only the rows on screen. The parts stand directly under each other and look like one card: the
 * [first] draws its top edge and the [last] its bottom edge.
 */
@Composable
fun LocalGroupedCardPart(
    first: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val card = LookUi.round(16f)
    val shape = card.copy(
        topStart = if (first) card.topStart else CornerSize(0.dp),
        topEnd = if (first) card.topEnd else CornerSize(0.dp),
        bottomEnd = if (last) card.bottomEnd else CornerSize(0.dp),
        bottomStart = if (last) card.bottomStart else CornerSize(0.dp),
    )
    val outline = ZiroOutline.copy(alpha = 0.45f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .drawWithContent {
                drawContent()
                // The outline of a card that reaches past the open sides of this part.
                val line = ceil(1.dp.toPx())
                val corner = card.topStart.toPx(size, this)
                val above = if (first) 0f else corner + line
                val below = if (last) 0f else corner + line
                clipRect {
                    drawRoundRect(
                        color = outline,
                        topLeft = Offset(line / 2, line / 2 - above),
                        size = Size(size.width - line, size.height + above + below - line),
                        cornerRadius = CornerRadius((corner - line / 2).coerceAtLeast(0f)),
                        style = Stroke(line),
                    )
                }
            }
            .themedBackground(ZiroSurface.copy(alpha = 0.85f), shape),
        content = content,
    )
}

/**
 * Section header inside or above a [LocalGroupedCard], with an optional "Show all" action. The action
 * stands beneath the title where both have no room beside each other, as with large text.
 */
@Composable
fun LocalGroupSectionHeader(
    title: String,
    countText: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = title,
            color = ZiroTextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!countText.isNullOrBlank()) {
                Text(
                    text = countText,
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                if (!countText.isNullOrBlank()) Spacer(Modifier.width(10.dp))
                Text(
                    text = actionLabel,
                    color = AppPalette,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(LookUi.round(10f))
                        .clickable(onClick = onActionClick)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** Subtle row divider aligned with the row text start inside a [LocalGroupedCard]. */
@Composable
fun LocalGroupRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 78.dp, end = 16.dp),
        color = ZiroOutline.copy(alpha = 0.3f),
    )
}

/**
 * Standard row for a single local track. A long press opens the song menu and a swipe to the right
 * adds the track to the queue, as on every other song row.
 */
@Composable
fun LocalSongRow(
    song: LocalSong,
    navController: NavController,
    playerViewModel: PlayerViewModel,
    onClick: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    if (menuOpen) {
        SongOptionsSheet(song.toSongsModel(), navController, LocalContext.current, onDismiss = { menuOpen = false })
    }
    SongSwipeRow(onAddToQueue = { playerViewModel.addToQueue(song.toSongsModel()) }) {
        LocalSongDetails(song, Modifier.combinedClickable(onLongClick = { menuOpen = true }, onClick = onClick))
    }
}

@Composable
private fun LocalSongDetails(song: LocalSong, modifier: Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        LocalArtworkThumb(artUri = song.albumArtUri, size = 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = Lang.name(song.title),
                color = ZiroTextPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = Lang.name(Lang.format("{} · {}", song.artist, song.album)),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Row for a local album, artist or folder group. */
@Composable
fun LocalGroupRow(
    title: String,
    subtitle: String,
    artUri: Uri?,
    circleArt: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        LocalArtworkThumb(artUri = artUri, size = 54.dp, circleArt = circleArt)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = Lang.name(title),
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
