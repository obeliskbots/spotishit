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

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.audiobook.AudiobookMatch
import com.music.spotui.audiobook.BookRef
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.audiobook.LibriVoxBook
import com.music.spotui.audiobook.LibriVoxChapter
import com.music.spotui.di.Palette
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.extensions.langFormat
import com.music.spotui.ui.navigation.audiobookRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.AudiobookViewModel
import com.music.spotui.ui.viewmodel.AudiobookViewModel.Recording

/** The colour of the free label and of finished chapters. */
private val FreeGreen = Color(0xFF30D158)

/** The height of the top bar below the status bar. */
private val TopBarHeight = 52.dp

/**
 * The audiobook page: the book's cover on a backdrop in the cover's colour, its title, author and
 * readers, and whether it can be heard for free.
 *
 * A book with a free public-domain recording ([FreeAudiobooks]) gets a play button that resumes
 * where the listener stopped, the overall progress, a chooser for other recordings of the same
 * book, the description and every chapter with its length and how much of it was heard. A book
 * still under copyright says so and offers free books by the same author instead.
 */
@Composable
fun AudiobookScreen(navController: NavController, book: BookRef) {
    val vm: AudiobookViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(book.id) { vm.load(context, book) }

    val details by vm.details.collectAsState()
    val recording by vm.recording.collectAsState()
    val suggestions by vm.suggestions.collectAsState()
    val suggestionsByAuthor by vm.suggestionsByAuthor.collectAsState()
    val revision by PodcastProgress.revision.collectAsState()
    val shown = remember(details, book) { vm.current(book) }
    val free = recording as? Recording.Free
    val chapters = free?.book?.chapters.orEmpty()
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    var chooserOpen by remember { mutableStateOf(false) }

    val cover = shown.cover.ifBlank { free?.book?.cover.orEmpty() }
    var tint by remember { mutableStateOf(Color(0xFF3A3A3A)) }
    val backdrop by animateColorAsState(tint, tween(500), label = "book-tint")
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it }
    }

    val entries = remember(free, revision) {
        val b = free?.book ?: return@remember emptyMap()
        b.chapters.associate { it.number to PodcastProgress.entry(context, FreeAudiobooks.chapterQuery(b.id, it.number)) }
    }
    val overall = remember(free, revision) { free?.book?.let { FreeAudiobooks.progress(context, it) } ?: (0f to 0L) }
    val resumeIndex = remember(free, revision) { free?.book?.let { FreeAudiobooks.resumeIndex(context, it) } ?: 0 }
    val started = remember(free, revision) { free?.book?.let { FreeAudiobooks.started(context, it) } ?: false }
    val currentId = vm.currentSongId.value
    val playing = vm.currentSongPlayingState.value
    val songIds = remember(free) { free?.let { f -> FreeAudiobooks.songs(f.book, shown).map { it.id } }.orEmpty() }
    val activeIndex = songIds.indexOf(currentId)

    fun play(index: Int) {
        val b = free?.book ?: return
        vm.play(context, book, b, index)
    }

    // The top bar stays above the list and clear of the status bar. Its background appears as the
    // page scrolls, and the book's title once the header's title has moved under it.
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val barFill by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / with(density) { 120.dp.toPx() }).coerceIn(0f, 1f)
        }
    }
    val titleInBar by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 1 ||
                (listState.firstVisibleItemIndex == 1 && listState.firstVisibleItemScrollOffset > with(density) { 250.dp.toPx() })
        }
    }
    val barTitleAlpha by animateFloatAsState(if (titleInBar) 1f else 0f, tween(180), label = "book-bar-title")

    Box(Modifier.fillMaxSize().background(AppBackground)) {
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = bottomChromeInset() + 24.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(0f to backdrop.copy(alpha = 0.8f), 0.5f to AppBackground)),
    ) {
        item(key = "top") {
            Spacer(Modifier.statusBarsPadding().height(TopBarHeight))
        }
        item(key = "header") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ResilientArtworkImage(
                    url = cover,
                    modifier = Modifier
                        .size(216.dp)
                        .shadow(28.dp, RoundedCornerShape(10.dp))
                        .clip(LookUi.round(10f)),
                    highRes = true,
                    contentDescription = "",
                )
                Spacer(Modifier.height(20.dp))
                Text(
                    text = shown.title,
                    color = Color.White,
                    fontSize = 25.sp,
                    lineHeight = 29.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (shown.author.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(shown.author, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                readersLine(free?.book, details?.narrators.orEmpty())?.let { line ->
                    Spacer(Modifier.height(3.dp))
                    Text(line, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(recording)
                    free?.book?.let { b ->
                        if (b.totalSeconds > 0) MetaChip(length(b.totalSeconds * 1000L))
                        MetaChip(if (b.chapters.size == 1) Lang.t("1 chapter") else langFormat("{} chapters", b.chapters.size))
                    }
                }
                Spacer(Modifier.height(18.dp))
                AnimatedContent(
                    targetState = recording,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) },
                    contentKey = { it::class },
                    label = "book-state",
                ) { state ->
                    when (val r = state) {
                        is Recording.Free -> Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val pause = activeIndex >= 0 && playing
                                PlayPill(
                                    label = when {
                                        pause -> Lang.t("Pause")
                                        activeIndex >= 0 -> Lang.t("Resume")
                                        started -> Lang.t("Resume")
                                        else -> Lang.t("Play")
                                    },
                                    pause = pause,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (activeIndex >= 0) com.music.spotui.di.SongPlayer.togglePlayback() else play(resumeIndex)
                                }
                                Spacer(Modifier.width(10.dp))
                                RoundAction(Icons.Filled.Person, Lang.t("Choose a recording")) { chooserOpen = true }
                            }
                            if (started) {
                                Spacer(Modifier.height(12.dp))
                                BookProgress(overall.first, overall.second, r.book.chapters.getOrNull(resumeIndex)?.title)
                            }
                        }
                        Recording.NotFree -> NoticeCard(
                            title = Lang.t("Not free to listen"),
                            body = Lang.t("This book is still under copyright, so it has no free public-domain recording. Its catalog edition plays only for accounts with audiobook access."),
                            locked = true,
                        )
                        Recording.Unavailable -> NoticeCard(
                            title = Lang.t("Couldn't reach LibriVox"),
                            body = Lang.t("Check your connection and try again."),
                            locked = false,
                            action = Lang.t("Try again"),
                        ) { vm.retry(context) }
                        Recording.Loading -> Box(Modifier.fillMaxWidth().height(52.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
                val about = AudiobookMatch.aboutText(
                    details?.description?.takeIf { it.isNotBlank() } ?: free?.book?.description.orEmpty(),
                    details?.narrators.orEmpty(),
                )
                if (about.isNotBlank()) {
                    Spacer(Modifier.height(18.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .clickable(role = Role.Button) { aboutOpen = !aboutOpen }
                            .padding(16.dp)
                            .animateContentSize(),
                    ) {
                        Text(Lang.t("About this book"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            about,
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            maxLines = if (aboutOpen) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (free != null) {
            item(key = "chapters-title") {
                Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
                    Text(Lang.t("Chapters"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    val done = entries.values.count { it?.played == true }
                    if (done > 0) Text(langFormat("{} of {} heard", done, chapters.size), color = ZiroTextSecondary, fontSize = 13.sp)
                }
            }
            itemsIndexed(chapters, key = { _, c -> "c" + c.number }) { index, chapter ->
                ChapterRow(
                    chapter = chapter,
                    position = index + 1,
                    entry = entries[chapter.number],
                    showReader = free.book.readers.size > 1,
                    songId = songIds.getOrElse(index) { -1 },
                    isCurrent = index == activeIndex,
                    isPlaying = playing,
                ) { play(index) }
            }
            item(key = "credit") { Credit(context, free.book) }
        }

        if (recording == Recording.NotFree && suggestions.isNotEmpty()) {
            item(key = "suggestions") {
                Text(
                    if (suggestionsByAuthor) langFormat("Free from {}", shown.author) else Lang.t("Free classics"),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 10.dp),
                )
                LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) {
                    items(suggestions.size) { i ->
                        val s = suggestions[i]
                        BookCard(s) { navController.navigate(audiobookRoute(s.id, s.title, s.author, s.cover)) }
                    }
                }
            }
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .background(lerp(backdrop, Color.Black, 0.55f).copy(alpha = barFill))
            .statusBarsPadding()
            .height(TopBarHeight),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 6.dp)
                .size(46.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = Lang.t("Back")) { navController.navigateUp() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Lang.t("Back"), tint = Color.White)
        }
        Text(
            text = shown.title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 62.dp, end = 20.dp)
                .graphicsLayer { alpha = barTitleAlpha },
        )
    }
    }

    if (chooserOpen && free != null) {
        RecordingChooser(
            book = book,
            current = free.book,
            known = free.others,
            authors = details?.authors.orEmpty(),
            onDismiss = { chooserOpen = false },
        ) { picked ->
            chooserOpen = false
            if (picked.id != free.book.id) vm.choose(context, book, picked)
        }
    }
}

/** "Read by …" from the recording's readers, else the catalog's narrators. */
private fun readersLine(book: LibriVoxBook?, narrators: List<String>): String? {
    val readers = book?.readers.orEmpty()
    return when {
        readers.size == 1 -> langFormat("Read by {}", readers.first())
        readers.size in 2..3 -> langFormat("Read by {}", readers.joinToString(", "))
        readers.size > 3 -> langFormat("Read by {} volunteers", readers.size)
        book == null && narrators.isNotEmpty() -> langFormat("Narrated by {}", narrators.take(2).joinToString(", "))
        else -> null
    }
}

/** A length as "13 h 7 min" or "18 min". */
private fun length(ms: Long): String {
    val minutes = (ms / 60_000L).coerceAtLeast(if (ms > 0) 1 else 0)
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) langFormat("{} h {} min", h, m) else langFormat("{} min", m)
}

@Composable
private fun StatusBadge(recording: Recording) {
    val (label, color) = when (recording) {
        is Recording.Free -> Lang.t("Free · Public domain") to FreeGreen
        Recording.NotFree -> Lang.t("Not free") to Color.White.copy(alpha = 0.7f)
        Recording.Unavailable -> Lang.t("Offline") to Color.White.copy(alpha = 0.7f)
        Recording.Loading -> Lang.t("Looking for a free recording") to Color.White.copy(alpha = 0.7f)
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recording == Recording.NotFree) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun MetaChip(label: String) {
    Text(
        label,
        color = ZiroTextPrimary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.1f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun PlayPill(label: String, pause: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .height(52.dp)
            .clip(RoundedCornerShape(50))
            // White with black text reads clearly on every theme; the theme accent can be pale.
            .background(Color.White)
            .clickable(role = Role.Button, onClickLabel = label) { onClick() },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(if (pause) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
            contentDescription = null,
            tint = Color.Black,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(label, color = Color.Black, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.1f))
            .clickable(role = Role.Button, onClickLabel = label) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** The book's overall progress: a bar, the share heard, the time left and the next chapter. */
@Composable
private fun BookProgress(fraction: Float, leftMs: Long, next: String?) {
    val shownFraction by animateFloatAsState(fraction, tween(600), label = "book-progress")
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.16f)),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(shownFraction.coerceIn(0.02f, 1f)).background(Color.White))
        }
        Spacer(Modifier.height(7.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                langFormat("{}% · {} left", (fraction * 100).toInt(), length(leftMs)),
                color = ZiroTextSecondary,
                fontSize = 12.5.sp,
                maxLines = 1,
            )
            if (!next.isNullOrBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    langFormat("Next: {}", next),
                    color = ZiroTextSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun NoticeCard(title: String, body: String, locked: Boolean, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (locked) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(6.dp))
        Text(body, color = ZiroTextSecondary, fontSize = 14.sp, lineHeight = 20.sp)
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                action,
                color = Color.Black,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White)
                    .clickable(role = Role.Button) { onAction() }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun ChapterRow(
    chapter: LibriVoxChapter,
    position: Int,
    entry: PodcastProgress.Entry?,
    showReader: Boolean,
    songId: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val played = entry?.played == true
    val fraction = if (played) 1f else entry?.fraction ?: 0f
    val dim = if (played && !isCurrent) 0.55f else 1f
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = langFormat("Play {}", chapter.title)) { onClick() }
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChapterMark(position, fraction, played, isCurrent)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            BeatReactiveTrackTitle(
                text = chapter.title.ifBlank { langFormat("Chapter {}", position) },
                songId = songId,
                subtitle = null,
                isCurrent = isCurrent,
                isPlaying = isPlaying,
                color = Color.White.copy(alpha = dim),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
            )
            Spacer(Modifier.height(2.dp))
            val parts = buildList {
                if (chapter.durationMs > 0) {
                    val left = chapter.durationMs - (entry?.positionMs ?: 0L)
                    if (!played && fraction > 0f && left > 0) add(langFormat("{} left", length(left))) else add(length(chapter.durationMs))
                }
                if (showReader && chapter.readers.isNotEmpty()) add(chapter.readers.joinToString(", "))
            }
            Text(parts.joinToString(" · "), color = ZiroTextSecondary.copy(alpha = dim), fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The chapter number in a ring that fills as the chapter is heard; a check once it is finished. */
@Composable
private fun ChapterMark(position: Int, fraction: Float, played: Boolean, isCurrent: Boolean) {
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 2.5.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(Color.White.copy(alpha = 0.14f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            if (fraction > 0f) {
                drawArc(
                    if (played) FreeGreen else if (isCurrent) ZiroRed else Color.White,
                    -90f,
                    360f * fraction.coerceIn(0.04f, 1f),
                    false,
                    Offset(inset, inset),
                    arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        if (played) {
            Icon(Icons.Filled.Check, contentDescription = Lang.t("Finished"), tint = FreeGreen, modifier = Modifier.size(16.dp))
        } else {
            Text(
                position.toString(),
                color = if (isCurrent) ZiroRed else Color.White,
                fontSize = if (position >= 100) 10.sp else 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Credit for the recording and links to its LibriVox page and Internet Archive item. */
@Composable
private fun Credit(context: Context, book: LibriVoxBook) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp)) {
        Text(
            Lang.t("Recorded by LibriVox volunteers and hosted by the Internet Archive. The recording is in the public domain."),
            color = ZiroTextSecondary,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (book.pageUrl.isNotBlank()) LinkChip(Lang.t("LibriVox page")) { open(context, book.pageUrl) }
            if (book.archiveUrl.isNotBlank()) LinkChip(Lang.t("Internet Archive")) { open(context, book.archiveUrl) }
            if (book.textUrl.isNotBlank()) LinkChip(Lang.t("Read the text")) { open(context, book.textUrl) }
        }
    }
}

@Composable
private fun LinkChip(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = ZiroTextPrimary,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

private fun open(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** A book cover with its title and author, for the free rows. */
@Composable
internal fun BookCard(book: BookRef, onClick: () -> Unit) {
    Column(
        Modifier
            .width(146.dp)
            .padding(6.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() },
    ) {
        Box {
            ResilientArtworkImage(
                url = book.cover,
                modifier = Modifier.size(134.dp).clip(LookUi.round(8f)),
                compact = true,
                contentDescription = "",
            )
            FreeTag(Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(book.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (book.author.isNotBlank()) {
            Text(book.author, color = ZiroTextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The small "Free" label drawn on the cover of a book that can be heard for free. */
@Composable
internal fun FreeTag(modifier: Modifier = Modifier) {
    Text(
        Lang.t("Free"),
        color = Color.Black,
        fontSize = 10.sp,
        fontWeight = FontWeight.Black,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(FreeGreen)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingChooser(
    book: BookRef,
    current: LibriVoxBook,
    known: List<LibriVoxBook>,
    authors: List<String>,
    onDismiss: () -> Unit,
    onPick: (LibriVoxBook) -> Unit,
) {
    val context = LocalContext.current
    val list by produceState(initialValue = if (known.isEmpty()) null else listOf(current) + known, book.id) {
        if (value == null) {
            val all = FreeAudiobooks.recordings(context, book, authors)
            value = (listOf(current) + all).distinctBy { it.id }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        containerColor = Color(0xFF1C1C1E),
        scrimColor = Color.Black.copy(alpha = 0.5f),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                Lang.t("Recordings"),
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            Text(
                Lang.t("Volunteers often record the same book more than once. Pick the reading you like."),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            )
            val rows = list
            if (rows == null) {
                Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                }
            } else {
                rows.take(12).forEach { r ->
                    val selected = r.id == current.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onPick(r) }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(r.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val meta = buildList {
                                if (r.totalSeconds > 0) add(length(r.totalSeconds * 1000L))
                                add(r.language)
                                if (com.music.spotui.audiobook.AudiobookMatch.isDramatic(r.title)) add(Lang.t("Several voices"))
                            }
                            Text(meta.joinToString(" · "), color = ZiroTextSecondary, fontSize = 12.5.sp, maxLines = 1)
                        }
                        if (selected) Icon(Icons.Filled.Check, contentDescription = Lang.t("Selected"), tint = FreeGreen)
                    }
                }
            }
        }
    }
}
