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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.extensions.StorePalette
import com.music.spotui.ui.extensions.StoreTopBar
import com.music.spotui.ui.window.insidePage

/** Formats a SHA-256 digest as uppercase hexadecimal pairs separated by colons. */
internal fun formattedFingerprint(value: String): String {
    if (value.isBlank()) return Lang.t("Not available")
    return value.uppercase().chunked(2).joinToString(":")
}

/**
 * Page frame of the extension approval and Dangerous Mode pages, in the look of the extension
 * store: the store's black background, its back row and large title. [content] receives the
 * padding that keeps it clear of the system navigation bar.
 */
@Composable
internal fun PluginPage(
    title: String,
    onBack: () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    Column(Modifier.fillMaxSize().background(StorePalette.Background)) {
        StoreTopBar(title = title, onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth().insidePage()) {
            content(WindowInsets.navigationBars.asPaddingValues())
        }
    }
}

/** Standard content padding for a Plugins list. */
internal val PluginPagePadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp)

/** A grouped card in the store's style: rounded corners on the dark group colour. */
@Composable
internal fun PluginCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(StorePalette.Surface, RoundedCornerShape(14.dp))
            .padding(16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

/** Section heading inside a card or page. */
@Composable
internal fun PluginSectionTitle(text: String) {
    Text(
        text = Lang.t(text).uppercase(),
        color = StorePalette.TextSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp),
    )
}

/** Primary body text. */
@Composable
internal fun PluginBody(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = StorePalette.TextPrimary,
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
        color = StorePalette.TextSecondary,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        modifier = modifier,
    )
}

/** Primary action button: a filled pill in the store's accent colour, or in [color]. */
@Composable
internal fun PluginPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = StorePalette.Accent,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = Color.Black,
            disabledContainerColor = StorePalette.Raised,
            disabledContentColor = StorePalette.TextSecondary,
        ),
    ) {
        Text(Lang.t(text), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** Secondary action button: an outlined pill. */
@Composable
internal fun PluginSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = StorePalette.TextPrimary,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        border = androidx.compose.foundation.BorderStroke(1.dp, StorePalette.Outline),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = contentColor,
            disabledContentColor = StorePalette.TextSecondary,
        ),
    ) {
        Text(Lang.t(text), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** Enable switch in the store's colours. */
@Composable
internal fun PluginSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = StorePalette.Accent,
            checkedBorderColor = StorePalette.Accent,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = StorePalette.Raised,
            uncheckedBorderColor = StorePalette.Raised,
        ),
    )
}
