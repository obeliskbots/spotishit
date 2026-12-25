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
package com.music.spotui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.LibraryItem
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.pagePadding
import java.util.Locale

private val Accent = Color(0xFF8B7CFF)
private val Field: Color get() = ZiroTextPrimary.copy(alpha = 0.12f)
private val Card: Color get() = ZiroTextPrimary.copy(alpha = 0.08f)

/**
 * The Your servers page: connects the listener's own music server through a library extension,
 * then browses its folders, searches it and plays from it. Its [entry] may name the folder to open first,
 * and is told which one is shown.
 */
@Composable
fun ServersScreen(navController: NavController, entry: NavBackStackEntry) {
    val vm: ServersViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        vm.refresh(context)
        vm.openAt(entry.arguments?.getString("place").orEmpty())
    }

    val sources by vm.sources.collectAsState()
    val browsing by vm.browsing.collectAsState()
    val path by vm.path.collectAsState()
    LaunchedEffect(browsing, path) { entry.savedStateHandle["place"] = vm.place() }
    val listing by vm.listing.collectAsState()
    val searchResults by vm.searchResults.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    // The folder path is held in memory only, so the hidden main screen is kept while a server is open.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(browsing != null, "server browsing")
    BackHandler(enabled = browsing != null) {
        if (searchResults != null) query = ""
        vm.back()
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().themedBackground(AppBackground),
        ) {
            val pluginId = browsing
            if (pluginId == null) {
                StartPage(vm, sources, onBack = { navController.navigateUp() }, onExtensions = { navController.navigate(Routes.Extensions.route) })
            } else {
                Browser(
                    vm = vm,
                    title = path.lastOrNull()?.title.orEmpty(),
                    pathTitles = path.map { it.title },
                    folder = path.lastOrNull(),
                    pluginId = pluginId,
                    listing = searchResults ?: listing,
                    searching = searchResults != null,
                    query = query,
                    onQuery = {
                        query = it
                        vm.search(it)
                    },
                    onBack = {
                        if (searchResults != null) query = ""
                        vm.back()
                    },
                )
            }
        }
    }
}

@Composable
private fun StartPage(
    vm: ServersViewModel,
    sources: List<ServerLibrary.Source>,
    onBack: () -> Unit,
    onExtensions: () -> Unit,
) {
    val context = LocalContext.current
    val installing by vm.installing.collectAsState()
    LazyColumn(
        contentPadding = pagePadding(bottom = bottomChromeInset()),
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
    ) {
        item { Header(Lang.t("Your servers"), onBack) }
        item { Hero() }
        if (sources.isEmpty()) {
            item {
                InfoCard(
                    title = Lang.t("Add the Home Server extension"),
                    text = Lang.t(
                        "It reads music from a WebDAV server, such as Nextcloud, ownCloud, a NAS or rclone serve webdav. " +
                            "It comes with Spotishit and runs in its own sandbox.",
                    ),
                ) {
                    if (vm.homeServerInstalled()) {
                        PillButton(Lang.t("Turn it on in Extensions"), filled = true, onClick = onExtensions)
                    } else {
                        PillButton(
                            if (installing) Lang.t("Adding…") else Lang.t("Add Home Server"),
                            filled = true,
                            busy = installing,
                        ) { vm.installHomeServer(context) }
                    }
                }
            }
        }
        sources.forEach { source ->
            item(key = "source:" + source.pluginId) {
                if (source.hosts.isEmpty()) {
                    ConnectCard(vm, source)
                } else {
                    ServerCard(
                        source = source,
                        onOpen = { vm.open(source.pluginId, source.hosts.first()) },
                        onRemove = { vm.disconnect(context, source.pluginId) },
                    )
                }
            }
        }
        item {
            Text(
                Lang.t(
                    "Spotishit connects only to HTTPS addresses you add here, and only the extension you added it to " +
                        "can reach them. Songs you play are kept in the playback cache like other songs.",
                ),
                color = PageGrey,
                fontSize = 12.sp,
                modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 8.dp),
            )
        }
    }
}

