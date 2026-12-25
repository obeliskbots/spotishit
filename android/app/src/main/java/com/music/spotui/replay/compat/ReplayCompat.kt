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
package com.music.spotui.replay.compat

import android.content.Context
import android.content.res.Resources
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.haptic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/**
 * The track shape that the Replay code adapted from BitChord works with.
 *
 * [videoId] is the stable key a track is counted under: the Spotify track id when the
 * track has one, otherwise the player's own id or address. [durationMs] carries the
 * catalog length so a play can be judged before the decoder reports one.
 */
@Serializable
data class Song(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationText: String? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val localUri: String? = null,
    val durationMs: Long = 0L,
    /** The first artist of [artist], when the catalog named the artists one by one. */
    val leadArtist: String? = null,
)

/** Artwork sizes requested for chart rows, cards and page headers. */
const val ROW_ART_PX = 160
const val CARD_ART_PX = 480
const val HEADER_ART_PX = 720

/**
 * Returns an address for this artwork at about [px] pixels. Spotify image addresses name
 * their size in a fixed prefix, so the nearest published size is chosen; any other
 * address is returned unchanged.
 */
fun String?.artworkAt(px: Int): String? {
    val url = this ?: return null
    val match = SPOTIFY_SIZE.find(url) ?: return url
    val size = when {
        px <= 64 -> "4851"
        px <= 300 -> "1e02"
        else -> "b273"
    }
    return url.replaceRange(match.groups[2]!!.range, size)
}

/** As [String.artworkAt], for the track's own artwork. */
fun Song.artworkAt(px: Int): String? = thumbnailUrl.artworkAt(px)

/** A Spotify track id inside a player query (`spotify:track:<id>`) or a track link. */
private val SPOTIFY_TRACK_URL = Regex("(?:spotify:track:|open\\.spotify\\.com/track/)([0-9A-Za-z]{22})")

private val SPOTIFY_SIZE = Regex("(ab67616d0000)(b273|1e02|4851)")

/** The track's length in milliseconds, from [Song.durationMs] or its `M:SS` text. */
fun Song.durationMillis(): Long = durationMs.takeIf { it > 0 } ?: durationText.durationMillis()

/** Parses an `M:SS` or `H:MM:SS` length, or returns 0 when the text is not one. */
fun String?.durationMillis(): Long {
    val parts = this?.trim()?.split(':')?.map { it.toLongOrNull() ?: return 0L } ?: return 0L
    if (parts.isEmpty() || parts.size > 3) return 0L
    return parts.fold(0L) { total, part -> total * 60 + part } * 1000L
}

