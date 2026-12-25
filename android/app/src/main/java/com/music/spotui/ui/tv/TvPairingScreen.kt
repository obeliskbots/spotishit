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

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.tvsync.QrCodeBitmap
import com.music.spotui.tvsync.TvPairingServer
import com.music.spotui.tvsync.TvSyncCrypto
import com.music.spotui.tvsync.TvSyncProgress
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay

private val PairInk = Color(0xFF0B0507)
private val PairCard = Color(0xFF1A0C0F)

/**
 * First-run and re-pairing screen for Spotishit TV.
 *
 * The phone links the TV either by scanning the QR code (which carries the TV's address and a
 * one-time secret) or by typing the six-digit code. The screen uses the Spotishit brand colours
 * from the application icon rather than the synced theme, because it is shown before any theme
 * has been synced. When the phone sends its snapshot, the sync checklist replaces the code.
 */
@Composable
fun TvPairingScreen(
    allowCancel: Boolean,
    onPairedAndSynced: () -> Unit,
    onManualSignIn: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val session by TvPairingServer.activeSession.collectAsState()
    val progress by TvSyncStore.syncProgress.collectAsState()

    LaunchedEffect(Unit) {
        TvSyncStore.updateSyncProgress(TvSyncProgress())
        TvPairingServer.startPairingSession(context)
    }
    DisposableEffect(Unit) {
        onDispose { TvPairingServer.endPairingSession() }
    }
    LaunchedEffect(progress.finished) {
        if (progress.finished) {
            delay(1_200L)
            TvSyncStore.updateSyncProgress(TvSyncProgress())
            onPairedAndSynced()
        }
    }
    // A code is valid for ten minutes; a fresh one replaces it so a stale code is never shown.
    LaunchedEffect(session?.createdAtMs) {
        val created = session?.createdAtMs ?: return@LaunchedEffect
        delay((10 * 60_000L - (System.currentTimeMillis() - created)).coerceAtLeast(1_000L))
        if (!TvSyncStore.syncProgress.value.active) TvPairingServer.startPairingSession(context)
    }

    val qrBitmap = remember(session?.qrUri) {
        session?.qrUri?.let { QrCodeBitmap.generateImageBitmap(it, sizePx = 600, highCorrection = true) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val glow = Brush.radialGradient(
                    colors = listOf(TvColors.brandRed.copy(alpha = 0.42f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.10f),
                    radius = size.maxDimension * 0.55f,
                )
                val ember = Brush.radialGradient(
                    colors = listOf(TvColors.brandRedDeep.copy(alpha = 0.95f), Color.Transparent),
                    center = Offset(size.width * 0.92f, size.height * 0.95f),
                    radius = size.maxDimension * 0.60f,
                )
                val sheen = Brush.linearGradient(
                    colors = listOf(Color.Transparent, TvColors.brandRed.copy(alpha = 0.10f), Color.Transparent),
                    start = Offset(0f, size.height),
                    end = Offset(size.width, 0f),
                )
                onDrawBehind {
                    drawRect(PairInk)
                    drawRect(ember)
                    drawRect(glow)
                    drawRect(sheen)
                }
            }
            .padding(horizontal = 56.dp, vertical = 36.dp),
    ) {
        TvBrandMark(modifier = Modifier.align(Alignment.TopStart))

        if (allowCancel) {
            TvFocusPill(
                label = "Back",
                compact = true,
                onClick = onCancel,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }

        if (progress.active || progress.finished || progress.error != null) {
            TvSyncChecklist(
                progress = progress,
                allowCancel = allowCancel,
                onRetry = {
                    TvSyncStore.updateSyncProgress(TvSyncProgress())
                    TvPairingServer.startPairingSession(context)
                },
                onCancel = onCancel,
                modifier = Modifier.align(Alignment.Center),
            )
            return@Box
        }

        Row(
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(top = 70.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // With a larger text size the steps and buttons can be taller than the screen. The padding
            // leaves room for the ring of a focused button.
            Column(modifier = Modifier.weight(1f).padding(end = 40.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                Text(
                    text = "Link your phone",
                    fontFamily = AppTitle,
                    color = Color.White,
                    fontSize = 36.sp,
                    // Keeps the two lines apart when a narrow screen wraps the title.
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Black,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Your account, extensions, play order, theme and downloads move over from your phone, and your phone becomes the remote.",
                    color = Color.White.copy(alpha = 0.72f),
                    fontFamily = AppSans,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
                Spacer(Modifier.height(16.dp))
                PairingStep("1", "Join the same Wi-Fi as this TV.")
                Spacer(Modifier.height(8.dp))
                PairingStep("2", "Scan the QR code with your phone camera.")
                Spacer(Modifier.height(8.dp))
                PairingStep("3", "Or enter this code in Settings › Spotishit TV:")
                Spacer(Modifier.height(12.dp))
                PairingCodeDigits(session?.code)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ListeningDot(ready = session?.host?.isNotBlank() == true)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = session?.host?.takeIf { it.isNotBlank() }?.let { "Waiting for your phone · $it" }
                            ?: "Connect this TV to Wi-Fi or Ethernet to pair",
                        color = Color.White.copy(alpha = 0.6f),
                        fontFamily = AppSans,
                        fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    TvFocusPill(
                        label = "New code",
                        compact = true,
                        leadingIcon = { tint -> Icon(TvIcons.Refresh, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp)) },
                        onClick = { TvPairingServer.startPairingSession(context) },
                        modifier = Modifier.focusRequester(focus),
                    )
                    TvFocusPill(
                        label = "Sign in on the TV instead",
                        compact = true,
                        onClick = onManualSignIn,
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(272.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(Color.White)
                        .border(4.dp, TvColors.brandRed.copy(alpha = 0.85f), RoundedCornerShape(26.dp))
                        .padding(18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = "Pairing QR code",
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier.size(62.dp).clip(CircleShape).background(Color.White),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                                contentDescription = null,
                                modifier = Modifier.size(76.dp),
                            )
                        }
                    } else {
                        CircularProgressIndicator(color = TvColors.brandRed)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Point your phone camera here",
                    color = Color.White.copy(alpha = 0.7f),
                    fontFamily = AppSans,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** Disco-ball icon with the Spotishit wordmark and a TV tag. */
@Composable
internal fun TvBrandMark(modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Image(
            painter = painterResource(id = R.mipmap.ic_launcher_foreground),
            contentDescription = "Spotishit",
            modifier = Modifier.size(54.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = "Spotishit",
            fontFamily = AppTitle,
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Black,
        )
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(TvColors.brandRed)
                .padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            Text("TV", color = Color.White, fontFamily = AppTitle, fontSize = 13.sp, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun PairingStep(number: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(TvColors.brandRed, TvColors.brandRedDeep))),
            contentAlignment = Alignment.Center,
        ) {
            Text(number, color = Color.White, fontFamily = AppSans, fontSize = 13.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(14.dp))
        Text(text, color = Color.White.copy(alpha = 0.92f), fontFamily = AppSans, fontSize = 15.sp)
    }
}

/** The six-digit code drawn as two groups of three digit tiles. */
@Composable
internal fun PairingCodeDigits(code: String?) {
    val digits = code?.let { TvSyncCrypto.normalizeCode(it) }.orEmpty()
    // Numbers read from left to right in every language, also on a mirrored page.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until 6) {
                if (i == 3) Spacer(Modifier.width(18.dp))
                Box(
                    modifier = Modifier
                        .padding(end = if (i == 2 || i == 5) 0.dp else 8.dp)
                        .size(width = 44.dp, height = 54.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PairCard)
                        .border(1.5.dp, TvColors.brandRed.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = digits.getOrNull(i)?.toString() ?: "·",
                        fontFamily = AppTitle,
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** Pulsing status dot; static on low-end devices or while hidden. */
@Composable
private fun ListeningDot(ready: Boolean) {
    val color = if (ready) Color(0xFF39D98A) else Color(0xFFFFB547)
    val active = ready && TvPerf.ambientAnimations && com.music.spotui.ui.components.rememberAnimationsActive()
    val alphaState = if (active) {
        rememberInfiniteTransition(label = "pair-dot").animateFloat(
            0.35f,
            1f,
            infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "pair-dot-alpha",
        )
    } else null
    androidx.compose.foundation.Canvas(modifier = Modifier.size(10.dp).graphicsLayer()) {
        drawCircle(color.copy(alpha = alphaState?.value ?: 1f))
    }
}

@Composable
private fun TvSyncChecklist(
    progress: TvSyncProgress,
    allowCancel: Boolean,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(560.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(PairCard.copy(alpha = 0.94f))
            .border(1.dp, TvColors.brandRed.copy(alpha = 0.45f), RoundedCornerShape(24.dp))
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                progress.error != null -> Unit
                progress.finished -> Icon(TvGlyphs.CheckCircle, contentDescription = null, tint = Color(0xFF39D98A), modifier = Modifier.size(30.dp))
                else -> CircularProgressIndicator(color = TvColors.brandRed, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = when {
                    progress.error != null -> "Pairing didn't finish"
                    progress.finished -> "You're all set"
                    else -> progress.stage.ifBlank { "Syncing with your phone…" }
                },
                fontFamily = AppTitle,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        progress.completedSteps.forEach { step ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(TvIcons.Check, contentDescription = null, tint = Color(0xFF39D98A), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(step, color = Color.White.copy(alpha = 0.86f), fontFamily = AppSans, fontSize = 15.sp)
            }
        }
        progress.error?.let { err ->
            Text(err, color = Color(0xFFFF7A7A), fontFamily = AppSans, fontSize = 15.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // The button that had the focus went with the code when the phone answered.
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                TvFocusPill(label = "Try again", selected = true, compact = true, onClick = onRetry, modifier = Modifier.focusRequester(focus))
                if (allowCancel) TvFocusPill(label = "Cancel", compact = true, onClick = onCancel)
            }
        }
    }
}