@Composable
private fun Header(title: String, onBack: () -> Unit, subtitle: String = "") {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.acrossPage().fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = Lang.t("Back"),
            tint = ZiroTextPrimary,
            modifier = Modifier.size(26.dp).clip(CircleShape).clickable(onClick = onBack),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = ZiroTextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, color = PageGrey, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The page's opening card: the server glyph on a glow and one sentence on what the page does. */
@Composable
private fun Hero() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 4.dp, 16.dp, 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(Accent.copy(alpha = 0.32f), Color(0x22000000))))
            .padding(18.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(54.dp).clip(RoundedCornerShape(16.dp)).background(Accent),
        ) {
            Icon(painterResource(R.drawable.ic_server), contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(Lang.t("Your own music, anywhere"), color = ZiroTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                Lang.t("Play the files on your home server with Spotishit's player, lyrics, effects and car support."),
                color = ZiroTextPrimary.copy(alpha = 0.86f),
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun InfoCard(title: String, text: String, actions: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Card)
            .padding(16.dp),
    ) {
        Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(text, color = PageGrey, fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        actions()
    }
}

/** The form that connects [source] to a server: address, user name and password. */
@Composable
private fun ConnectCard(vm: ServersViewModel, source: ServerLibrary.Source) {
    val context = LocalContext.current
    val connecting by vm.connecting.collectAsState()
    val error by vm.connectError.collectAsState()
    var address by rememberSaveable { mutableStateOf("https://") }
    var user by rememberSaveable { mutableStateOf("") }
    // The password is not saved with the screen's state.
    var password by remember { mutableStateOf("") }
    InfoCard(
        title = Lang.t("Connect a server"),
        text = Lang.format("{} reads your music over WebDAV. For Nextcloud, use the address shown under Files, Settings, WebDAV.", source.name),
    ) {
        FormField(Lang.t("Server address"), address, KeyboardType.Uri) {
            address = it
            vm.clearConnectError()
        }
        FormField(Lang.t("User name (optional)"), user, KeyboardType.Text) {
            user = it
            vm.clearConnectError()
        }
        FormField(Lang.t("Password (optional)"), password, KeyboardType.Password, secret = true) {
            password = it
            vm.clearConnectError()
        }
        AnimatedVisibility(
            visible = error != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Text(
                error.orEmpty(),
                color = Color(0xFFFF8A80),
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        PillButton(
            if (connecting) Lang.t("Connecting…") else Lang.t("Connect"),
            filled = true,
            busy = connecting,
        ) { vm.connect(context, source.pluginId, address, user, password) }
    }
}

@Composable
private fun FormField(
    label: String,
    value: String,
    keyboard: KeyboardType,
    secret: Boolean = false,
    onChange: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Text(label, color = PageGrey, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 15.sp),
            cursorBrush = SolidColor(Accent),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            // Keyboards put a space after the dots of an address when they correct words.
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard, imeAction = ImeAction.Next),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

/** A connected server: its host, the extension that serves it, and Open and Remove. */
@Composable
private fun ServerCard(source: ServerLibrary.Source, onOpen: () -> Unit, onRemove: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Card)
            .clickable(onClick = onOpen)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(Accent.copy(alpha = 0.25f)),
            ) {
                Icon(painterResource(R.drawable.ic_server), contentDescription = null, tint = Accent, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(source.hosts.first(), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Lang.name(source.name), color = PageGrey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF1ED760)))
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(Lang.t("Browse"), filled = true, onClick = onOpen)
            if (confirming) {
                PillButton(Lang.t("Remove this server"), filled = false, danger = true, onClick = onRemove)
                PillButton(Lang.t("Keep"), filled = false) { confirming = false }
            } else {
                PillButton(Lang.t("Remove"), filled = false) { confirming = true }
            }
        }
    }
}

