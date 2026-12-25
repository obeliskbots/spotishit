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

@file:OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.music.spotui.net

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.switchRow
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** Amber, for Offline mode. */
private val OfflineTint = Color(0xFFFFB74D)

/** Green, for Data saver. */
private val SaverTint = Color(0xFF1ED760)

/** A playlist offered for download in the data sheet and the mobile data suggestion. */
data class DownloadSuggestion(val name: String, val open: () -> Unit)

/**
 * The data tag beside the profile picture on Home: nothing while online, a green "Data saver" or
 * amber "Offline" pill otherwise. On narrow screens (under [COMPACT_WIDTH_DP]) only the glyph is
 * shown, in a circle of the same colour. A tap opens [DataModeSheet].
 */
@Composable
fun DataModeTag(suggestions: List<DownloadSuggestion>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    DataMode.init(context)
    val mode by DataMode.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    if (open) DataModeSheet(suggestions, onDismiss = { open = false })
    if (mode == DataMode.NORMAL) return
    val compact = LocalConfiguration.current.screenWidthDp < COMPACT_WIDTH_DP
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val tint = modeTint(mode)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(30.dp)
            .let { if (compact) it.size(30.dp) else it }
            .graphicsLayer { val k = if (pressed) 0.92f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(50))
            .background(tint.copy(alpha = 0.18f))
            .border(1.dp, tint.copy(alpha = 0.55f), RoundedCornerShape(50))
            .semantics { contentDescription = Lang.t("Data") + ": " + Lang.t(DataMode.name(mode)) }
            .clickable(interactionSource = source, indication = null, role = Role.Button) { open = true }
            .padding(horizontal = if (compact) 0.dp else 10.dp),
    ) {
        Canvas(Modifier.size(16.dp)) { drawModeGlyph(mode, tint) }
        if (!compact) {
            Text(
                Lang.t(DataMode.name(mode)),
                color = tint,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 5.dp),
                maxLines = 1,
            )
        }
    }
}

/** Screens narrower than this show the data tag as a glyph only. */
private const val COMPACT_WIDTH_DP = 380

/**
 * The data sheet: three tiles for Online, Data saver and Offline, a few icons that say what the
 * chosen mode changes, the Start offline switch, and, with saver or offline chosen, the playlists
 * the listener plays most to download. Text is kept to a few words per line.
 */
@Composable
fun DataModeSheet(suggestions: List<DownloadSuggestion>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    DataMode.init(context)
    val mode by DataMode.state.collectAsState()
    var startOffline by remember { mutableStateOf(DataMode.startOffline(context)) }
    val metered = remember { DataMode.metered(context) }
    val choose: (Int) -> Unit = { value ->
        DataMode.set(context, value)
        view.haptic(HapticFeedbackConstants.CLOCK_TICK)
    }
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, bottom = 14.dp),
            ) {
                Text(Lang.t("Data"), color = ZiroTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                // Which connection the phone uses now.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(ZiroSurfaceRaised).padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    LineIcon(if (metered) "cell" else "wifi", ZiroTextSecondary, 15.dp)
                    Text(
                        Lang.t(if (metered) "Mobile data" else "Wi-Fi"),
                        color = ZiroTextSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(horizontal = 16.dp)) {
                ModeTile(DataMode.NORMAL, mode, "Online", Modifier.weight(1f)) { choose(DataMode.NORMAL) }
                ModeTile(DataMode.SAVER, mode, "Data saver", Modifier.weight(1f)) { choose(DataMode.SAVER) }
                ModeTile(DataMode.OFFLINE, mode, "Offline", Modifier.weight(1f)) { choose(DataMode.OFFLINE) }
            }
            ModeEffects(mode, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(ZiroSurfaceRaised)
                    .switchRow(startOffline)
                    .clickable(role = Role.Switch) {
                        startOffline = !startOffline
                        DataMode.setStartOffline(context, startOffline)
                    }
                    .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            ) {
                LineIcon("moon", OfflineTint, 20.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(Lang.t("Start offline"), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(Lang.t("Every time the app opens"), color = ZiroTextSecondary, fontSize = 12.5.sp)
                }
                Switch(
                    checked = startOffline,
                    onCheckedChange = { startOffline = it; DataMode.setStartOffline(context, it) },
                    modifier = Modifier.partOfRow(),
                    colors = SwitchDefaults.colors(checkedTrackColor = AppPalette, checkedThumbColor = ZiroBackground),
                )
            }
            if (mode != DataMode.NORMAL && suggestions.isNotEmpty()) {
                DownloadTip(suggestions, onDismiss, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
            }
        }
    }
}

/** One of the three mode tiles: a glyph in a circle and a short name; the chosen one is tinted. */
@Composable
private fun ModeTile(value: Int, current: Int, title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val selected = value == current
    val tint = modeTint(value)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(if (selected) tint.copy(alpha = 0.16f) else ZiroSurfaceRaised, label = "mode tile")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .graphicsLayer { val k = if (pressed) 0.95f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(18.dp))
            .background(fill)
            .border(1.5.dp, if (selected) tint else Color.Transparent, RoundedCornerShape(18.dp))
            .semantics { contentDescription = Lang.t(title) }
            .clickable(interactionSource = source, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 16.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(46.dp).clip(CircleShape).background(if (selected) tint else ZiroSurface),
        ) {
            Canvas(Modifier.size(24.dp)) { drawModeGlyph(value, if (selected) Color.Black else ZiroTextSecondary) }
        }
        Text(
            Lang.t(title),
            color = if (selected) ZiroTextPrimary else ZiroTextSecondary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp, start = 4.dp, end = 4.dp),
        )
    }
}

