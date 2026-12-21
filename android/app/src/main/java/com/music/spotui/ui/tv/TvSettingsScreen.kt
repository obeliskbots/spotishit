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

package com.music.spotui.ui.tv

import com.music.spotui.data.preferences.setWifiQuality
import com.music.spotui.data.preferences.getWifiQuality
import com.music.spotui.data.preferences.StreamQuality
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.connect.ConnectManager
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ThemeStore
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.tvsync.TvSyncApplier
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TvSettingsCategory(val label: String) {
    PHONE_SYNC("Phone Sync"),
    EXTENSIONS("Extensions & Order"),
    APPEARANCE("Theme & Display"),
    PLAYBACK("Playback & Quality"),
    ACCOUNT("Account"),
}

/**
 * Two-column D-pad settings screen for Spotishit TV:
 * - Manage Phone Sync, trigger manual sync, toggle Phone Download Streaming, or pair a new phone.
 * - Inspect synced extensions & exact playback order mirrored from Spotishit Mobile.
 * - Preview synced theme swatches, toggle Pure Black AMOLED or Dark Mode default.
 * - Adjust audio quality, Spotify Connect, or sign out.
 */
@Composable
internal fun TvSettingsScreen(
    account: AccountModel,
    onBack: () -> Unit,
    onOpenPairing: () -> Unit,
    onLoggedOut: () -> Unit,
    accountScope: com.music.spotui.data.api.Api.HomeCache.Scope? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedCategory by remember { mutableStateOf(TvSettingsCategory.PHONE_SYNC) }
    val pairedPhone by TvSyncStore.pairedPhoneFlow.collectAsState()
    val phoneOnline by TvSyncStore.phoneOnline.collectAsState()
    val phoneDownloads by PhoneDownloadCatalog.entries.collectAsState()
    val syncProgress by TvSyncStore.syncProgress.collectAsState()

    var streamFromPhone by remember { mutableStateOf(TvSyncStore.isTvStreamFromPhoneEnabled(context)) }
    var darkModeDefault by remember { mutableStateOf(TvSyncStore.isTvDarkModeDefault(context)) }
    var countPlays by remember { mutableStateOf(com.music.spotui.playcount.PlayCountSettings.enabled(context)) }
    var amoled by remember { mutableStateOf(ThemeStore.amoled(context)) }
    var connectOn by remember { mutableStateOf(ConnectManager.isConnectEnabled(context)) }
    var wifiQuality by remember { mutableStateOf(getWifiQuality(context)) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var checkingPhone by remember { mutableStateOf(false) }
    var cacheLimit by remember { mutableStateOf(com.music.spotui.cache.CacheSettings.limitBytes(context)) }
    // RIGHT from any category enters the content pane, whatever row the category sits on.
    val contentFocus = remember { FocusRequester() }
    val firstCategoryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstCategoryFocus.requestFocus() } }
    var refreshTick by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZiroBackground)
            .padding(horizontal = 42.dp, vertical = 28.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                TvBrandMark()
                Spacer(Modifier.height(4.dp))
                Text(
                    text = pairedPhone?.let { "Synced with ${it.phoneName}" } ?: "Not paired with a phone yet",
                    color = ZiroTextSecondary,
                    fontSize = 14.sp,
                )
            }
            TvFocusPill(label = "Back", onClick = onBack)
        }

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            // Left categories rail
            Column(
                modifier = Modifier.width(260.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvSettingsCategory.entries.forEach { cat ->
                    val selected = cat == selectedCategory
                    TvFocusableSurface(
                        onClick = { selectedCategory = cat },
                        onFocused = { selectedCategory = cat },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = if (selected) AppPalette.copy(alpha = 0.22f) else ZiroSurface.copy(alpha = 0.7f),
                        focusedContainerColor = AppPalette,
                        focusedBorderColor = Color.White,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusProperties { right = contentFocus }
                            .then(if (cat.ordinal == 0) Modifier.focusRequester(firstCategoryFocus) else Modifier),
                    ) { focused ->
                        Text(
                            text = cat.label,
                            color = when {
                                focused -> ZiroBackground
                                selected -> AppPalette
                                else -> ZiroTextPrimary
                            },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        )
                    }
                }
            }

            // Right details pane
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(20.dp))
                    .background(ZiroSurface.copy(alpha = 0.85f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(20.dp))
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                statusBanner?.let { banner ->
                    Text(banner, color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }

                when (selectedCategory) {
                    TvSettingsCategory.PHONE_SYNC -> {
                        Text("Spotishit Mobile Sync", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        val phone = pairedPhone
                        if (phone != null) {
                            val syncedAt = if (phone.lastSyncMs > 0L) {
                                SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(phone.lastSyncMs))
                            } else {
                                "Never"
                            }
                            TvPhoneStatusCard(
                                phoneName = phone.phoneName,
                                online = phoneOnline,
                                checking = checkingPhone,
                                detail = "${phone.phoneHost} • Last synced: $syncedAt • ${phoneDownloads.size} track(s) ready on the phone",
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (!phoneOnline) {
                                    TvFocusPill(
                                        modifier = Modifier.focusRequester(contentFocus),
                                        label = if (checkingPhone) "Connecting…" else "Retry connection",
                                        selected = true,
                                        onClick = {
                                            if (checkingPhone) return@TvFocusPill
                                            checkingPhone = true
                                            scope.launch {
                                                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                    PhoneDownloadCatalog.refreshFromPhone(context, force = true)
                                                }
                                                checkingPhone = false
                                                statusBanner = if (ok) "Connected to ${phone.phoneName}." else
                                                    "${phone.phoneName} did not answer. Open Spotishit on the phone and check that both are on the same Wi-Fi."
                                            }
                                        },
                                    )
                                }
                                TvFocusPill(
                                    modifier = if (phoneOnline) Modifier.focusRequester(contentFocus) else Modifier,
                                    label = if (syncProgress.active) "Syncing…" else "Sync now",
                                    selected = phoneOnline,
                                    onClick = {
                                        if (syncProgress.active) return@TvFocusPill
                                        scope.launch {
                                            val res = TvSyncApplier.pullFromPairedPhone(context)
                                            statusBanner = res.fold(
                                                onSuccess = { it },
                                                onFailure = { it.message ?: "Sync failed" },
                                            )
                                            refreshTick++
                                        }
                                    },
                                )
                                TvFocusPill(
                                    label = "Pair another phone",
                                    onClick = onOpenPairing,
                                )
                                TvFocusPill(
                                    label = "Unpair",
                                    onClick = {
                                        TvSyncStore.savePairedPhone(context, null)
                                        PhoneDownloadCatalog.clear(context)
                                        statusBanner = "Phone unpaired."
                                    },
                                )
                            }
                            if (syncProgress.active) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(color = AppPalette, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text(syncProgress.stage, color = ZiroTextSecondary, fontSize = 14.sp)
                                }
                            }
                        } else {
                            Text(
                                "Link Spotishit Mobile to automatically sync your Spotify session, extensions, playback order, theme colors, and stream downloaded songs straight from your phone.",
                                color = ZiroTextSecondary,
                                fontSize = 15.sp,
                            )
                            TvFocusPill(
                                modifier = Modifier.focusRequester(contentFocus),
                                label = "Show QR Code & Pair Phone",
                                selected = true,
                                onClick = onOpenPairing,
                            )
                        }

                        TvSettingsToggleRow(
                            title = "Play through your phone",
                            subtitle = "Tracks your phone has saved or cached start from it at once, and other tracks are found by your phone's sources and streamed over Wi-Fi. The TV uses its own extensions only when the phone cannot be reached.",
                            checked = streamFromPhone,
                            onToggle = {
                                streamFromPhone = !streamFromPhone
                                TvSyncStore.setTvStreamFromPhoneEnabled(context, streamFromPhone)
                            },
                        )
                    }

                    TvSettingsCategory.EXTENSIONS -> {
                        Text("Synced Extensions & Playback Order", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        TvFocusPill(
                            label = if (syncProgress.active) "Syncing…" else "Sync again from phone",
                            compact = true,
                            modifier = Modifier.focusRequester(contentFocus),
                            onClick = {
                                if (syncProgress.active || pairedPhone == null) return@TvFocusPill
                                scope.launch {
                                    statusBanner = TvSyncApplier.pullFromPairedPhone(context).fold(
                                        onSuccess = { it },
                                        onFailure = { it.message ?: "Sync failed" },
                                    )
                                    refreshTick++
                                }
                            },
                        )
                        val rows = remember(refreshTick) { PluginRoutes.sourceRows(context) }
                        val bundles = remember(refreshTick) { SpotishitPlugins.host?.bundleRepository?.listInstalled().orEmpty() }
                        val orpheon = remember(refreshTick) { OrpheonRuntime.installedPackages() }

                        Text(
                            "Playback order (tried from top to bottom after phone downloads):",
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                        )
                        rows.forEachIndexed { idx, row ->
                            TvInfoCard(
                                title = "${idx + 1}. ${row.displayName}",
                                subtitle = if (row.builtIn) "Built-in playback provider" else "Synced extension (${row.providerId})",
                            )
                        }
                        Text(
                            "Installed extensions on TV: ${bundles.size} bundle(s), ${orpheon.size} Orpheon JS extension(s). Re-sync from your phone anytime after adding or reordering extensions.",
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                        )
                    }

                    TvSettingsCategory.APPEARANCE -> {
                        Text("Theme & Display", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        val themeName = remember(refreshTick) { ThemeStore.currentName(context) }
                        val paletteColors = remember(refreshTick) {
                            runCatching { ThemeStore.palette(ThemeStore.current(context)) }.getOrDefault(ThemeStore.DEFAULT)
                        }
                        TvInfoCard(
                            title = "Active Theme: $themeName",
                            subtitle = "Synced from your Spotishit Mobile theme & Look preferences.",
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(0, 1, 2, 4, 6, 8).forEach { roleIdx ->
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(paletteColors[roleIdx]))
                                        .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                                )
                            }
                        }
                        TvSettingsToggleRow(
                            modifier = Modifier.focusRequester(contentFocus),
                            title = "Pure Black (OLED / AMOLED)",
                            subtitle = "Use true black canvas backgrounds across TV screens.",
                            checked = amoled,
                            onToggle = {
                                amoled = !amoled
                                ThemeStore.amoled(context, amoled)
                                TvSyncStore.bumpThemeRevision()
                                refreshTick++
                            },
                        )
                        TvSettingsToggleRow(
                            title = "Now Playing Dark Mode by default",
                            subtitle = "Dim full-screen Now Playing artwork automatically.",
                            checked = darkModeDefault,
                            onToggle = {
                                darkModeDefault = !darkModeDefault
                                TvSyncStore.setTvDarkModeDefault(context, darkModeDefault)
                            },
                        )
                    }

                    TvSettingsCategory.PLAYBACK -> {
                        Text("Playback & Audio Quality", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("Wi-Fi streaming quality", color = ZiroTextSecondary, fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(
                                StreamQuality.NORMAL to "Data saver",
                                StreamQuality.HIGH to "High",
                                StreamQuality.LOSSLESS to "Lossless",
                            ).forEach { (value, label) ->
                                TvFocusPill(
                                    modifier = if (value == StreamQuality.NORMAL) Modifier.focusRequester(contentFocus) else Modifier,
                                    label = label,
                                    selected = wifiQuality == value || (wifiQuality == StreamQuality.LOW && value == StreamQuality.NORMAL),
                                    onClick = {
                                        wifiQuality = value
                                        setWifiQuality(context, value)
                                        statusBanner = "Streaming quality set to $label."
                                    },
                                )
                            }
                        }
                        Text("Storage on this TV", color = ZiroTextSecondary, fontSize = 14.sp)
                        Text(
                            "Artwork and pages are kept so screens open at once; tracks streamed from your phone are kept as space allows.",
                            color = ZiroTextSecondary.copy(alpha = 0.8f),
                            fontSize = 12.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(
                                500L * com.music.spotui.cache.CacheSettings.MB to "500 MB",
                                1L * com.music.spotui.cache.CacheSettings.GB to "1 GB",
                                2L * com.music.spotui.cache.CacheSettings.GB to "2 GB",
                                4L * com.music.spotui.cache.CacheSettings.GB to "4 GB",
                                8L * com.music.spotui.cache.CacheSettings.GB to "8 GB",
                            ).forEach { (bytes, label) ->
                                TvFocusPill(
                                    label = label,
                                    selected = cacheLimit == bytes,
                                    onClick = {
                                        cacheLimit = bytes
                                        com.music.spotui.cache.CacheSettings.setLimitBytes(context, bytes)
                                        statusBanner = "This TV keeps up to $label."
                                    },
                                )
                            }
                        }
                        TvSettingsToggleRow(
                            title = "Spotify Connect",
                            subtitle = "Show this TV in Spotify Connect so you can control playback from your phone.",
                            checked = connectOn,
                            onToggle = {
                                connectOn = !connectOn
                                ConnectManager.setConnectEnabled(context, connectOn)
                            },
                        )
                        TvSettingsToggleRow(
                            title = "Count plays on Spotify",
                            subtitle = "Songs this TV plays are also played silently by Spotify's Web Player, so they show in your Spotify history and stats.",
                            checked = countPlays,
                            onToggle = {
                                countPlays = !countPlays
                                com.music.spotui.playcount.PlayCountSettings.setEnabled(context, countPlays)
                            },
                        )
                    }

                    TvSettingsCategory.ACCOUNT -> {
                        Text("Account", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        TvInfoCard(
                            title = account.name.ifBlank { "Signed in" },
                            subtitle = account.email.ifBlank { "Connected via Spotishit session" },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvFocusPill(
                                modifier = Modifier.focusRequester(contentFocus),
                                label = "Re-pair with Phone",
                                onClick = onOpenPairing,
                            )
                            TvFocusableSurface(
                                onClick = {
                                    // Clears the stored session and the sign-in pages' cookies, so
                                    // signing in again asks for the account. Clearing the session
                                    // also retires the account data held in memory; the login's
                                    // offline catalog and queued like changes are removed as well
                                    // (see tvSignOut). The Log out is for the account this card
                                    // shows: when another session was installed since (a paired
                                    // phone's update), nothing is cleared or unpaired (H37).
                                    val expected = accountScope ?: com.music.spotui.data.api.Api.HomeCache.scope(context)
                                    if (tvSignOut(context, expected) == null) {
                                        statusBanner = "The account changed, or Log out could not be finished. Check the account and try again."
                                    } else {
                                        TvSyncStore.savePairedPhone(context, null)
                                        PhoneDownloadCatalog.clear(context)
                                        onLoggedOut()
                                    }
                                },
                                shape = CircleShape,
                                containerColor = ZiroRed.copy(alpha = 0.24f),
                                focusedContainerColor = ZiroRed,
                                focusedBorderColor = Color.White,
                            ) { focused ->
                                Text(
                                    text = "Log out",
                                    color = if (focused) Color.White else ZiroRed,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Connection state of the paired phone: a coloured dot, a plain status line and details. */
@Composable
private fun TvPhoneStatusCard(phoneName: String, online: Boolean, checking: Boolean, detail: String) {
    val color = when {
        checking -> Color(0xFFF5C451)
        online -> Color(0xFF1ED760)
        else -> TvColors.phoneOffline
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ZiroSurfaceRaised.copy(alpha = 0.72f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(phoneName, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                when {
                    checking -> "Connecting…"
                    online -> "Connected. Tracks play through your phone."
                    else -> "Not connected. The TV can't reach your phone on Wi-Fi, so it plays with its own extensions."
                },
                color = color,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(detail, color = ZiroTextSecondary, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun TvInfoCard(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ZiroSurfaceRaised.copy(alpha = 0.72f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@Composable
private fun TvSettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onToggle,
        shape = RoundedCornerShape(14.dp),
        containerColor = ZiroSurfaceRaised.copy(alpha = 0.65f),
        focusedContainerColor = ZiroSurfaceRaised,
        focusedBorderColor = Color.White,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(subtitle, color = ZiroTextSecondary, fontSize = 12.sp)
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (checked) AppPalette else Color.White.copy(alpha = 0.16f))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = if (checked) "ON" else "OFF",
                    color = if (checked) ZiroBackground else Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black,
                )
            }
        }
    }
}
