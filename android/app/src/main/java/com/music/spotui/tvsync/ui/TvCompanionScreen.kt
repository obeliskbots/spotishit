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

package com.music.spotui.tvsync.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsHome
import com.music.spotui.tvsync.DiscoveredTv
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.PhoneCompanionServer
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvCompanionService
import com.music.spotui.tvsync.TvLanDiscovery
import com.music.spotui.tvsync.TvMode
import com.music.spotui.tvsync.TvPairingServer
import com.music.spotui.tvsync.TvPairingUri
import com.music.spotui.tvsync.TvSyncCrypto
import com.music.spotui.tvsync.MobileSyncOptions
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.sway
import com.music.spotui.ui.components.turn
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.tv.TvIcons
import com.music.spotui.ui.window.ThisDevice
import com.music.spotui.ui.window.insidePage
import com.music.spotui.update.shownText
import kotlin.math.PI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sin
import java.time.Instant
import java.time.ZoneId

// Fixed brand colours. They are written as literals so the colour theme does not remap them:
// the red matches the Spotishit TV badge in the profile sidebar and the mirror-ball logo, and the
// other colours match the badges used on the Settings pages.
private val TvRed = Color(0xFFE5484D)
private val TvRedDeep = Color(0xFFB4232B)
private val Violet = Color(0xFF7C5CFF)
private val Blue = Color(0xFF3D8BFF)
private val Pink = Color(0xFFE2457A)
private val Green = Color(0xFF22A861)
private val Amber = Color(0xFFE0A100)

/**
 * Mobile companion screen for Spotishit TV, opened from the profile sidebar. It has three
 * layouts: a pairing guide when no TV is linked, the linked TVs with Play on TV and Sync when one
 * or more are linked, and a now-playing view while a TV is the playback output. Pairing works by
 * QR code or 6-digit code, and the sync switches choose what is sent to the TV (account session,
 * extensions and provider order, theme and preferences, and the phone's downloaded tracks over
 * local Wi-Fi).
 */
