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

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** How many popular songs an artist page lists before "See more" is chosen, and after. */
internal const val POPULAR_COLLAPSED = 5
private const val POPULAR_EXPANDED = 10

/** The size of an artist's [name] at the top of the page, in sp: longer names are smaller. */
internal fun artistNameSp(name: String): Float = when (name.codePointCount(0, name.length)) {
    in 0..20 -> 42f
    in 21..30 -> 36f
    else -> 30f
}

/** The green rosette with a check mark that marks a verified artist. */
@Composable
internal fun VerifiedBadge() {
    Box(Modifier.size(18.dp).drawBehind { drawRosette() })
}

private fun DrawScope.drawRosette() {
    val side = min(size.width, size.height)
    val outline = Path()
    val steps = 120
    for (i in 0..steps) {
        val angle = 2 * PI * i / steps
        val radius = side / 2f * (0.92 + 0.08 * cos(10 * angle)).toFloat()
        val x = center.x + (radius * sin(angle)).toFloat()
        val y = center.y - (radius * cos(angle)).toFloat()
        if (i == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
    }
    outline.close()
    drawPath(outline, Color(0xFF1ED760))

    val check = Path().apply {
        moveTo(center.x - 0.21f * side, center.y + 0.02f * side)
        lineTo(center.x - 0.06f * side, center.y + 0.16f * side)
        lineTo(center.x + 0.22f * side, center.y - 0.13f * side)
    }
    drawPath(check, Color.White, style = Stroke(0.11f * side, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Whether "See more" was chosen, by the id of an artist's first popular song. The last 16 are kept. */
private val expandedLists = object : LinkedHashMap<Int, MutableState<Boolean>>() {
    override fun removeEldestEntry(eldest: Map.Entry<Int, MutableState<Boolean>>): Boolean = size > 16
}

/** The popular songs [row] shows after the first [POPULAR_COLLAPSED], with the button that opens and closes them. */
internal fun LazyListScope.morePopularTracks(
    popular: List<ArtistTrackUi>,
    row: @Composable LazyItemScope.(Int) -> Unit,
) {
    if (popular.size <= POPULAR_COLLAPSED) return
    val expanded = expandedLists.getOrPut(popular.first().song.id) { mutableStateOf(false) }
    item("artist-popular-more") {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            if (expanded.value) {
                for (index in POPULAR_COLLAPSED until min(popular.size, POPULAR_EXPANDED)) row(index)
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                val pill = RoundedCornerShape(50)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .border(1.dp, ZiroTextSecondary, pill)
                        .clip(pill)
                        .clickable { expanded.value = !expanded.value }
                        .padding(horizontal = 18.dp),
                ) {
                    Text(
                        if (expanded.value) "Show less" else "See more",
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
