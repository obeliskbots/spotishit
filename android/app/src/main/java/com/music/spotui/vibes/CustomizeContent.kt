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

package com.music.spotui.vibes

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.Glide
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjUi
import com.music.spotui.stream.HomeLayout
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookPreview
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.stream.PlayerContextLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * The song shown on the Customize editor's previews: what the player has selected now, or
 * nothing when the queue is empty.
 */
internal data class NowSong(
    val title: String,
    val artist: String,
    val cover: String,
    val playing: Boolean,
    val liked: Boolean,
    /** Where the queue was started from, as the Now Playing header names it. */
    val context: String,
)

/**
 * The song the player has selected, read from the player's state, so the previews show the
 * listener's own song. Null while nothing is queued.
 */
@Composable
internal fun rememberNowSong(): NowSong? {
    val state = SongPlayer.currentState() ?: return null
    val title = state.title.value
    if (title.isBlank()) return null
    val album = state.album.value
    return NowSong(
        title = title,
        artist = state.singer.value,
        cover = state.coverUri.value,
        playing = state.playingState.value,
        liked = state.likeState.value,
        context = PlayerContextLink.title(album).ifBlank { album },
    )
}

/** The song after (or before, for a negative [offset]) the selected one in the queue, for a skip on the preview. */
internal fun queuedSong(offset: Int): NowSong? {
    val state = SongPlayer.currentState() ?: return null
    val queue = state.queue.value
    if (queue.isEmpty()) return null
    val index = queue.indexOfFirst { it.id == state.songId.value }.takeIf { it >= 0 } ?: state.songIndex.value
    val song = queue[Math.floorMod(index + offset, queue.size)]
    return NowSong(song.title, song.singer, song.coverUri, playing = true, liked = false, context = "")
}

/** How far into the selected song the player is, as a fraction, extrapolated locally while playing. */
@Composable
internal fun rememberSongProgress(): Float {
    val (pos, dur) = rememberSongClock()
    return if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * The time into the selected song and its length, in milliseconds, extrapolated locally while
 * playing and resynced from [SongPlayer] on track/play-state/position changes and every 8 s.
 */
@Composable
internal fun rememberSongClock(): Pair<Long, Long> {
    val state = SongPlayer.currentState()
    val playing = state?.playingState?.value ?: false
    val songId = state?.songId?.value ?: 0
    val clock = remember { com.music.spotui.ui.components.PlaybackProgressClock() }
    val position = remember { mutableLongStateOf(0L) }
    val duration = remember { mutableLongStateOf(0L) }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(playing)
    fun publish(now: Long = android.os.SystemClock.uptimeMillis()) {
        val nextPos = clock.positionAt(now)
        if (position.longValue != nextPos) position.longValue = nextPos
        if (duration.longValue != clock.durationMs) duration.longValue = clock.durationMs
    }
    LaunchedEffect(clock) {
        SongPlayer.positionMs.collect {
            clock.syncFromPlayer(playingNow)
            publish()
        }
    }
    LaunchedEffect(playing, songId) {
        clock.syncFromPlayer(playing)
        publish()
        while (playing) {
            com.music.spotui.ui.components.visibleDelay(1_000L)
            val now = android.os.SystemClock.uptimeMillis()
            if (clock.needsDriftResync(now)) {
                clock.syncFromPlayer(playing, now)
            }
            publish(now)
        }
    }
    return position.longValue to duration.longValue
}

/** Loads the picture at [url] at about [px] pixels, or returns null while it loads or when it fails. */
@Composable
internal fun rememberPicture(url: String?, px: Int): Bitmap? {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) { loadPicture(context, url, px) }
    }
    return bitmap
}

/** The colour the Now Playing background takes from cover [url], as the real player works it out. */
@Composable
internal fun rememberCoverColour(url: String?, fallback: Color): Color {
    val context = LocalContext.current
    var colour by remember(url) { mutableStateOf(fallback) }
    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        Palette().extractTintColor(context, url) { colour = Color(DjUi.tint(it.value.toLong())) }
    }
    return colour
}

private fun loadPicture(context: Context, url: String, px: Int): Bitmap? = runCatching {
    Glide.with(context.applicationContext)
        .asBitmap()
        .load(PlaybackArtwork.model(url, null))
        .submit(px, px)
        .get(12, TimeUnit.SECONDS)
}.getOrNull()

/**
 * The listener's Home for the Home preview: the greeting, the shortcut tiles and the first
 * sections of the Home feed shown last, with the song that is playing in the mini player. Text
 * shows at once; pictures follow as they load. Null until Home has been loaded once in this run
 * of the app and no song is selected.
 */
@Composable
internal fun rememberHomeContent(song: NowSong?, progress: Float): LookPreview.Content? {
    val context = LocalContext.current
    val feed = remember { Api.home }
    val sections = remember(feed) {
        @Suppress("UNCHECKED_CAST")
        feed?.let { runCatching { HomeLayout.sections(it.sections) as List<HomeSection> }.getOrDefault(it.sections) }.orEmpty()
    }
    val grid = sections.firstOrNull()?.takeIf { it.title.isBlank() }
    val rows = if (grid != null) sections.drop(1) else sections
    val cards = rows.getOrNull(0)
    val rounds = rows.getOrNull(1)
    val list = rows.getOrNull(2)
    var pictures by remember(feed) { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    LaunchedEffect(feed) {
        val wanted = buildList {
            grid?.items?.take(6)?.forEach { add(it.imageUrl to 120) }
            cards?.items?.take(3)?.forEach { add(it.imageUrl to 320) }
            rounds?.items?.take(4)?.forEach { add(it.imageUrl to 200) }
            list?.items?.take(3)?.forEach { add(it.imageUrl to 120) }
        }.filter { it.first.isNotBlank() }.distinctBy { it.first }
        if (wanted.isEmpty()) return@LaunchedEffect
        pictures = withContext(Dispatchers.IO) {
            coroutineScope {
                wanted.map { (url, px) -> async { loadPicture(context, url, px)?.let { url to it } } }.awaitAll()
            }.filterNotNull().toMap()
        }
    }
    val miniArt = rememberPicture(song?.cover, 120)
    if (feed == null && song == null) return null
    return LookPreview.Content().apply {
        greeting = HomeLayout.greeting() ?: feed?.greeting
        grid?.items?.take(6)?.forEachIndexed { i, item ->
            tiles[i] = item.name
            tileArt[i] = pictures[item.imageUrl]
        }
        cards?.let { section ->
            cardsTitle = section.title
            section.items.take(3).forEachIndexed { i, item ->
                this.cards[i] = item.name
                cardSubtitles[i] = subtitle(item)
                cardArt[i] = pictures[item.imageUrl]
            }
        }
        rounds?.let { section ->
            roundTitle = section.title
            roundCircles = section.items.firstOrNull() is HomeItem.Artist
            section.items.take(4).forEachIndexed { i, item ->
                this.rounds[i] = item.name
                roundArt[i] = pictures[item.imageUrl]
            }
        }
        list?.items?.take(3)?.forEachIndexed { i, item ->
            this.rows[i] = item.name
            rowSubtitles[i] = subtitle(item)
            rowArt[i] = pictures[item.imageUrl]
        }
        if (song != null) {
            miniTitle = song.title
            miniArtist = song.artist
            this.miniArt = miniArt
            playing = song.playing
            this.progress = progress
        }
    }
}

private fun subtitle(item: HomeItem): String = when (item) {
    is HomeItem.Album -> item.artists.ifBlank { item.subtitle }
    is HomeItem.Playlist -> item.subtitle
    is HomeItem.Artist -> Lang.t("Artist")
}
