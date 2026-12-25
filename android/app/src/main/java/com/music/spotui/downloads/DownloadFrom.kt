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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.extensions.ExtensionIcons
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.extensions.ExtensionIcon
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The menu of [item]: its removal when it is saved, and the sources that it can be downloaded from. A
 * tap on one gets the song from there at once, and "Automatic" stands for the usual order. The check
 * marks the source of the saved file ([saved]), and each row tells why its source had no file of the
 * song the last time it was asked.
 */
@Composable
internal fun DownloadFromSheet(batch: DownloadBatch, item: DownloadBatch.Item, saved: DownloadSources.Source?, onDismiss: () -> Unit) {
    val song = item.song
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            val file = saved?.takeIf { item.saved }
            MenuSheetHeader(
                cover = song.coverUri,
                title = song.title,
                subtitle = listOfNotNull(Lang.name(song.singer), file?.label?.let(Lang::t)).filter { it.isNotBlank() }.joinToString(" · "),
            )
        },
    ) { DownloadFromRows(batch, item, saved, onDismiss) }
}

/** The rows of the sheet. [onDone] is called after one was chosen. */
@Composable
internal fun DownloadFromRows(batch: DownloadBatch, item: DownloadBatch.Item, saved: DownloadSources.Source?, onDone: () -> Unit) {
    val rests = remember { batch.place.rests }?.collectAsState()?.value
    val choices = remember(item, rests) { batch.place.choices(batch.app, item.song) }
    val refusals = batch.place.board.refusals(item.url)
    fun from(providerId: String?) {
        batch.from(item, providerId)
        onDone()
    }
    val screen = LocalContext.current
    Column {
        if (item.saved) ChoiceRow(
            icon = {
                val inDrive = batch.place == DriveDownloads
                Icon(if (inDrive) DriveMenuGlyph else MenuGlyphs.Downloaded, contentDescription = null, Modifier.size(32.dp).padding(3.dp), ZiroRed)
            },
            name = Lang.t(if (batch.place == DriveDownloads) "Remove from Drive" else "Remove download"),
            detail = null,
            current = false,
        ) {
            batch.remove(item, screen)
            onDone()
        }
        DownloadText(
            Lang.t("Download from"), 14.sp, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp),
            ZiroTextSecondary, FontWeight.Bold,
        )
        ChoiceRow(
            icon = { Icon(MenuGlyphs.Download, contentDescription = null, Modifier.size(32.dp).padding(3.dp), ZiroTextSecondary) },
            name = Lang.t("Automatic"),
            detail = null,
            current = false,
        ) { from(null) }
        for (choice in choices) ChoiceRow(
            icon = {
                val context = LocalContext.current
                val icon = remember(choice.providerId) { ExtensionIcons.address(context, choice.providerId) }
                ExtensionIcon(choice.name, icon, brandColor = null, size = 32.dp, id = choice.providerId)
            },
            name = choice.name,
            detail = detailOf(choice, refusals[choice.providerId]),
            current = item.saved && saved?.providerId == choice.providerId,
        ) { from(choice.providerId) }
    }
}

/** The quality of [choice], then the time it still takes no requests, or why it had no file ([refusal]). */
@Composable
private fun detailOf(choice: SourceChoice, refusal: String?): AnnotatedString {
    val more = when {
        choice.restsUntilMs > System.currentTimeMillis() -> timeUntil(choice.restsUntilMs)
        else -> refusal?.let(Lang::t)
    }
    return buildAnnotatedString {
        if (choice.lossless) withStyle(SpanStyle(color = DownloadColors.Accent)) { append("● ") }
        append(Lang.t(if (choice.lossless) "Lossless" else "Lossy"))
        if (more != null) append(" · $more")
    }
}

@Composable
private fun ChoiceRow(icon: @Composable () -> Unit, name: String, detail: AnnotatedString?, current: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .choice(current)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        icon()
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            DownloadText(name, 16.sp, color = ZiroTextPrimary)
            if (detail != null) DownloadText(detail, 13.sp, color = ZiroTextSecondary, maxLines = 3)
        }
        if (current) Icon(PlaylistGlyphs.Check, contentDescription = null, Modifier.padding(start = 12.dp).size(22.dp), ZiroRed)
    }
}
