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

package com.music.spotui.ui.screens

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.data.api.CanvasUrlCache
import com.music.spotui.lyrics.ResourceMedia
import com.music.spotui.stream.NowLayout
import com.music.spotui.ui.components.WhenCovered
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.video.wokenByPictures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

// The Canvas video behind Now Playing: its lookup and player, its view, and the frame kept while lyrics cover it.

/** Maximum disk space reserved for cached Canvas loop videos. */
private const val CANVAS_CACHE_LIMIT_BYTES = 24L * 1024L * 1024L

/** The part of the next song's Canvas that is read ahead: enough for its first frames. */
private const val CANVAS_START_BYTES = 384L * 1024L

/** How long a song stays before the Canvas of the one after it is looked up, so that quick skips ask only once. */
private const val NEXT_CANVAS_DELAY_MS = 1_200L

/** Longest edge of the kept Canvas frame, in pixels. */
private const val CANVAS_FRAME_MAX_EDGE = 1_280

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private object CanvasVideoCache {
    @Volatile
    private var cache: androidx.media3.datasource.cache.SimpleCache? = null

    fun factory(context: Context) = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(source(context))

    /** Reads the start of the video at [url] into the cache, so that its first frame needs no wait for the network. */
    suspend fun readStart(context: Context, url: String) = withContext(Dispatchers.IO) {
        val start = androidx.media3.datasource.DataSpec.Builder()
            .setUri(android.net.Uri.parse(url)).setLength(CANVAS_START_BYTES).build()
        val writer = androidx.media3.datasource.cache.CacheWriter(source(context).createDataSource(), start, null, null)
        try {
            writer.cache()
        } catch (e: java.io.IOException) {
            // The video is then read from its start when its song begins, as without this.
            Log.i("PlayerScreen", "Canvas start not read ahead: ${e.message}")
        }
    }

    private fun source(context: Context): androidx.media3.datasource.cache.CacheDataSource.Factory {
        val app = context.applicationContext
        val simpleCache = cache ?: synchronized(this) {
            cache ?: androidx.media3.datasource.cache.SimpleCache(
                java.io.File(app.cacheDir, "canvas-video"),
                androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(CANVAS_CACHE_LIMIT_BYTES),
                androidx.media3.database.StandaloneDatabaseProvider(app),
            ).also { cache = it }
        }
        val upstream = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
        return androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}

/**
 * Whether the Canvas video view is mounted. It is not mounted when there is nothing to render,
 * while it is parked under full-screen lyrics, or while full-screen lyrics are open before it has
 * shown its first frame ([showCanvas] is null): the lyrics hide it, and a video mounted then would
 * decode for the whole lyrics session without the first-frame wait ever completing.
 */
internal fun canvasMountedFor(renderCanvas: Boolean, parked: Boolean, lyricsCover: Boolean, showCanvas: Boolean?): Boolean =
    renderCanvas && !parked && !(lyricsCover && showCanvas == null)

/**
 * Whether Now Playing has the look of a Canvas: the large cover is away and a small one stands
 * beside the title. That is so while the video is [showing] and, so that the page does not change
 * its look twice, already while its first frame is [expected]. While it is [undecided] whether a
 * song has a Canvas, the page keeps the Canvas look of the song before it. A large cover of this
 * song that has been on screen ([coverSeen]) stays until the video covers it.
 */
internal fun canvasLook(showing: Boolean, expected: Boolean, undecided: Boolean, coverSeen: Boolean): Boolean =
    showing || ((expected || undecided) && !coverSeen)

/** The look Now Playing had last, for the song that comes after it. It is no Compose state: only a new song reads it. */
internal class LastLook {
    var canvas = false
}

/**
 * The player of the Canvas videos while Now Playing is open. It goes on from one song to the next
 * with its decoder and its view, so the picture of one song stays until the next one has its own.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class CanvasReel(private val context: Context) {
    var player: ExoPlayer? = null
        private set
    private var url: String? = null

    /** The player, which now shows the video at [next]. */
    fun show(next: String): ExoPlayer {
        val playing = player
        if (playing != null && url == next && playing.playerError == null) return playing
        val exo = playing ?: build().also { player = it }
        url = next
        exo.setMediaItem(MediaItem.fromUri(next))
        if (playing == null || ResourceMedia.follow(exo)) exo.prepare()
        return exo
    }

    fun release() {
        player?.let(ResourceMedia::dispose)
        player = null
        url = null
    }

    private fun build(): ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(CanvasVideoCache.factory(context))
        .also { ResourceMedia.videoBuffers(it) }
        .wokenByPictures(context)
        .build()
        .apply {
            setVideoFrameMetadataListener(com.music.spotui.ui.components.VideoPictures)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                .build()
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
        }
}