@Composable
private fun PillButton(
    text: String,
    filled: Boolean,
    busy: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val color = if (danger) Color(0xFFFF6B6B) else ZiroTextPrimary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .then(if (filled) Modifier.background(Accent) else Modifier.border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(20.dp)))
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A server's folder or search results, with an album header when the folder holds songs. */
@Composable
private fun Browser(
    vm: ServersViewModel,
    title: String,
    pathTitles: List<String>,
    folder: ServersViewModel.Folder?,
    pluginId: String,
    listing: ServersViewModel.Listing,
    searching: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val currentId = vm.currentSongId.value
    val playing = vm.playing.value
    LazyColumn(
        contentPadding = pagePadding(bottom = bottomChromeInset()),
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
    ) {
        item {
            Header(
                title = if (searching) Lang.t("Search") else title,
                onBack = onBack,
                subtitle = if (searching || pathTitles.size < 2) "" else pathTitles.dropLast(1).joinToString(" › "),
            )
        }
        item { SearchField(query, onQuery) }
        when (listing) {
            ServersViewModel.Listing.Loading -> item { Spinner() }
            is ServersViewModel.Listing.Failed -> item {
                Message(listing.message, Lang.t("Try again")) { if (searching) vm.search(query) else vm.load() }
            }
            is ServersViewModel.Listing.Items -> {
                val items = listing.items
                val tracks = items.filter { it.isTrack }
                if (items.isEmpty()) {
                    item {
                        Message(
                            if (searching) {
                                Lang.t("Nothing found yet. Each search reads more of a large server, so try again in a moment.")
                            } else {
                                Lang.t("This folder has no music")
                            },
                            null,
                        )
                    }
                }
                if (!searching && tracks.isNotEmpty() && folder != null && folder.id.isNotEmpty()) {
                    item {
                        AlbumHeader(
                            pluginId = pluginId,
                            title = folder.title,
                            artworkId = folder.artworkId.ifBlank { tracks.first().artworkId },
                            artist = tracks.map { it.artist }.filter { it.isNotBlank() }.distinct().singleOrNull().orEmpty(),
                            count = tracks.size,
                            onPlay = { vm.play(context, tracks, tracks.first()) },
                            onShuffle = { vm.play(context, tracks, tracks.first(), shuffle = true) },
                        )
                    }
                }
                // Extensions can list an item twice (a playlist that holds a song twice, for
                // example); lazy lists refuse a repeated key, so one row is shown per item.
                items(items.distinctBy { it.id }, key = { it.id }) { item ->
                    if (item.isTrack) {
                        val current = (ServerLibrary.queryOf(pluginId, item.id).hashCode() and 0x7fffffff) == currentId
                        TrackRow(item, current, current && playing) { vm.play(context, tracks, item) }
                    } else {
                        FolderRow(pluginId, item) { vm.openFolder(item) }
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
            if (value.isEmpty()) Text(Lang.t("Search this server"), color = PageGrey, fontSize = 15.sp)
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

/** The cover, name, artist and song count of a folder of songs, with Play and Shuffle. */
@Composable
private fun AlbumHeader(
    pluginId: String,
    title: String,
    artworkId: String,
    artist: String,
    count: Int,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(16.dp, 8.dp, 16.dp, 12.dp),
    ) {
        Cover(pluginId, artworkId, title, Modifier.size(120.dp), corner = 14)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(Lang.name(title), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val line = listOf(artist, if (count == 1) Lang.t("1 song") else Lang.format("{} songs", count))
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            Text(line, color = PageGrey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(Accent).clickable(onClick = onPlay),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = Lang.t("Play"), tint = ZiroTextPrimary, modifier = Modifier.size(26.dp))
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(40.dp).clip(CircleShape).border(1.dp, ZiroTextPrimary.copy(alpha = 0.33f), CircleShape).clickable(onClick = onShuffle),
                ) {
                    Icon(painterResource(R.drawable.car_shuffle), contentDescription = Lang.t("Shuffle"), tint = ZiroTextPrimary, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun FolderRow(pluginId: String, item: LibraryItem, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (item.kind == PluginContract.Library.KIND_ALBUM || item.artworkId.isNotBlank()) {
            Cover(pluginId, item.artworkId, item.title, Modifier.size(56.dp), corner = 8)
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(Card),
            ) {
                Icon(painterResource(R.drawable.ic_folder), contentDescription = null, tint = Accent, modifier = Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(Lang.name(item.title), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = item.subtitle.ifBlank {
                if (item.kind == PluginContract.Library.KIND_ALBUM) Lang.t("Album") else Lang.t("Folder")
            }
            Text(line, color = PageGrey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TrackRow(item: LibraryItem, current: Boolean, playing: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
            if (playing) {
                Icon(painterResource(R.drawable.ic_playing), contentDescription = Lang.t("Playing"), tint = Accent, modifier = Modifier.size(18.dp))
            } else {
                Text(
                    if (item.trackNumber > 0) item.trackNumber.toString() else "•",
                    color = if (current) Accent else PageGrey,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                Lang.name(item.title),
                color = if (current) Accent else ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val line = listOf(item.artist, item.album.takeIf { it != item.title }.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (line.isNotEmpty()) Text(line, color = PageGrey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val format = formatOf(item)
        if (format.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                format,
                color = if (lossless(item)) Color(0xFFFFD27A) else PageGrey,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, ZiroTextPrimary.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * A folder's cover read through the extension, over a coloured square with the first letter of
 * [title] that shows while the cover loads or when there is none.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Cover(pluginId: String, artworkId: String, title: String, modifier: Modifier, corner: Int) {
    val context = LocalContext.current
    val file by produceState(ServerLibrary.cachedArtwork(context, pluginId, artworkId), pluginId, artworkId) {
        if (value == null && artworkId.isNotBlank()) value = ServerLibrary.artwork(context, pluginId, artworkId)
    }
    val hue = ((title.hashCode() and 0xffff) % 360).toFloat()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(corner.dp))
            .background(Brush.linearGradient(listOf(Color.hsv(hue, 0.5f, 0.5f), Color.hsv((hue + 40f) % 360f, 0.55f, 0.28f)))),
    ) {
        Text(title.trim().take(1).uppercase(Locale.getDefault()), color = Color.White.copy(alpha = 0.9f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        val shown = file
        if (shown != null) {
            GlideImage(model = shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

private fun formatOf(item: LibraryItem): String = when (item.mimeType.lowercase(Locale.ROOT)) {
    "audio/flac", "audio/x-flac" -> "FLAC"
    "audio/mpeg" -> "MP3"
    "audio/mp4", "audio/aac", "audio/x-m4a" -> "AAC"
    "audio/ogg", "audio/opus" -> "OGG"
    "audio/wav", "audio/x-wav" -> "WAV"
    "audio/x-aiff", "audio/aiff" -> "AIFF"
    "audio/alac" -> "ALAC"
    else -> ""
}

private fun lossless(item: LibraryItem): Boolean = formatOf(item) in setOf("FLAC", "WAV", "AIFF", "ALAC")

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
            PillButton(action, filled = false, onClick = onAction)
        }
    }
}
