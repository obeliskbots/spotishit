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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.extensions.ExternalInstallPreview
import com.music.spotui.extensions.ExternalInstallState
import com.music.spotui.extensions.isNewerVersion
import com.music.spotui.stream.Lang
import com.music.spotui.ui.extensions.StorePalette.Accent as AppPalette
import com.music.spotui.ui.extensions.StorePalette.Red as ZiroRed
import com.music.spotui.ui.extensions.StorePalette.Surface as ZiroSurface
import com.music.spotui.ui.extensions.StorePalette.Raised as ZiroSurfaceRaised
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary

/**
 * Themed bottom sheet presented when opening a `.sxt` file or `spotishit://extension/<id>` link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionInstallSheet(
    state: ExternalInstallState,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
    allowHostAccounts: Boolean = false,
    onEnableHostAccountsAndInstall: () -> Unit = onInstall,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    com.music.spotui.ui.components.AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZiroSurface,
        contentColor = ZiroTextPrimary,
        dragHandle = { StoreSheetHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            when (state) {
                is ExternalInstallState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = AppPalette,
                            trackColor = ZiroSurfaceRaised,
                            strokeWidth = 3.dp,
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = Lang.t("Checking extension…"),
                            color = ZiroTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    ExtensionGhostButton(
                        text = Lang.t("Cancel"),
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is ExternalInstallState.Refused -> {
                    RefusedContent(state = state, onDismiss = onDismiss)
                }

                is ExternalInstallState.Ready -> {
                    val needsHostAccountPrompt =
                        state.preview.hostAccounts.isNotEmpty() && !allowHostAccounts
                    ReadyContent(
                        preview = state.preview,
                        installing = false,
                        progress = null,
                        allowHostAccounts = allowHostAccounts,
                        onInstall = if (needsHostAccountPrompt) {
                            onEnableHostAccountsAndInstall
                        } else {
                            onInstall
                        },
                        onDismiss = onDismiss,
                    )
                }

                is ExternalInstallState.Installing -> {
                    ReadyContent(
                        preview = state.preview,
                        installing = true,
                        progress = state.progress,
                        allowHostAccounts = allowHostAccounts,
                        onInstall = {},
                        onDismiss = onDismiss,
                    )
                }

                is ExternalInstallState.Installed -> {
                    ReadyContent(
                        preview = state.preview,
                        installing = false,
                        progress = 1f,
                        allowHostAccounts = allowHostAccounts,
                        onInstall = {},
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun RefusedContent(
    state: ExternalInstallState.Refused,
    onDismiss: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ExtensionIcon(
            id = state.name ?: "extension",
            name = state.name ?: "?",
            iconUrl = state.iconUrl,
            brandColor = state.brandColor,
            size = 54.dp,
            cornerRadius = 14f,
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = state.name ?: Lang.t("This extension can't be installed"),
                color = ZiroTextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = Lang.t("Install extension"),
                color = ZiroTextSecondary,
                fontSize = 12.sp,
            )
        }
    }
    Spacer(Modifier.height(16.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .background(ZiroRed.copy(alpha = 0.14f))
            .padding(14.dp),
    ) {
        Text(
            text = Lang.t(state.reason),
            color = ZiroRed,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 20.sp,
        )
    }
    Spacer(Modifier.height(18.dp))
    ExtensionGhostButton(
        text = Lang.t("Close"),
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadyContent(
    preview: ExternalInstallPreview,
    installing: Boolean,
    progress: Float?,
    allowHostAccounts: Boolean = false,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ExtensionIcon(
            id = preview.id,
            name = preview.name,
            iconUrl = preview.iconUrl,
            brandColor = preview.brandColor,
            size = 64.dp,
            cornerRadius = 16f,
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = preview.name,
                color = ZiroTextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            PublisherBadge(
                publisherName = preview.publisherName,
                publisherKind = preview.publisherKind,
                developerMode = preview.publisherKind == ExtensionPublisherKind.Unverified,
            )
            val meta = buildList {
                if (preview.version.isNotBlank()) add("v${preview.version}")
                formatExtensionSize(preview.sizeBytes)?.let { add(it) }
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (!preview.origin.isNullOrBlank()) {
                Text(
                    text = "${Lang.t("Origin")} · ${preview.origin}",
                    color = ZiroTextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }

    if (preview.tagline.isNotBlank()) {
        Spacer(Modifier.height(12.dp))
        Text(
            text = rememberExtensionTranslations(listOf(preview.tagline), listOf(preview.name)).of(preview.tagline),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }

    if (preview.features.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Text(
            text = Lang.t("What it adds"),
            color = ZiroTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            preview.features.forEach { feature ->
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(ZiroSurfaceRaised)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = featureSheetLabel(feature),
                        color = ZiroTextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    Text(
        text = Lang.t("Sites it can reach"),
        color = ZiroTextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = if (preview.sites.isNotEmpty()) {
            preview.sites.joinToString(", ")
        } else {
            Lang.t("Doesn't reach any external sites")
        },
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )

    if (preview.hostAccounts.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Text(
            text = Lang.t("Accounts it can access"),
            color = ZiroTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = Lang.t("Uses your active Spotify session (read-only) for streams and downloads."),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        if (!allowHostAccounts && !installing) {
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                    .background(Color(0xFFFFB74D).copy(alpha = 0.14f))
                    .padding(12.dp),
            ) {
                Text(
                    text = Lang.format(
                        "Installing {} will automatically turn on \"Allow extensions account credentials\" in Extensions > Advanced so it can use your active Spotify session without another login.",
                        preview.name,
                    ),
                    color = ZiroTextPrimary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }

    val isUpdate = isNewerVersion(preview.version, preview.installedVersion)
    if (preview.installedVersion != null) {
        Spacer(Modifier.height(10.dp))
        val statusMsg = when {
            preview.installedVersion == preview.version -> Lang.t("Already installed")
            isUpdate -> Lang.format("Update to v{}", preview.version)
            else -> Lang.name("v${preview.installedVersion} → v${preview.version}")
        }
        Text(
            text = statusMsg,
            color = AppPalette,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }

    Spacer(Modifier.height(20.dp))
    if (installing) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        ) {
            if (progress != null) {
                CircularProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.size(24.dp),
                    color = AppPalette,
                    trackColor = ZiroSurfaceRaised,
                    strokeWidth = 3.dp,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = AppPalette,
                    trackColor = ZiroSurfaceRaised,
                    strokeWidth = 3.dp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = Lang.t("Installing…"),
                color = ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    } else {
        val actionLabel = if (isUpdate) Lang.format("Update to v{}", preview.version) else Lang.t("Install")
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ExtensionGhostButton(
                text = Lang.t("Cancel"),
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
            ExtensionPillButton(
                text = actionLabel,
                onClick = onInstall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun featureSheetLabel(feature: ExtensionFeature): String = when (feature) {
    ExtensionFeature.Play -> Lang.t("Plays music")
    ExtensionFeature.Download -> Lang.t("Downloads")
    ExtensionFeature.Lyrics -> Lang.t("Lyrics")
    ExtensionFeature.Devices -> Lang.t("Devices")
    ExtensionFeature.Look -> Lang.t("Look")
    ExtensionFeature.Blocks -> Lang.t("Blocks")
}
