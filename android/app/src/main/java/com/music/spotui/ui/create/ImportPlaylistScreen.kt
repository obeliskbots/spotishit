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

package com.music.spotui.ui.create

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.dj.AiPlaylistBuilder
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.screens.colourOnGlow
import com.music.spotui.ui.screens.homeAmbienceStops
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insideWindow
import com.music.spotui.update.shownText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class ImportStage { READING, MATCHING, REVIEW, FAILED }

/**
 * Full-screen import of a playlist file chosen from the Library's add button. The file is read,
 * each song is looked up in the catalog with a running count, and the result is shown for review:
 * found songs can be removed or played, songs that were not found are listed with their line in
 * the file. Saving creates the playlist on the listener's account.
 */
@Composable
fun ImportPlaylistScreen(
    uri: Uri,
    onSaved: (String, String) -> Unit,
    onPlay: (List<SongsModel>, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var stage by remember { mutableStateOf(ImportStage.READING) }
    var error by remember { mutableStateOf<String?>(null) }
    var format by remember { mutableStateOf("") }
    var total by remember { mutableIntStateOf(0) }
    var done by remember { mutableIntStateOf(0) }
    var found by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var skipped by remember { mutableIntStateOf(0) }
    val matched = remember { mutableStateListOf<ImportRow>() }
    val missing = remember { mutableStateListOf<ImportRow>() }
    var showMissing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun run() {
        error = null
        stage = ImportStage.READING
        done = 0
        found = 0
        matched.clear()
        missing.clear()
        job = scope.launch {
            try {
                val playlist = PlaylistImport.read(context, uri)
                if (playlist.tracks.isEmpty()) {
                    error = Lang.t("No songs were found in this file. It needs a title column or Spotify links.")
                    stage = ImportStage.FAILED
                    return@launch
                }
                format = playlist.format
                skipped = playlist.skipped
                total = playlist.tracks.size
                if (name.isBlank()) {
                    name = playlist.name.ifBlank { PlaylistImport.fileName(context, uri) }
                        .ifBlank { Lang.t("Imported playlist") }
                        .take(100)
                }
                stage = ImportStage.MATCHING
                val rows = PlaylistImport.match(context, playlist) { d, f ->
                    done = d
                    found = f
                }
                // The same track listed twice in the file is kept once.
                val seen = HashSet<String>()
                rows.forEach { row ->
                    val song = row.match
                    when {
                        song == null -> missing += row
                        seen.add(song.id) -> matched += row
                    }
                }
                stage = ImportStage.REVIEW
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Throwable) {
                error = failure.shownText(Lang.t("Couldn't read this file."))
                stage = ImportStage.FAILED
            }
        }
    }

    fun save() {
        if (saving || matched.isEmpty()) return
        saving = true
        error = null
        val title = name.trim().ifEmpty { Lang.t("Imported playlist") }
        scope.launch {
            val result = AiPlaylistBuilder.save(context, title, "", matched.mapNotNull { it.match?.id })
            saving = false
            result.onSuccess { id ->
                onSaved(id, title)
            }.onFailure {
                error = it.shownText(Lang.t("Couldn't save the playlist. Try again in a moment."))
            }
        }
    }

    LaunchedEffect(uri) { run() }

    Dialog(
        onDismissRequest = {
            if (!saving) {
                job?.cancel()
                keyboard?.hide()
                onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        CoversWindowsBelow()
        Box(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .background(Brush.verticalGradient(*homeAmbienceStops())),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .insideWindow()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                TopBar(onClose = {
                    if (!saving) {
                        job?.cancel()
                        onDismiss()
                    }
                })
                AnimatedContent(
                    targetState = stage,
                    transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(140)) },
                    modifier = Modifier.weight(1f),
                    label = "import-stage",
                ) { current ->
                    when (current) {
                        ImportStage.READING, ImportStage.MATCHING -> MatchingStage(
                            reading = current == ImportStage.READING,
                            format = format,
                            done = done,
                            total = total,
                            found = found,
                        )
                        ImportStage.FAILED -> FailedStage(error.orEmpty(), onRetry = { run() })
                        ImportStage.REVIEW -> ReviewStage(
                            name = name,
                            onName = { name = it.take(100) },
                            matched = matched,
                            missing = missing,
                            skipped = skipped,
                            showMissing = showMissing,
                            onShowMissing = { showMissing = it },
                            onRemove = { matched.remove(it) },
                            onPlay = { index ->
                                val songs = matched.mapNotNull { it.match }
                                if (songs.isNotEmpty()) onPlay(PlaylistImport.songsOf(songs), index)
                            },
                            error = error,
                            saving = saving,
                            onSave = { save() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 16.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = Lang.t("Close")) { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Lang.t("Close"), tint = colourOnGlow())
        }
        Spacer(Modifier.width(6.dp))
        Text(Lang.t("Import playlist"), color = colourOnGlow(), fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

// ── Matching ───────────────────────────────────────────────────────────

/** A progress ring with the running count while the file is read and its songs are looked up. */
@Composable
private fun MatchingStage(reading: Boolean, format: String, done: Int, total: Int, found: Int) {
    val target = if (total > 0) done.toFloat() / total else 0f
    val fraction by animateFloatAsState(target, tween(300), label = "import-progress")
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(176.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 10.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(
                    color = Color.White.copy(alpha = 0.12f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke),
                )
                drawArc(
                    color = ZiroRed,
                    startAngle = -90f,
                    sweepAngle = 360f * fraction,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (reading || total == 0) "…" else "$done",
                    color = ZiroTextPrimary,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Black,
                )
                if (!reading && total > 0) {
                    Text(Lang.format("of {}", total), color = ZiroTextSecondary, fontSize = 14.sp)
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        Text(
            if (reading) Lang.t("Reading the file") else Lang.t("Finding your songs"),
            color = ZiroTextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        val detail = when {
            reading -> ""
            done == 0 -> if (format.isNotBlank()) "$format · ${songCount(total)}" else ""
            else -> Lang.format("{} found so far", found)
        }
        Text(detail, color = ZiroTextSecondary, fontSize = 15.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun FailedStage(message: String, onRetry: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(Lang.t("Couldn't import this file"), color = ZiroTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(message, color = ZiroTextSecondary, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier
                .height(46.dp)
                .clip(RoundedCornerShape(50))
                .background(ZiroSurfaceRaised)
                .clickable(role = Role.Button) { onRetry() }
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Refresh, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(Lang.t("Try again"), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}

// ── Review ─────────────────────────────────────────────────────────────

@Composable
private fun ReviewStage(
    name: String,
    onName: (String) -> Unit,
    matched: List<ImportRow>,
    missing: List<ImportRow>,
    skipped: Int,
    showMissing: Boolean,
    onShowMissing: (Boolean) -> Unit,
    onRemove: (ImportRow) -> Unit,
    onPlay: (Int) -> Unit,
    error: String?,
    saving: Boolean,
    onSave: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 18.dp)) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Mosaic(
                        matched.mapNotNull { it.match?.cover }.filter { it.isNotBlank() }.distinct(),
                        Modifier.size(190.dp).shadow(26.dp, RoundedCornerShape(6.dp)),
                    )
                }
                Spacer(Modifier.height(20.dp))
                BasicTextField(
                    value = name,
                    onValueChange = onName,
                    maxLines = 2,
                    cursorBrush = SolidColor(ZiroRed),
                    textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppTitle, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                )
                Spacer(Modifier.height(6.dp))
                Text(summary(matched, missing.size), color = ZiroTextSecondary, fontSize = 14.sp)
                if (skipped > 0) {
                    Text(
                        if (skipped == 1) Lang.t("1 row without a title was skipped")
                        else Lang.format("{} rows without a title were skipped", skipped),
                        color = ZiroTextSecondary.copy(alpha = 0.75f),
                        fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SaveButton(saving = saving, enabled = matched.isNotEmpty(), onClick = onSave)
                    Spacer(Modifier.weight(1f))
                    PlayCircle(enabled = matched.isNotEmpty()) { onPlay(0) }
                }
                AnimatedVisibility(visible = error != null) {
                    Text(error.orEmpty(), color = Color(0xFFFF98A3), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(Lang.format("Found · {}", matched.size), selected = !showMissing, compact = true) { onShowMissing(false) }
                    Chip(Lang.format("Not found · {}", missing.size), selected = showMissing, compact = true) { onShowMissing(true) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (showMissing) {
            if (missing.isEmpty()) {
                item { EmptyNote(Lang.t("Every song in the file was found.")) }
            }
            items(missing, key = { "m" + it.source.line }) { row -> MissingRow(row.source) }
        } else {
            if (matched.isEmpty()) {
                item { EmptyNote(Lang.t("None of the songs could be found in the catalog.")) }
            }
            items(matched, key = { it.match?.id ?: ("l" + it.source.line) }) { row ->
                val song = row.match ?: return@items
                FoundRow(
                    song = song,
                    onPlay = { onPlay(matched.indexOf(row).coerceAtLeast(0)) },
                    onRemove = { onRemove(row) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

private fun summary(matched: List<ImportRow>, missing: Int): String {
    val minutes = matched.sumOf { (it.match?.durationMs ?: 0).toLong() } / 60000
    val time = if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min" else "$minutes min"
    val songs = songCount(matched.size)
    return if (missing > 0) "$songs · $time · " + Lang.format("{} not found", missing) else "$songs · $time"
}

@Composable
private fun EmptyNote(text: String) {
    Text(
        text,
        color = ZiroTextSecondary,
        fontSize = 14.sp,
        modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun FoundRow(song: ImportedSong, onPlay: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = Lang.format("Play {}", song.title)) { onPlay() }
            .padding(start = 18.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(ZiroSurfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            if (song.cover.isNotBlank()) {
                GlideImage(model = song.cover, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.fillMaxSize())
            } else {
                NotePlaceholder()
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(Lang.name(song.title), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Lang.name(song.artist), color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = Lang.format("Remove {}", song.title)) { onRemove() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Close, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun MissingRow(track: CsvTrack) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(ZiroSurfaceRaised.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) { NotePlaceholder(alpha = 0.35f) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                Lang.name(track.title.ifBlank { track.spotifyId }),
                color = ZiroTextPrimary.copy(alpha = 0.7f),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val detail = listOf(Lang.name(track.artist), Lang.format("Line {}", track.line)).filter { it.isNotBlank() }.joinToString(" · ")
            Text(detail, color = ZiroTextSecondary.copy(alpha = 0.8f), fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A single music note, drawn where a song has no cover picture. */
@Composable
private fun NotePlaceholder(alpha: Float = 0.6f) {
    Canvas(Modifier.size(22.dp)) {
        val color = Color.White.copy(alpha = alpha)
        val stroke = 2.dp.toPx()
        val r = size.width * 0.2f
        val head = Offset(size.width * 0.35f, size.height * 0.75f)
        drawCircle(color, r, head)
        drawLine(color, Offset(head.x + r - stroke / 2, head.y), Offset(head.x + r - stroke / 2, size.height * 0.1f), stroke, StrokeCap.Round)
        drawLine(color, Offset(head.x + r - stroke / 2, size.height * 0.1f), Offset(size.width * 0.9f, size.height * 0.28f), stroke, StrokeCap.Round)
    }
}