/** The colour of a mode: the app colour for Online, green for Data saver, amber for Offline. */
private fun modeTint(mode: Int): Color = when (mode) {
    DataMode.OFFLINE -> OfflineTint
    DataMode.SAVER -> SaverTint
    else -> AppPalette
}

/** What a mode changes: a line icon and a few words each, two to a row. */
private class Effect(val icon: String, val text: String, val good: Boolean = true)

private fun effectsOf(mode: Int): List<Effect> = when (mode) {
    DataMode.SAVER -> listOf(
        Effect("quality", "Lighter quality"),
        Effect("next", "Next song only"),
        Effect("eyeoff", "No Canvas videos"),
        Effect("sync", "Plays sent later"),
        Effect("wifi", "Wi-Fi unchanged"),
        Effect("cell", "Mobile data only"),
    )
    DataMode.OFFLINE -> listOf(
        Effect("download", "Downloads play"),
        Effect("block", "No internet used", good = false),
        Effect("song", "Cached songs play"),
        Effect("sync", "Plays sent later"),
    )
    else -> listOf(
        Effect("quality", "Full quality"),
        Effect("spark", "Canvas and extras"),
        Effect("next", "Songs load ahead"),
        Effect("sync", "Plays sent now"),
    )
}

@Composable
private fun ModeEffects(mode: Int, modifier: Modifier = Modifier) {
    val tint = modeTint(mode)
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ZiroSurfaceRaised)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        effectsOf(mode).chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth()) {
                pair.forEach { effect -> EffectCell(effect, tint, Modifier.weight(1f)) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun EffectCell(effect: Effect, tint: Color, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.padding(vertical = 6.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background((if (effect.good) tint else OfflineTint).copy(alpha = 0.16f)),
        ) { LineIcon(effect.icon, if (effect.good) tint else OfflineTint, 17.dp) }
        Text(
            Lang.t(effect.text),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            maxLines = 2,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 10.dp, end = 6.dp),
        )
    }
}

/** The glyph of [mode] (cloud, leaf or crossed cloud) in [color], for other screens. */
@Composable
fun DataModeGlyph(mode: Int, color: Color, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawModeGlyph(mode, color) }
}

/** Suggests downloading the listener's most played playlists, so nothing has to stream. */
@Composable
private fun DownloadTip(suggestions: List<DownloadSuggestion>, onOpened: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            Lang.t("Download these to play with no data"),
            color = ZiroTextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 18.sp,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            suggestions.take(4).forEach { item ->
                Text(
                    Lang.name(item.name),
                    color = ZiroTextPrimary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(GridBackground)
                        .clickable(role = Role.Button) { onOpened(); item.open() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/**
 * The one-time suggestion shown on Home when Spotishit finds itself on mobile data (or Android's
 * Data Saver is on): what Data saver does, in a few lines, and the playlists worth downloading.
 * [onAnswer] gets true when the listener switches Data saver on.
 */
@Composable
fun DataSaverSuggestion(suggestions: List<DownloadSuggestion>, onAnswer: (Boolean) -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = { onAnswer(false) }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(ZiroSurface)
                .padding(20.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).clip(CircleShape).background(SaverTint.copy(alpha = 0.16f)),
            ) { Canvas(Modifier.size(22.dp)) { drawModeGlyph(DataMode.SAVER, SaverTint) } }
            Spacer(Modifier.height(12.dp))
            Text(Lang.t("Switch to Data saver?"), color = ZiroTextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(
                Lang.t(
                    if (DataMode.androidDataSaver(context)) "Android's Data Saver is on."
                    else "You're on mobile data.",
                ),
                color = ZiroTextSecondary,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            )
            ModeEffects(DataMode.SAVER)
            if (suggestions.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                DownloadTip(suggestions, onOpened = { onAnswer(false) })
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                Text(
                    Lang.t("Not now"),
                    color = ZiroTextSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button) { onAnswer(false) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
                Text(
                    Lang.t("Use Data saver"),
                    color = Color.Black,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(SaverTint)
                        .clickable(role = Role.Button) { onAnswer(true) }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/** A cloud (online), a leaf (Data saver) or a crossed cloud (offline). */
private fun DrawScope.drawModeGlyph(mode: Int, color: Color) {
    val w = size.width
    val stroke = Stroke(width = w * 0.1f, cap = StrokeCap.Round)
    if (mode == DataMode.SAVER) {
        val leaf = Path().apply {
            moveTo(w * 0.18f, w * 0.84f)
            cubicTo(w * 0.1f, w * 0.3f, w * 0.5f, w * 0.12f, w * 0.88f, w * 0.12f)
            cubicTo(w * 0.9f, w * 0.55f, w * 0.62f, w * 0.88f, w * 0.18f, w * 0.84f)
            close()
        }
        drawPath(leaf, color, style = stroke)
        drawLine(color, Offset(w * 0.18f, w * 0.84f), Offset(w * 0.62f, w * 0.4f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        return
    }
    val cloud = Path().apply {
        moveTo(w * 0.26f, w * 0.78f)
        cubicTo(w * 0.02f, w * 0.78f, w * 0.04f, w * 0.44f, w * 0.28f, w * 0.46f)
        cubicTo(w * 0.32f, w * 0.18f, w * 0.7f, w * 0.16f, w * 0.74f, w * 0.44f)
        cubicTo(w * 0.98f, w * 0.44f, w * 0.98f, w * 0.78f, w * 0.74f, w * 0.78f)
        close()
    }
    drawPath(cloud, color, style = stroke)
    if (mode == DataMode.OFFLINE) {
        drawLine(color, Offset(w * 0.12f, w * 0.12f), Offset(w * 0.88f, w * 0.88f), strokeWidth = w * 0.1f, cap = StrokeCap.Round)
    }
}
