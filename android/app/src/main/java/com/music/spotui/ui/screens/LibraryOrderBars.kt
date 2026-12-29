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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insidePage
import java.util.Locale

@Composable
internal fun LibrarySortBar(
    sortOrder: LibrarySortOrder,
    count: Int,
    searching: Boolean,
    grid: Boolean,
    onClick: () -> Unit,
    onToggleGrid: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (grid) Modifier else Modifier.insidePage())
            .heightIn(min = 48.dp)
            .padding(start = 15.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedPressable(
            onClick = onClick,
            label = Lang.t("Change library sort order"),
            shape = LookUi.round(14f),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        ) {
            Row(
                modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 3.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibrarySortGlyph(Modifier.size(21.dp))
                Spacer(Modifier.width(7.dp))
                Column {
                    Text(
                        text = if (!searching) {
                            sortOrder.label
                        } else if (count == 1) {
                            Lang.t("1 result")
                        } else {
                            Lang.format("{} results", count)
                        },
                        color = ZiroTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (searching) {
                        // The order has its own translation; only the English one is written small.
                        val order = Lang.t(sortOrder.label)
                        Text(
                            Lang.format("Sorted by {}", if (order == sortOrder.label) order.lowercase(Locale.ROOT) else order),
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        AnimatedPressable(
            onClick = onToggleGrid,
            label = Lang.t(if (grid) "Show library as a list" else "Show library as a grid"),
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            Box(
                Modifier.fillMaxSize().padding(5.dp)
                    .themedBackground(ZiroSurfaceRaised.copy(alpha = 0.62f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = grid,
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.55f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(150), targetScale = 1.25f))
                    },
                    label = "layout-icon",
                ) { isGrid ->
                    Icon(
                        painterResource(if (isGrid) R.drawable.ic_view_list else R.drawable.ic_view_grid),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = ZiroTextPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LibrarySortGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val color = ZiroTextPrimary
        val stroke = 2.1.dp.toPx()
        val mid = size.height * 0.34f
        val mid2 = size.height * 0.68f
        drawLine(color, Offset(size.width * 0.18f, mid), Offset(size.width * 0.82f, mid), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, mid), Offset(size.width * 0.34f, mid - size.height * 0.14f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, mid), Offset(size.width * 0.34f, mid + size.height * 0.14f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, mid2), Offset(size.width * 0.82f, mid2), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.82f, mid2), Offset(size.width * 0.66f, mid2 - size.height * 0.14f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.82f, mid2), Offset(size.width * 0.66f, mid2 + size.height * 0.14f), stroke, StrokeCap.Round)
    }
}

@Composable
internal fun LibraryOrderBar(onRestoreDefault: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(Lang.t("Drag to reorder"), Modifier.weight(1f), color = ZiroTextPrimary, fontSize = 13.sp)
        TextButton(onClick = onRestoreDefault, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Text(Lang.t("Restore default"), color = ZiroTextSecondary, fontSize = 12.sp)
        }
        TextButton(onClick = onDone, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text(Lang.t("Done"), color = AppPalette, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun PinnedGroupHeader(count: Int, folded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(Lang.t("Pinned"), color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(6.dp))
        Text("$count", color = ZiroTextSecondary, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = onToggle,
            modifier = Modifier.semantics { contentDescription = Lang.t(if (folded) "Show pinned items" else "Hide pinned items") },
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Text(
                Lang.t(if (folded) "Show" else "Hide"),
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** The orders of Your Library in the same sheet as the orders of a playlist. */
@Composable
internal fun LibrarySortSheet(
    sortOrder: LibrarySortOrder,
    hasCustomOrder: Boolean,
    onSortSelected: (LibrarySortOrder) -> Unit,
    onDismiss: () -> Unit,
    podcasts: Boolean = false,
) {
    val orders = LibrarySortOrder.entries.filter {
        when (it) {
            LibrarySortOrder.CUSTOM -> hasCustomOrder
            LibrarySortOrder.UPDATED -> podcasts
            else -> true
        }
    }
    SortBySheet(
        rows = orders.map { order ->
            SortSheetRow(order.label, order == sortOrder, direction = null) { onSortSelected(order) }
        },
        onDismiss = onDismiss,
    )
}