/** Holds the current track's prepared Canvas while the navigation shell is visible. */
internal class CanvasPreload {
    var player by mutableStateOf<ExoPlayer?>(null)
    var url by mutableStateOf<String?>(null)
    var resolved by mutableStateOf(false)

    /** True while the last lookup failed (as opposed to finding no Canvas); it is tried again. */
    var failed = false

    /**
     * The Canvas URL for which Now Playing fell back to the cover for good because no frame
     * rendered in time. Its player is released and not prepared again until the track changes or
     * Now Playing is opened again.
     */
    var declined by mutableStateOf<String?>(null)

    /** Records that Now Playing gave up on the current Canvas, which releases its player. */
    fun decline() {
        if (url != null) declined = url
    }
}

/**
 * The Canvas of [trackId], which is played while Now Playing is open ([active]). The Canvas of the
 * song after it, [nextTrackId], is looked up meanwhile, so its page has the right look from its
 * first frame.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun rememberCanvasPreload(
    trackId: String,
    nextTrackId: String,
    viewModel: PlayerViewModel,
    active: Boolean = true,
    playing: Boolean = false,
): CanvasPreload {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    com.music.spotui.stream.PlaybackOfflineSignal.currentVersion()
    val canLookAhead = playing && com.music.spotui.cache.BackgroundBudget.unmetered(context)
    val enabledTrack = if (lifecycleState.isAtLeast(Lifecycle.State.STARTED) && (active || canLookAhead)) {
        NowLayout.canvas(trackId)?.takeIf { it.isNotBlank() }
    } else {
        null
    }
    val reel = remember { CanvasReel(context) }
    DisposableEffect(reel) { onDispose { reel.release() } }
    val canvas = remember(enabledTrack) {
        CanvasPreload().apply {
            // A Canvas that was looked up before is there from the first frame of Now Playing.
            val kept = enabledTrack?.let(CanvasUrlCache.shared::kept) ?: return@apply
            url = kept.url?.takeIf { it.isNotBlank() }
            resolved = true
            // The view of the song before goes on with this one.
            if (url != null) player = reel.player
        }
    }
    val offline = com.music.spotui.stream.PlaybackOfflineNetwork.offline()
    // Resolve only the Canvas URL while browsing other screens; avoid allocating a hardware
    // video decoder and graphic buffers until Now Playing is actually open.
    // A lookup that failed is asked again when Now Playing opens or the connection returns; a URL
    // or a confirmed absence is kept for this preload.
    LaunchedEffect(canvas, active, offline) {
        if (canvas.resolved && (!canvas.failed || offline)) return@LaunchedEffect
        var failed = false
        val url = try {
            enabledTrack?.let { viewModel.canvasUrl(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PlayerScreen", "Canvas lookup failed", e)
            failed = true
            null
        }
        canvas.failed = failed
        canvas.url = url?.takeIf { it.isNotBlank() }
        canvas.resolved = true
    }
    val next = if (active && enabledTrack != null && canvas.resolved && !offline) nextTrackId.ifBlank { null } else null
    LaunchedEffect(next) {
        if (next == null) return@LaunchedEffect
        delay(NEXT_CANVAS_DELAY_MS)
        val url = try {
            viewModel.canvasUrl(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("PlayerScreen", "Next Canvas not looked up: ${e.message}")
            null
        }
        if (!url.isNullOrBlank() && com.music.spotui.cache.BackgroundBudget.unmetered(context)) {
            CanvasVideoCache.readStart(context, url)
        }
    }
    val resolvedUrl = canvas.url
    val declined = resolvedUrl != null && canvas.declined == resolvedUrl
    LaunchedEffect(canvas, resolvedUrl, active, declined) {
        // Leaving Now Playing ends a fallback, so the Canvas is tried again on the next opening.
        if (!active) canvas.declined = null
        if (!active || resolvedUrl.isNullOrBlank() || declined) {
            canvas.player = null
            reel.release()
        } else {
            canvas.player = reel.show(resolvedUrl)
        }
    }
    return canvas
}

/**
 * Emits once for each error [player] reports from now on, starting with one already reported.
 * Collected on the main thread, where the player's listeners are called.
 */