/** Formats a length in milliseconds as `M:SS`, or null when it is unknown. */
fun durationText(ms: Long): String? {
    if (ms <= 0) return null
    val seconds = ms / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** Whether this entry counts as a song: not a live radio station, an audiobook chapter or a podcast episode. */
fun SongsModel.isSong(): Boolean =
    !RadioDirectory.isRadio(url) && !FreeAudiobooks.isChapter(url) && !EpisodeDownloads.isEpisode(url)

/**
 * Converts a player queue entry to the Replay track shape. Returns null for entries with
 * no title, which the player uses while a track is still loading, and for what is no song.
 */
fun SongsModel.toReplaySong(): Song? {
    if (title.isBlank() || !isSong()) return null
    val key = spotifyTrackId.takeIf { it.isNotBlank() }
        ?: SPOTIFY_TRACK_URL.find(url)?.groupValues?.get(1)
        ?: url.takeIf { it.isNotBlank() }
        ?: "track:$id"
    val local = url.takeIf { it.startsWith("content://") || it.startsWith("file://") }
    return Song(
        videoId = key,
        title = title,
        artist = singer,
        thumbnailUrl = coverUri.takeIf { it.isNotBlank() },
        durationText = durationText(durationMs.toLong()),
        albumName = album.takeIf { it.isNotBlank() },
        localUri = local,
        durationMs = durationMs.toLong(),
    )
}

/** The brand red used for rank badges. */
val AccentRed = Color(0xFFE5484D)

/** The horizontal page margin used by the Replay page. */
val PAGE_GUTTER = 16.dp

/**
 * Icons used by the Replay pages. Play and the chevron come from the core Material set; the
 * others are drawn here from the Material Symbols outlines (Apache License 2.0), because the
 * app does not include the extended icon library.
 */
object ReplayIcons {
    val Play: ImageVector get() = Icons.Rounded.PlayArrow
    val ChevronRight: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardArrowRight
    val Clock: ImageVector by lazy {
        icon("Clock", "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm0.5-13H11v6l5.25 3.15 0.75-1.23-4.5-2.67z")
    }
    val Share: ImageVector by lazy {
        icon("Share", "M16 5l-1.42 1.42-1.59-1.59V16h-1.98V4.83L9.42 6.42 8 5l4-4 4 4zm4 5v11c0 1.1-0.9 2-2 2H6c-1.11 0-2-0.9-2-2V10c0-1.11 0.89-2 2-2h3v2H6v11h12V10h-3V8h3c1.1 0 2 0.89 2 2z")
    }
    val Download: ImageVector by lazy {
        icon("Download", "M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z")
    }
    val VolumeUp: ImageVector by lazy {
        icon("VolumeUp", "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-0.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89 0.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-0.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z")
    }
    val VolumeOff: ImageVector by lazy {
        icon("VolumeOff", "M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c0.03-0.2 0.05-0.41 0.05-0.63zm2.5 0c0 0.94-0.2 1.82-0.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89 0.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-0.67 0.52-1.42 0.93-2.25 1.18v2.06c1.38-0.31 2.63-0.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z")
    }
    val Sparkle: ImageVector by lazy {
        icon("Sparkle", "M19 9l1.25-2.75L23 5l-2.75-1.25L19 1l-1.25 2.75L15 5l2.75 1.25L19 9zm-7.5 0.5L9 4 6.5 9.5 1 12l5.5 2.5L9 20l2.5-5.5L17 12l-5.5-2.5zM19 15l-1.25 2.75L15 19l2.75 1.25L19 23l1.25-2.75L23 19l-2.75-1.25L19 15z")
    }

    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = com.music.spotui.ui.components.svgPathNodes(path), fill = SolidColor(Color.Black))
            .build()
}

/** Reads a string resource and passes it through the app language tables. */
@Composable
fun trs(@StringRes id: Int, vararg args: Any): String = translated(stringResource(id), args)

/** Reads a plural resource and passes it through the app language tables. */
@Composable
fun trp(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    translated(pluralStringResource(id, count), args)

/** [Context.getString] passed through the app language tables. */
fun Context.tString(@StringRes id: Int, vararg args: Any): String = translated(getString(id), args)

/** [Resources.getQuantityString] passed through the app language tables. */
fun Resources.tQuantity(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    translated(getQuantityString(id, count), args)

/** A place for a value in an Android string resource, such as `%1$s`. */
private val RESOURCE_VALUE = Regex("""%(?:\d\$)?[sd]""")

/** The translation of [resource], whose places are written `{}` in the language tables, with [args] filled in. */
private fun translated(resource: String, args: Array<out Any>): String =
    Lang.format(RESOURCE_VALUE.replace(resource, "{}"), *args)

/** Shows an image from an address, file or content URI, cropped like the Coil original. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun AsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    alignment: Alignment = Alignment.Center,
    alpha: Float = 1f,
) {
    GlideImage(
        model = model,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        alignment = alignment,
        alpha = alpha,
    )
}

/** The short vibrations Replay plays on page turns and on the final slide. */
enum class Haptic { Tick, Tap, Slam }

/** Plays [Haptic] patterns through the view's own haptic feedback, which honours system settings. */
class Haptics internal constructor(private val view: android.view.View) {
    fun play(haptic: Haptic) {
        val constant = when (haptic) {
            Haptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.Tap -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Slam -> HapticFeedbackConstants.LONG_PRESS
        }
        view.haptic(constant)
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

/**
 * Whether motion should be kept to a minimum. Follows the system animation scale, which is
 * where Android's "Remove animations" accessibility switch lands.
 */
object ReplayMotion {
    private val state = MutableStateFlow(false)
    val reduceAnimation: StateFlow<Boolean> = state.asStateFlow()

    fun refresh(context: Context) {
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        state.value = scale == 0f
    }
}

/** One timed lyric line, as the Replay best-part finder reads it. */
data class LyricLine(val timeMs: Long, val text: String, val isGap: Boolean = false)
