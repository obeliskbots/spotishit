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
package com.music.spotui.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** One part of a storage: what fills it, how many [bytes] that takes, and the size as it is written. */
@Immutable
internal class StoragePart(val label: String, val bytes: Long, val size: String, val color: Color)

/** The colours of the parts beside the accent one, in every theme. */
internal object StorageColors {
    val Others = Color(0xFF8E8E93)
    val Second = Color(0xFF6BA4F8)

    /** The space that nothing fills. */
    val Free = Color.White.copy(alpha = 0.16f)
}

/**
 * A storage of [total] bytes as one bar of its [parts], with the name and the size of each below.
 * What they leave is free, and its size is [free].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorageBar(parts: List<StoragePart>, total: Long, free: String, modifier: Modifier = Modifier) {
    val shown = parts.filter { it.bytes > 0L }
    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
            val gap = 2.dp.toPx()
            val least = 3.dp.toPx()
            var from = 0f
            fun part(width: Float, color: Color) {
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - from - width else from
                drawRect(color, Offset(x, 0f), Size(width, size.height))
                from += width + gap
            }
            for (part in shown) {
                val width = (size.width * (part.bytes.toDouble() / total.coerceAtLeast(1L)).toFloat()).coerceAtLeast(least)
                part(width.coerceAtMost((size.width - from).coerceAtLeast(0f)), part.color)
            }
            if (from < size.width) part(size.width - from, StorageColors.Free)
        }
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (part in shown) Legend(part.label, part.size, part.color)
            Legend("Free space", free, StorageColors.Free)
        }
    }
}

@Composable
private fun Legend(label: String, size: String, color: Color) {
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(Lang.t(label), Modifier.padding(start = 6.dp), color = ZiroTextSecondary, fontSize = 12.5.sp, maxLines = 1)
        Text(size, Modifier.padding(start = 5.dp), color = ZiroTextPrimary, fontSize = 12.5.sp, maxLines = 1)
    }
}
