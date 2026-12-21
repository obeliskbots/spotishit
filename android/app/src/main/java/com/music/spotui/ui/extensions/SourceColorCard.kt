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

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.quality.QualityBadge
import com.music.spotui.quality.QualityMark
import com.music.spotui.quality.QualityTier
import com.music.spotui.quality.SourceColors

/**
 * Picks the colour an extension's name has in Now Playing's quality badge. The card shows the
 * badge as it will look, with no other text, and a row of colours: the extension's own default
 * first, then [SourceColors.PALETTE].
 */
@Composable
internal fun SourceColorCard(listing: ExtensionListing, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val chosen by SourceColors.chosen.collectAsState()
    val default = SourceColors.defaultFor(listing.brandColor)
    val current = SourceColors.forExtension(listing.id, listing.brandColor, chosen)
    val picked = chosen[listing.id]
    ExtensionCard(modifier = modifier, padding = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            QualityBadge(
                tier = if (listing.lossless) QualityTier.LOSSLESS else QualityTier.HIGH,
                mark = if (listing.lossless) QualityMark.VERIFIED else QualityMark.NONE,
                source = listing.name,
                color = Color(current),
                fontSize = 15.sp,
                modifier = Modifier.padding(start = 2.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                Swatch(default, selected = picked == null) { SourceColors.set(context, listing.id, null) }
                SourceColors.PALETTE.filter { it != default }.forEach { color ->
                    Swatch(color, selected = picked == color) { SourceColors.set(context, listing.id, color) }
                }
            }
        }
    }
}

/** One colour to pick; the picked one wears a ring. */
@Composable
private fun Swatch(color: Long, selected: Boolean, onClick: () -> Unit) {
    val ring by animateDpAsState(if (selected) 2.5.dp else 0.dp, tween(180), label = "swatchRing")
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            // A border of width zero still draws a hairline, so it is left out until the ring shows.
            .then(if (ring > 0.dp) Modifier.border(ring, Color.White, CircleShape) else Modifier)
            .quietClick(role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = "#" + (color and 0xFFFFFF).toString(16).padStart(6, '0')
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(if (selected) 24.dp else 30.dp)
                .clip(CircleShape)
                .background(Color(color)),
        )
    }
}
