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
package com.music.spotui.ui.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.plugins.ProviderOrderEntry
import com.music.spotui.ui.plugins.ProviderOrderScope
import com.music.spotui.ui.plugins.ProviderOrderStateHolder
import com.music.spotui.ui.plugins.ProviderQualityTiers
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlin.math.roundToInt

/**
 * The play order, inline on the Extensions page: one numbered list of the sources that
 * can play songs. Hold a row (or drag its handle) to move it. The new order is saved for
 * playing at every quality and, for the sources that can download, for downloading too,
 * so there is one order to think about. Separate orders per quality or for downloads stay
 * available behind [onMoreOptions].
 */
@Composable
internal fun PlayOrderCard(
    stateHolder: ProviderOrderStateHolder,
    orderingStore: ProviderOrderingStore,
    installed: List<ExtensionListing>,
    onMoreOptions: () -> Unit,
) {
    LaunchedEffect(stateHolder) { stateHolder.observeChanges() }
    val state by stateHolder.state.collectAsState()
    val source = state.playback.entries.filter { it.enabled || it.isBuiltIn }
    val rows = remember { mutableStateListOf<ProviderOrderEntry>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val haptics = LocalHapticFeedback.current
    val rowHeightPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }

    // Follow the stored order whenever no drag is in progress.
    LaunchedEffect(source.map { it.providerId }) {
        if (draggingId == null) {
            rows.clear()
            rows.addAll(source)
        }
    }

    fun commit() {
        val ids = rows.map { it.providerId }
        applyEverywhere(stateHolder, orderingStore, ids)
    }

    fun dragBy(dy: Float) {
        val id = draggingId ?: return
        dragOffset += dy
        val index = rows.indexOfFirst { it.providerId == id }
        if (index < 0) return
        if (dragOffset > rowHeightPx / 2f && index < rows.lastIndex) {
            rows.add(index + 1, rows.removeAt(index))
            dragOffset -= rowHeightPx
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        } else if (dragOffset < -rowHeightPx / 2f && index > 0) {
            rows.add(index - 1, rows.removeAt(index))
            dragOffset += rowHeightPx
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun start(id: String) {
        draggingId = id
        dragOffset = 0f
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun end() {
        if (draggingId != null) commit()
        draggingId = null
        dragOffset = 0f
    }

    Column {
        Text(
            text = Lang.t("Play order"),
            color = ZiroTextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
        )
        Text(
            text = Lang.t("Spotishit tries these from top to bottom. Hold one to move it."),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(LookUi.round(18f))
                .let { LookUi.bgd(it, com.music.spotui.ui.theme.ZiroSurface.value.toLong(), LookUi.round(18f), 0, null) },
        ) {
            if (rows.isEmpty()) {
                Text(
                    text = Lang.t("Add an extension to choose where songs play from."),
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
            rows.forEachIndexed { index, entry ->
              // Keying by provider keeps the pressed row's gesture alive when it swaps places.
              key(entry.providerId) {
                val dragging = entry.providerId == draggingId
                val listing = installed.firstOrNull { it.id == entry.providerId }
                Box(
                    modifier = Modifier
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragging) dragOffset else 0f
                            scaleX = if (dragging) 1.03f else 1f
                            scaleY = if (dragging) 1.03f else 1f
                        }
                        .then(
                            if (dragging) {
                                Modifier
                                    .shadow(12.dp, LookUi.round(14f))
                                    .clip(LookUi.round(14f))
                                    .background(ZiroSurfaceRaised)
                            } else {
                                Modifier
                            },
                        )
                        .pointerInput(entry.providerId) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { start(entry.providerId) },
                                onDragEnd = { end() },
                                onDragCancel = { end() },
                                onDrag = { change, amount -> change.consume(); dragBy(amount.y) },
                            )
                        },
                ) {
                    PlayOrderRow(
                        number = index + 1,
                        entry = entry,
                        listing = listing,
                        handleModifier = Modifier.pointerInput(entry.providerId) {
                            detectDragGestures(
                                onDragStart = { start(entry.providerId) },
                                onDragEnd = { end() },
                                onDragCancel = { end() },
                                onDrag = { change, amount -> change.consume(); dragBy(amount.y) },
                            )
                        },
                    )
                }
                if (index < rows.lastIndex && !dragging) {
                    Box(
                        Modifier
                            .padding(start = 16.dp + 24.dp + 40.dp + 12.dp)
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .background(ZiroOutline),
                    )
                }
              }
            }
        }
        Text(
            text = Lang.t("More options"),
            color = AppPalette,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .padding(top = 4.dp)
                .quietClick(onClick = onMoreOptions)
                .padding(vertical = 10.dp, horizontal = 2.dp),
        )
    }
}

private val ROW_HEIGHT = 64.dp

@Composable
private fun PlayOrderRow(
    number: Int,
    entry: ProviderOrderEntry,
    listing: ExtensionListing?,
    handleModifier: Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = number.toString(),
            color = if (number == 1) AppPalette else ZiroTextSecondary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(24.dp),
        )
        ExtensionIcon(
            id = entry.providerId,
            name = if (entry.isBuiltIn) Lang.t(entry.displayName) else entry.displayName,
            iconUrl = listing?.iconUrl,
            brandColor = listing?.brandColor ?: AppPalette.toArgb().toLong(),
            size = 40.dp,
            cornerRadius = 10f,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (entry.isBuiltIn) {
                    Lang.t(entry.displayName).substringBefore(" (").trim()
                } else {
                    listing?.name ?: entry.displayName
                },
                color = ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    number == 1 -> Lang.t("Tried first")
                    entry.isBuiltIn -> Lang.t("Built in")
                    else -> listing?.tagline ?: Lang.t("Extension")
                },
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DragHandle(color = ZiroTextSecondary, modifier = handleModifier.padding(4.dp))
    }
}

/**
 * Saves [playbackIds] as the playing order for every quality tier, and the same relative
 * order for downloading (download-capable sources only, others kept at the end).
 */
private fun applyEverywhere(
    holder: ProviderOrderStateHolder,
    store: ProviderOrderingStore,
    playbackIds: List<String>,
) {
    val stored = holder.list(ProviderOrderScope.PLAYBACK).entries.map { it.providerId }
    val fullPlayback = playbackIds + stored.filter { it !in playbackIds }
    val downloads = holder.list(ProviderOrderScope.DOWNLOADS).entries.map { it.providerId }
    val downloadOrder = fullPlayback.filter { it in downloads } + downloads.filter { it !in fullPlayback }
    store.setProviderOrder(ProviderCapability.STREAM, fullPlayback)
    if (downloadOrder.isNotEmpty()) store.setProviderOrder(ProviderCapability.DOWNLOAD, downloadOrder)
    ProviderQualityTiers.all.forEach { tier ->
        store.setProviderOrder(ProviderCapability.STREAM, fullPlayback, tier.value)
        if (downloadOrder.isNotEmpty()) {
            store.setProviderOrder(ProviderCapability.DOWNLOAD, downloadOrder, tier.value)
        }
    }
    holder.refresh()
}
