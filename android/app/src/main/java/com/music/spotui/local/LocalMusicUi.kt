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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel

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
    playerViewModel.restoreQueue(models, null, playerViewModel.shuffleState.value, playerViewModel.trackRepeat.value)
    playerViewModel.updateSongState(
        selected.coverUri,
        selected.title,
        selected.singer,
        true,
        selected.id,
        index,
        selected.album,
    )
    SongPlayer.playSong(selected.url, context)
}

/** Card shown on Local screens when audio storage permission has not been granted. */
@Composable
fun LocalPermissionCard(
    modifier: Modifier = Modifier,
    onPermissionResult: () -> Unit = {},
) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        LocalLibraryStore.refresh(context)
        onPermissionResult()
    }
    Column(
        modifier = LookUi.bg(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .border(1.dp, ZiroOutline.copy(alpha = 0.7f), LookUi.round(16f)),
            ZiroSurface.value.toLong(),
            LookUi.round(16f),
        )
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
            onClick = { launcher.launch(LocalLibraryStore.audioPermission()) },
            shape = LookUi.round(22f),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppPalette,
                contentColor = Color.Black,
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
        modifier = LookUi.bg(
            Modifier
                .size(size)
                .clip(shape)
                .border(1.dp, ZiroOutline.copy(alpha = 0.45f), shape),
            ZiroSurfaceRaised.value.toLong(),
            shape,
        ),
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
        modifier = LookUi.bg(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(shape)
                .border(1.dp, ZiroOutline.copy(alpha = 0.45f), shape),
            ZiroSurface.copy(alpha = 0.85f).value.toLong(),
            shape,
        ),
        content = content,
    )
}

/** Section header inside or above a [LocalGroupedCard], with an optional "Show all" action. */
@Composable
fun LocalGroupSectionHeader(
    title: String,
    countText: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = title,
            color = ZiroTextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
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

/** Subtle row divider aligned with the row text start inside a [LocalGroupedCard]. */
@Composable
fun LocalGroupRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 78.dp, end = 16.dp),
        color = ZiroOutline.copy(alpha = 0.3f),
    )
}

/** Standard row for a single local track. */
@Composable
fun LocalSongRow(
    song: LocalSong,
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
        LocalArtworkThumb(artUri = song.albumArtUri, size = 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                color = ZiroTextPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${song.artist} · ${song.album}",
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
                text = title,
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

/** Bottom sheet listing the songs inside a local album, artist or folder. */
@Composable
fun LocalGroupSheet(
    title: String,
    subtitle: String,
    songs: List<LocalSong>,
    onDismiss: () -> Unit,
    onPlaySong: (Int) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZiroSurface,
        contentColor = ZiroTextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = ZiroTextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Button(
                    onClick = {
                        onPlaySong(0)
                        onDismiss()
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppPalette,
                        contentColor = Color.Black,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(Lang.t("Play"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
            ) {
                itemsIndexed(songs) { index, song ->
                    LocalSongRow(
                        song = song,
                        onClick = {
                            onPlaySong(index)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}
