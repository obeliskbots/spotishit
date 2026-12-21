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

package com.music.spotui.stream

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The sources of one song and what each of them returns for it. The song menu opens this as
 * "Sources and quality": every playback and download source is asked for the song as a pinned
 * background request, without playing the result, and the answer is listed with the format,
 * quality and time it took, or the reason the source had no stream. A song can then be pinned
 * to one source before it plays, or downloaded again from one source.
 */
object SongSources {

    /** What one source answered. */
    sealed class State {
        /** The request is running. */
        object Checking : State()

        /**
         * The source returned a stream; [format] describes it, [ms] is the time the answer took and
         * [short] is true when a lossless request got a compressed stream.
         */
        data class Found(val format: String, val ms: Long, val short: Boolean = false) : State()

        /** The source had no stream; [reason] is its own message or the host's. */
        data class Missing(val reason: String, val ms: Long) : State()

        /** The source was not asked, for the reason in [note]. */
        data class NotChecked(val note: String) : State()
    }

    /** One row of the sheet: a source, the switch kind used to pin it, and what it can do. */
    data class Row(
        val providerId: String,
        val name: String,
        /** The pin kind for playback ([PluginRoutes.SourceRow.kind]), or null when the source cannot stream. */
        val kind: String?,
        val canDownload: Boolean,
    )

    /** Longest wait for one source's answer. */
    private const val CHECK_TIMEOUT_MS = 30_000L

    /** Longest reason shown in a row. */
    private const val MAX_REASON = 140

    /** Sources asked at the same time, so a long list does not start every extension at once. */
    internal const val PARALLEL = 3

    /**
     * The tier the sheet asks for: the download quality when it is lossless, so a missing
     * lossless file shows here, otherwise the playback quality.
     */
    fun tier(context: Context): String {
        val download = PluginRoutes.downloadTier(context)
        return if (PluginRoutes.isLosslessTier(download)) download else PluginRoutes.playbackTier(context)
    }

    /** The playback sources in Playback order, then download-only sources in Downloads order. */
    fun rows(context: Context, tier: String): List<Row> {
        val downloads = PluginRoutes.downloadSourceIds(tier)
        val rows = LinkedHashMap<String, Row>()
        for (row in PluginRoutes.sourceRows(context, tier)) {
            rows[row.providerId] = Row(row.providerId, TuneUi.sourceName(row), row.kind, row.providerId in downloads)
        }
        for (id in downloads) {
            if (id !in rows) rows[id] = Row(id, DownloadSources.nameOf(id), kind = null, canDownload = true)
        }
        return rows.values.toList()
    }

    /** Text for a tier, for the sheet's header. */
    fun tierLabel(tier: String): String = when {
        tier.equals(com.music.spotui.plugin.api.PluginContract.Quality.HIRES, ignoreCase = true) -> "Hi-Res"
        PluginRoutes.isLosslessTier(tier) -> "Lossless"
        tier.equals(com.music.spotui.plugin.api.PluginContract.Quality.DATA_SAVER, ignoreCase = true) -> "Data saver"
        else -> "High"
    }

    /** The format of [audio], for example "FLAC 24-bit · 96 kHz", with the source's own quality word. */
    fun formatOf(providerId: String, audio: AudioMetadata?): String {
        if (audio == null) return "Format not reported"
        val source = DownloadSources.Source(
            providerId = providerId,
            name = "",
            // The format rules compare lower-case names; sources report them in either case.
            codec = audio.codec.orEmpty().ifBlank { audio.mimeType.substringAfter('/') }.lowercase(java.util.Locale.ROOT),
            container = audio.container.orEmpty().lowercase(java.util.Locale.ROOT),
            bitDepth = audio.bitDepth,
            sampleRateHz = audio.sampleRateHz,
            kbps = audio.bitrateKbps,
            lossless = audio.lossless,
            savedAt = 0L,
        )
        val format = source.format
        // A source's own label is left out when it only repeats the format ("NoteBurner AAC 256 kbps").
        val label = audio.qualityLabel?.trim()?.takeIf {
            it.isNotEmpty() && !it.endsWith(format, ignoreCase = true) && !format.contains(it, ignoreCase = true)
        }
        return format + (label?.let { " · $it" } ?: "")
    }

    /**
     * A reason short enough for one row: markup from an error page is removed, white space is
     * collapsed and the text is cut at [MAX_REASON] characters.
     */
    fun tidy(reason: String): String {
        val text = reason.replace(Regex("<[^>]*>?"), " ").replace(Regex("\\s+"), " ").trim().trimEnd(':').trim()
        if (text.isEmpty()) return "No reason given"
        return if (text.length <= MAX_REASON) text else text.take(MAX_REASON - 1).trimEnd() + "…"
    }

