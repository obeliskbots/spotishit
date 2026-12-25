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
package com.music.spotui.radio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.RadioStation
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.pagePadding

private val Accent = Color(0xFFE5484D)
private val Field: Color get() = ZiroTextPrimary.copy(alpha = 0.12f)

/**
 * The Radio page: live stations from radio extensions, with search, genres and the stations
 * played on this device.
 */
@Composable
fun RadioScreen(navController: NavController) {
    val vm: RadioViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.start(context) }

    val page by vm.page.collectAsState()
    val results by vm.results.collectAsState()
    val recent by vm.recent.collectAsState()
    val sources by vm.sources.collectAsState()
    val source by vm.source.collectAsState()
    val query = vm.query
    // The search text, a chosen extension and search or genre results are held in memory only,
    // so the hidden main screen is kept while any of them is showing.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(
        query.isNotEmpty() || results != null || (source != null && source != sources.firstOrNull()),
        "radio search",
    )
    val currentId = vm.currentSongId.value
    val playing = vm.playing.value
    val pluginId = source?.pluginId.orEmpty()

    fun play(station: RadioStation, row: List<RadioStation>, from: String = pluginId) {
        vm.play(context, from, station, row)
    }

    fun isCurrent(from: String, station: RadioStation): Boolean =
        RadioDirectory.queryOf(from, station.id).hashCode() and 0x7fffffff == currentId

    BackHandler(enabled = results != null, onBack = vm::closeResults)

    Surface(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = pagePadding(bottom = bottomChromeInset()),
            modifier = Modifier.fillMaxSize().themedBackground(AppBackground).statusBarsPadding(),
        ) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.acrossPage().fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = Lang.t("Back"),
                        tint = ZiroTextPrimary,
                        modifier = Modifier.size(26.dp).clip(CircleShape).clickable { navController.navigateUp() },
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(Lang.t("Live radio"), color = ZiroTextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (sources.size > 1) {
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        items(sources) { item ->
                            Chip(item.name, selected = item.pluginId == pluginId) { vm.choose(item) }
                        }
                    }
                }
            }
            if (page !is RadioViewModel.Page.NoSource) {
                item {
                    SearchField(query, vm::search)
                }
            }
            val shown = results
            if (shown != null) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(16.dp, 12.dp, 8.dp, 4.dp),
                    ) {
                        Text(
                            Lang.name(shown.title),
                            color = ZiroTextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = Lang.t("Close"),
                            tint = PageGrey,
                            modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = vm::closeResults).padding(8.dp),
                        )
                    }
                }
                when {
                    shown.loading && shown.stations.isEmpty() -> item { Spinner() }
                    shown.failed -> item { Message(Lang.t("Couldn't search stations"), Lang.t("Try again"), vm::retryResults) }
                    shown.stations.isEmpty() -> item { Message(Lang.t("No stations found"), null, null) }
                    // Station lists come from extensions and may repeat an entry; lazy lists refuse
                    // a repeated key, so each list shows one row per key.
                    else -> items(shown.stations.distinctBy { it.id }, key = { "r:" + it.id }) { station ->
                        StationRow(station, isCurrent(pluginId, station), playing) { play(station, shown.stations) }
                    }
                }
                return@LazyColumn
            }
            when (val current = page) {
                RadioViewModel.Page.Loading -> item { Spinner() }
                RadioViewModel.Page.NoSource -> item {
                    Empty(onOpen = { navController.navigate(Routes.Extensions.route) })
                }
                is RadioViewModel.Page.Failed -> item { Message(Lang.t(current.message), Lang.t("Try again")) { vm.reload() } }
                is RadioViewModel.Page.Home -> {
                    if (recent.isNotEmpty()) {
                        item {
                            SectionTitle(Lang.t("Recently played"), action = Lang.t("Clear")) { vm.clearRecent(context) }
                            LazyRow(
                                modifier = Modifier.acrossPage(),
                                contentPadding = pagePadding(side = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(recent.distinctBy { it.pluginId + "/" + it.station.id }, key = { "p:" + it.pluginId + "/" + it.station.id }) { item ->
                                    StationTile(item.station, isCurrent(item.pluginId, item.station), playing) {
                                        play(item.station, recent.filter { it.pluginId == item.pluginId }.map { it.station }, item.pluginId)
                                    }
                                }
                            }
                        }
                    }
                    if (current.sections.isEmpty()) {
                        item { Message(Lang.t("No stations found"), Lang.t("Try again")) { vm.reload() } }
                    }
                    current.sections.forEachIndexed { index, section ->
                        item(key = "s:$index:" + section.id + section.title) {
                            SectionTitle(section.title)
                            if (section.kind == PluginContract.Radio.SECTION_TAGS) {
                                Tags(section.tags) { vm.openTag(it) }
                            } else {
                                LazyRow(
                                    modifier = Modifier.acrossPage(),
                                    contentPadding = pagePadding(side = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(section.stations.distinctBy { it.id }, key = { it.id }) { station ->
                                        StationTile(station, isCurrent(pluginId, station), playing) { play(station, section.stations) }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            Lang.format("Stations stream from their own servers. Listings come from {}.", source?.name.orEmpty()),
                            color = PageGrey,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(16.dp, 24.dp, 16.dp, 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 4.dp, 16.dp, 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Field)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = PageGrey, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(Lang.t("Search stations"), color = PageGrey, fontSize = 15.sp)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 15.sp),
                cursorBrush = SolidColor(Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                Icons.Filled.Close,
                contentDescription = Lang.t("Clear search"),
                tint = PageGrey,
                modifier = Modifier.size(20.dp).clip(CircleShape).clickable { onChange("") },
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(16.dp, 20.dp, 16.dp, 10.dp),
    ) {
        Text(title, color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(action, color = PageGrey, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onAction).padding(8.dp, 4.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tags(tags: List<String>, onTag: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = 16.dp),
    ) {
        tags.forEach { tag -> Chip(tag.replaceFirstChar { it.uppercaseChar() }, selected = false) { onTag(tag) } }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (selected) AppBackground else ZiroTextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) ZiroTextPrimary else Field)
            .choice(selected)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** A square station tile for the horizontal rows. */
@Composable
private fun StationTile(station: RadioStation, current: Boolean, playing: Boolean, onClick: () -> Unit) {
    Column(modifier = Modifier.width(128.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)) {
        Artwork(station, current && playing, Modifier.size(128.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            Lang.name(station.name),
            color = if (current) Accent else ZiroTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(RadioDirectory.subtitle(station), color = PageGrey, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A full-width station row for search results and genres. */
@Composable
private fun StationRow(station: RadioStation, current: Boolean, playing: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Artwork(station, current && playing, Modifier.size(56.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                Lang.name(station.name),
                color = if (current) Accent else ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(RadioDirectory.subtitle(station), color = PageGrey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val quality = RadioDirectory.qualityLabel(station).removePrefix("Live").removePrefix(" · ")
        if (quality.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(quality, color = PageGrey, fontSize = 11.sp)
        }
    }
}

/**
 * The station's logo over a coloured square with its first letter, which shows when the station
 * has no logo or the logo cannot be loaded. A playing station gets an equalizer badge.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Artwork(station: RadioStation, playing: Boolean, modifier: Modifier) {
    val hue = ((station.name.hashCode() and 0xffff) % 360).toFloat()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(Color.hsv(hue, 0.55f, 0.55f), Color.hsv((hue + 40f) % 360f, 0.6f, 0.3f)))),
    ) {
        Text(
            station.name.trim().take(1).uppercase(),
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        if (station.artworkUrl.isNotBlank()) {
            GlideImage(
                model = station.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (playing) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Accent),
            ) {
                Icon(painterResource(R.drawable.ic_playing), contentDescription = Lang.t("Playing"), tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun Spinner() {
    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Accent, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
    }
}

@Composable
private fun Message(text: String, action: String?, onAction: (() -> Unit)? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(32.dp),
    ) {
        Text(text, color = PageGrey, fontSize = 15.sp, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(14.dp))
            Text(
                action,
                color = ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(20.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            )
        }
    }
}

@Composable
private fun Empty(onOpen: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(32.dp, 48.dp, 32.dp, 32.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(72.dp).clip(CircleShape).background(Accent.copy(alpha = 0.18f)),
        ) {
            Icon(painterResource(R.drawable.radio_live), contentDescription = null, tint = Accent, modifier = Modifier.size(36.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(Lang.t("Live radio comes from extensions"), color = ZiroTextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            Lang.t("Install a radio extension in Settings, Extensions to browse stations here."),
            color = PageGrey,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Text(
            Lang.t("Open Extensions"),
            color = AppBackground,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(ZiroTextPrimary).clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}
