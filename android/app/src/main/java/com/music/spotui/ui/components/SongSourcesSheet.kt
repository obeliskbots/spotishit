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

package com.music.spotui.ui.components

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.SongSources
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Stands for the source of a download in the usual order, which names none. */
private const val USUAL_ORDER = ""

/**
 * The sheet that lists the sources of [song] with what each of them has (see [SongSources]).
 *
 * "Automatic" stands for the usual order. A tap on a row chooses it for playing the song, and the
 * check marks the choice. The arrow at the end of a row downloads the song from that source, which
 * later downloads of the song then ask first; it is filled for the source the saved file came from
 * and has the accent for the source that is kept. The arrow in the header asks all sources again.
 * [onDownloaded] runs when a download that was started here saved the song.
 */
@Composable
internal fun SongSourcesSheet(song: SongsModel, context: Context, onDownloaded: () -> Unit = {}, onDismiss: () -> Unit) {
    val tier = remember { SongSources.tier(context) }
    val rows = remember(song.url) { SongSources.rows(context, tier) }
    val states = remember(song.url) { mutableStateMapOf<String, SongSources.State>() }
    var chosen by remember(song.url) { mutableStateOf(SongSources.pinnedKind(context, song)) }
    var kept by remember(song.url) { mutableStateOf(SongSources.keptDownload(context, song)) }
    var busy by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableIntStateOf(0) }
    val saved = remember(song.url, busy) { DownloadSources.get(context, song.url)?.takeIf { isDownloaded(context, song) } }

    LaunchedEffect(song.url, run) {
        rows.forEach { states[it.providerId] = SongSources.State.Checking }
        val gate = Semaphore(SongSources.PARALLEL)
        rows.forEach { row ->
            launch {
                states[row.providerId] = gate.withPermit {
                    withContext(Dispatchers.IO) { SongSources.check(context, song, row, tier) }
                }
            }
        }
    }

    fun choose(kind: String) {
        if (kind == chosen) return
        SongSources.pin(context, song, kind)
        chosen = kind
        if (SongPlayer.currentRequest == song.url) AppNotice.show(Lang.t("Used from the next play"))
    }

    fun download(providerId: String?) {
        if (busy != null) return
        busy = providerId ?: USUAL_ORDER
        SongSources.downloadFrom(context, song, providerId) { ok ->
            busy = null
            kept = SongSources.keptDownload(context, song)
            if (ok) onDownloaded() else AppNotice.error(SongPlayer.lastDownloadError ?: Lang.t("The download didn't finish."))
        }
        kept = SongSources.keptDownload(context, song)
    }

    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = song.coverUri,
                title = song.title,
                subtitle = listOfNotNull(Lang.name(song.singer), saved?.label?.let(Lang::t)).filter { it.isNotBlank() }.joinToString(" · "),
                trailing = {
                    val checking = states.values.any { it is SongSources.State.Checking }
                    SheetAction("Check again", enabled = !checking, onClick = { run++ }) {
                        Icon(Icons.Default.Refresh, Lang.t("Check again"), Modifier.size(24.dp), ZiroTextSecondary)
                    }
                },
            )
        },
    ) {
        SourceRow(
            name = Lang.t("Automatic"),
            detail = null,
            chosen = chosen.isEmpty(),
            onChoose = { choose("") },
            download = SourceDownload(busy == USUAL_ORDER, done = false, kept = false, enabled = busy == null) { download(null) }
                .takeIf { PluginRoutes.downloadRouted() },
        )
        rows.forEach { row ->
            val state = states[row.providerId] ?: SongSources.State.Checking
            SourceRow(
                name = row.name,
                detail = detailOf(state),
                missing = state is SongSources.State.Missing,
                chosen = row.kind != null && row.kind == chosen,
                onChoose = row.kind?.let { kind -> { choose(kind) } },
                download = SourceDownload(
                    running = busy == row.providerId,
                    done = saved?.providerId == row.providerId,
                    kept = row.providerId == kept,
                    enabled = busy == null,
                ) { download(row.providerId) }.takeIf { row.canDownload },
            )
        }
    }
}

/** The line under a source's name: the format and the time the answer took, or why there is none. */
private fun detailOf(state: SongSources.State): String = when (state) {
    SongSources.State.Checking -> Lang.t("Checking…")
    is SongSources.State.Found -> "${state.format} · ${seconds(state.ms)}"
    is SongSources.State.Missing -> Lang.t(state.reason)
    is SongSources.State.NotChecked -> Lang.t(state.note)
}

/** [ms] in seconds with one decimal, for example "1.8 s". */
internal fun seconds(ms: Long): String = String.format(java.util.Locale.ROOT, "%.1f s", ms / 1000f)

/** The download arrow of a row: [running] shows progress in its place, [done] fills it, [kept] gives it the accent. */
private class SourceDownload(val running: Boolean, val done: Boolean, val kept: Boolean, val enabled: Boolean, val start: () -> Unit)

@Composable
private fun SourceRow(
    name: String,
    detail: String?,
    chosen: Boolean,
    onChoose: (() -> Unit)?,
    download: SourceDownload?,
    missing: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onChoose != null) Modifier.clickable(role = Role.RadioButton, onClick = onChoose) else Modifier)
            .heightIn(min = 60.dp)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(Modifier.weight(1f).alpha(if (missing) 0.5f else 1f)) {
            Text(name, color = if (chosen) AppPalette else ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) {
                Text(detail, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chosen) {
            Icon(PlaylistGlyphs.Check, Lang.t("Selected"), Modifier.padding(start = 12.dp).size(22.dp), AppPalette)
        }
        if (download != null) {
            SheetAction("Download", enabled = download.enabled, onClick = download.start) {
                if (download.running) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = AppPalette, strokeWidth = 2.dp)
                } else {
                    Icon(
                        if (download.done) MenuGlyphs.Downloaded else MenuGlyphs.Download,
                        contentDescription = Lang.t("Download"),
                        modifier = Modifier.size(24.dp),
                        tint = if (download.done || download.kept) ZiroRed else ZiroTextSecondary,
                    )
                }
            }
        }
    }
}

/** A 48 dp round touch area around [icon], named [label] for screen readers. */
@Composable
private fun SheetAction(label: String, enabled: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = Lang.t(label), role = Role.Button, onClick = onClick),
    ) { icon() }
}
