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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.sway
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.columnsOnPage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.outline

@Composable
internal fun LibraryEmptyState(
    filtered: Boolean,
    query: String,
    onClearFilters: () -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val scale = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        if (Vibes.reducedMotion(context)) return@LaunchedEffect
        repeat(2) {
            scale.animateTo(1.06f, tween(750, easing = FastOutSlowInEasing))
            scale.animateTo(0.96f, tween(750, easing = FastOutSlowInEasing))
        }
        scale.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(108.dp)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
                .background(
                    Brush.radialGradient(
                        listOf(
                            ZiroRed.copy(alpha = 0.34f),
                            EmptyStateGlow.copy(alpha = 0.1f),
                            Color.Transparent,
                        ),
                    ),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (filtered) Icons.Default.Search else Icons.Default.Favorite,
                contentDescription = null,
                modifier = Modifier.size(42.dp),
                tint = ZiroTextPrimary,
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = Lang.t(if (filtered) "Nothing matches yet" else "Your library is ready for music"),
            color = ZiroTextPrimary,
            fontSize = 23.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            lineHeight = 28.sp,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = when {
                query.isNotBlank() -> Lang.t("Try another search or clear the active filter.")
                filtered -> Lang.t("There aren't any saved items in this category.")
                else -> Lang.t("Refresh to sync your saved music from Spotify.")
            },
            color = ZiroTextSecondary,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = if (filtered) onClearFilters else onRefresh,
            shape = LookUi.round(24f),
            colors = ButtonDefaults.buttonColors(containerColor = ZiroRed, contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 13.dp),
        ) {
            Text(
                text = Lang.t(if (filtered) "Clear filters" else "Refresh library"),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
internal fun LibraryErrorState(onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            Lang.t("Couldn't load your library"),
            color = ZiroTextPrimary,
            fontSize = 23.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            Lang.t("Your saved cache is safe. Check your connection and try the sync again."),
            color = ZiroTextSecondary,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onRetry,
            shape = LookUi.round(18f),
            colors = ButtonDefaults.buttonColors(containerColor = ZiroRed),
        ) {
            Text(Lang.t("Try again"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun LibrarySkeleton(grid: Boolean) {
    val clock = rememberStepClock()
    val shimmer = { if (clock == null) 0.5f else 0.28f + 0.44f * clock.sway(920) }
    val baseColor = ZiroSurfaceRaised
    val primaryFill = Modifier.redrawnAlone().drawBehind { drawRect(baseColor.copy(alpha = shimmer())) }
    val secondaryFill = Modifier.redrawnAlone().drawBehind { drawRect(baseColor.copy(alpha = shimmer() * 0.78f)) }

    val style = PageStyles.current
    if (grid) {
        val columns = columnsOnPage(style.columns)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 15.dp, top = 4.dp, end = 15.dp, bottom = bottomChromeInset()),
            verticalArrangement = Arrangement.spacedBy(15.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(columns * 5, contentType = { "skeleton-grid" }) {
                Column {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(style.libraryCovers.outline(13f)).then(primaryFill))
                    if (!style.names) return@Column
                    Spacer(Modifier.height(9.dp))
                    Box(Modifier.fillMaxWidth(0.86f).height(16.dp).clip(LookUi.round(5f)).then(primaryFill))
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth(0.62f).height(12.dp).clip(LookUi.round(4f)).then(secondaryFill))
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = pagePadding(top = 3.dp, bottom = bottomChromeInset(), side = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(8, contentType = { "skeleton-list" }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(rowSizes(style.rows).art).clip(style.libraryCovers.outline(8f)).then(primaryFill))
                    Column(Modifier.padding(start = 14.dp)) {
                        Box(Modifier.width(176.dp).height(18.dp).clip(LookUi.round(5f)).then(primaryFill))
                        Spacer(Modifier.height(9.dp))
                        Box(Modifier.width(112.dp).height(13.dp).clip(LookUi.round(4f)).then(secondaryFill))
                    }
                }
            }
        }
    }
}

private val EmptyStateGlow = Color(0xFF20262B)
