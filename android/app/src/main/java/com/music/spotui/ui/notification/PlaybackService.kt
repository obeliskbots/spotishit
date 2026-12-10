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

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.music.spotui.MainActivity
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.data.preferences.isAutoDownloadAfterPlayEnabled
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.isWebPlaybackEnabled
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.lyrics.SpicyNotification
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.Controls
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.stream.PlaybackButtons
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.ProtectedOwnership
import com.music.spotui.stream.ProtectedSpotify
import com.music.spotui.stream.Tune
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.widget.SpotishitWidgets
import com.music.spotui.ui.widget.WidgetSnapshot
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject

/**
 * Hosts the media session over the app's single playback engine.
 *
 * While native playback owns the stream the session wraps [SongPlayer]'s
 * ExoPlayer. While the hidden Spotify web player owns it the session switches
 * to [WebMediaPlayer]. The service also exposes the Android Auto library tree,
 * keeps the like/shuffle notification buttons in sync and drives the handoff
 * between web and native playback at track boundaries.
 */
@AndroidEntryPoint
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    @Inject
    lateinit var currentSongState: CurrentSongState

    @Inject
    lateinit var repository: AppRepository

    private var mediaSession: MediaLibrarySession? = null
    private var webPlayer: WebMediaPlayer? = null
    private var sessionPlayerWrapper: SessionPlayerWrapper? = null
    private var bitmapLoaderExecutor: com.google.common.util.concurrent.ListeningExecutorService? = null
    private var showingWeb = false
    private var lastSystemControlTrackId: String? = null
    private var lastSystemShuffleMode: SpotifyShuffleMode? = null
    private var pendingSpotifyShuffleEndSongId: Int? = null
    private var preparedWebTransitionKey: String? = null
    private var spotifyShuffleSuccessorFallback: Job? = null
    private var lastHandledNativeCompletionToken = Long.MIN_VALUE
    private var lastAutoCacheCurrentSongId = Int.MIN_VALUE
    private val strayWebAudioHandler = Handler(Looper.getMainLooper())
    private var strayWebAudioCheck: Runnable? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val trackById = ConcurrentHashMap<String, SongsModel>()
    private val queueByTrackId = ConcurrentHashMap<String, List<SongsModel>>()

    private fun adoptVerifiedBrowserCurrent() {
        if (SongPlayer.holdingFailedTrack || SongPlayer.awaitingStart || !SpotifyWebPlayer.ownsPlayback ||
            !SpotifyWebPlayer.canAdoptObservedBrowserItem() ||
            SpotifyWebPlayer.currentItemKind != "track"
        ) {
            return
        }
        val itemId = SpotifyWebPlayer.currentItemId
        if (itemId.isEmpty()) return
        val queue = currentSongState.queue.value
        queue.forEachIndexed { index, song ->
            if (itemId == song.spotifyTrackId) {
                if (currentSongState.songId.value != song.id) {
                    currentSongState.updateSongState(
                        song.coverUri,
                        song.title,
                        song.singer,
                        SpotifyWebPlayer.isAudible,
                        song.id,
                        index,
                        song.album,
                    )
                    refreshSystemMediaButtons()
                }
                return
            }
        }
    }

    /**
     * Returns why the web player's audio is not what the app presents, or null when it is. The web
     * player must not be audible while native playback owns the session, after it gave up ownership,
     * while the app holds a track that failed to start, or while it plays a different song than the
     * one shown in the app.
     */
    private fun strayWebAudioReason(): String? {
        if (!SpotifyWebPlayer.isAudible) return null
        if (ProtectedOwnership.nativeOwns()) return "native-owns"
        if (!SpotifyWebPlayer.ownsPlayback) return "not-owned"
        if (SongPlayer.holdingFailedTrack) return "failed-track"
        if (SpotifyWebPlayer.currentItemKind != "track") return null
        val pageId = SpotifyWebPlayer.currentItemId
        val shown = currentSongState.queue.value.firstOrNull { it.id == currentSongState.songId.value } ?: return null
        if (pageId.isBlank() || shown.spotifyTrackId.isBlank() || shown.spotifyTrackId == pageId) return null
        // Relinked tracks carry another id for the same recording, so the title must differ too.
        val pageTitle = SpotifyWebPlayer.pageMediaTitle
        if (pageTitle.isBlank() || sameSongTitle(pageTitle, shown.title)) return null
        return "different-song"
    }

    private fun sameSongTitle(a: String, b: String): Boolean {
        fun norm(value: String) = value.lowercase().substringBefore(" (").substringBefore(" - ").filter { it.isLetterOrDigit() }
        val x = norm(a)
        val y = norm(b)
        return x.isNotEmpty() && (x == y || x.startsWith(y) || y.startsWith(x))
    }

    /**
     * Pauses web player audio that the app does not present. The check runs after a grace period so
     * handoffs, adopted successors and shuffle transitions settle first, and only acts if the
     * mismatch is still present then.
     */
    private fun scheduleStrayWebAudioCheck() {
        if (strayWebAudioCheck != null || strayWebAudioReason() == null) return
        val check = Runnable {
            strayWebAudioCheck = null
            val reason = strayWebAudioReason() ?: return@Runnable
            Log.w(
                TAG,
                "pausing web player audio the app is not presenting reason=" + reason +
                    " page=" + SpotifyWebPlayer.currentItemKind + ":" + SpotifyWebPlayer.currentItemId +
                    " shownSongId=" + currentSongState.songId.value,
            )
            SpotifyWebPlayer.pause()
        }
        strayWebAudioCheck = check
        strayWebAudioHandler.postDelayed(check, STRAY_WEB_AUDIO_GRACE_MS)
    }

    private fun currentSongModel(): SongsModel? {
        val queue = currentSongState.queue.value
        if (SpotifyWebPlayer.currentItemKind == "track") {
            val itemId = SpotifyWebPlayer.currentItemId
            if (itemId.isNotBlank()) {
                queue.firstOrNull { it.spotifyTrackId == itemId }?.let { return it }
            }
        }
        val songId = currentSongState.songId.value
        return queue.firstOrNull { it.id == songId }
    }

    /** The like and shuffle actions shown on the notification and lock screen. */
    fun buildSystemMediaButtons(): List<CommandButton> {
        val buttons = ArrayList<CommandButton>(3)
        val song = currentSongModel()
        val liked = song != null && isSongLiked(this, song.id.toString())
        buttons += CommandButton.Builder(
            if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
        )
            .setDisplayName(if (liked) "Unlike" else "Like")
            .setSessionCommand(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
            .setSlots(4, 6)
            .build()

        val shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode
        buttons += CommandButton.Builder(
            if (shuffle == SpotifyShuffleMode.SHUFFLE) {
                CommandButton.ICON_SHUFFLE_ON
            } else {
                CommandButton.ICON_SHUFFLE_OFF
            },
        )
            .setDisplayName(if (shuffle == SpotifyShuffleMode.SHUFFLE) "Shuffle on" else "Shuffle")
            .setSessionCommand(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
            .setSlots(5, 6)
            .build()

        buttons += CommandButton.Builder(CommandButton.ICON_SHUFFLE_STAR)
            .setDisplayName(
                if (shuffle == SpotifyShuffleMode.SMART_SHUFFLE) {
                    "Smart Shuffle on"
                } else {
                    "Smart Shuffle"
                },
            )
            .setSessionCommand(SessionCommand(ACTION_SMART_SHUFFLE, Bundle.EMPTY))
            .setSlots(6)
            .build()

        @Suppress("UNCHECKED_CAST")
        return Controls.buttons(PlaybackButtons.spotify(buttons, this), this) as List<CommandButton>
    }

    /**
     * Requests the opposite like state for the current track from a system surface.
     * The change is applied when Spotify confirms it; the system buttons are refreshed then.
     */
    fun handleSystemLike() {
        val song = currentSongModel() ?: return
        val target = LikeToggle.target(isSongLiked(this, song.id.toString()))
        SpotifySync.setLiked(this, song.id, song.spotifyTrackId, target) { _ ->
            refreshSystemMediaButtons()
        }
    }

    /** Toggle plain or smart shuffle from a system surface. */
    fun handleSystemShuffle(smart: Boolean) {
        val displayed = SpotifyWebPlayer.displayedSpotifyShuffleMode
        val next = if (smart) {
            if (displayed == SpotifyShuffleMode.SMART_SHUFFLE) {
                SpotifyShuffleMode.OFF
            } else {
                SpotifyShuffleMode.SMART_SHUFFLE
            }
        } else {
            if (displayed == SpotifyShuffleMode.SHUFFLE) {
                SpotifyShuffleMode.OFF
            } else {
                SpotifyShuffleMode.SHUFFLE
            }
        }
        SpotifyWebPlayer.setSpotifyShuffleMode(next)
        currentSongState.updateShuffleState(false)
        refreshSystemMediaButtons()
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (SpicyNotification.deferUpdate(this, session)) return
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    /** Re-publish the custom system buttons after their state changed. */
    fun refreshSystemMediaButtons() {
        val session = mediaSession ?: return
        val buttons = buildSystemMediaButtons()
        session.setCustomLayout(buttons)
        session.setMediaButtonPreferences(buttons)
    }

    override fun onCreate() {
        SpicyLyrics.attachService(this)
        super.onCreate()
        sendSnapshotApplyNotifications()
        watchScreenForCover()
        SpicyNotification.attach(this)
        LikeBus.attach(this)
        Tune.service(this)
        restoreLastSession()
        serviceScope.launch {
            snapshotFlow {
                WidgetSnapshot(
                    title = currentSongState.title.value,
                    artist = currentSongState.singer.value,
                    playing = currentSongState.playingState.value,
                    hasPrevious = currentSongState.songIndex.value > 0,
                    art = currentSongState.coverUri.value,
                )
            }.collect { SpotishitWidgets.update(this@PlaybackService, it) }
        }
        serviceScope.launch {
            snapshotFlow {
                listOf(
                    currentSongState.songId.value.toString(),
                    currentSongState.title.value,
                    currentSongState.singer.value,
                    currentSongState.album.value,
                    currentSongState.coverUri.value,
                )
            }.collect {
                if (!showingWeb) {
                    sessionPlayerWrapper?.notifyMetadataChanged()
                    loadEmbeddedCover()
                }
                com.music.spotui.lockscreen.LockGlowPublisher.songChanged()
            }
        }
        serviceScope.launch {
            snapshotFlow { currentSongState.playingState.value }
                .collect { com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged() }
        }
        SongPlayer.bindState(currentSongState)
        SongPlayer.setOnNativePlayingChanged { playing ->
            serviceScope.launch {
                if (!SpotifyWebPlayer.ownsPlayback) {
                    currentSongState.updatePlayingState(playing)
                    currentSongState.updatePreparingState(!playing && SongPlayer.isBufferingOrLoading())
                }
                scheduleStrayWebAudioCheck()
                com.music.spotui.connect.ConnectManager.onPlayerPlayingChanged(playing)
            }
        }
        SongPlayer.setOnNativePlaybackEnded { completed ->
            serviceScope.launch { handleNativePlaybackEnded(completed) }
        }
        SongPlayer.ensureCreated(this)
        val base = SongPlayer.exoPlayer ?: return

        val activityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            activityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        webPlayer = WebMediaPlayer(mainLooper, currentSongState) { forward ->
            advance(forward)
        }

        val bitmapExecutor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))
        bitmapLoaderExecutor = bitmapExecutor
        val bitmapLoader = CacheBitmapLoader(
            SpotishitBitmapLoader(
                applicationContext,
                bitmapExecutor,
                DataSourceBitmapLoader(applicationContext),
            ),
        )
        mediaSession = MediaLibrarySession.Builder(this, wrap(base), LibraryCallback())
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(bitmapLoader)
            .build()
        mediaSession?.player?.let(::watchPlayingState)
        com.music.spotui.lockscreen.LockGlowPublisher.attach(this, { mediaSession?.player }, { loadEmbeddedCover() }) {
            val title = currentSongState.title.value
            // The queue entry carries the catalog ID and length; the player may still hold the
            // previous song while the new one loads, so its length is not used.
            val entry = currentSongState.queue.value.getOrNull(currentSongState.songIndex.value)
                ?.takeIf { it.id == currentSongState.songId.value }
            com.music.spotui.lockscreen.LockGlowPublisher.Song(
                key = currentSongState.songId.value.toString() + "|" + title + "|" + currentSongState.singer.value,
                title = title,
                artist = currentSongState.singer.value,
                album = currentSongState.album.value,
                durationMs = entry?.durationMs?.toLong()?.takeIf { it > 0L } ?: 0L,
                trackId = entry?.spotifyTrackId?.takeIf { it.length == 22 }.orEmpty(),
                cover = normalizeSessionArtworkUriString(currentSongState.coverUri.value).orEmpty(),
            )
        }

        SongPlayer.onPlayerSwapped = { newPlayer ->
            if (ProtectedOwnership.nativeOwns()) showingWeb = false
            if (!showingWeb) {
                mediaSession?.let { session ->
                    SpicyNotification.begin()
                    session.player = wrap(newPlayer)
                    watchPlayingState(newPlayer)
                }
                currentSongState.updatePlayingState(newPlayer.isPlaying)
                currentSongState.updatePreparingState(SongPlayer.isBufferingOrLoading())
            }
            scheduleStrayWebAudioCheck()
        }

        syncSessionPlayer()
        SpotifyWebPlayer.onPlaybackSourceAvailable = null

        val onStateChanged = {
            if (ProtectedOwnership.nativeOwns()) {
                syncSessionPlayer()
                currentSongState.updatePlayingState(SongPlayer.isPlaying())
                currentSongState.updatePreparingState(ProtectedOwnership.preparing() || SongPlayer.isBufferingOrLoading())
            } else {
                adoptVerifiedBrowserCurrent()
                val itemId = if (SpotifyWebPlayer.currentItemKind == "track") {
                    SpotifyWebPlayer.currentItemId
                } else {
                    null
                }
                var refresh = false
                if (lastSystemControlTrackId != itemId) {
                    lastSystemControlTrackId = itemId
                    refresh = true
                }
                val shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode
                if (shuffle != lastSystemShuffleMode) {
                    lastSystemShuffleMode = shuffle
                    refresh = true
                }
                if (refresh) refreshSystemMediaButtons()

                val wasShowingWeb = showingWeb
                syncSessionPlayer()
                if (showingWeb) {
                    webPlayer?.refresh()
                    currentSongState.updatePlayingState(SpotifyWebPlayer.isAudible)
                    currentSongState.updatePreparingState(SpotifyWebPlayer.isPreparing)
                    maybePrepareWebTransition()
                    if (SpotifyWebPlayer.isPlaying) {
                        val songId = currentSongState.songId.value
                        if (lastAutoCacheCurrentSongId != songId) {
                            lastAutoCacheCurrentSongId = songId
                            SongPlayer.autoCacheNextTrack(
                                applicationContext,
                                currentSongState.queue.value,
                                currentSongState.songId.value,
                            )
                        }
                    }
                } else if (wasShowingWeb) {
                    currentSongState.updatePlayingState(false)
                    currentSongState.updatePreparingState(SongPlayer.isBufferingOrLoading())
                }
            }
            scheduleStrayWebAudioCheck()
        }
        SpotifyWebPlayer.onStateChanged = onStateChanged
        onStateChanged()

        SpotifyWebPlayer.onPlaybackEnded = { kind, id ->
            SongPlayer.onSpotifyWebTrackEnded(kind, id)
            if (SpotifyWebPlayer.ownsPlayback) {
                preparedWebTransitionKey = null
                val selection = PlaybackTransitionGuard.spotifyCompletion(
                    currentSongState.queue.value,
                    currentSongState.songId.value,
                    kind,
                    id,
                    currentSongState.songIndex.value,
                )
                if (selection != null) {
                    completeCurrent(selection.song.id, true, kind, id)
                }
            }
        }

        SpotifyWebPlayer.onContextSuccessor = { successor ->
            serviceScope.launch { adoptSpotifyShuffledSuccessor(successor) }
        }
    }

    /** Point the media session at whichever engine is currently producing audio. */
    private fun syncSessionPlayer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { syncSessionPlayer() }
            return
        }
        val wantWeb = if (ProtectedOwnership.nativeOwns()) {
            false
        } else {
            SongPlayer.webPlaybackActive() ||
                SpotifyWebPlayer.ownsPlayback ||
                SpotifyWebPlayer.isAudible
        }
        if (wantWeb == showingWeb) return
        val session = mediaSession ?: return
        val nextPlayer: Player = if (wantWeb) {
            sessionPlayerWrapper = null
            webPlayer ?: return
        } else {
            wrap(SongPlayer.exoPlayer ?: return)
        }
        showingWeb = wantWeb
        SpicyNotification.begin()
        session.player = nextPlayer
        if (!showingWeb) loadEmbeddedCover()
    }

    /** Cover images already loaded for the session, by normalized artwork URI. */
    private val embeddedCovers = android.util.LruCache<String, ByteArray>(8)
    private var coverJob: Job? = null
    private var coverJobKey: String? = null
    private var neighbourCoverJob: Job? = null
    private var screenReceiver: android.content.BroadcastReceiver? = null
    private var snapshotWrites: androidx.compose.runtime.snapshots.ObserverHandle? = null

    /** The loaded cover of the current track, or null while it is not loaded yet. */
    private fun embeddedArtwork(): ByteArray? {
        val key = normalizeSessionArtworkUriString(currentSongState.coverUri.value) ?: return null
        return embeddedCovers.get(key)
    }

    /**
     * Loads the current track's cover and publishes the metadata again with the image attached.
     * The lock screen and notification then show the cover as soon as it is decoded, without a
     * separate image request that could wait behind the previous track's (seen after skipping from
     * the lock screen).
     *
     * A cached copy in any size is used first. A download that fails (image requests on a mobile
     * network can take longer than the image loader's default socket timeout) is tried again a few
     * times while the track is still current, and again when the screen turns on. Once the cover is
     * attached, the covers of the neighbouring queue entries are loaded too, so a skip from the
     * lock screen finds its cover already decoded.
     */
    private fun loadEmbeddedCover(recheckCache: Boolean = false) {
        val key = normalizeSessionArtworkUriString(currentSongState.coverUri.value) ?: return
        if (embeddedCovers.get(key) != null) {
            prefetchNeighbourCovers()
            com.music.spotui.lockscreen.LockGlowPublisher.cover(applicationContext, key, embeddedCovers.get(key))
            return
        }
        if (coverJobKey == key && coverJob?.isActive == true && !recheckCache) return
        coverJob?.cancel()
        coverJobKey = key
        coverJob = serviceScope.launch {
            for ((attempt, wait) in COVER_RETRY_DELAYS_MS.withIndex()) {
                if (wait > 0L) delay(wait)
                if (normalizeSessionArtworkUriString(currentSongState.coverUri.value) != key) return@launch
                val bytes = runInterruptible(Dispatchers.IO) { coverBytes(key) }
                if (bytes != null) {
                    embeddedCovers.put(key, bytes)
                    if (normalizeSessionArtworkUriString(currentSongState.coverUri.value) == key && !showingWeb) {
                        sessionPlayerWrapper?.notifyMetadataChanged()
                    }
                    com.music.spotui.lockscreen.LockGlowPublisher.cover(applicationContext, key, bytes)
                    prefetchNeighbourCovers()
                    return@launch
                }
                if (!com.music.spotui.update.NetworkNotice.isUnvalidatedOrOffline(applicationContext)) {
                    Log.w(TAG, "session cover not loaded (attempt ${attempt + 1} of ${COVER_RETRY_DELAYS_MS.size})")
                }
            }
        }
    }

    /** Loads the covers of the entries next to the current one into [embeddedCovers]. */
    private fun prefetchNeighbourCovers() {
        if (neighbourCoverJob?.isActive == true) return
        val queue = currentSongState.queue.value
        val index = currentSongState.songIndex.value
        val keys = listOf(index + 1, index + 2, index - 1)
            .mapNotNull { queue.getOrNull(it)?.coverUri }
            .mapNotNull(::normalizeSessionArtworkUriString)
            .distinct()
            .filter { embeddedCovers.get(it) == null }
        if (keys.isEmpty()) return
        neighbourCoverJob = serviceScope.launch {
            for (key in keys) {
                val bytes = runInterruptible(Dispatchers.IO) {
                    coverBytes(key, allowNetwork = !com.music.spotui.update.NetworkNotice.isPoorOrOffline(applicationContext))
                } ?: continue
                embeddedCovers.put(key, bytes)
                // The track may have changed to this entry while its cover was loading.
                if (normalizeSessionArtworkUriString(currentSongState.coverUri.value) == key) {
                    if (!showingWeb) sessionPlayerWrapper?.notifyMetadataChanged()
                    com.music.spotui.lockscreen.LockGlowPublisher.cover(applicationContext, key, bytes)
                }
            }
        }
    }

    /**
     * The JPEG bytes of the cover at [uri]. A cached copy of the same album image in another size
     * is accepted at once; otherwise the image is downloaded with a socket timeout long enough for
     * slow mobile networks.
     */
    private fun coverBytes(uri: String, allowNetwork: Boolean = true): ByteArray? {
        val manager = runCatching { com.bumptech.glide.Glide.with(applicationContext) }.getOrNull() ?: return null
        val bitmap = loadSessionCover(applicationContext, manager, uri, allowNetwork) ?: return null
        return try {
            val out = java.io.ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) out.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "PlaybackService"
        /** Largest edge of the cover attached to the session metadata. */
        const val EMBEDDED_COVER_PX = 720
        /** Socket timeout for a cover download. */
        const val COVER_SOCKET_TIMEOUT_MS = 15_000
        /** Waits before each attempt to load the session cover while its track is current. */
        val COVER_RETRY_DELAYS_MS = longArrayOf(0L, 2_000L, 6_000L, 15_000L, 40_000L)
        /** How long web player audio may differ from the presented song before it is paused. */
        private const val STRAY_WEB_AUDIO_GRACE_MS = 3000L
        const val ROOT = "root"
        const val NODE_LIKED = "liked"
        const val NODE_DOWNLOADS = "downloads"
        const val NODE_PLAYLISTS = "playlists"
        const val NODE_ALBUMS = "albums"
        const val ACTION_LIKE = "com.music.spotishit.LIKE"
        const val ACTION_SHUFFLE = "com.music.spotishit.SHUFFLE"
        const val ACTION_SMART_SHUFFLE = "com.music.spotishit.SMART_SHUFFLE"

        fun loadSessionCover(
            context: Context,
            manager: com.bumptech.glide.RequestManager,
            uri: String,
            allowNetwork: Boolean = true,
        ): Bitmap? {
            PlaybackArtwork.existingArtwork(uri)?.let { file ->
                decodeCover(manager, file, cacheOnly = false)?.let { return it }
            }
            for (candidate in com.music.spotui.stream.NowArtwork.cacheUrls(uri)) {
                val source = PlaybackArtwork.cachedSource(context, candidate)
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val cached = source ?: com.music.spotui.lyrics.SpicyArt.cachedCover(context, candidate)
                if (cached != null) {
                    decodeCover(manager, cached, cacheOnly = false)?.let { return it }
                }
                decodeCover(manager, candidate, cacheOnly = true)?.let { return it }
            }
            if (!allowNetwork || com.music.spotui.update.NetworkNotice.isUnvalidatedOrOffline(context)) return null
            return decodeCover(manager, uri, cacheOnly = false)
        }

        private fun decodeCover(manager: com.bumptech.glide.RequestManager, model: Any, cacheOnly: Boolean): Bitmap? {
            val target = manager.asBitmap()
                .load(model)
                .diskCacheStrategy(if (model is ByteArray) com.bumptech.glide.load.engine.DiskCacheStrategy.NONE
                    else com.bumptech.glide.load.engine.DiskCacheStrategy.ALL)
                .onlyRetrieveFromCache(cacheOnly)
                .timeout(COVER_SOCKET_TIMEOUT_MS)
                .submit(EMBEDDED_COVER_PX, EMBEDDED_COVER_PX)
            return try {
                val bitmap = target.get(if (cacheOnly) 3L else 20L, java.util.concurrent.TimeUnit.SECONDS)
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (interrupted: InterruptedException) {
                throw interrupted
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { manager.clear(target) }
            }
        }
    }


    /**
     * Makes changes to the playback state reach the flows below even when no screen is open.
     *
     * The state is held in Compose snapshot state. Changes made outside a composition are
     * announced only when apply notifications are sent, which the UI toolkit does while a screen is
     * shown. When the process runs only this service (for example after Android restarted it for a
     * media button), nothing else sends them, and the session would keep the previous track's
     * metadata until a screen opened.
     */
    private fun sendSnapshotApplyNotifications() {
        val handler = Handler(Looper.getMainLooper())
        val scheduled = java.util.concurrent.atomic.AtomicBoolean(false)
        snapshotWrites = androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver {
            if (scheduled.compareAndSet(false, true)) {
                handler.post {
                    scheduled.set(false)
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                }
            }
        }
    }

    /** Tries the session cover again when the screen turns on or the device is unlocked. */
    private fun watchScreenForCover() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!showingWeb) {
                    loadEmbeddedCover(recheckCache = com.music.spotui.update.NetworkNotice.isPoorOrOffline(context))
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenReceiver = receiver
        }
    }

    private fun wrap(base: Player): ForwardingPlayer =
        SessionPlayerWrapper(base).also { sessionPlayerWrapper = it }

    private inner class SessionPlayerWrapper(base: Player) : ForwardingPlayer(base) {
        private val sessionListeners = java.util.concurrent.CopyOnWriteArraySet<Player.Listener>()
        private val mainHandler = Handler(Looper.getMainLooper())
        private val metadataGuard = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                val resolved = getMediaMetadata()
                if (resolved != mediaMetadata) {
                    notifyMetadataChanged()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val resolved = getMediaMetadata()
                if (resolved != mediaItem?.mediaMetadata) {
                    notifyMetadataChanged()
                }
            }
        }

        init {
            base.addListener(metadataGuard)
        }

        override fun getMediaMetadata(): MediaMetadata =
            resolveSessionMediaMetadata(
                base = super.getMediaMetadata(),
                title = currentSongState.title.value,
                artist = currentSongState.singer.value,
                album = currentSongState.album.value,
                coverUri = currentSongState.coverUri.value,
                artworkData = embeddedArtwork(),
            )

        override fun getCurrentMediaItem(): MediaItem? {
            val item = super.getCurrentMediaItem() ?: return null
            val merged = resolveSessionMediaMetadata(
                base = item.mediaMetadata,
                title = currentSongState.title.value,
                artist = currentSongState.singer.value,
                album = currentSongState.album.value,
                coverUri = currentSongState.coverUri.value,
                artworkData = embeddedArtwork(),
            )
            return if (merged == item.mediaMetadata) {
                item
            } else {
                item.buildUpon().setMediaMetadata(merged).build()
            }
        }

        override fun getMediaItemAt(index: Int): MediaItem {
            val item = super.getMediaItemAt(index)
            if (index != currentMediaItemIndex) return item
            val merged = resolveSessionMediaMetadata(
                base = item.mediaMetadata,
                title = currentSongState.title.value,
                artist = currentSongState.singer.value,
                album = currentSongState.album.value,
                coverUri = currentSongState.coverUri.value,
                artworkData = embeddedArtwork(),
            )
            return if (merged == item.mediaMetadata) {
                item
            } else {
                item.buildUpon().setMediaMetadata(merged).build()
            }
        }

        override fun addListener(listener: Player.Listener) {
            sessionListeners.add(listener)
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            sessionListeners.remove(listener)
            super.removeListener(listener)
        }

        fun notifyMetadataChanged() {
            val emit = Runnable {
                val resolved = getMediaMetadata()
                val currentItem = getCurrentMediaItem()
                sessionListeners.forEach { listener ->
                    listener.onMediaMetadataChanged(resolved)
                    if (currentItem != null) {
                        listener.onMediaItemTransition(
                            currentItem,
                            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                        )
                    }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                emit.run()
            } else {
                mainHandler.post(emit)
            }
        }

        override fun getPlaybackState(): Int {
            val state = super.getPlaybackState()
            if (state == Player.STATE_IDLE && SongPlayer.awaitingStart && currentSongState.title.value.isNotBlank()) {
                return Player.STATE_BUFFERING
            }
            return state
        }

        override fun getPlayWhenReady(): Boolean {
            if (super.getPlaybackState() == Player.STATE_IDLE &&
                SongPlayer.awaitingStart &&
                currentSongState.title.value.isNotBlank()
            ) {
                return true
            }
            return super.getPlayWhenReady()
        }

        override fun hasNextMediaItem(): Boolean = true

        override fun hasPreviousMediaItem(): Boolean = true

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if ((mediaItemIndex == 0 || mediaItemIndex == currentMediaItemIndex) &&
                ProtectedSpotify.seekTo(positionMs)
            ) {
                return
            }
            super.seekTo(mediaItemIndex, positionMs)
        }

        override fun seekTo(positionMs: Long) {
            if (ProtectedSpotify.seekTo(positionMs)) return
            super.seekTo(positionMs)
        }

        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon()
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .build()

        override fun isCommandAvailable(command: Int): Boolean = when (command) {
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> true

            else -> super.isCommandAvailable(command)
        }

        override fun play() {
            if (!showingWeb) SongPlayer.play() else super.play()
        }

        override fun pause() {
            if (!showingWeb) SongPlayer.pause() else super.pause()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (!showingWeb) {
                if (playWhenReady) SongPlayer.play() else SongPlayer.pause()
            } else {
                super.setPlayWhenReady(playWhenReady)
            }
        }

        override fun seekToNext() = advance(true)

        override fun seekToNextMediaItem() = advance(true)

        override fun seekToPrevious() = advance(false)

        override fun seekToPreviousMediaItem() = advance(false)
    }

    /** Advance the in-app queue, then the Spotify shuffle transport, then adjacent. */
    private fun advance(
        forward: Boolean,
        expectedCurrentSongId: Int? = null,
        useSpotifyShuffleTransport: Boolean = true,
    ) {
        spotifyShuffleSuccessorFallback?.cancel()
        spotifyShuffleSuccessorFallback = null
        pendingSpotifyShuffleEndSongId = null
        preparedWebTransitionKey = null

        if (PlaybackQueue.advance(this, forward, expectedCurrentSongId) ||
            Tune.advance(this, forward, expectedCurrentSongId)
        ) {
            return
        }

        if (useSpotifyShuffleTransport && SpotifyWebPlayer.isSpotifyShuffleActive()) {
            val moved = if (forward) {
                SpotifyWebPlayer.nextShuffled()
            } else {
                SpotifyWebPlayer.previousShuffled()
            }
            if (moved) return
        }

        preparedWebTransitionKey = null
        if (expectedCurrentSongId != null &&
            currentSongState.songId.value != expectedCurrentSongId
        ) {
            return
        }
        // An automatic advance (expectedCurrentSongId is set) never starts the row that just ended. A queue
        // whose other rows are unavailable therefore stops instead of replaying the same row.
        val automatic = expectedCurrentSongId != null
        val currentId = currentSongState.songId.value
        val selection = PlaybackTransitionGuard.adjacent(
            currentSongState.queue.value,
            currentId,
            currentSongState.songIndex.value,
            forward,
            PlaybackTransitionGuard.skipUnavailable(),
            if (automatic) setOf(currentId) else emptySet(),
        ) ?: run {
            if (automatic) currentSongState.updatePlayingState(false)
            return
        }
        val song = selection.song
        currentSongState.updateSongState(
            song.coverUri,
            song.title,
            song.singer,
            true,
            song.id,
            selection.index,
            song.album,
        )
        SongPlayer.playSong(song.url, applicationContext)
    }

    private fun replayCurrent(expectedCurrentSongId: Int? = null) {
        if (expectedCurrentSongId != null &&
            currentSongState.songId.value != expectedCurrentSongId
        ) {
            return
        }
        val queue = currentSongState.queue.value
        val song = queue.firstOrNull { it.id == currentSongState.songId.value }
            ?: queue.getOrNull(currentSongState.songIndex.value)
            ?: return
        currentSongState.updatePlayingState(true)
        SongPlayer.playSong(song.url, applicationContext)
    }

    private fun handleNativePlaybackEnded(completed: SongPlayer.NativePlaybackIdentity) {
        if (SpotifyWebPlayer.ownsPlayback ||
            SongPlayer.isCrossfadeActive() ||
            completed.token == lastHandledNativeCompletionToken
        ) {
            return
        }
        val selection = PlaybackTransitionGuard.nativeCompletion(
            currentSongState.queue.value,
            currentSongState.songId.value,
            completed.songId,
            completed.query,
        ) ?: return
        lastHandledNativeCompletionToken = completed.token
        completeCurrent(selection.song.id, false)
    }

    private fun completeCurrent(
        expectedSongId: Int,
        webPlayback: Boolean,
        completedKind: String = "",
        completedId: String = "",
    ) {
        if (currentSongState.songId.value != expectedSongId) return
        val queue = currentSongState.queue.value
        val song = queue.firstOrNull { it.id == expectedSongId } ?: return

        if (isAutoDownloadAfterPlayEnabled(applicationContext)) {
            Log.d(TAG, "auto-download after play id=$expectedSongId")
            SongPlayer.autoDownloadAfterPlayback(song, applicationContext)
        }

        if (webPlayback &&
            completedKind == "track" &&
            !currentSongState.repeat.value
        ) {
            val context = currentSongState.spotifyPlaybackContext.value
            if (context != null &&
                context.isSupported() &&
                SpotifyWebPlayer.isSpotifyShuffleActive() &&
                SpotifyWebPlayer.awaitShuffledSuccessor(completedId)
            ) {
                pendingSpotifyShuffleEndSongId = expectedSongId
                spotifyShuffleSuccessorFallback?.cancel()
                spotifyShuffleSuccessorFallback = serviceScope.launch {
                    delay(9_000L)
                    if (pendingSpotifyShuffleEndSongId == expectedSongId &&
                        currentSongState.songId.value == expectedSongId
                    ) {
                        pendingSpotifyShuffleEndSongId = null
                    }
                }
                Log.d(
                    TAG,
                    "awaiting Spotify-owned ${SpotifyWebPlayer.spotifyShuffleMode.wireValue} " +
                        "successor after=$completedId",
                )
                return
            }
        }

        val contextSuccessor = if (webPlayback) {
            PlaybackTransitionGuard.spotifyContextSuccessor(
                queue,
                currentSongState.songId.value,
                currentSongState.songIndex.value,
                completedKind,
                completedId,
                currentSongState.spotifyPlaybackContext.value,
                currentSongState.shuffle.value,
                currentSongState.repeat.value,
            )
        } else {
            null
        }

        var continuedSpotifyContext = false
        if (contextSuccessor != null) {
            val context = currentSongState.spotifyPlaybackContext.value
            if (context != null) {
                continuedSpotifyContext = SongPlayer.continueSpotifyContext(
                    completedId,
                    contextSuccessor.song,
                    contextSuccessor.index,
                    context,
                    applicationContext,
                )
                if (continuedSpotifyContext) {
                    preparedWebTransitionKey = null
                    val next = contextSuccessor.song
                    currentSongState.updateSongState(
                        next.coverUri,
                        next.title,
                        next.singer,
                        true,
                        next.id,
                        contextSuccessor.index,
                        next.album,
                    )
                    Log.d(
                        TAG,
                        "Spotify context accepted successor completed=$completedId " +
                            "next=${next.spotifyTrackId} index=${contextSuccessor.index}",
                    )
                }
            }
            if (continuedSpotifyContext) return
        }

        if (currentSongState.consumeTrackReplay()) {
            replayCurrent(expectedSongId)
        } else if (queue.size > 1) {
            advance(true, expectedSongId, useSpotifyShuffleTransport = false)
        } else {
            if (webPlayback) SpotifyWebPlayer.abandonPlayback()
            currentSongState.updatePlayingState(false)
        }
    }

    private fun adoptSpotifyShuffledSuccessor(successor: SpotifyWebPlayer.ContextSuccessor) {
        if (SongPlayer.holdingFailedTrack || SongPlayer.awaitingStart) return
        val context = currentSongState.spotifyPlaybackContext.value
            ?.takeIf { it.isSupported() }
            ?: return
        if (!SpotifyWebPlayer.ownsPlayback ||
            !SpotifyWebPlayer.isSpotifyShuffleActive() ||
            !successor.shuffleMode.isEnabled()
        ) {
            return
        }
        if (currentSongState.shuffle.value) {
            currentSongState.updateShuffleState(false)
        }
        val queue = currentSongState.queue.value
        val completed = PlaybackTransitionGuard.spotifyCompletion(
            queue,
            currentSongState.songId.value,
            "track",
            successor.previousId,
            currentSongState.songIndex.value,
        ) ?: return
        var candidate = PlaybackTransitionGuard.spotifyShuffledQueueCandidate(
            queue,
            completed.song.id,
            completed.index,
            successor.previousId,
            successor.id,
        )

        val smartInsert = if (candidate == null &&
            successor.shuffleMode == SpotifyShuffleMode.SMART_SHUFFLE &&
            successor.title.isNotBlank()
        ) {
            SongsModel(
                id = stableSpotifySmartShuffleSongId(successor.id, queue),
                title = successor.title,
                album = successor.album,
                singer = successor.artist,
                coverUri = successor.artwork,
                url = SongPlayer.buildSpotifyPlayQuery(
                    successor.id,
                    successor.title,
                    successor.artist,
                ),
                spotifyTrackId = successor.id,
                explicit = false,
                durationMs = successor.durationState.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            )
        } else {
            null
        }

        if (candidate == null) {
            candidate = smartInsert?.let {
                PlaybackTransitionGuard.Selection(queue.size, it)
            }
            if (candidate == null) {
                Log.w(
                    TAG,
                    "rejected Spotify ${successor.shuffleMode.wireValue} successor " +
                        "outside queue previous=${successor.previousId} next=${successor.id}",
                )
                return
            }
        }

        if (smartInsert != null) {
            currentSongState.updateQueue(queue + smartInsert, context)
        } else if (candidate.song.durationMs <= 0 && successor.durationState in 1..Int.MAX_VALUE.toLong()) {
            // The Spotify web player reports the length of the track that follows; it fills a song
            // whose length is still unknown and is not part of the queue update above.
            val duration = successor.durationState.toInt()
            currentSongState.updateMissingDuration(candidate.song.url, duration)
            candidate = candidate.copy(song = candidate.song.copy(durationMs = duration))
        }
        if (!SongPlayer.continueSpotifyContext(
                successor.previousId,
                candidate.song,
                candidate.index,
                context,
                applicationContext,
                true,
            )
        ) {
            if (smartInsert != null) {
                currentSongState.updateQueue(queue, context)
            }
            return
        }

        spotifyShuffleSuccessorFallback?.cancel()
        spotifyShuffleSuccessorFallback = null
        pendingSpotifyShuffleEndSongId = null
        preparedWebTransitionKey = null
        val next = candidate.song
        currentSongState.updateSongState(
            next.coverUri,
            next.title,
            next.singer,
            true,
            next.id,
            candidate.index,
            next.album,
        )
        Log.d(
            TAG,
            "adopted Spotify ${successor.shuffleMode.wireValue} successor " +
                "previous=${successor.previousId} next=${successor.id} " +
                "index=${candidate.index} smartInserted=${smartInsert != null}",
        )
    }

    private fun stableSpotifySmartShuffleSongId(spotifyId: String, queue: List<SongsModel>): Int {
        var id = ("spotify-smart:$spotifyId").hashCode() and Int.MAX_VALUE
        if (id < 1) id = 1
        queue.forEach { song ->
            if (song.id == id && song.spotifyTrackId != spotifyId) {
                id = if (id == Int.MAX_VALUE) 1 else id + 1
            }
        }
        return id
    }

    /** Preload the next Spotify item when the web engine will own the next track. */
    private fun maybePrepareWebTransition() {
        if (!isWebPlaybackEnabled(applicationContext) || !SongPlayer.webPlaybackActive()) {
            return
        }
        val queue = currentSongState.queue.value
        if (queue.isEmpty()) return
        if (queue.size == 1 && !currentSongState.repeat.value) return

        var currentIndex = currentSongState.songIndex.value
        if (currentIndex !in queue.indices ||
            queue[currentIndex].id != currentSongState.songId.value
        ) {
            currentIndex = queue.indexOfFirst { it.id == currentSongState.songId.value }
        }
        currentIndex = currentIndex.coerceIn(0, queue.lastIndex)
        val context = currentSongState.spotifyPlaybackContext.value

        if (!currentSongState.repeat.value &&
            context != null &&
            context.isSupported() &&
            SpotifyWebPlayer.isSpotifyShuffleActive()
        ) {
            if (Regex("[A-Za-z0-9]{22}").matches(queue[currentIndex].spotifyTrackId)) {
                val key = "${currentSongState.songId.value}:spotify:" +
                    SpotifyWebPlayer.spotifyShuffleMode.wireValue
                if (preparedWebTransitionKey == key) return
                preparedWebTransitionKey = key
                SpotifyWebPlayer.prepareShuffledNext()
                return
            }
        }

        val next = if (currentSongState.repeat.value) {
            queue[currentIndex]
        } else {
            queue[if (currentIndex < queue.lastIndex) currentIndex + 1 else 0]
        }
        val kind: String
        val id: String
        if (Regex("[A-Za-z0-9]{22}").matches(next.spotifyTrackId)) {
            kind = "track"
            id = next.spotifyTrackId
        } else {
            if (!next.url.startsWith("episode:")) return
            val episodeId = next.url.removePrefix("episode:")
            if (!Regex("[A-Za-z0-9]{22}").matches(episodeId)) return
            kind = "episode"
            id = episodeId
        }
        if (downloadedPathForQuery(applicationContext, next.url) != null) return

        val current = queue[currentIndex]
        val selection = PlaybackTransitionGuard.spotifyContextSuccessor(
            queue,
            current.id,
            currentIndex,
            "track",
            current.spotifyTrackId,
            currentSongState.spotifyPlaybackContext.value,
            currentSongState.shuffle.value,
            currentSongState.repeat.value,
        )
        val expectedIndex = if (currentIndex < queue.lastIndex) currentIndex + 1 else -1
        val directSuccessor = selection?.index == expectedIndex
        val key = "${currentSongState.songId.value}:$kind:$id:" +
            "${currentSongState.shuffle.value}:${currentSongState.repeat.value}:$directSuccessor"
        if (preparedWebTransitionKey == key) return
        preparedWebTransitionKey = key
        SpotifyWebPlayer.prepareNext(kind, id, directSuccessor)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val accepted = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            val commands = SessionCommands.Builder()
            commands.add(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
            for (code in 50000..50006) commands.add(code)
            commands.add(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_SMART_SHUFFLE, Bundle.EMPTY))
            if (controller.packageName == packageName) {
                commands.add(SessionCommand(SpotishitWidgets.TOGGLE_COMMAND, Bundle.EMPTY))
            }
            Controls.commands(commands)
            accepted.setAvailableSessionCommands(commands.build())
            val buttons = buildSystemMediaButtons()
            accepted.setCustomLayout(buttons)
            accepted.setMediaButtonPreferences(buttons)
            return accepted.build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val result = when (customCommand.customAction) {
                SpotishitWidgets.TOGGLE_COMMAND -> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
                    }
                    if (currentSongState.playingState.value) SongPlayer.pause() else SongPlayer.play()
                    0
                }

                ACTION_LIKE -> {
                    handleSystemLike()
                    0
                }

                ACTION_SHUFFLE -> {
                    handleSystemShuffle(false)
                    0
                }

                ACTION_SMART_SHUFFLE -> {
                    handleSystemShuffle(true)
                    0
                }

                else -> Controls.command(customCommand.customAction)
            }
            return Futures.immediateFuture(SessionResult(result))
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean = Controls.mediaButton(intent)

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "spotui"), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            LibraryResult.ofItemList(ImmutableList.copyOf(childrenOf(parentId)), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val song = trackById[mediaId]
            val result = if (song != null) {
                LibraryResult.ofItem(playable(song), null)
            } else {
                LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            }
            return Futures.immediateFuture(result)
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val requested = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull()
            val song = requested?.let { trackById[it.mediaId] }
            if (song != null && requested != null) {
                val queue = queueByTrackId[requested.mediaId] ?: listOf(song)
                currentSongState.updateQueue(queue)
                val index = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                currentSongState.updateSongState(
                    song.coverUri,
                    song.title,
                    song.singer,
                    true,
                    song.id,
                    index,
                    song.album,
                )
                SongPlayer.playSong(song.url, applicationContext)
            }
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    emptyList(),
                    C.INDEX_UNSET,
                    C.TIME_UNSET,
                ),
            )
        }
    }

    private suspend fun childrenOf(parentId: String): List<MediaItem> = when {
        parentId == ROOT -> listOf(
            folder(NODE_LIKED, "Liked Songs"),
            folder(NODE_DOWNLOADS, "Downloads"),
            folder(NODE_PLAYLISTS, "Playlists"),
            folder(NODE_ALBUMS, "Albums"),
        )

        parentId == NODE_LIKED ->
            registerTracks(
                NODE_LIKED,
                lastSuccess(repository.provideLikedSongs()).orEmpty(),
            )

        parentId == NODE_DOWNLOADS ->
            registerTracks(NODE_DOWNLOADS, getDownloadedSongs(applicationContext))

        parentId == NODE_PLAYLISTS -> libraryEntries()
            .filter {
                it.isPlaylist &&
                    it.spotifyId != "liked-songs" &&
                    it.spotifyId != "downloaded-offline"
            }
            .map { folder("playlist/${it.spotifyId}", it.name, it.coverUri) }

        parentId == NODE_ALBUMS -> libraryEntries()
            .filter { !it.isPlaylist }
            .map {
                folder(
                    "album/${Uri.encode(it.name)}/${Uri.encode(it.artists)}",
                    it.name,
                    it.coverUri,
                )
            }

        parentId.startsWith("playlist/") -> registerTracks(
            parentId,
            lastSuccess(
                repository.providePlaylistSongs(parentId.removePrefix("playlist/")),
            ).orEmpty(),
        )

        parentId.startsWith("album/") -> {
            val parts = parentId.removePrefix("album/").split('/')
            val name = Uri.decode(parts.getOrElse(0) { "" })
            val artist = Uri.decode(parts.getOrElse(1) { "" })
            registerTracks(
                parentId,
                lastSuccess(repository.provideAlbumSongs(name, artist)).orEmpty(),
            )
        }

        else -> emptyList()
    }

    private suspend fun libraryEntries(): List<LibraryEntry> =
        lastSuccess(repository.provideLibrary()).orEmpty()

    /** Runs a (possibly paged) response flow to completion and keeps the final data. */
    private suspend fun <T> lastSuccess(flow: Flow<Response<T>>): T? =
        runCatching { flow.toList() }.getOrNull()
            ?.filterIsInstance<Response.Success<T>>()
            ?.lastOrNull()
            ?.data

    private fun registerTracks(parentId: String, songs: List<SongsModel>): List<MediaItem> {
        songs.forEach { song ->
            trackById["song/${song.id}"] = song
            queueByTrackId["song/${song.id}"] = songs
        }
        return songs.map { playable(it) }
    }

    private fun folder(id: String, title: String, coverUri: String = ""): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .apply { if (coverUri.isNotBlank()) setArtworkUri(Uri.parse(coverUri)) }
                    .build(),
            )
            .build()

    private fun playable(song: SongsModel): MediaItem =
        MediaItem.Builder()
            .setMediaId("song/${song.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.singer)
                    .setAlbumTitle(song.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .apply {
                        if (song.coverUri.isNotBlank()) setArtworkUri(Uri.parse(song.coverUri))
                    }
                    .build(),
            )
            .build()

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                result.set(block())
            } catch (error: Exception) {
                result.setException(error)
            }
        }
        return result
    }

    /**
     * Mirrors the player's play state into the playback state. A restored session starts playing
     * asynchronously and does not always pass through the native playing callback, so the playing
     * state (and the widgets that show it) follows the player itself. Web playback reports its own state.
     */
    private var watchedPlayingPlayer: Player? = null

    private fun watchPlayingState(player: Player) {
        watchedPlayingPlayer = player
        com.music.spotui.connect.ConnectManager.watchPlayer(player)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (watchedPlayingPlayer !== player) return
                SpotishitWidgets.playingChanged(this@PlaybackService, isPlaying)
                if (!SpotifyWebPlayer.ownsPlayback) currentSongState.updatePlayingState(isPlaying)
                com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
            }
        })
    }

    /**
     * Puts the saved session back into the playback state when nothing is loaded yet, so that a
     * widget or media button can resume it after the service was stopped or the app was force-stopped.
     * The UI restores the same session when it opens, and that restore is skipped once a title is set.
     */
    private fun restoreLastSession() {
        if (currentSongState.title.value.isNotBlank()) return
        val restored = loadLastPlaybackSession(this) ?: return
        val queue = restored.queue.ifEmpty { listOf(restored.song) }
        val index = restored.songIndex.takeIf { it in queue.indices && queue[it].id == restored.song.id }
            ?: queue.indexOfFirst { it.id == restored.song.id }.coerceAtLeast(0)
        currentSongState.restoreQueue(
            queue,
            SpotifyPlaybackContext.from(restored.spotifyContextKind, restored.spotifyContextId),
            restored.shuffle,
            restored.trackRepeat,
        )
        currentSongState.updateSongState(
            restored.song.coverUri,
            restored.song.title,
            restored.song.singer,
            false,
            restored.song.id,
            index,
            restored.song.album,
        )
        SongPlayer.setRestorePoint(restored.song.url, restored.positionMs)
    }

    override fun onDestroy() {
        snapshotWrites?.dispose()
        snapshotWrites = null
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        com.music.spotui.lockscreen.LockGlowPublisher.detach(this)
        strayWebAudioCheck?.let { strayWebAudioHandler.removeCallbacks(it) }
        strayWebAudioCheck = null
        SpicyNotification.detach(this)
        spotifyShuffleSuccessorFallback?.cancel()
        spotifyShuffleSuccessorFallback = null
        serviceScope.cancel()
        SpotishitWidgets.playbackStopped(this)
        SongPlayer.onPlayerSwapped = null
        SongPlayer.setOnNativePlayingChanged(null)
        SongPlayer.setOnNativePlaybackEnded(null)
        SpotifyWebPlayer.onPlaybackSourceAvailable = null
        SpotifyWebPlayer.onStateChanged = null
        SpotifyWebPlayer.onPlaybackEnded = null
        SpotifyWebPlayer.onContextSuccessor = null
        SongPlayer.release()
        webPlayer?.release()
        webPlayer = null
        sessionPlayerWrapper = null
        mediaSession?.release()
        mediaSession = null
        bitmapLoaderExecutor?.shutdown()
        bitmapLoaderExecutor = null
        super.onDestroy()
    }

    /**
     * Loads artwork for the media session (notification, lock screen, connected cars).
     *
     * Offline-pinned artwork is read first. Network images then come from the image loader's disk
     * cache, which the app's own screens fill, so artwork that is shown in the app is also shown on
     * the lock screen without a network connection. Only an image that is not cached is
     * downloaded, through the same loader so that it is cached for the next time. Media3's
     * DataSourceBitmapLoader remains the fallback and handles every other scheme.
     */
    private class SpotishitBitmapLoader(
        private val context: Context,
        private val executor: com.google.common.util.concurrent.ListeningExecutorService,
        private val delegate: DataSourceBitmapLoader,
    ) : BitmapLoader {
        override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = delegate.decodeBitmap(data)

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val normalized = normalizeSessionArtworkUri(uri.toString()) ?: uri
            val scheme = normalized.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return delegate.loadBitmap(normalized)
            return executor.submit<Bitmap> {
                val manager = com.bumptech.glide.Glide.with(context)
                loadSessionCover(context, manager, normalized.toString())
                    ?: throw java.io.IOException("Artwork unavailable")
            }
        }
    }
}

internal fun normalizeSessionArtworkUriString(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return if (trimmed.startsWith("/")) "file://$trimmed" else com.music.spotui.stream.NowArtwork.normalize(trimmed)
}

internal fun normalizeSessionArtworkUri(raw: String?): Uri? =
    normalizeSessionArtworkUriString(raw)?.let(Uri::parse)

internal data class SessionMetadataFields(
    val title: String?,
    val artist: String?,
    val album: String?,
    val artworkUriString: String?,
    val clearArtworkData: Boolean,
)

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
    val trackChanged = cleanTitle.isNotEmpty() && cleanBaseTitle.isNotEmpty() && cleanBaseTitle != cleanTitle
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
    builder.setArtworkUri(merged.artworkUriString?.let(Uri::parse))
    if (merged.clearArtworkData) {
        builder.setArtworkData(null, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
    }
    // The cover itself, when it is already loaded, so system surfaces need no separate image load.
    if (artworkData != null) {
        builder.setArtworkData(artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
    }
    return builder.build()
}