@Composable
fun TvCompanionScreen(
    onBack: () -> Unit,
    initialPairUri: String? = null,
    onInitialPairUriConsumed: () -> Unit = {},
) {
    // A pairing link in the restored navigation arguments would run again in a new activity.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "TV pairing")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val pairedTvs by TvSyncStore.pairedTvsFlow.collectAsState()
    val activePairId by TvCast.activePairId.collectAsState()
    var options by remember { mutableStateOf(TvSyncStore.mobileSyncOptions(context)) }
    var codeInput by remember { mutableStateOf("") }
    var manualHost by remember { mutableStateOf("") }
    var showManualHost by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var showLinkAnother by remember { mutableStateOf(false) }
    var showSyncOptions by remember { mutableStateOf(false) }
    var discoveredTvs by remember { mutableStateOf<List<DiscoveredTv>>(emptyList()) }
    var selectedTv by remember { mutableStateOf<DiscoveredTv?>(null) }
    var scanningNetwork by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var downloadCount by remember { mutableIntStateOf(0) }
    var localIp by remember { mutableStateOf<String?>(null) }

    // The page glow follows the Home glow, like the profile sidebar and the Settings welcome card.
    val glow = remember {
        runCatching { HomeGlow.color(context) }.getOrDefault(HomeGlow.DARK)
            .let { if (it == HomeGlow.DARK) TvRed else Color(it) }
    }
    val brand = remember {
        runCatching {
            context.assets.open("settings/spotishit.webp").use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
        }.getOrNull()
    }
    val castingTv = pairedTvs.firstOrNull { it.pairId == activePairId }
    val scroll = rememberScrollState()

    // When a TV becomes or stops being the output, the page changes layout: show it from the top
    // and drop the message left over from pairing or syncing.
    LaunchedEffect(castingTv?.pairId) {
        if (!busy) statusMessage = null
        scroll.animateScrollTo(0)
    }

    fun scanForTvs() {
        scope.launch {
            scanningNetwork = true
            val found = withContext(Dispatchers.IO) { TvLanDiscovery.discoverPairingTvs(context) }
            discoveredTvs = found
            if (selectedTv != null && found.none { it.tvDeviceId == selectedTv?.tvDeviceId }) {
                selectedTv = null
            }
            scanningNetwork = false
        }
    }

    fun pairWithQr(uri: TvPairingUri) {
        if (busy) return
        scope.launch {
            busy = true
            statusMessage = Lang.format("Connecting to {} and syncing your Spotishit setup…", uri.tvName)
            statusIsError = false
            val res = PhoneCompanionServer.pairByQr(context, uri)
            res.fold(
                onSuccess = { tv ->
                    statusMessage = Lang.format("Linked and synced with {}.", tv.tvName)
                    statusIsError = false
                    codeInput = ""
                    showLinkAnother = false
                },
                onFailure = { err ->
                    statusMessage = err.shownText("Pairing failed.")
                    statusIsError = true
                },
            )
            busy = false
        }
    }

    fun linkWithCode() {
        if (busy) return
        scope.launch {
            busy = true
            statusMessage = "Linking and syncing with TV…"
            statusIsError = false
            val hostParts = manualHost.trim().split(':')
            val host = hostParts.getOrNull(0)?.takeIf { it.isNotBlank() }
            val port = hostParts.getOrNull(1)?.toIntOrNull() ?: TvPairingServer.DEFAULT_PORT
            val res = PhoneCompanionServer.pairByCode(
                context = context,
                code = codeInput,
                targetTv = selectedTv,
                manualHost = host,
                manualPort = port,
            )
            res.fold(
                onSuccess = { tv ->
                    statusMessage = Lang.format("Linked and synced with {}.", tv.tvName)
                    statusIsError = false
                    codeInput = ""
                    showLinkAnother = false
                },
                onFailure = { err ->
                    statusMessage = err.shownText("Could not pair with TV.")
                    statusIsError = true
                },
            )
            busy = false
        }
    }

    fun syncNow(tv: PairedTv) {
        scope.launch {
            busy = true
            statusMessage = Lang.format("Sending your latest theme, extensions and order to {}…", TvMode.friendlyName(tv.tvName))
            statusIsError = false
            val res = PhoneCompanionServer.pushSyncToTv(context, tv)
            res.fold(
                onSuccess = {
                    statusMessage = Lang.format("Synced {} with your phone.", TvMode.friendlyName(tv.tvName))
                    statusIsError = false
                },
                onFailure = { err ->
                    statusMessage = err.shownText("Sync failed.")
                    statusIsError = true
                },
            )
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        TvSyncStore.pairedTvs(context)
        withContext(Dispatchers.IO) {
            downloadCount = runCatching { getDownloadedEntries(context).size }.getOrDefault(0)
            localIp = TvLanDiscovery.localIpv4Address()
        }
        scanForTvs()
    }

    LaunchedEffect(initialPairUri) {
        val parsed = TvPairingUri.parse(initialPairUri)
        if (parsed != null) {
            onInitialPairUriConsumed()
            pairWithQr(parsed)
        }
    }

    if (showScanner) {
        QrScannerDialog(
            onScanned = { uri ->
                showScanner = false
                pairWithQr(uri)
            },
            onDismiss = { showScanner = false },
        )
    }

    // The pairing controls, shown open on an unlinked phone and behind "Link another TV" otherwise.
    val linkPanel: @Composable () -> Unit = {
        LinkPanel(
            firstTv = pairedTvs.isEmpty(),
            busy = busy,
            codeInput = codeInput,
            onCode = { raw -> codeInput = TvSyncCrypto.normalizeCode(raw).take(6) },
            manualHost = manualHost,
            onManualHost = { manualHost = it },
            showManualHost = showManualHost,
            onToggleManualHost = { showManualHost = !showManualHost },
            discoveredTvs = discoveredTvs,
            scanning = scanningNetwork,
            selectedTv = selectedTv,
            onSelectTv = { tv -> selectedTv = if (selectedTv?.tvDeviceId == tv.tvDeviceId) null else tv },
            onScan = { showScanner = true },
            onLink = { linkWithCode() },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ZiroBackground),
    ) {
        // The Home glow behind the top of the page; stronger while music plays on a TV.
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (castingTv != null) 520.dp else 420.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            glow.copy(alpha = if (castingTv != null) 0.75f else 0.6f),
                            glow.copy(alpha = 0.2f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = bottomChromeInset()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text(
                    "Spotishit TV",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { scanForTvs() }, enabled = !scanningNetwork) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Scan Wi-Fi for TVs", tint = Color.White)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .insidePage()
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (castingTv != null) {
                    NowOnTv(
                        tv = castingTv,
                        busy = busy,
                        onSync = { syncNow(castingTv) },
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TvHero(brand = brand, linked = pairedTvs.isNotEmpty())
                        WifiChip(localIp)
                    }
                }

                statusMessage?.let { msg -> StatusBanner(msg, statusIsError, busy) }

                if (pairedTvs.isEmpty()) {
                    linkPanel()
                } else {
                    val others = pairedTvs.filter { it.pairId != activePairId }
                    if (others.isNotEmpty()) {
                        SectionTitle(if (castingTv != null) "Other TVs" else "Your TVs")
                        others.forEach { tv ->
                            PairedTvCard(
                                tv = tv,
                                busy = busy,
                                onSyncNow = { syncNow(tv) },
                                onRemove = {
                                    TvSyncStore.removePairedTv(context, tv.pairId)
                                    TvCompanionService.syncServiceState(context)
                                    statusMessage = Lang.format("Unpaired {}.", TvMode.friendlyName(tv.tvName))
                                    statusIsError = false
                                },
                            )
                        }
                    }
                    FoldRow(
                        badge = "tv",
                        color = TvRed,
                        title = "Link another TV",
                        detail = "QR code or 6-digit code",
                        open = showLinkAnother,
                        onClick = { showLinkAnother = !showLinkAnother },
                    )
                    AnimatedVisibility(
                        visible = showLinkAnother,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) { linkPanel() }
                }

                SectionTitle("What comes along")
                SyncOptions(
                    options = options,
                    downloadCount = downloadCount,
                    expanded = pairedTvs.isEmpty() || showSyncOptions,
                    onExpand = { showSyncOptions = !showSyncOptions },
                    collapsible = pairedTvs.isNotEmpty(),
                    onChange = { updated ->
                        val streamChanged = updated.streamDownloadsToTv != options.streamDownloadsToTv
                        options = updated
                        TvSyncStore.saveMobileSyncOptions(context, updated)
                        if (streamChanged) TvCompanionService.syncServiceState(context)
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = ZiroTextPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
}

/** The result of the last pairing or sync request, with a spinner while it runs. */
@Composable
private fun StatusBanner(message: String, error: Boolean, busy: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (error) TvRed.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.08f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
        } else {
            Icon(
                if (error) Icons.Filled.Close else Icons.Filled.Check,
                contentDescription = null,
                tint = if (error) TvRed else Green,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(text = message, color = ZiroTextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
    }
}

/** The Wi-Fi state under the hero: the phone's address when ready, or a hint to join Wi-Fi. */
@Composable
private fun WifiChip(localIp: String?) {
    val ready = localIp != null
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.1f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (ready) Green else Amber),
        )
        Text(
            text = if (ready) "  Wi-Fi ready · $localIp" else "  Join Wi-Fi to link a TV",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * A drawn TV showing the Spotishit mirror ball, with rings that ripple out from it. The ripples
 * are slower and fainter until a TV is linked.
 */
@Composable
private fun TvHero(brand: ImageBitmap?, linked: Boolean) {
    val clock = rememberStepClock()
    Box(Modifier.size(width = 248.dp, height = 172.dp), contentAlignment = Alignment.TopCenter) {
        Box(
            modifier = Modifier
                .size(width = 248.dp, height = 148.dp)
                .redrawnAlone()
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF1C1B22), Color(0xFF0B0B0E))))
                .border(2.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2, size.height / 2)
                val ripple = clock?.turn(if (linked) 2200 else 3200) ?: 0f
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(TvRed.copy(alpha = 0.55f), Color.Transparent),
                        center = center,
                        radius = size.height * 0.62f,
                    ),
                    radius = size.height * 0.62f,
                    center = center,
                )
                for (i in 0 until 3) {
                    val t = (ripple + i / 3f) % 1f
                    drawCircle(
                        color = TvRed.copy(alpha = (1f - t) * (if (linked) 0.55f else 0.35f)),
                        radius = size.height * (0.3f + 0.5f * t),
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
            if (brand != null) {
                Image(
                    bitmap = brand,
                    contentDescription = "Spotishit logo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(76.dp)
                        .graphicsLayer { rotationZ = -8f + 16f * (clock?.sway(2600) ?: 0.5f) }
                        .clip(CircleShape),
                )
            }
        }
        // The stand.
        Box(
            Modifier
                .padding(top = 148.dp)
                .size(width = 16.dp, height = 14.dp)
                .background(Color.White.copy(alpha = 0.22f)),
        )
        Box(
            Modifier
                .padding(top = 162.dp)
                .size(width = 86.dp, height = 6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color.White.copy(alpha = 0.22f)),
        )
    }
}

/**
 * The page while a linked TV is the playback output: the cover of the current track on a drawn
 * TV, the TV's name, the track, a play and pause button and a button that moves playback back to
 * this phone.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun NowOnTv(tv: PairedTv, busy: Boolean, onSync: () -> Unit) {
    val state = SongPlayer.currentState()
    val title = state?.title?.value.orEmpty()
    val singer = state?.singer?.value.orEmpty()
    val cover = state?.coverUri?.value.orEmpty()
    val playing = state?.playingState?.value ?: false
    val clock = rememberStepClock(playing)
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The TV screen showing the cover, with a live badge and moving bars at the bottom.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(196.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF0B0B0E))
                .border(2.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(22.dp)),
        ) {
            if (cover.isNotBlank()) {
                GlideImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f },
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))),
            )
            Row(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                if (cover.isNotBlank()) {
                    GlideImage(
                        model = cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(96.dp).clip(RoundedCornerShape(12.dp)),
                    )
                    Spacer(Modifier.width(14.dp))
                }
                Canvas(Modifier.weight(1f).height(34.dp).redrawnAlone()) {
                    val phase = 2f * PI.toFloat() * (clock?.turn(1400) ?: 0f)
                    val bars = 14
                    val gap = 4.dp.toPx()
                    val barW = (size.width - gap * (bars - 1)) / bars
                    for (i in 0 until bars) {
                        val wave = sin(phase + i * 0.7f) * 0.5f + 0.5f
                        val bh = size.height * (0.2f + 0.8f * wave * (if (playing) 1f else 0.15f))
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.85f),
                            topLeft = Offset(i * (barW + gap), size.height - bh),
                            size = Size(barW, bh),
                            cornerRadius = CornerRadius(barW / 2),
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(12.dp)
                    .clip(RoundedCornerShape(50))
                    .background(TvRed)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .graphicsLayer { alpha = 0.35f + 0.65f * (clock?.sway(800) ?: 1f) }
                        .clip(CircleShape)
                        .background(Color.White),
                )
                Text("  ON TV", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
            }
        }

        Text(
            "Playing on ${TvMode.friendlyName(tv.tvName)}",
            color = Color.White.copy(alpha = 0.8f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 18.dp),
        )
        Text(
            title.ifBlank { "Nothing playing yet" },
            color = Color.White,
            fontSize = 24.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp, start = 8.dp, end = 8.dp),
        )
        if (singer.isNotBlank()) {
            Text(
                Lang.name(singer),
                color = ZiroTextSecondary,
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.padding(top = 2.dp, start = 8.dp, end = 8.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 18.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Top,
        ) {
            RoundAction(
                label = ThisDevice.name(),
                onClick = { TvCast.returnToPhone(resumeHere = true) },
                enabled = true,
            ) { Icon(TvIcons.Phone, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .clickable { SongPlayer.togglePlayback() },
                ) {
                    if (playing) {
                        Icon(
                            painterResource(R.drawable.ic_playing),
                            contentDescription = "Pause",
                            tint = Color.Black,
                            modifier = Modifier.size(28.dp),
                        )
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.Black, modifier = Modifier.size(34.dp))
                    }
                }
            }
            RoundAction(label = "Sync", onClick = onSync, enabled = !busy) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** A round secondary button with a label under it, used beside the play button. */
@Composable
private fun RoundAction(label: String, onClick: () -> Unit, enabled: Boolean, icon: @Composable () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(88.dp).padding(top = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f))
                .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                .clickable(enabled = enabled, onClick = onClick),
        ) { icon() }
        Text(
            label,
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * The pairing controls: on a first link the three steps, then the QR button, the TVs found on
 * Wi-Fi, the 6-digit code boxes and the optional TV address.
 */
@Composable
private fun LinkPanel(
    firstTv: Boolean,
    busy: Boolean,
    codeInput: String,
    onCode: (String) -> Unit,
    manualHost: String,
    onManualHost: (String) -> Unit,
    showManualHost: Boolean,
    onToggleManualHost: () -> Unit,
    discoveredTvs: List<DiscoveredTv>,
    scanning: Boolean,
    selectedTv: DiscoveredTv?,
    onSelectTv: (DiscoveredTv) -> Unit,
    onScan: () -> Unit,
    onLink: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (firstTv) {
            SectionTitle("Link your TV")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(ZiroSurface)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                PairStep(1, "Open Spotishit on your TV", last = false)
                PairStep(2, "Scan the code it shows", last = false)
                PairStep(3, "Your setup comes along", last = true)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(ZiroSurface)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Button(
                onClick = onScan,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = TvRed, contentColor = Color.White),
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_view_grid),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text("Scan the TV's QR code", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            NearbyTvs(tvs = discoveredTvs, scanning = scanning, selected = selectedTv, onSelect = onSelectTv)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(1.dp).background(ZiroOutline.copy(alpha = 0.6f)))
                Text(
                    "or type the code",
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 10.dp),
                )
                Box(Modifier.weight(1f).height(1.dp).background(ZiroOutline.copy(alpha = 0.6f)))
            }

            // The code reads from left to right in every language, as on the TV.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                CodeBoxes(value = codeInput, onValueChange = onCode)
            }

            if (showManualHost) {
                OutlinedTextField(
                    value = manualHost,
                    onValueChange = onManualHost,
                    label = { Text("TV IP address (optional)") },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = ZiroTextPrimary,
                        unfocusedTextColor = ZiroTextPrimary,
                        focusedBorderColor = TvRed,
                        unfocusedBorderColor = ZiroOutline,
                        focusedLabelColor = TvRed,
                        unfocusedLabelColor = ZiroTextSecondary,
                        cursorColor = TvRed,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onToggleManualHost) {
                    Text(
                        if (showManualHost) "Hide TV address" else "Enter TV address",
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                    )
                }
                val ready = TvSyncCrypto.normalizeCode(codeInput).length == 6
                Button(
                    onClick = onLink,
                    enabled = !busy && ready,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                        disabledContainerColor = ZiroSurfaceRaised,
                        disabledContentColor = ZiroTextSecondary,
                    ),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.height(46.dp),
                ) {
                    Text("Link", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
    }
}

