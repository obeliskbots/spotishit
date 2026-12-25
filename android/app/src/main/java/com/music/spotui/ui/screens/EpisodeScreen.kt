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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.di.Palette
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.podcast.EpisodeDownloadButton
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.YourEpisodes
import com.music.spotui.podcast.npv.ChapterRow
import com.music.spotui.podcast.npv.EpisodeText
import com.music.spotui.podcast.npv.TranscriptKind
import com.music.spotui.podcast.npv.TranscriptLine
import com.music.spotui.podcast.npv.TranscriptTiming
import com.music.spotui.podcast.npv.chapterAt
import com.music.spotui.podcast.npv.rememberEpisodePosition
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.podcast.rememberEpisodeSaved
import com.music.spotui.stream.AppLinks
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.EpisodeViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/** The height of the top bar below the status bar. */
private val TopBarHeight = 52.dp

/** Chapters and transcript lines shown before "Show all". */
private const val CHAPTERS_SHOWN = 5
private const val LINES_SHOWN = 6

/**
 * The page of one podcast episode: its cover, title, show, date and length (or the time left),
 * the play button, saving to "Your Episodes", download, share and menu. Below them the
 * description, whose links open and whose time stamps play the episode from there, and the
 * chapters and the transcript when the episode has them; a tap on a chapter or a line plays from
 * there as well.
 */
