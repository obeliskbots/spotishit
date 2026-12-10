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
package com.music.spotui.ui.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.extensions.extensionWarningColor
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** Formats a SHA-256 digest as uppercase hexadecimal pairs separated by colons. */
internal fun formattedFingerprint(value: String): String {
    if (value.isBlank()) return Lang.t("Not available")
    return value.uppercase().chunked(2).joinToString(":")
}

/** Returns a localized status label. */
@Composable
internal fun pluginStatusLabel(status: PluginListStatus): String = Lang.t(
    when (status) {
        PluginListStatus.ENABLED -> "Enabled"
        PluginListStatus.DISABLED -> "Disabled"
        PluginListStatus.NEEDS_APPROVAL -> "Needs approval"
        PluginListStatus.INCOMPATIBLE_API -> "Incompatible API version"
        PluginListStatus.SIGNATURE_CHANGED -> "Signature changed"
        PluginListStatus.UNAVAILABLE -> "Unavailable"
    },
)

/** Returns a localized execution-mode label. */
@Composable
internal fun pluginModeLabel(mode: PluginRuntimeMode): String = Lang.t(
    when (mode) {
        PluginRuntimeMode.SANDBOXED -> "Sandboxed"
        PluginRuntimeMode.DANGEROUS_MODE -> "Dangerous mode"
        PluginRuntimeMode.DANGEROUS_MODE_PENDING -> "Dangerous mode requested"
    },
)

/** Status colour used by pills and labels. */
internal fun pluginStatusColor(status: PluginListStatus): Color = when (status) {
    PluginListStatus.ENABLED -> AppPalette
    PluginListStatus.DISABLED -> ZiroTextSecondary
    PluginListStatus.NEEDS_APPROVAL -> extensionWarningColor()
    PluginListStatus.SIGNATURE_CHANGED -> ZiroRed
    PluginListStatus.INCOMPATIBLE_API -> ZiroRed
    PluginListStatus.UNAVAILABLE -> ZiroTextSecondary
}

/** Page frame shared by every standalone Plugins screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginPage(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = ZiroBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        color = ZiroTextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = Lang.t("Back"),
                        tint = ZiroTextPrimary,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .size(26.dp)
                            .clickable(onClick = onBack),
                    )
                },
                actions = { actions() },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ZiroBackground),
            )
        },
    ) { padding -> content(padding) }
}

/** Standard content padding for a Plugins list. */
internal val PluginPagePadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp)

/** A themed card used for grouped plugin content. */
@Composable
internal fun PluginCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = LookUi.round(18f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .let { LookUi.bgd(it, ZiroSurface.value.toLong(), shape, 0, null) }
            .padding(16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

/** Section heading inside a card or page. */
@Composable
internal fun PluginSectionTitle(text: String) {
    Text(
        text = Lang.t(text),
        color = ZiroTextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

/** Primary body text. */
@Composable
internal fun PluginBody(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = ZiroTextPrimary,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        modifier = modifier,
    )
}

/** Secondary explanatory text. */
@Composable
internal fun PluginMuted(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        modifier = modifier,
    )
}

/** Small rounded status or marker label. */
@Composable
internal fun PluginPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** First-provider marker. */
@Composable
internal fun PluginFirstMarker() {
    PluginPill(Lang.t("First"), AppPalette)
}

/** Primary action button. */
@Composable
internal fun PluginPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = AppPalette,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = LookUi.round(14f),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = ZiroBackground,
            disabledContainerColor = ZiroSurfaceRaised,
            disabledContentColor = ZiroTextSecondary,
        ),
    ) {
        Text(Lang.t(text), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

/** Secondary action button. */
@Composable
internal fun PluginSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = ZiroTextPrimary,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = LookUi.round(14f),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = contentColor,
            disabledContentColor = ZiroTextSecondary,
        ),
    ) {
        Text(Lang.t(text), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

/** Themed enable switch. */
@Composable
internal fun PluginSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = ZiroBackground,
            checkedTrackColor = AppPalette,
            uncheckedThumbColor = ZiroTextSecondary,
            uncheckedTrackColor = ZiroSurfaceRaised,
        ),
    )
}

/** Thin divider matching the card outline. */
@Composable
internal fun PluginDivider() {
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ZiroOutline.copy(alpha = 0.65f)),
    )
}

/** Circular index badge used by provider order rows. */
@Composable
internal fun PluginIndexBadge(index: Int) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .background(ZiroSurfaceRaised, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = (index + 1).toString(),
            color = ZiroTextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Row layout used for a labelled value in the detail screen. */
@Composable
internal fun PluginFactRow(label: String, value: String) {
    Column(Modifier.padding(vertical = 7.dp)) {
        Text(
            text = Lang.t(label),
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            color = ZiroTextPrimary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}