/**
 * One numbered step of the pairing guide. The numbers sit on one line joined by a thin rail, and
 * each step is a single line so the guide reads evenly.
 */
@Composable
private fun PairStep(number: Int, text: String, last: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp).fillMaxSize(), contentAlignment = Alignment.Center) {
            if (number > 1) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .width(2.dp)
                        .height(11.dp)
                        .background(TvRed.copy(alpha = 0.4f)),
                )
            }
            if (!last) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .width(2.dp)
                        .height(11.dp)
                        .background(TvRed.copy(alpha = 0.4f)),
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(TvRed, TvRedDeep))),
            ) {
                Text("$number", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
            }
        }
        Text(
            text,
            color = ZiroTextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 14.dp).weight(1f),
        )
    }
}

/**
 * TVs that answered the Wi-Fi scan. While scanning, a pulsing dot is shown; a found TV can be
 * selected so the typed code is sent to it.
 */
@Composable
private fun NearbyTvs(
    tvs: List<DiscoveredTv>,
    scanning: Boolean,
    selected: DiscoveredTv?,
    onSelect: (DiscoveredTv) -> Unit,
) {
    if (scanning && tvs.isEmpty()) {
        val clock = rememberStepClock()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer { alpha = 0.3f + 0.7f * (clock?.sway(700) ?: 1f) }
                    .clip(CircleShape)
                    .background(TvRed),
            )
            Text("  Looking for TVs on your Wi-Fi…", color = ZiroTextSecondary, fontSize = 12.sp)
        }
        return
    }
    if (tvs.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("On your Wi-Fi", color = ZiroTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        tvs.forEach { tv ->
            val isSelected = selected?.tvDeviceId == tv.tvDeviceId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isSelected) TvRed.copy(alpha = 0.18f) else ZiroSurfaceRaised)
                    .border(1.dp, if (isSelected) TvRed else Color.Transparent, RoundedCornerShape(14.dp))
                    .clickable { onSelect(tv) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Badge("tv", TvRed, size = 34, iconSize = 18)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        TvMode.friendlyName(tv.tvName),
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (isSelected) "Type the code shown on this TV" else "Tap, then type its code",
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                    )
                }
                if (isSelected) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = TvRed)
            }
        }
    }
}