internal fun canvasErrors(player: Player): kotlinx.coroutines.flow.Flow<Unit> = callbackFlow {
    val listener = object : Player.Listener {
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            trySend(Unit)
        }
    }
    if (player.playerError != null) trySend(Unit)
    player.addListener(listener)
    awaitClose { player.removeListener(listener) }
}

/**
 * The Canvas video's view and the frame kept while full-screen lyrics cover Now Playing.
 *
 * [parked] is true while the video is stopped and its view removed; [frame] holds the picture
 * that stands in for the video until it renders again.
 */
internal class CanvasHold {
    var view: CanvasView? = null
    var frame by mutableStateOf<ImageBitmap?>(null)
    var parked by mutableStateOf(false)

    /**
     * Copies the video frame on screen at half size, with the longest edge at most
     * [CANVAS_FRAME_MAX_EDGE] (a zoomed video surface can be larger than the screen), or returns
     * null when it cannot be read or the view changed while it was read. Called on the main thread.
     */
    suspend fun capture(): ImageBitmap? {
        val shown = view ?: return null
        val surface = shown.surface
        var width = surface.width / 2
        var height = surface.height / 2
        if (width <= 0 || height <= 0) return null
        val longest = maxOf(width, height)
        if (longest > CANVAS_FRAME_MAX_EDGE) {
            width = maxOf(1, width * CANVAS_FRAME_MAX_EDGE / longest)
            height = maxOf(1, height * CANVAS_FRAME_MAX_EDGE / longest)
        }
        return try {
            val bitmap = com.music.spotui.video.readPicture(surface, width, height)
            if (view !== shown) null else bitmap?.asImageBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PlayerScreen", "Canvas frame not kept", e)
            null
        }
    }
}

/** The Canvas of [exo]. [onHidden] is told whether its view is hidden; no frame can come then. */
@Composable
internal fun CanvasVideo(exo: ExoPlayer, hold: CanvasHold, onHidden: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    WhenCovered(hold) { hold.view?.covered = it }
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        factory = { ctx ->
            // The video is shown in a SurfaceView, so the system compositor presents the decoder's
            // frames directly. A TextureView imports every decoder output buffer into the app's GPU
            // context and draws the frame into the window each vsync; on a Pixel 7a that held about
            // 38 MB more graphics memory while Now Playing showed a Canvas. The video sits under the
            // window, so the scrim and controls drawn above it composite as before. PlaybackVideo.bind
            // keeps the view at alpha 0 until the first frame has rendered; until then no hole is
            // cut in the window, and the kept frame beneath the view stays visible.
            CanvasView(ctx).apply {
                this.onHidden = onHidden
                ResourceMedia.bind(this, exo)
                setPlayer(exo)
                hold.view = this
                // A video stopped while full-screen lyrics were open is prepared again here and
                // resumes from the position at which it stopped.
                if (exo.playerError != null || exo.playbackState == Player.STATE_IDLE) exo.prepare()
                exo.play()
            }
        },
        update = { hold.view = it },
        onRelease = { view ->
            if (hold.view === view) hold.view = null
            view.onHidden = null
            onHidden(false)
            if (ResourceMedia.unbind(exo)) exo.pause()
            view.setPlayer(null)
        },
    )
}
