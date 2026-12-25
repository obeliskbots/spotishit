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
package com.music.spotui.meaning

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.stream.Lang
import java.net.URLEncoder

private val SheetBackground = Color(0xFF1C1C1C)
private val CardBackground = Color(0xFF262626)
private val Muted = Color(0xFFB3B3B3)
private val Faint = Color(0xFF8A8A8A)

/** Genius's yellow, used for the light bulb and the quote bars. */
val MeaningYellow = Color(0xFFFFE45E)

/** A light bulb outline, the symbol for song meanings. */
val MeaningIcon: ImageVector by lazy {
    ImageVector.Builder(name = "Meaning", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = com.music.spotui.ui.components.svgPathNodes(
                "M9,16.2C7.2,15 6,12.9 6,10.5A6,6 0 0 1 18,10.5C18,12.9 16.8,15 15,16.2V17.8H9Z" +
                    "M10,20.6H14M10.6,12.2L12,13.6L13.4,12.2M12,13.6V16.2",
            ),
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

private sealed class SheetState {
    object Loading : SheetState()
    data class Ready(val result: MeaningResult, val lines: List<String>) : SheetState()
}

/** The meaning sheet for [request]: what Genius says about the song, or about one line of it. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun MeaningSheet(request: SongMeanings.Request, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var attempt by remember(request) { mutableIntStateOf(0) }
    var state by remember(request) { mutableStateOf<SheetState>(SheetState.Loading) }

    LaunchedEffect(request, attempt) {
        state = SheetState.Loading
        val result = SongMeanings.load(request.title, request.artist, refresh = attempt > 0)
        val lines = if (result is MeaningResult.Found) SongMeanings.lyricLines(context, request) else emptyList()
        state = SheetState.Ready(result, lines)
    }

    com.music.spotui.ui.components.AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SheetBackground,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.88f)) {
            when (val current = state) {
                SheetState.Loading -> Column(modifier = Modifier.fillMaxWidth()) {
                    Header(request, art = null)
                    Centered {
                        CircularProgressIndicator(color = MeaningYellow, strokeWidth = 3.dp, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.height(14.dp))
                        Text(Lang.t("Looking this song up on Genius…"), color = Muted, fontSize = 14.sp)
                    }
                }
                is SheetState.Ready -> when (val result = current.result) {
                    is MeaningResult.Failed -> Column(modifier = Modifier.fillMaxWidth()) {
                        Header(request, art = null)
                        Centered {
                            Text(Lang.t("Couldn't reach Genius"), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Text(Lang.t("Check your connection and try again."), color = Muted, fontSize = 14.sp)
                            Spacer(Modifier.height(18.dp))
                            Pill(Lang.t("Try again"), filled = true) { attempt++ }
                        }
                    }
                    MeaningResult.NotFound -> Column(modifier = Modifier.fillMaxWidth()) {
                        Header(request, art = null)
                        Centered {
                            Text(Lang.t("No meaning for this song yet"), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Text(Lang.t("Genius has no page for it."), color = Muted, fontSize = 14.sp)
                            Spacer(Modifier.height(18.dp))
                            Pill(Lang.t("Search on Genius"), filled = false) {
                                val query = URLEncoder.encode("${request.title} ${request.artist}".trim(), "UTF-8")
                                openLink(context, "https://genius.com/search?q=$query")
                            }
                        }
                    }
                    is MeaningResult.Found -> Found(request, result.meaning, current.lines)
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Found(request: SongMeanings.Request, meaning: SongMeaning, lines: List<String>) {
    val context = LocalContext.current
    val ordered = remember(meaning, lines) { GeniusMatch.order(meaning.notes, lines) }
    val forLine = remember(meaning, request.line) { request.line?.let { GeniusMatch.forLine(meaning.notes, it) }.orEmpty() }
    var showAll by remember(meaning) { mutableStateOf(false) }
    val rest = if (request.line != null) ordered.filter { it !in forLine } else ordered
    val visible = if (showAll) rest else rest.take(12)

    LazyColumn(modifier = Modifier.fillMaxWidth()) {
        item { Header(request, art = meaning.hit.art.takeIf { it.isNotBlank() && !it.contains("default_cover") }) }
        if (request.line != null) {
            item { SectionTitle(Lang.t("This line")) }
            item { Quote(request.line, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
            if (forLine.isEmpty()) {
                item {
                    Text(
                        Lang.t("No one has explained this line yet."),
                        color = Muted, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            } else {
                items(forLine) { note -> NoteCard(note, showFragment = forLine.size > 1 || note.fragment.length > request.line.length + 20) }
            }
        }
        if (meaning.about.isNotBlank()) {
            item { SectionTitle(Lang.t("About this song")) }
            item { About(meaning.about) }
        }
        if (rest.isNotEmpty()) {
            item {
                SectionTitle(
                    if (request.line != null) Lang.t("More lines explained")
                    else Lang.t("Lines explained") + " · " + rest.size,
                )
            }
            items(visible) { note -> NoteCard(note, showFragment = true) }
            if (!showAll && rest.size > visible.size) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Pill(Lang.format("Show all {}", rest.size), filled = false) { showAll = true }
                    }
                }
            }
        }
        if (meaning.about.isBlank() && meaning.notes.isEmpty()) {
            item {
                Text(
                    Lang.t("Genius has a page for this song, but nobody has explained it yet."),
                    color = Muted, fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
            }
        }
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Pill(Lang.t("Read on Genius"), filled = false) { openLink(context, meaning.url) }
                Spacer(Modifier.height(10.dp))
                Text(Lang.t("Written by Genius contributors"), color = Faint, fontSize = 12.sp)
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Header(request: SongMeanings.Request, art: String?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
    ) {
        Box(
            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF333333)),
            contentAlignment = Alignment.Center,
        ) {
            // The bulb stays underneath, so it shows while the picture loads or when it cannot load.
            Icon(MeaningIcon, contentDescription = null, tint = MeaningYellow, modifier = Modifier.size(28.dp))
            if (art != null) {
                GlideImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.size(52.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(Lang.t("Meaning"), color = MeaningYellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(Lang.name(request.title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Lang.name(request.artist), color = Muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun About(text: String) {
    var open by remember(text) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(CardBackground)
            .clickable { open = !open }
            .animateContentSize()
            .padding(16.dp),
    ) {
        Text(
            text, color = Color(0xFFE6E6E6), fontSize = 15.sp, lineHeight = 22.sp,
            maxLines = if (open) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
        )
        if (text.length > 280) {
            Spacer(Modifier.height(8.dp))
            Text(if (open) Lang.t("Show less") else Lang.t("Read more"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Quote(text: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth()) {
        Box(modifier = Modifier.width(3.dp).height(22.dp).clip(RoundedCornerShape(2.dp)).background(MeaningYellow))
        Spacer(Modifier.width(10.dp))
        Text(text, color = Color.White, fontSize = 15.sp, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp)
    }
}

@Composable
private fun NoteCard(note: GeniusNote, showFragment: Boolean) {
    var open by remember(note) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(CardBackground)
            .clickable { open = !open }
            .animateContentSize()
            .padding(16.dp),
    ) {
        if (showFragment) {
            Quote(note.fragment.lines().filter { it.isNotBlank() }.take(4).joinToString("\n"))
            Spacer(Modifier.height(10.dp))
        }
        Text(
            note.body, color = Color(0xFFD9D9D9), fontSize = 14.sp, lineHeight = 21.sp,
            maxLines = if (open) Int.MAX_VALUE else 7, overflow = TextOverflow.Ellipsis,
        )
        val badge = when {
            note.verified -> Lang.t("Verified by the artist")
            !note.accepted -> Lang.t("Not yet reviewed by Genius editors")
            else -> null
        }
        if (badge != null) {
            Spacer(Modifier.height(8.dp))
            Text(badge, color = if (note.verified) MeaningYellow else Faint, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 70.dp, start = 32.dp, end = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) { content() }
}

@Composable
private fun Pill(label: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (filled) Color.White else Color.Transparent)
            .then(if (filled) Modifier else Modifier.background(Color(0x22FFFFFF)))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 11.dp),
    ) {
        Text(label, color = if (filled) Color.Black else Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

private fun openLink(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
