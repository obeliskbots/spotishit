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
package com.music.spotui.nerd

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.TvCast
import com.music.spotui.ui.components.rememberCopyLabel
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** Whether the Stats for nerds panel is open. */
object NerdStatsState {
    var visible by mutableStateOf(false)
}

/**
 * The Stats for nerds panel: a translucent card over the top of Now Playing that refreshes twice
 * a second while it is open. It does not take focus, so the player stays usable underneath.
 */
@Composable
fun NerdStatsPanel(onClose: () -> Unit) {
    val context = LocalContext.current
    var rows by remember { mutableStateOf(emptyList<NerdStats.Row>()) }
    // The panel closes when the main screen is disposed, so the hidden main screen is kept while
    // it is open; its readings pause while the app is not visible.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "stats for nerds")
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                rows = currentRows(context)
                delay(500L)
            }
        }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val copyLabel = rememberCopyLabel("Copy")
    Popup(
        alignment = Alignment.TopCenter,
        offset = with(density) { IntOffset(0, 96.dp.roundToPx()) },
        // The panel stays open while the player is used; Close hides it.
        properties = PopupProperties(focusable = false, dismissOnClickOutside = false),
        onDismissRequest = onClose,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 14.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xE6101010))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    Lang.t("Stats for nerds"),
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    Lang.t(copyLabel.text),
                    color = Color(0xFF8AB4F8), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { if (copy(context, rows)) copyLabel.confirm() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
                Box(
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Close, contentDescription = Lang.t("Close"), tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (row in rows) {
                    Row {
                        Text(
                            Lang.t(row.label),
                            color = Color(0xFF9E9E9E), fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(118.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(row.value, color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private fun currentRows(context: Context): List<NerdStats.Row> {
    val remote = TvCast.tvName.value?.let { "Spotishit TV · $it" }
        ?: SpeakerCast.activeName.value?.let { "Google Cast · $it" }
    val source = listOf(SongPlayer.currentSource, SongPlayer.currentQuality)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(" · ")
    val player = if (SongPlayer.webPlaybackActive()) null else SongPlayer.activeExoPlayer()
    // The download record of the current song, when the phone holds a copy saved by an extension.
    val url = SongPlayer.currentRequest
    val saved = url.takeIf { it.isNotBlank() }?.let { com.music.spotui.downloads.DownloadSources.get(context, it) }
    val playingSaved = SongPlayer.currentSource == "Downloaded"
    return NerdStats.rows(context, player, source, remote, saved, playingSaved)
}

/** Puts [rows] on the clipboard. Returns whether it worked. */
private fun copy(context: Context, rows: List<NerdStats.Row>): Boolean {
    val text = rows.joinToString("\n") { "${it.label}: ${it.value}" }
    return runCatching {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Stats for nerds", text))
    }.isSuccess
}
