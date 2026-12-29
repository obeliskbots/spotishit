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

package com.music.spotui.ui.notification

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.music.spotui.auto.CarQueue
import com.music.spotui.stream.NowArtwork

/** The address of a cover as the session names it: a file address for a path, or null without a cover. */
internal fun normalizeSessionArtworkUriString(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return if (trimmed.startsWith("/")) "file://$trimmed" else NowArtwork.normalize(trimmed)
}

internal fun normalizeSessionArtworkUri(raw: String?): Uri? =
    normalizeSessionArtworkUriString(raw)?.let(Uri::parse)

/** The texts and the cover that the session shows; [clearArtworkData] tells that an attached cover belongs to another song. */
internal data class SessionMetadataFields(
    val title: String?,
    val artist: String?,
    val album: String?,
    val artworkUriString: String?,
    val clearArtworkData: Boolean,
)

/** Joins what the player knows of its item (base) with the song that the app shows, which counts more. */
internal fun computeMergedSessionMetadata(
    baseTitle: String?,
    baseArtist: String?,
    baseAlbum: String?,
    baseArtworkUri: String?,
    title: String,
    artist: String,
    album: String,
    coverUri: String,
): SessionMetadataFields {
    val cleanTitle = title.trim()
    val cleanArtist = artist.trim()
    val cleanAlbum = album.trim()
    val stateArtwork = normalizeSessionArtworkUriString(coverUri)
    val cleanBaseTitle = baseTitle?.trim().orEmpty()
    val trackChanged = (cleanTitle.isNotEmpty() && cleanBaseTitle.isNotEmpty() && cleanBaseTitle != cleanTitle) ||
        (cleanArtist.isNotEmpty() && !baseArtist.isNullOrBlank() && baseArtist.trim() != cleanArtist) ||
        (cleanAlbum.isNotEmpty() && !baseAlbum.isNullOrBlank() && baseAlbum.trim() != cleanAlbum)
    val resolvedArtwork = when {
        stateArtwork != null -> stateArtwork
        trackChanged -> null
        else -> baseArtworkUri?.trim()?.takeIf { it.isNotEmpty() }
    }
    val clearArtData = trackChanged || (stateArtwork != null && baseArtworkUri != stateArtwork)
    return SessionMetadataFields(
        title = cleanTitle.ifEmpty { baseTitle },
        artist = cleanArtist.ifEmpty { baseArtist },
        album = cleanAlbum.ifEmpty { baseAlbum },
        artworkUriString = resolvedArtwork,
        clearArtworkData = clearArtData,
    )
}

/** The details of the song that the app shows, built on [base], with [artworkData] as its cover when that is loaded. */
internal fun resolveSessionMediaMetadata(
    base: MediaMetadata?,
    title: String,
    artist: String,
    album: String,
    coverUri: String,
    artworkData: ByteArray? = null,
): MediaMetadata {
    val merged = computeMergedSessionMetadata(
        baseTitle = base?.title?.toString(),
        baseArtist = base?.artist?.toString(),
        baseAlbum = base?.albumTitle?.toString(),
        baseArtworkUri = base?.artworkUri?.toString(),
        title = title,
        artist = artist,
        album = album,
        coverUri = coverUri,
    )
    val builder = base?.buildUpon() ?: MediaMetadata.Builder()
    merged.title?.let(builder::setTitle)
    merged.artist?.let(builder::setArtist)
    merged.album?.let(builder::setAlbumTitle)
    // Android's media controls read this address, in three fields, with every notification. A song on
    // the phone that is known to have no picture is therefore announced without one.
    builder.setArtworkUri(merged.artworkUriString?.takeUnless(PhoneCovers::isMissing)?.let(Uri::parse))
    if (merged.clearArtworkData) {
        builder.setArtworkData(null, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
    }
    // The cover itself, when it is already loaded, so system surfaces need no separate image load.
    if (artworkData != null) {
        builder.setArtworkData(artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
    }
    return builder.build()
}

/**
 * The result of the last [resolveSessionMediaMetadata]. The session asks for the details of a song
 * many times, and every result holds its own copy of the cover, so the same one is given out until
 * one of its parts changes. Used on the main thread only.
 */
internal class SessionMetadataMemo {
    private var base: MediaMetadata? = null
    private var artworkData: ByteArray? = null
    private var texts: List<String> = emptyList()
    private var coverMissing = false
    private var result: MediaMetadata? = null

    fun resolve(
        base: MediaMetadata?,
        title: String,
        artist: String,
        album: String,
        coverUri: String,
        artworkData: ByteArray?,
    ): MediaMetadata {
        val texts = listOf(title, artist, album, coverUri)
        // The address of a cover on the phone is announced or left out by this, which can change while the song plays.
        val coverMissing = PhoneCovers.isMissing(normalizeSessionArtworkUriString(coverUri) ?: base?.artworkUri?.toString().orEmpty())
        result?.let {
            if (base === this.base && artworkData === this.artworkData && texts == this.texts && coverMissing == this.coverMissing) return it
        }
        return resolveSessionMediaMetadata(base, title, artist, album, coverUri, artworkData).also {
            this.base = base
            this.artworkData = artworkData
            this.texts = texts
            this.coverMissing = coverMissing
            result = it
        }
    }
}

/**
 * Returns [playerDurationMs] when the player knows the track duration, falling back to
 * [catalogDurationMs] while a stream is still preparing or lacks container length metadata.
 */
internal fun resolveSessionDurationMs(playerDurationMs: Long, catalogDurationMs: Int): Long = when {
    playerDurationMs != C.TIME_UNSET && playerDurationMs > 0L -> playerDurationMs
    catalogDurationMs > 0 -> catalogDurationMs.toLong()
    else -> playerDurationMs
}

/**
 * Whether the session reports the current song as loading. It does while the song is being
 * started ([awaitingStart]) and the player does not play it yet: the player holds nothing, or it
 * still holds the song before it and is paused.
 */
internal fun sessionShowsStart(
    awaitingStart: Boolean,
    playerState: Int,
    playerPlayWhenReady: Boolean,
    holdsEarlierSong: Boolean,
): Boolean = awaitingStart &&
    (playerState == Player.STATE_IDLE || (!playerPlayWhenReady && holdsEarlierSong))

/** A timeline of the one song [item] that is being started; [durationMs] is its length when known. */
@OptIn(UnstableApi::class)
internal fun startingSongTimeline(item: MediaItem, songId: Int, durationMs: Long): CarQueue.QueueTimeline {
    val durationUs = if (durationMs == C.TIME_UNSET || durationMs <= 0L) C.TIME_UNSET else durationMs * 1000L
    return CarQueue.QueueTimeline(
        items = listOf(item),
        durationsUs = longArrayOf(durationUs),
        current = 0,
        currentDurationUs = durationUs,
        currentSeekable = false,
        uids = listOf(songId),
    )
}