/** The 6-digit pairing code as six boxes in two groups; the next box to fill is outlined. */
@Composable
private fun CodeBoxes(value: String, onValueChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (i in 0 until 6) {
                    if (i == 3) {
                        Box(Modifier.width(8.dp).height(2.dp).background(ZiroTextSecondary.copy(alpha = 0.5f)))
                    }
                    val digit = value.getOrNull(i)?.toString().orEmpty()
                    val next = i == value.length
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ZiroSurfaceRaised)
                            .border(
                                if (next) 2.dp else 1.dp,
                                if (next) TvRed else ZiroOutline.copy(alpha = 0.5f),
                                RoundedCornerShape(12.dp),
                            ),
                    ) {
                        Text(digit, color = ZiroTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Black)
                    }
                }
            }
        },
    )
}

/**
 * A linked TV that is not the output: its name and last sync, Play on TV, Sync, and an unpair
 * button that asks once more before removing the TV.
 */
@Composable
private fun PairedTvCard(
    tv: PairedTv,
    busy: Boolean,
    onSyncNow: () -> Unit,
    onRemove: () -> Unit,
) {
    val lastSyncedLabel = remember(tv.lastSyncMs) {
        val synced = DateText.of(Instant.ofEpochMilli(tv.lastSyncMs).atZone(ZoneId.systemDefault()), "MMMdjm")
        Lang.t("Ready to play") + " · " + if (tv.lastSyncMs <= 0L) Lang.t("never synced") else Lang.format("synced {}", synced)
    }
    val context = LocalContext.current
    var castMessage by remember(tv.pairId) { mutableStateOf<String?>(null) }
    var confirmRemove by remember(tv.pairId) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(TvRed.copy(alpha = 0.28f), ZiroSurface)))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(22.dp))
            .padding(start = 16.dp, top = 14.dp, end = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Badge("tv", TvRed, size = 46, iconSize = 24)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    TvMode.friendlyName(tv.tvName),
                    color = ZiroTextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                )
                Text(
                    castMessage ?: lastSyncedLabel,
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                )
            }
            if (confirmRemove) {
                TextButton(onClick = { confirmRemove = false; onRemove() }, enabled = !busy) {
                    Text("Unpair", color = TvRed, fontWeight = FontWeight.Bold)
                }
            } else {
                IconButton(onClick = { confirmRemove = true }, enabled = !busy) {
                    Icon(Icons.Filled.Close, contentDescription = "Unpair TV", tint = ZiroTextSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Like a Spotify Connect device: the phone's queue moves to the TV and the phone's own
            // player controls it. The same choice is in the player's device picker.
            Button(
                onClick = {
                    castMessage = "Connecting…"
                    TvCast.start(context, tv) { ok, message ->
                        castMessage = message.takeUnless { ok || it.isEmpty() }
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = TvRed, contentColor = Color.White),
                shape = RoundedCornerShape(50),
                modifier = Modifier.weight(1f).height(46.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play on TV", fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.1f))
                    .clickable(enabled = !busy, onClick = onSyncNow),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Sync", tint = ZiroTextPrimary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** A row that opens or closes the section under it, styled like the Settings rows. */
@Composable
private fun FoldRow(badge: String, color: Color, title: String, detail: String, open: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(ZiroSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Badge(badge, color)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(detail, color = ZiroTextSecondary, fontSize = 13.sp)
        }
        Icon(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = if (open) "Close" else "Open",
            tint = ZiroTextSecondary,
            modifier = Modifier.rotate(if (open) 180f else 0f),
        )
    }
}

/**
 * The sync switches, each with a coloured badge like the Settings rows. Once a TV is linked the
 * list starts folded behind a summary row.
 */
@Composable
private fun SyncOptions(
    options: MobileSyncOptions,
    downloadCount: Int,
    expanded: Boolean,
    collapsible: Boolean,
    onExpand: () -> Unit,
    onChange: (MobileSyncOptions) -> Unit,
) {
    val on = listOf(options.syncAccount, options.syncExtensions, options.syncThemeAndPrefs, options.streamDownloadsToTv).count { it }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(ZiroSurface)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        if (collapsible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onExpand)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Badge("cloud", Violet)
                Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
                    Text("Synced to your TVs", color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(Lang.format("{} of 4 turned on", on), color = ZiroTextSecondary, fontSize = 13.sp)
                }
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "Close" else "Open",
                    tint = ZiroTextSecondary,
                    modifier = Modifier.rotate(if (expanded) 180f else 0f),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column {
                SyncOptionRow(
                    badge = "account",
                    color = Green,
                    title = "Account and session",
                    subtitle = "Signs your TV in without typing a password",
                    checked = options.syncAccount,
                    onChange = { onChange(options.copy(syncAccount = it)) },
                )
                SyncOptionRow(
                    badge = "grid",
                    color = Blue,
                    title = "Extensions and play order",
                    subtitle = "Installs your extensions and keeps your source order",
                    checked = options.syncExtensions,
                    onChange = { onChange(options.copy(syncExtensions = it)) },
                )
                SyncOptionRow(
                    badge = "palette",
                    color = Pink,
                    title = "Theme and preferences",
                    subtitle = "Colours, Look, language, quality and sound",
                    checked = options.syncThemeAndPrefs,
                    onChange = { onChange(options.copy(syncThemeAndPrefs = it)) },
                )
                SyncOptionRow(
                    badge = "download",
                    color = Amber,
                    title = "Downloads on the TV",
                    subtitle = when (downloadCount) {
                        0 -> "Songs saved on this phone play on the TV over Wi-Fi"
                        1 -> "1 downloaded song can play on the TV over Wi-Fi"
                        else -> Lang.format("{} downloaded songs can play on the TV over Wi-Fi", downloadCount)
                    },
                    checked = options.streamDownloadsToTv,
                    onChange = { onChange(options.copy(streamDownloadsToTv = it)) },
                )
            }
        }
    }
}

@Composable
private fun SyncOptionRow(
    badge: String,
    color: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Badge(badge, color)
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp, end = 12.dp)) {
            Text(title, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 17.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = title },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = color,
                checkedBorderColor = color,
                uncheckedThumbColor = ZiroTextSecondary,
                uncheckedTrackColor = ZiroSurfaceSoft,
            ),
        )
    }
}

/** A Settings icon drawn in white at [sizeDp], for the coloured badges. */
@Composable
private fun glyph(name: String, sizeDp: Int): Painter {
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    return remember(name, px) {
        BitmapPainter(SettingsHome.glyph(name, 0xFFFFFFFF.toInt(), px).toBitmap(px, px).asImageBitmap())
    }
}

/** An icon on a rounded tile with a diagonal gradient of [color], matching the Settings badges. */
@Composable
private fun Badge(name: String, color: Color, size: Int = 38, iconSize: Int = 21) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size * 0.3f).dp))
            .background(Brush.linearGradient(listOf(mix(color, Color.White, 0.18f), color))),
    ) {
        Image(painter = glyph(name, iconSize), contentDescription = null, modifier = Modifier.size(iconSize.dp))
    }
}

private fun mix(from: Color, to: Color, amount: Float): Color = Color(
    red = from.red + (to.red - from.red) * amount,
    green = from.green + (to.green - from.green) * amount,
    blue = from.blue + (to.blue - from.blue) * amount,
    alpha = 1f,
)