    /**
     * Asks only [row]'s source for [song] at [tier] and describes the answer. Built-in sources
     * may not take over playback for the request, and any stream descriptors returned are closed.
     */
    suspend fun check(context: Context, song: SongsModel, row: Row, tier: String): State {
        if (row.kind == null) return State.NotChecked("Download only. It can't be checked without downloading.")
        if (row.providerId == ProviderDefaults.DIRECT_ID) {
            return State.NotChecked("Plays through the built-in player, so it can't be checked here.")
        }
        val host = PluginRoutes.host() ?: return State.NotChecked("Extensions are not available.")
        val track = PluginRoutes.descriptor(song, tier, pinned = true)
        val started = System.currentTimeMillis()
        val result = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
            runCatching {
                host.dispatcher.resolvePlayback(
                    track = track,
                    interactiveTap = false,
                    pinnedProviderId = row.providerId,
                    claimBuiltIn = { _, _ -> null },
                )
            }
        } ?: return State.Missing("No answer within ${CHECK_TIMEOUT_MS / 1000} s", System.currentTimeMillis() - started)
        val elapsed = System.currentTimeMillis() - started
        val answer = result.getOrElse { error ->
            return State.Missing(tidy(error.message ?: error.javaClass.simpleName), elapsed)
        }
        return when (answer) {
            is PluginHostResult.Success -> {
                val stream = answer.value.streamResult
                runCatching { stream?.streamFd?.close() }
                runCatching { stream?.introPrefixFd?.close() }
                if (answer.value.providerId != row.providerId) {
                    State.Missing("Answered by ${DownloadSources.nameOf(answer.value.providerId)} instead", elapsed)
                } else {
                    val audio = stream?.audio
                    val short = PluginRoutes.isLosslessTier(tier) && audio != null && !audio.lossless
                    State.Found(formatOf(row.providerId, audio), elapsed, short)
                }
            }
            is PluginHostResult.Failure -> State.Missing(tidy(reasonOf(answer.error, row.providerId)), elapsed)
        }
    }

    /** The most specific message in [error] for [providerId]. */
    private fun reasonOf(error: PluginHostError, providerId: String): String {
        val specific = when (error) {
            is PluginHostError.PinnedUnavailable -> error.causeError?.let { reasonOf(it, providerId) } ?: error.userMessage
            is PluginHostError.AllProvidersFailed ->
                error.attempts.firstOrNull { it.providerId == providerId }?.error?.let { reasonOf(it, providerId) }
            else -> error.userMessage
        }
        return specific?.takeIf { it.isNotBlank() } ?: error.message ?: error.javaClass.simpleName
    }

    /** Pins [song] to the source of [kind] for playback, as This song › Play this song from does. */
    fun pin(context: Context, song: SongsModel, kind: String) {
        Tune.setPin(context, Tune.key(song), kind)
    }

    /** The pin kind of [song], or an empty string for the automatic order. */
    fun pinnedKind(context: Context, song: SongsModel): String = Tune.pin(context, Tune.key(song)).orEmpty()

    /**
     * Downloads [song] again, from [providerId] alone or in the usual Downloads order when it is
     * null. With download extensions the saved file stays until the new file is saved, which then
     * replaces it whatever the two qualities are, so a failed download leaves the song as it was.
     * Without them (the built-in route has no replace step) the saved file is removed first.
     * [done] runs on the main thread with true when a new file was saved.
     */
    fun redownload(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        if (PluginRoutes.downloadRouted()) {
            PluginRoutes.beginRedownload(song.url, providerId)
            SongPlayer.downloadSong(song, app) { ok ->
                PluginRoutes.endRedownload(song.url)
                done(ok)
            }
            return
        }
        val start = { SongPlayer.downloadSong(song, app) { ok -> done(ok) } }
        if (!com.music.spotui.data.preferences.isDownloaded(app, song)) {
            start()
            return
        }
        // The remover asks for the system's approval when the file is in the shared music folder.
        DownloadDeletion.remove(context, { DownloadDeletion.targetsFor(app, listOf(song)) }) {
            if (com.music.spotui.data.preferences.isDownloaded(app, song)) {
                AppNotice.error(Lang.t("Couldn't remove the saved file, so it wasn't downloaded again."))
                done(false)
            } else {
                start()
            }
        }
    }
}