@Composable
fun EpisodeScreen(navController: NavController, episodeId: String, title: String = "", startMs: Long = 0L) {
    val vm: EpisodeViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(episodeId) { vm.load(context, episodeId, startMs) }

    val episode by vm.episode.collectAsState()
    val extras by vm.extras.collectAsState()
    val failed by vm.failed.collectAsState()
    val saved = rememberEpisodeSaved(episodeId)
    val revision by PodcastProgress.revision.collectAsState()
    val entry = remember(episodeId, revision) { PodcastProgress.entry(context, episodeId) }
    val isCurrent = episode?.song?.id == vm.currentSongId.value
    val playing = isCurrent && vm.currentSongPlayingState.value

    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    var allChapters by rememberSaveable { mutableStateOf(false) }
    var allLines by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

    val cover = episode?.cover.orEmpty()
    var tint by remember { mutableStateOf(Palette.known(cover) ?: Color(0xFF3A3A3A)) }
    val backdrop by animateColorAsState(tint, tween(500), label = "episode-tint")
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it }
    }

    val transcript = extras?.transcript
    val lines = remember(transcript) { transcript?.spoken.orEmpty() }
    val chapters = extras?.chapters.orEmpty()
    // The chapter and the line being spoken, marked while this episode is the current one.
    var chapterNow by remember { mutableIntStateOf(-1) }
    var lineNow by remember { mutableIntStateOf(-1) }
    if (isCurrent && (chapters.isNotEmpty() || transcript != null)) {
        EpisodeCursor(playing) { position ->
            chapterNow = chapterAt(chapters, position)?.let { chapters.indexOf(it) } ?: -1
            lineNow = transcript?.activeIndex(position) ?: -1
        }
    } else {
        SideEffect { chapterNow = -1; lineNow = -1 }
    }

    fun openShow() {
        val id = episode?.showId?.ifBlank { null } ?: extras?.show?.id ?: return
        navController.navigate(showRoute(id, episode?.showName.orEmpty()))
    }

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
                (listState.firstVisibleItemIndex == 1 && listState.firstVisibleItemScrollOffset > with(density) { 220.dp.toPx() })
        }
    }
    val barTitleAlpha by animateFloatAsState(if (titleInBar) 1f else 0f, tween(180), label = "episode-bar-title")
    val shownTitle = Lang.name(episode?.title?.ifBlank { null } ?: title)

    Box(Modifier.fillMaxSize().background(AppBackground)) {
        LazyColumn(
            state = listState,
            contentPadding = pagePadding(bottom = bottomChromeInset() + 24.dp),
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0f to backdrop.copy(alpha = 0.75f), 0.45f to AppBackground)),
        ) {
            item(key = "top") { Spacer(Modifier.statusBarsPadding().height(TopBarHeight)) }
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ResilientArtworkImage(
                            url = cover,
                            modifier = Modifier
                                .size(180.dp)
                                .shadow(24.dp, RoundedCornerShape(10.dp))
                                .clip(LookUi.round(10f)),
                            highRes = true,
                            contentDescription = "",
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = shownTitle,
                        color = ZiroTextPrimary,
                        fontSize = 23.sp,
                        lineHeight = 28.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val showName = episode?.showName?.ifBlank { null } ?: extras?.show?.name.orEmpty()
                    if (showName.isNotBlank()) {
                        Text(
                            Lang.name(showName),
                            color = ZiroTextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button, onClickLabel = Lang.t("Go to podcast")) { openShow() }
                                .padding(vertical = 6.dp),
                        )
                    }
                    episode?.let { shown ->
                        val meta = episodeMeta(shown, entry)
                        if (meta.isNotBlank()) Text(meta, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1)
                        if (entry != null && !entry.played && entry.positionMs > 0) {
                            Box(
                                Modifier
                                    .padding(top = 10.dp)
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(ZiroTextPrimary.copy(alpha = 0.18f)),
                            ) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(entry.fraction.coerceIn(0.02f, 1f)).background(ZiroRed))
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // The mark stands flush with the text above it; its touch area reaches further.
                            Box(Modifier.width(38.dp)) {
                                SaveButton(
                                    saved = saved,
                                    item = episodeId,
                                    size = 26.dp,
                                    touch = 44.dp,
                                    off = ZiroTextSecondary,
                                    on = AppPalette,
                                    modifier = Modifier.graphicsLayer { translationX = -9.dp.toPx() },
                                ) { YourEpisodes.change(context, episodeId, !saved) }
                            }
                            if (shown.playable) {
                                EpisodeDownloadButton(shown.song, shown.song.url in rememberDownloadedEpisodes(), size = 32.dp)
                            }
                            HeaderAction(painterResource(R.drawable.ic_share), Lang.t("Share"), 20) { shareEpisode(context, episodeId) }
                            HeaderAction(painterResource(R.drawable.ic_dots), Lang.t("More options"), 20) { menuOpen = true }
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(ZiroRed)
                                    .clickable(role = Role.Button) {
                                        if (shown.playable) vm.play(context)
                                        else AppNotice.show(Lang.t("This episode isn't available"), AppNoticeKind.WARNING)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painterResource(if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
                                    contentDescription = Lang.t(if (playing) "Pause" else "Play"),
                                    tint = onAccent(),
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (failed) {
                item(key = "failed") {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(Lang.t("Couldn't load this episode"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(10.dp))
                        PageChip(Lang.t("Try again")) { vm.retry(context) }
                    }
                }
            }

            val source = extras?.html?.ifBlank { null } ?: extras?.description?.ifBlank { null } ?: episode?.description.orEmpty()
            if (source.isNotBlank()) {
                item(key = "about") {
                    EpisodeAbout(source, episode?.durationMs ?: 0L, aboutOpen, onToggle = { aboutOpen = !aboutOpen }, onTime = { vm.play(context, it) })
                }
            }

            if (chapters.isNotEmpty()) {
                item(key = "chapters") {
                    SectionTitle(Lang.t("Chapters"), chapters.size > CHAPTERS_SHOWN, allChapters) { allChapters = !allChapters }
                }
                val shown = if (allChapters) chapters else chapters.take(CHAPTERS_SHOWN)
                itemsIndexed(shown, key = { index, _ -> "c$index" }, contentType = { _, _ -> "chapter" }) { index, chapter ->
                    ChapterRow(chapter, index == chapterNow) { vm.play(context, chapter.startMs) }
                }
            }

            if (lines.isNotEmpty()) {
                item(key = "transcript") {
                    SectionTitle(Lang.t("Transcript"), lines.size > LINES_SHOWN, allLines) { allLines = !allLines }
                }
                val timed = transcript?.timing != TranscriptTiming.NONE
                val shown = if (allLines) lines else lines.take(LINES_SHOWN)
                itemsIndexed(shown, key = { index, _ -> "t$index" }, contentType = { _, _ -> "line" }) { index, line ->
                    TranscriptRow(line, index == lineNow, if (timed) { { vm.play(context, line.startMs) } } else null)
                }
            }

            if (episode != null) {
                item(key = "show") {
                    Text(
                        Lang.t("See all episodes"),
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(start = 8.dp, top = 18.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable(role = Role.Button) { openShow() }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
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
                text = shownTitle,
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

    val song = episode?.song
    if (menuOpen && song != null) {
        SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuOpen = false })
    }
}

/**
 * Reports the position of the playing episode once a second. It is composed on its own, so the
 * page is composed again only when the marked chapter or line changes.
 */
@Composable
private fun EpisodeCursor(playing: Boolean, onPosition: (Long) -> Unit) {
    val position = rememberEpisodePosition(playing, intervalMs = 1_000L)
    SideEffect { onPosition(position) }
}

/** An icon of the page's row of actions, with a touch area of 44 dp. */
@Composable
private fun HeaderAction(icon: Painter, label: String, size: Int, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = ZiroTextSecondary, modifier = Modifier.size(size.dp))
    }
}

/** The title of a part of the page; [more] adds "Show all" or "Show less" at its end. */
@Composable
private fun SectionTitle(title: String, more: Boolean, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 22.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (more) {
            Text(
                Lang.t(if (open) "Show less" else "Show all"),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/** The description. Its links open, its time stamps run [onTime], and a tap anywhere else shows all of it. */
@Composable
private fun EpisodeAbout(source: String, durationMs: Long, open: Boolean, onToggle: () -> Unit, onTime: (Long) -> Unit) {
    val context = LocalContext.current
    val about = remember(source, durationMs) { EpisodeText.of(source, durationMs) }
    val accent = ZiroRed
    val text = remember(about, accent) {
        val styles = TextLinkStyles(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold))
        AnnotatedString.Builder(about.text).apply {
            for (mark in about.marks) when (mark) {
                is EpisodeText.Link -> addLink(LinkAnnotation.Clickable("link", styles) { openEpisodeLink(context, mark.address) }, mark.start, mark.end)
                is EpisodeText.Time -> addLink(LinkAnnotation.Clickable("time", styles) { onTime(mark.ms) }, mark.start, mark.end)
            }
        }.toAnnotatedString()
    }
    var cut by remember(about) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = cut || open, interactionSource = null, indication = null) { onToggle() }
            .padding(start = 18.dp, end = 18.dp, top = 18.dp)
            .animateContentSize(),
    ) {
        Text(
            text,
            color = ZiroTextSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            maxLines = if (open) Int.MAX_VALUE else 5,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) cut = it.hasVisualOverflow },
        )
        if (cut || open) {
            Text(
                Lang.t(if (open) "Show less" else "Show more"),
                color = ZiroTextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** A line of the transcript; [current] marks the one being spoken. */
@Composable
private fun TranscriptRow(line: TranscriptLine, current: Boolean, onClick: (() -> Unit)?) {
    val music = line.kind == TranscriptKind.MUSIC
    Text(
        Lang.name(if (music) "♪ " + line.text else line.text),
        color = if (current) ZiroTextPrimary else ZiroTextSecondary,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
        fontStyle = if (music) FontStyle.Italic else FontStyle.Normal,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 5.dp),
    )
}

@Composable
private fun PageChip(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = ZiroTextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(ZiroTextPrimary.copy(alpha = 0.1f))
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/** Opens the system's share sheet with the address of the episode [id]. */
private fun shareEpisode(context: Context, id: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, EpisodePages.link(id))
    context.startActivity(Intent.createChooser(send, Lang.t("Share")))
}

/** Opens a link of a description: the app's own page when it has one, else the browser. */
private fun openEpisodeLink(context: Context, address: String) {
    if (AppLinks.openInApp(context, address)) return
    val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    if (opened.isFailure) AppNotice.error(Lang.t("Couldn't open this link"))
}
