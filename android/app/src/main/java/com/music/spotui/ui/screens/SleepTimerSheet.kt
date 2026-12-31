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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SleepTimer
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.theme.AppPalette

/** Sleep timer choices, opened from the queue's Timer tile. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val accent = Color(AppPalette.toArgb())
    var mode by remember { mutableIntStateOf(SleepTimer.mode()) }
    var left by remember { mutableLongStateOf(SleepTimer.remainingMs()) }
    var custom by remember { mutableFloatStateOf(SleepTimer.lastMinutes(context).toFloat().coerceIn(5f, 180f)) }
    LaunchedEffect(mode) {
        while (mode != SleepTimer.OFF) {
            visibleDelay(1_000L)
            mode = SleepTimer.mode()
            left = SleepTimer.remainingMs()
        }
    }
    fun refresh() { mode = SleepTimer.mode(); left = SleepTimer.remainingMs() }
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = QueueSheetColor,
    ) {
        // It scrolls where the window is lower than the sheet, as in split screen.
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(Lang.t("Sleep timer"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black)
            Text(
                when (mode) {
                    SleepTimer.MINUTES -> Lang.format("Music stops in {}", SleepTimer.clock(left))
                    SleepTimer.END_OF_SONG -> Lang.t("Music stops when this song ends")
                    else -> Lang.t("Off")
                },
                color = if (mode == SleepTimer.OFF) QueueMuted else accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (mode == SleepTimer.MINUTES) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    SheetTile("+5 minutes", false, accent, Modifier.weight(1f)) { SleepTimer.extend(5); refresh() }
                    SheetTile("+15 minutes", false, accent, Modifier.weight(1f)) { SleepTimer.extend(15); refresh() }
                }
            }
            val choices = listOf(5, 10, 15, 30, 45, 60, 90)
            choices.chunked(4).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    line.forEach { minutes ->
                        SheetTile("$minutes min", false, accent, Modifier.weight(1f)) { SleepTimer.start(context, minutes); refresh() }
                    }
                    repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            SheetTile("End of this song", mode == SleepTimer.END_OF_SONG, accent, Modifier.fillMaxWidth().choice(mode == SleepTimer.END_OF_SONG)) {
                SleepTimer.endOfSong(context); refresh()
            }
            // A duration of your own, from 5 minutes to 3 hours.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 18.dp)) {
                Text(Lang.t("Your own time"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(formatMinutes(custom.toInt()), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = custom,
                onValueChange = { custom = (it / 5f).toInt() * 5f },
                valueRange = 5f..180f,
                modifier = Modifier.semantics {
                    contentDescription = Lang.t("Your own time")
                    stateDescription = formatMinutes(custom.toInt())
                },
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = accent, inactiveTrackColor = QueueTileColor),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                SheetTile(Lang.format("Start {}", Lang.t(formatMinutes(custom.toInt()))), true, accent, Modifier.weight(1f)) {
                    SleepTimer.start(context, custom.toInt()); refresh()
                }
                if (mode != SleepTimer.OFF) {
                    SheetTile("Turn off", false, accent, Modifier.weight(1f)) { SleepTimer.off(context); refresh() }
                }
            }
        }
    }
}

private fun formatMinutes(minutes: Int): String =
    if (minutes < 60) "$minutes min" else if (minutes % 60 == 0) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60} min"

private val TileIcon = 28.dp
private val TileLine = 16.sp

/** The height of a [SheetTile] with an icon; it grows with large text. */
@Composable
internal fun iconTileHeight(): Dp = with(LocalDensity.current) { maxOf(60.dp, TileIcon + TileLine.toDp() + 14.dp) }

/** A button of the queue and the sleep timer: a label, beneath an [icon] when it has one. */
@Composable
internal fun SheetTile(
    label: String,
    active: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    icon: Painter? = null,
    onClick: () -> Unit,
) {
    val tint = if (active) accent else Color.White
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(if (icon != null) iconTileHeight() else 52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(QueueTileColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(TileIcon))
        // A long word, such as Shuffle in German, is written smaller rather than cut.
        BasicText(
            Lang.t(label),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = shrinkingFrom(if (icon != null) 12.sp else 13.sp, 7.sp),
            style = LocalTextStyle.current.copy(
                color = tint,
                lineHeight = TileLine,
                fontWeight = if (icon != null) FontWeight.Medium else FontWeight.SemiBold,
            ),
            modifier = Modifier.padding(top = if (icon != null) 2.dp else 0.dp),
        )
    }
}