/**
 * The sheet that lists every source of [song] with its answer (see [SongSources]). Each row
 * that can stream offers "Play from this", which pins the song to that source, and each row
 * that can download offers "Download from this". The footer offers "Back to automatic" for a
 * pinned song and "Download again" in the usual order.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SongSourcesSheet(song: SongsModel, context: Context, onDismiss: () -> Unit) {
    val tier = remember { SongSources.tier(context) }
    val rows = remember(song.url) { SongSources.rows(context, tier) }
    val states = remember(song.url) { mutableStateMapOf<String, SongSources.State>() }
    var pinned by remember(song.url) { mutableStateOf(SongSources.pinnedKind(context, song)) }
    var busy by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val saved = remember(song.url, busy) { DownloadSources.get(context, song.url) }
    val downloaded = remember(song.url, busy) { com.music.spotui.data.preferences.isDownloaded(context, song) }

    LaunchedEffect(song.url, run) {
        rows.forEach { states[it.providerId] = SongSources.State.Checking }
        val gate = Semaphore(SongSources.PARALLEL)
        rows.forEach { row ->
            launch {
                val state = gate.withPermit {
                    withContext(Dispatchers.IO) { SongSources.check(context, song, row, tier) }
                }
                states[row.providerId] = state
            }
        }
    }

    fun download(providerId: String?, label: String) {
        if (busy != null) return
        busy = providerId ?: ""
        AppNotice.show(Lang.t("Downloading from") + " " + label)
        SongSources.redownload(context, song, providerId) { ok ->
            busy = null
            if (ok) {
                AppNotice.success(Lang.t("Downloaded from") + " " + label)
            } else {
                AppNotice.error(SongPlayer.lastDownloadError ?: Lang.t("The download didn't finish."))
            }
        }
    }

    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Column(modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 12.dp)) {
                Text(Lang.t("Sources and quality"), color = ZiroTextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.padding(2.dp))
                Text(
                    "${song.title} · ${song.singer}",
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
                Spacer(Modifier.padding(2.dp))
                Text(
                    Lang.t("Each source was asked for") + " " + Lang.t(SongSources.tierLabel(tier)) + ". " +
                        Lang.t("Nothing plays while it checks."),
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                )
                if (saved != null && downloaded) {
                    Spacer(Modifier.padding(4.dp))
                    Text(
                        Lang.t("Saved file") + ": " + saved.label,
                        color = if (saved.checkWarning) Color(0xFFFFB74D) else ZiroTextPrimary,
                        fontSize = 13.sp,
                    )
                }
            }
            HorizontalDivider(color = ZiroSurfaceRaised)
            if (rows.isEmpty()) {
                Text(
                    Lang.t("No sources are installed and switched on."),
                    color = ZiroTextSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp),
                )
            }
            rows.forEach { row ->
                SourceRowView(
                    row = row,
                    state = states[row.providerId] ?: SongSources.State.Checking,
                    pinned = row.kind != null && row.kind == pinned,
                    downloading = busy == row.providerId,
                    downloadEnabled = busy == null,
                    onPlay = row.kind?.let { kind ->
                        {
                            SongSources.pin(context, song, kind)
                            pinned = kind
                            AppNotice.show(Lang.t("Plays from") + " " + row.name + " " + Lang.t("the next time this song starts"))
                        }
                    },
                    onDownload = if (row.canDownload) ({ download(row.providerId, row.name) }) else null,
                )
                HorizontalDivider(color = ZiroSurfaceRaised)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(20.dp, 14.dp),
            ) {
                FooterPill(Lang.t("Check again"), enabled = states.values.none { it is SongSources.State.Checking }) { run++ }
                if (pinned.isNotEmpty()) {
                    FooterPill(Lang.t("Back to automatic")) {
                        SongSources.pin(context, song, "")
                        pinned = ""
                        AppNotice.show(Lang.t("This song uses the usual source order again"))
                    }
                }
                if (PluginRoutes.downloadRouted()) {
                    FooterPill(
                        if (downloaded) Lang.t("Download again") else Lang.t("Download"),
                        enabled = busy == null,
                    ) { download(null, Lang.t("the usual order")) }
                }
            }
            Spacer(Modifier.padding(6.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceRowView(
    row: SongSources.Row,
    state: SongSources.State,
    pinned: Boolean,
    downloading: Boolean,
    downloadEnabled: Boolean,
    onPlay: (() -> Unit)?,
    onDownload: (() -> Unit)?,
) {
    val (dot, line) = when (state) {
        SongSources.State.Checking -> ZiroTextSecondary to Lang.t("Checking…")
        // Amber marks a compressed stream sent for a lossless request.
        is SongSources.State.Found -> (if (state.short) Color(0xFFFFB74D) else Color(0xFF1ED760)) to
            "${state.format} · ${state.ms} ms"
        is SongSources.State.Missing -> Color(0xFFE57373) to "${state.reason} · ${state.ms} ms"
        is SongSources.State.NotChecked -> ZiroTextSecondary.copy(alpha = 0.5f) to Lang.t(state.note)
    }
    Column(modifier = Modifier.fillMaxWidth().padding(20.dp, 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
            Text(row.name, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (pinned) Text(Lang.t("Chosen"), color = AppPalette, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(line, color = ZiroTextSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 18.dp, top = 2.dp))
        if (onPlay != null || onDownload != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(start = 18.dp, top = 8.dp),
            ) {
                if (onPlay != null) FooterPill(Lang.t(if (pinned) "Playing from this" else "Play from this"), enabled = !pinned, onClick = onPlay)
                if (onDownload != null) {
                    FooterPill(
                        Lang.t(if (downloading) "Downloading…" else "Download from this"),
                        enabled = downloadEnabled,
                        onClick = onDownload,
                    )
                }
            }
        }
    }
}

@Composable
private fun FooterPill(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (enabled) ZiroTextPrimary else ZiroTextSecondary.copy(alpha = 0.5f),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(ZiroSurfaceRaised)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
