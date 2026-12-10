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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.ui.plugins.ProviderOrderEntry
import com.music.spotui.ui.plugins.ProviderOrderScope
import com.music.spotui.ui.plugins.ProviderOrderStateHolder
import com.music.spotui.ui.plugins.ProviderQualityTiers
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlin.math.roundToInt

/**
 * Bottom sheet for reordering playback and download sources.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrderSheet(
    stateHolder: ProviderOrderStateHolder?,
    installed: List<ExtensionListing>,
    onToggleExtension: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZiroSurface,
        contentColor = ZiroTextPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 8.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(ZiroOutline),
            )
        },
    ) {
        OrderSheetContent(
            stateHolder = stateHolder,
            installed = installed,
            onToggleExtension = onToggleExtension,
        )
    }
}

@Composable
internal fun OrderSheetContent(
    stateHolder: ProviderOrderStateHolder?,
    installed: List<ExtensionListing>,
    onToggleExtension: (String, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var selectedScope by remember { mutableStateOf(ProviderOrderScope.PLAYBACK) }
    var perQuality by remember { mutableStateOf(false) }

    if (stateHolder != null) {
        LaunchedEffect(stateHolder) { stateHolder.openDownloadsOn(PluginRoutes.downloadTier(context)) }
        LaunchedEffect(stateHolder) { stateHolder.observeChanges() }
    }

    val orderState = stateHolder?.state?.collectAsState()?.value
    val byId = remember(installed) { installed.associateBy { it.id } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
    ) {
        Text(
            text = Lang.t("Order of sources"),
            color = ZiroTextPrimary,
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold,
            ),
        )
        Text(
            text = Lang.t("Spotishit tries them top to bottom and moves on if one can't play."),
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp),
        )

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .background(ZiroSurfaceRaised)
                .padding(4.dp),
        ) {
            listOf(
                ProviderOrderScope.PLAYBACK to Lang.t("Playing"),
                ProviderOrderScope.DOWNLOADS to Lang.t("Downloading"),
            ).forEach { (scope, label) ->
                val active = selectedScope == scope
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(CircleShape)
                        .background(if (active) AppPalette else Color.Transparent)
                        .quietClick(role = Role.Tab) { selectedScope = scope },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (active) ZiroBackground else ZiroTextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        val currentList = when (selectedScope) {
            ProviderOrderScope.PLAYBACK -> orderState?.playback
            ProviderOrderScope.DOWNLOADS -> orderState?.downloads
        }

        if (perQuality && currentList != null && stateHolder != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProviderQualityTiers.all.forEach { tier ->
                    val selected = tier.value == currentList.selectedTier
                    FilterChip(
                        selected = selected,
                        onClick = { stateHolder.setTier(selectedScope, tier.value) },
                        label = {
                            Text(
                                text = Lang.t(tier.labelKey),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AppPalette,
                            selectedLabelColor = ZiroBackground,
                            labelColor = ZiroTextSecondary,
                            containerColor = ZiroSurfaceRaised,
                        ),
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        val entries = currentList?.entries ?: fallbackEntries(installed, selectedScope)
        entries.forEachIndexed { index, entry ->
            if (index > 0) ExtensionDivider()
            val listing = byId[entry.providerId]
            OrderRow(
                index = index,
                count = entries.size,
                entry = entry,
                listing = listing,
                onToggle = { enabled ->
                    if (!entry.isBuiltIn) {
                        onToggleExtension(entry.providerId, enabled)
                    }
                },
                onMove = { from, to ->
                    stateHolder?.move(selectedScope, from, to)
                },
            )
        }

        Spacer(Modifier.height(8.dp))
        ExtensionDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .quietClick(role = Role.Switch) { perQuality = !perQuality }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = Lang.t("Different order per quality"),
                color = ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            ExtensionSwitch(
                checked = perQuality,
                onCheckedChange = { perQuality = it },
            )
        }
    }
}

@Composable
private fun OrderRow(
    index: Int,
    count: Int,
    entry: ProviderOrderEntry,
    listing: ExtensionListing?,
    onToggle: (Boolean) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
) {
    val density = LocalDensity.current
    val rowHeight = with(density) { 64.dp.toPx() }
    var dragOffset by remember(entry.providerId) { mutableFloatStateOf(0f) }
    var dragging by remember(entry.providerId) { mutableStateOf(false) }

    val signedOut = listing?.account is ExtensionAccount.SignedOut
    val subtitle = when {
        entry.isBuiltIn -> Lang.t("Built in")
        signedOut -> Lang.t("Skipped until you sign in")
        !entry.enabled -> Lang.t("Off")
        !entry.approved -> Lang.t("Needs approval")
        else -> listing?.tagline?.ifBlank { Lang.t("Ready") } ?: Lang.t("Ready")
    }
    val subtitleColor = if (signedOut && !entry.isBuiltIn) extensionWarningColor() else ZiroTextSecondary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer {
                translationY = dragOffset
                shadowElevation = if (dragging) 8f else 0f
            }
            .pointerInput(entry.providerId, index, count, rowHeight) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { dragging = true },
                    onDragCancel = {
                        dragging = false
                        dragOffset = 0f
                    },
                    onDragEnd = {
                        val target = (index + (dragOffset / rowHeight).roundToInt())
                            .coerceIn(0, (count - 1).coerceAtLeast(0))
                        dragging = false
                        dragOffset = 0f
                        if (target != index) onMove(index, target)
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        dragOffset += amount.y
                    },
                )
            }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = (index + 1).toString(),
            color = ZiroTextSecondary,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            modifier = Modifier.width(22.dp),
        )
        ExtensionIcon(
            id = entry.providerId,
            name = if (entry.isBuiltIn) Lang.t(entry.displayName) else entry.displayName,
            iconUrl = listing?.iconUrl,
            brandColor = if (entry.isBuiltIn) AppPalette.toArgb().toLong() else listing?.brandColor,
            size = 36.dp,
            cornerRadius = 10f,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (entry.isBuiltIn) Lang.t(entry.displayName) else entry.displayName,
                color = ZiroTextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
            Text(
                text = subtitle,
                color = subtitleColor,
                fontSize = 12.sp,
            )
        }
        ExtensionSwitch(
            checked = entry.enabled,
            onCheckedChange = onToggle,
            enabled = !entry.isBuiltIn,
        )
        Spacer(Modifier.width(8.dp))
        val dragDesc = Lang.t("Reorder") + " " + entry.displayName
        DragHandle(
            color = ZiroTextSecondary,
            modifier = Modifier
                .semantics { contentDescription = dragDesc }
                .padding(horizontal = 6.dp, vertical = 8.dp),
        )
    }
}

private fun fallbackEntries(
    installed: List<ExtensionListing>,
    scope: ProviderOrderScope,
): List<ProviderOrderEntry> {
    val direct = ProviderOrderEntry(
        providerId = ProviderOrderStateHolder.DIRECT_PROVIDER_ID,
        displayName = ProviderOrderStateHolder.DIRECT_DISPLAY_NAME,
        isBuiltIn = true,
        enabled = true,
        approved = true,
    )
    val feature = when (scope) {
        ProviderOrderScope.PLAYBACK -> com.music.spotui.extensions.ExtensionFeature.Play
        ProviderOrderScope.DOWNLOADS -> com.music.spotui.extensions.ExtensionFeature.Download
    }
    val extensions = installed
        .filter { feature in it.features }
        .map {
            ProviderOrderEntry(
                providerId = it.id,
                displayName = it.name,
                isBuiltIn = false,
                enabled = it.enabled,
                approved = true,
            )
        }
    return listOf(direct) + extensions
}
