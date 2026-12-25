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
package com.music.spotui.quality

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.drive.DriveCopies
import com.music.spotui.lossless.LosslessCheck
import com.music.spotui.stream.NbStream
import com.music.spotui.stream.PlaybackSourceLabel
import com.music.spotui.ui.components.visibleDelay

/** The decoded format as the badge reads it; [sample] is null while it is unknown. */
private data class FormatFacts(val sample: String?, val bits: Int, val rate: Int, val kbps: Int)

private fun formatFacts(): FormatFacts =
    PlaybackSourceLabel.facts()?.let { FormatFacts(it.sample, it.bits, it.rate, it.kbps) } ?: FormatFacts(null, 0, 0, 0)

/** How often, and how many times, the badge reads the player's format after the source changes. */
private const val FORMAT_READ_MS = 1_000L
private const val FORMAT_READS = 10

/** Where the song that plays now lies, and the source it once came from when it is a saved copy. */
private class Origin(val place: QualityPlace, val source: String?, val fromLossy: Boolean)

private fun originOf(context: Context, source: String): Origin {
    val key = SongPlayer.playingCacheKey
    val inDrive = key?.let { DriveCopies.under(context, it) }
    if (inDrive != null) return Origin(QualityPlace.DRIVE, inDrive.source, fromLossy = false)
    // A stream that is played again from the cache has the same name inside the player.
    if (source != DOWNLOADED || SongPlayer.displaySourceLabel(source) != null) return Origin(QualityPlace.STREAM, null, false)
    val saved = DownloadSources.get(context, SongPlayer.currentRequest)
    return Origin(QualityPlace.PHONE, saved?.name, saved?.fromLossyStream == true)
}

private const val DOWNLOADED = "Downloaded"

/**
 * The quality badge of the song [songId] that plays from [source]: the quality, where the song lies
 * when that is Google Drive or a download, and its source in that source's colour. Codec, bit depth and
 * the lossless check's details are in Stats for nerds. [quality] is what the source calls its quality; it
 * counts until the player's own format is known.
 */
@Composable
fun PlayingQuality(songId: Int, source: String, quality: String, modifier: Modifier = Modifier) {
    if (source.isBlank()) return
    val context = LocalContext.current
    val label = NbStream.label(source) ?: source
    val verdict = LosslessCheck.current.value
    // The player's format is read again for a few seconds after the song or its source changes,
    // because it becomes known only once audio is decoded.
    var format by remember(songId, source, quality) { mutableStateOf(formatFacts()) }
    LaunchedEffect(songId, source, quality) {
        repeat(FORMAT_READS) {
            visibleDelay(FORMAT_READ_MS)
            val next = formatFacts()
            if (next != format) format = next
        }
    }
    val downloads = DownloadSources.revision.intValue
    val origin = remember(songId, source, quality, format, downloads, SongPlayer.playingCacheKey) { originOf(context, source) }
    val lossyStream = QualityBadges.isLossyStream(
        source, replayCopy = SongPlayer.displaySourceLabel(source) != null, savedFromLossy = origin.fromLossy,
    )
    val tier = QualityBadges.tier(format.sample, format.bits, format.rate, format.kbps, quality, verdict, lossyStream)
    val chosen by SourceColors.chosen.collectAsState()
    val sources by SourceColors.sources.collectAsState()
    val name = origin.source?.ifBlank { null } ?: when (origin.place) {
        QualityPlace.DRIVE -> "Google Drive"
        else -> if (label == "YouTube") "Streamed" else label
    }
    QualityBadge(
        tier = tier,
        mark = QualityBadges.mark(tier, verdict),
        source = name,
        color = Color(SourceColors.forSource(name, chosen, sources, saved = origin.place != QualityPlace.STREAM)),
        modifier = modifier,
        place = origin.place,
    )
}
