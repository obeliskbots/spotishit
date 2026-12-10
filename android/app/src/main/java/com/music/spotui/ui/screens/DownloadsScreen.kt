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

import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkSavedSongs

import com.music.spotui.ui.navigation.bottomChromeInset
import android.app.Activity
import android.app.RecoverableSecurityException
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.preferences.getDownloadedBytes
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.DownloadRecognitionRules
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DownloadsScreen(navController: NavController) {

    val playerViewModel: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current

    // Completed downloads (from prefs) + live in-progress ones (from SongPlayer). Poll
    // while the screen is open so a track appears here the moment its download starts,
    // shows a live percentage, and moves into the list when it finishes.
    val recognitionRev = recognitionRevision().collectAsState().value
    var downloads by remember(recognitionRev) { mutableStateOf(getDownloadedEntries(context)) }
    val songs = remember(downloads) { downloads.map { it.first } }
    val localCovers by produceState(emptyMap<String, String>(), downloads) {
        val entries = downloads
        value = withContext(Dispatchers.IO) {
            val history by lazy { getListeningHistory(context) }
            buildMap {
                for ((song, path) in entries) {
                    ensureActive()
                    if (song.coverUri.isBlank()) {
                        ArtworkBackfill.localDownloadCover(context, song, path) { history }
                            ?.let { put(path, it) }
                    }
                }
            }
        }
    }
    var inProgress by remember {
        mutableStateOf(com.music.spotui.di.SongPlayer.downloadingSnapshot())
    }
    var scanningDuplicates by remember { mutableStateOf(false) }
    var duplicateGroups by remember { mutableStateOf<List<DownloadRecognitionRules.DuplicateGroup>?>(null) }
    var pendingRemoveGroups by remember { mutableStateOf<List<DownloadRecognitionRules.DuplicateGroup>>(emptyList()) }
    var pendingApi29Uris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val connection by NetworkNoticeStore.state.collectAsState()
    var loadingSavedQueue by remember { mutableStateOf(false) }

    fun finishConfirmedDuplicateRemoval(groups: List<DownloadRecognitionRules.DuplicateGroup>) {
        val extras = groups.flatMap { it.remove }
        scope.launch {
            withContext(Dispatchers.IO) {
                DownloadRecognition.deleteConfirmedPrivateDuplicates(extras)
                DownloadRecognition.onDuplicatesDeleted(context, groups)
            }
            downloads = getDownloadedEntries(context)
            pendingRemoveGroups = emptyList()
            pendingApi29Uris = emptyList()
            duplicateGroups = null
            Lang.toast(
                context,
                Lang.t("Removed duplicates"),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    lateinit var processApi29Queue: (List<Uri>, List<DownloadRecognitionRules.DuplicateGroup>) -> Unit
    val deleteRequestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            pendingRemoveGroups = emptyList()
            pendingApi29Uris = emptyList()
            Lang.toast(
                context,
                Lang.t("No duplicates removed"),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            return@rememberLauncherForActivityResult
        }
        val activeGroups = pendingRemoveGroups
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            finishConfirmedDuplicateRemoval(activeGroups)
        } else {
            val currentUris = pendingApi29Uris
            val head = currentUris.firstOrNull()
            val tail = if (currentUris.size > 1) currentUris.drop(1) else emptyList()
            scope.launch {
                if (head != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { context.contentResolver.delete(head, null, null) }
                    }
                }
                if (tail.isEmpty()) {
                    finishConfirmedDuplicateRemoval(activeGroups)
                } else {
                    processApi29Queue(tail, activeGroups)
                }
            }
        }
    }

    processApi29Queue = { uris, groups ->
        scope.launch {
            var idx = 0
            while (idx < uris.size) {
                val uri = uris[idx]
                val recoverable = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.delete(uri, null, null)
                        null
                    } catch (sec: RecoverableSecurityException) {
                        sec
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (recoverable != null) {
                    pendingApi29Uris = uris.subList(idx, uris.size)
                    deleteRequestLauncher.launch(
                        IntentSenderRequest.Builder(recoverable.userAction.actionIntent.intentSender).build(),
                    )
                    return@launch
                }
                idx++
            }
            finishConfirmedDuplicateRemoval(groups)
        }
    }

    fun startDuplicateScan() {
        if (scanningDuplicates) return
        scanningDuplicates = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                DownloadRecognition.scanDuplicates(context)
            }
            duplicateGroups = found
            scanningDuplicates = false
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startDuplicateScan()
        } else {
            Lang.toast(
                context,
                Lang.t("Permission needed to inspect saved audio files"),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun requestConfirmedDelete(groups: List<DownloadRecognitionRules.DuplicateGroup>) {
        if (groups.isEmpty()) {
            duplicateGroups = null
            return
        }
        val removeList = groups.flatMap { it.remove }
        val uris = DownloadRecognition.externalDeleteUris(removeList)
        if (uris.isEmpty()) {
            finishConfirmedDuplicateRemoval(groups)
            return
        }
        pendingRemoveGroups = groups
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            deleteRequestLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } else {
            processApi29Queue(uris, groups)
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        DownloadRecognition.ensureStarted(context)
        while (true) {
            val snap = com.music.spotui.di.SongPlayer.downloadingSnapshot()
            // A download leaving the snapshot means it finished → refresh the saved list.
            if (snap.size != inProgress.size) downloads = getDownloadedEntries(context)
            inProgress = snap
            com.music.spotui.ui.components.visibleDelay(400)
        }
    }

    var menuSong by remember { mutableStateOf<com.music.spotui.data.entity.SongsModel?>(null) }
    menuSong?.let { sel ->
        com.music.spotui.ui.components.SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    val accent = AppPalette

    Surface(
        modifier = LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        )
    ) {
        Column(
            modifier = LookUi.bgd(
                Modifier.fillMaxSize(),
                Color(AppBackground.toArgb()).value.toLong(),
                null,
                2,
                null,
            ).verticalScroll(rememberScrollState()).padding(bottom = bottomChromeInset())
        ) {
            Box(Modifier.fillMaxWidth()) {
                PlaylistAmbience(CoverPaletteColors(ZiroSurfaceRaised, ZiroSurfaceSoft, accent))
                Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                    PlaylistBackButton(onBack = { navController.navigateUp() })
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        DownloadCollectionArtwork(Modifier.size(172.dp), radius = 7.dp, glyphSize = 68.dp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 14.dp, top = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Downloaded",
                            color = ZiroTextPrimary,
                            fontSize = 29.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = 33.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (songs.isNotEmpty() || connection.hasSavedSongs) {
                            TextButton(
                                enabled = !loadingSavedQueue,
                                onClick = {
                                    loadingSavedQueue = true
                                    scope.launch {
                                        try {
                                            NetworkSavedSongs.playSavedSongs(context, playerViewModel)
                                        } finally {
                                            loadingSavedQueue = false
                                        }
                                    }
                                },
                            ) {
                                Text(Lang.t(if (loadingSavedQueue) "Checking…" else "Play saved"), color = accent)
                            }
                        }
                    }
                    Text(
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                        text = "${songs.size} song${if (songs.size == 1) "" else "s"} • " +
                            "${formatBytes(getDownloadedBytes(context))} • available offline",
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // ── Duplicate scan + Clear all actions (per-song Export lives in the ⋯ menu) ──
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp, 0.dp, 20.dp, 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (scanningDuplicates) {
                        Lang.t("Scanning downloads…")
                    } else {
                        Lang.t("Find duplicate downloads")
                    },
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = LookUi.bgd(
                        Modifier.clip(RoundedCornerShape(50)),
                        ZiroSurfaceRaised.value.toLong(),
                        null,
                        2,
                        null,
                    )
                        .clickable(enabled = !scanningDuplicates) {
                            if (LocalLibraryStore.hasAudioPermission(context)) {
                                startDuplicateScan()
                            } else {
                                audioPermissionLauncher.launch(LocalLibraryStore.audioPermission())
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
                if (songs.isNotEmpty()) {
                    Text(
                        text = "Clear all",
                        color = Color(0xFFE57373),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = LookUi.bgd(
                            Modifier.clip(RoundedCornerShape(50)),
                            ZiroSurfaceRaised.value.toLong(),
                            null,
                            2,
                            null,
                        )
                            .clickable {
                                val n = com.music.spotui.data.preferences.clearAllDownloads(context)
                                downloads = getDownloadedEntries(context)
                                Lang.toast(
                                    context, "Removed $n download${if (n == 1) "" else "s"}",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            }

            duplicateGroups?.let { groups ->
                val totalRemove = groups.sumOf { it.remove.size }
                val totalReclaim = groups.sumOf { it.reclaimBytes }
                AlertDialog(
                    onDismissRequest = { duplicateGroups = null },
                    title = {
                        Text(
                            text = Lang.t("Duplicate downloads"),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    text = {
                        if (groups.isEmpty()) {
                            Text(
                                text = Lang.t("No duplicate downloads found"),
                                color = Color(0xFFB3B3B3),
                                fontSize = 14.sp,
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 380.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = "${groups.size} • $totalRemove • ${formatBytes(totalReclaim)}",
                                    color = Color(0xFF1DB954),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                groups.forEach { group ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(ZiroSurfaceRaised)
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = if (group.displayArtist.isNotBlank()) {
                                                "${group.displayTitle} — ${group.displayArtist}"
                                            } else {
                                                group.displayTitle
                                            },
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                        )
                                        val keepQuality = if (group.keep.lossless) {
                                            Lang.t("Lossless")
                                        } else if (group.keep.effectiveBitrateBps() > 0L) {
                                            "${group.keep.effectiveBitrateBps() / 1000L} kbps"
                                        } else {
                                            ""
                                        }
                                        Text(
                                            text = "${Lang.t("Keep")}: ${group.keep.fileName} (${formatBytes(group.keep.fileSizeBytes)}" +
                                                (if (keepQuality.isNotEmpty()) ", $keepQuality" else "") +
                                                (if (group.keep.folderName.isNotEmpty()) ", ${group.keep.folderName}" else "") + ")",
                                            color = Color(0xFF1DB954),
                                            fontSize = 12.sp,
                                        )
                                        group.remove.forEach { extra ->
                                            val extraQuality = if (extra.lossless) {
                                                Lang.t("Lossless")
                                            } else if (extra.effectiveBitrateBps() > 0L) {
                                                "${extra.effectiveBitrateBps() / 1000L} kbps"
                                            } else {
                                                ""
                                            }
                                            Text(
                                                text = "${Lang.t("Remove")}: ${extra.fileName} (${formatBytes(extra.fileSizeBytes)}" +
                                                    (if (extraQuality.isNotEmpty()) ", $extraQuality" else "") +
                                                    (if (extra.folderName.isNotEmpty()) ", ${extra.folderName}" else "") + ")",
                                                color = Color(0xFFE57373),
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (groups.isEmpty()) {
                            TextButton(onClick = { duplicateGroups = null }) {
                                Text(Lang.t("Close"), color = Color.White)
                            }
                        } else {
                            TextButton(onClick = { requestConfirmedDelete(groups) }) {
                                Text(
                                    text = "${Lang.t("Remove duplicates")} ($totalRemove · ${formatBytes(totalReclaim)})",
                                    color = Color(0xFFE57373),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    },
                    dismissButton = {
                        if (groups.isNotEmpty()) {
                            TextButton(onClick = { duplicateGroups = null }) {
                                Text(Lang.t("Cancel"), color = Color(0xFFB3B3B3))
                            }
                        }
                    },
                )
            }

            // ── In-progress downloads (with live progress bar) ──
            inProgress.forEach { (song, pct) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp, 8.dp),
                ) {
                    ResilientArtworkImage(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(LookUi.round(6f)),
                        url = song.coverUri,
                        compact = true,
                    )
                    Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(text = song.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Spacer(modifier = Modifier.height(4.dp))
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { (pct.coerceIn(0, 100)) / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(LookUi.round(2f)),
                            color = accent,
                            trackColor = Color(0xFF333333),
                        )
                    }
                    Text(
                        text = "$pct%",
                        color = Color.Gray,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }

            if (songs.isEmpty() && inProgress.isEmpty()) {
                Text(
                    text = "No downloads yet. Tap ⋯ on a track and choose Download.",
                    color = Color.Gray,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp),
                )
            } else {
                downloads.forEachIndexed { index, (song, path) ->
                    val cover = song.coverUri.ifBlank {
                        localCovers[path].orEmpty().ifBlank {
                            if (song.id == playerViewModel.currentSongId.value) {
                                playerViewModel.currentSongCoverUri.value
                            } else {
                                ""
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp, 8.dp)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onLongClick = { menuSong = song },
                                onClick = {
                                    playerViewModel.updateQueue(songs)
                                    SongPlayer.playSong(song.url, context)
                                    playerViewModel.updateSongState(
                                        cover, song.title, song.singer,
                                        true, song.id, index, "Downloaded"
                                    )
                                },
                            )
                    ) {
                        ResilientArtworkImage(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(LookUi.round(6f)),
                            url = cover,
                            compact = true,
                        )
                        Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                            BeatReactiveTrackTitle(
                                text = song.title,
                                songId = song.id,
                                subtitle = null,
                                isCurrent = song.id == playerViewModel.currentSongId.value,
                                isPlaying = playerViewModel.currentSongPlayingState.value,
                                color = ZiroTextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier,
                                playingColor = Color.Unspecified,
                                maxLines = 1,
                            )
                            Text(
                                text = song.singer,
                                color = ZiroTextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = PlaybackArtists.singer(song, null) as Modifier,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.padding(80.dp))
        }
    }
}

/**
 * Formats a byte count for the Downloads header: plain bytes below 1 KiB, then one
 * decimal place for KB and MB, and two decimal places for GB.
 */
private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
