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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The sources one download asks. A source [chosen] for this download is the only one. Otherwise the
 * source [kept] for the song is asked first, by itself, and the usual order follows when it has no
 * file for it, so a song that was saved once is never harder to get than before.
 */
internal class DownloadTurn(private val chosen: String?, kept: String?) {
    /** The single source to ask now, or null for the usual order. */
    var only: String? = chosen ?: kept
        private set

    /** Goes on after a refusal. Returns false when no other source is left to ask. */
    fun next(): Boolean {
        if (chosen != null || only == null) return false
        only = null
        return true
    }
}

/**
 * The sources of one song and what each of them returns for it. The song menu opens this as
 * "Sources and quality": every playback and download source is asked for the song as a pinned
 * background request, without playing the result, and the answer is listed with the format,
 * quality and time it took, or the reason the source had no stream. A song can then be pinned
 * to one source before it plays, or downloaded again from one source, which then stays the first
 * one asked for later downloads of the song.
 */
object SongSources {

    /** What one source answered. */
    sealed class State {
        /** The request is running. */
        object Checking : State()

        /** The source returned a stream; [format] describes it and [ms] is the time the answer took. */
        data class Found(val format: String, val ms: Long) : State()

        /** The source had no stream; [reason] is its own message or the host's. */
        data class Missing(val reason: String) : State()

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

    /** The status number a server answered with, as extensions name it: "Search failed with HTTP 404", "catalogue answered 503". */
    private val SERVER_STATUS = Regex("\\b(?:HTTP|answered) [1-5]\\d\\d\\b")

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

    /**
     * The playback sources in Playback order, then download-only sources in Downloads order. A
     * source that the order of [tier] leaves out, for example one with compressed files at
     * Lossless, can still be chosen for one song.
     */
    fun rows(context: Context, tier: String): List<Row> {
        val downloads = (PluginRoutes.downloadSourceIds(tier) + PluginRoutes.savingSourceIds()).distinct()
        val rows = LinkedHashMap<String, Row>()
        for (row in PluginRoutes.sourceRows(context, tier)) {
            rows[row.providerId] = Row(row.providerId, TuneUi.sourceName(row), row.kind, row.providerId in downloads)
        }
        for (id in downloads) {
            if (id !in rows) rows[id] = Row(id, DownloadSources.nameOf(id), kind = null, canDownload = true)
        }
        return rows.values.toList()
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
        // A label that begins with the format says it in more detail ("ALAC 24-bit · 44.1 kHz").
        if (label != null && label.startsWith(format, ignoreCase = true)) return label
        val name = DownloadSources.nameOf(providerId)
        val news = label?.split(" · ").orEmpty().filterNot { it.equals(name, ignoreCase = true) || format.contains(it, ignoreCase = true) }
        return (listOf(format) + news).joinToString(" · ")
    }

    /** Whether [reason] tells no more than the status number of a server. */
    fun namesServerStatus(reason: String): Boolean = SERVER_STATUS.containsMatchIn(reason)

    /**
     * A reason short enough for one row: markup from an error page is removed, white space is
     * collapsed and the text is cut at [MAX_REASON] characters. A status number of a server means
     * nothing to a listener and stays in the log.
     */
    fun tidy(reason: String): String {
        val text = reason.replace(Regex("<[^>]*>?"), " ").replace(Regex("\\s+"), " ").trim().trimEnd(':').trim()
        if (text.isEmpty()) return "No reason given"
        if (namesServerStatus(text)) return "Not available"
        return if (text.length <= MAX_REASON) text else text.take(MAX_REASON - 1).trimEnd() + "…"
    }

    /**
     * Asks only [row]'s source for [song] at [tier] and describes the answer. Built-in sources
     * may not take over playback for the request, and any stream descriptors returned are closed.
     */
    suspend fun check(context: Context, song: SongsModel, row: Row, tier: String): State {
        if (row.kind == null) return State.NotChecked("Download only")
        // Direct plays through the built-in player, which has no request that only asks.
        if (row.providerId == ProviderDefaults.DIRECT_ID) return State.NotChecked("Not checked")
        val host = PluginRoutes.host() ?: return State.NotChecked("Not checked")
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
        } ?: return State.Missing("No answer within ${CHECK_TIMEOUT_MS / 1000} s")
        val elapsed = System.currentTimeMillis() - started
        val answer = result.getOrElse { error ->
            return State.Missing(tidy(error.message ?: error.javaClass.simpleName))
        }
        return when (answer) {
            is PluginHostResult.Success -> {
                val stream = answer.value.streamResult
                runCatching { stream?.streamFd?.close() }
                runCatching { stream?.introPrefixFd?.close() }
                if (answer.value.providerId != row.providerId) {
                    State.Missing("Answered by ${DownloadSources.nameOf(answer.value.providerId)} instead")
                } else {
                    State.Found(formatOf(row.providerId, stream?.audio), elapsed)
                }
            }
            is PluginHostResult.Failure -> State.Missing(reason(answer.error, row.providerId))
        }
    }

    /** Why [providerId] had nothing, as [error] tells it, in a few words. */
    internal fun reason(error: PluginHostError, providerId: String): String = tidy(reasonOf(error, providerId))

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

    /** The source that later downloads of [song] ask first, or an empty string for the usual order. */
    fun keptDownload(context: Context, song: SongsModel): String = Tune.downloadPin(context, Tune.key(song))

    /** Keeps [providerId] as the first source for later downloads of [song]; null returns to the usual order. */
    fun keepDownload(context: Context, song: SongsModel, providerId: String?) {
        Tune.setDownloadPin(context, Tune.key(song), providerId)
    }

    /**
     * Downloads [song] for the Sources sheet: from [providerId], which is then kept for later
     * downloads of the song, or in the usual order when it is null ("Automatic"). The usual order
     * ends a source kept before, and that happens first, because this download would ask the kept
     * source otherwise. A source that did not save a file is not kept. [start] runs the download.
     */
    internal fun downloadFrom(
        context: Context,
        song: SongsModel,
        providerId: String?,
        start: (done: (Boolean) -> Unit) -> Unit = { done -> redownload(context, song, providerId, done) },
        done: (Boolean) -> Unit,
    ) {
        if (providerId == null) keepDownload(context, song, null)
        start { ok ->
            if (ok && providerId != null) keepDownload(context, song, providerId)
            done(ok)
        }
    }

    /**
     * Downloads [song] again, from [providerId] alone or in the usual Downloads order when it is
     * null. With download extensions the saved file stays until the new file is saved, which then
     * replaces it whatever the two qualities are, so a failed download leaves the song as it was.
     * Without them (the built-in route has no replace step) the saved file is removed first.
     * [done] runs on the main thread with true when a new file was saved.
     */
    fun redownload(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        if (PluginRoutes.downloadRouted(song.url)) {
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
                AppNotice.error(Lang.t("Couldn't replace the download"))
                done(false)
            } else {
                start()
            }
        }
    }
}
