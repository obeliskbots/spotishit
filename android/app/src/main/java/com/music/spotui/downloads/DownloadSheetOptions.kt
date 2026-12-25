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
package com.music.spotui.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.setDownloadQuality
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.extensions.LosslessSources
import com.music.spotui.extensions.SourceRules
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.switchRow
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.KitSwitch

/** The options above the songs of the download sheet that apply to [batch] now, from top to bottom. */
@Composable
internal fun downloadOptions(batch: DownloadBatch, totals: DownloadTotals): List<@Composable () -> Unit> {
    val lossless = remember(batch.scanned) {
        runCatching { LosslessSources.active(LosslessSources.Use.DOWNLOAD).any(batch.place::takes) }.getOrDefault(false)
    }
    return buildList {
        if (batch.keepKind != null) add { KeepRow(batch) }
        if (lossless && !batch.removing && batch.upgradeItems.isEmpty() && totals.left + totals.failed > 0) add { BestQualityRow(batch) }
        if (!batch.active && batch.scanned && !batch.removing && totals.left == 0 && batch.losslessSource != null && batch.upgradeOffer > 0) {
            add { LosslessCopiesRow(batch) }
        }
    }
}

/** One option: a mark, a title with a short [note], and what stands at the [end]. */
@Composable
private fun OptionRow(icon: ImageVector, title: String, note: String?, tint: Color, modifier: Modifier, end: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(24.dp), tint)
        Row(Modifier.weight(1f).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            DownloadText(title, 16.sp, Modifier.weight(1f, fill = false), ZiroTextPrimary)
            if (note != null) DownloadText(note, 13.sp, Modifier.padding(start = 8.dp), ZiroTextSecondary)
        }
        end()
    }
}

/** An option that is on or off. */
@Composable
private fun SwitchOption(icon: ImageVector, title: String, note: String?, on: Boolean, change: () -> Unit) = OptionRow(
    icon, Lang.t(title), note?.let(Lang::t),
    tint = if (on) ZiroRed else ZiroTextSecondary,
    modifier = Modifier.clickable(onClick = change).switchRow(on),
) { KitSwitch(on, Modifier.partOfRow(), accent = ZiroRed) }

/** "Keep it downloaded": new songs of the list follow on their own. */
@Composable
private fun KeepRow(batch: DownloadBatch) {
    val inDrive = batch.place == DriveDownloads
    val off = !inDrive && !KeptDownloads.enabled(batch.app)
    SwitchOption(
        icon = if (inDrive) DriveMenuGlyph else MenuGlyphs.Download,
        title = if (inDrive) "Keep it in Drive" else "Keep it downloaded",
        note = "Off in Settings".takeIf { off },
        on = batch.keepWanted,
    ) {
        batch.keepWanted = !batch.keepWanted
        if (batch.started || batch.finished) batch.applyKeep()
    }
}

/**
 * "Best quality": every lossless source is asked and the best file is kept. Turning it on also sets
 * the download quality to Lossless, which the search needs.
 */
@Composable
private fun BestQualityRow(batch: DownloadBatch) {
    val app = batch.app
    var on by remember { mutableStateOf(SourceRules.bestQuality(app) && getDownloadQuality(app) == StreamQuality.LOSSLESS) }
    SwitchOption(Icons.Filled.Star, "Best quality", note = "Slower", on = on) {
        on = !on
        SourceRules.setBestQuality(app, on)
        if (on) setDownloadQuality(app, StreamQuality.LOSSLESS)
    }
}

/**
 * "Get lossless copies": asks the lossless sources for the saved songs that hold compressed audio. A
 * song keeps its file when no lossless copy is found.
 */
@Composable
private fun LosslessCopiesRow(batch: DownloadBatch) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { batch.upgrade() }
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val accent = ZiroRed
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Canvas(Modifier.size(10.dp)) { drawCircle(accent) } }
        DownloadText(Lang.t("Get lossless copies"), 16.sp, Modifier.weight(1f).padding(start = 14.dp), ZiroTextPrimary)
        DownloadText(batch.upgradeOffer.toString(), 16.sp, Modifier.padding(start = 8.dp), accent, FontWeight.Bold)
    }
}
