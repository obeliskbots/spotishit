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
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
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
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.music.spotui.MainActivity
import com.music.spotui.audio.dac.DacVolume
import com.music.spotui.auto.CarArrangement
import com.music.spotui.auto.CarArtwork
import com.music.spotui.auto.CarConnection
import com.music.spotui.auto.CarDevice
import com.music.spotui.device.Autoplay
import com.music.spotui.auto.CarLink
import com.music.spotui.auto.CarQueue
import com.music.spotui.auto.CarSignIn
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.isAutoDownloadAfterPlayEnabled
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.lyrics.SpicyNotification
import com.music.spotui.play.LikeBus
import com.music.spotui.play.ListEnd
import com.music.spotui.play.PreviousSong
import com.music.spotui.stream.Controls
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.PlaybackCommands
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.ProtectedOwnership
import com.music.spotui.stream.ProtectedSpotify
import com.music.spotui.stream.Tune
import com.music.spotui.threads.Workers
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.widget.SpotishitWidgets
import com.music.spotui.ui.widget.WidgetCommands
import com.music.spotui.ui.widget.WidgetSnapshot
import com.music.spotui.ui.widget.WidgetUpNext
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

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
class PlaybackService : MediaLibraryService(), PlaybackCommands {

    @Inject
    lateinit var currentSongState: CurrentSongState

    @Inject
    lateinit var repository: AppRepository

    private var mediaSession: MediaLibrarySession? = null
    private var webPlayer: WebMediaPlayer? = null
    private var sessionPlayer: SessionPlayer? = null
    private var bitmapLoaderExecutor: com.google.common.util.concurrent.ListeningExecutorService? = null
    /** Whether the web player is what the session shows. */
    internal var showingWeb = false
        private set
    private var lastSystemControlTrackId: String? = null
    private var lastSystemShuffleMode: SpotifyShuffleMode? = null
    private var lastPublishedSystemButtons: List<CommandButton>? = null
    private var pendingSpotifyShuffleEndSongId: Int? = null
    private var preparedWebTransitionKey: String? = null
    private var spotifyShuffleSuccessorFallback: Job? = null
    private var lastHandledNativeCompletionToken = Long.MIN_VALUE
    private var lastAutoCacheCurrentSongId = Int.MIN_VALUE

    /** Pauses web player audio that the app does not present. */
    private val strayWebAudio by lazy { StrayWebAudio(currentSongState) }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Follows whether the phone projects to a car through Android Auto. */
    private var carConnection: CarConnection? = null

    /**
     * Car controllers connected to the session, by [carKey]: in-car Android head units and the
     * templated car screens.
     */
    private val carControllers = java.util.Collections.synchronizedSet(HashSet<String>())

    /** True when the service runs in the car itself, whose own media screen shows the session. */
    internal val inCar by lazy { CarDevice.isCar(this) }

    /**
     * True while a car shows the session: the car this runs in, Android Auto projecting, or an
     * automotive controller or the templated car screens connected. The car buttons and the car queue are offered only then.
     */
    internal val carActive: Boolean
        get() = inCar || carConnection?.isConnected == true || carControllers.isNotEmpty()

    /** What a car or another media browser sees of the library and starts from it. */
    internal val carLibrary by lazy { CarLibrary(this, repository, currentSongState, serviceScope, ::refreshSystemMediaButtons) }

    /** The address of the cover at [source] as the session names it. A car's own media screen reads no web addresses. */
    internal fun coverAddress(source: String): Uri? = if (inCar) CarArtwork.uri(this, source) else Uri.parse(source)

    /** In the car itself: its media screen asks again for what the sign-in or the settings can have changed. */
    private val carLibraryChanged = Runnable {
        serviceScope.launch {
            val session = mediaSession ?: return@launch
            if (!CarSignIn.needed(this@PlaybackService)) session.clearReplicatedLibraryError()
            for (list in CarArrangement.lists(this@PlaybackService)) session.notifyChildrenChanged(list, Int.MAX_VALUE, null)
        }
    }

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

    /** The like and shuffle actions shown on the notification, lock screen and connected watches, or a car's buttons. */
    fun buildSystemMediaButtons(): List<CommandButton> {
        val song = currentSongModel()
        val liked = song != null && isSongLiked(this, song.id.toString())
        if (!carActive) return SessionButtons.phone(this, song, liked)
        return SessionButtons.car(
            song,
            liked,
            currentSongState.trackRepeat.value,
            radioOn = carLibrary.radioOn,
        )
    }

    /** The car's Shuffle button: off, then shuffle, then Smart Shuffle, then off again. */
    private fun cycleCarShuffle() {
        SpotifyWebPlayer.setSpotifyShuffleMode(SpotifyWebPlayer.displayedSpotifyShuffleMode.next(this))
        currentSongState.updateShuffleState(false)
        sessionPlayer?.notifyShuffleModeChanged()
        refreshSystemMediaButtons()
    }

    /** The car's Repeat button: off, then the list, then the current song, then off again. */
    private fun cycleCarRepeat() {
        val next = when (currentSongState.trackRepeat.value) {
            TrackRepeat.OFF -> TrackRepeat.LIST
            TrackRepeat.LIST -> TrackRepeat.ON
            TrackRepeat.ONCE, TrackRepeat.ON -> TrackRepeat.OFF
        }
        currentSongState.setTrackRepeat(next)
        sessionPlayer?.notifyRepeatModeChanged()
        refreshSystemMediaButtons()
    }

    /** A car connected or disconnected: the buttons and the queue the session reports change. */
    private fun carStateChanged() {
        Log.i(TAG_CAR, "Car ${if (carActive) "connected" else "disconnected"}")
        if (carActive) carLibrary.prewarm()
        com.music.spotui.connect.RemoteFollow.setPhoneOnly(carActive)
        com.music.spotui.net.RadioUse.inCar = carActive
        SessionAnnouncements.carChanged(carActive)
        refreshSystemMediaButtons()
        sessionPlayer?.notifyQueueChanged()
    }

    /** Carries out what the home screen widgets ask for. */
    private val widgetControls by lazy {
        WidgetControls(this, serviceScope, currentSongState, repository, this, ::skipToRow) { sessionPlayer }
    }

    /** Plays row [index] of the queue, the occurrence the listener chose. */
    internal fun skipToRow(index: Int) {
        val queue = currentSongState.queue.value
        if (index !in queue.indices) return
        val song = queue[index]
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, applicationContext)
    }

    /**
     * Requests the opposite like state for the current track from a system surface.
     * The change is applied when Spotify confirms it; the system buttons are refreshed then.
     */
    override fun handleSystemLike() {
        val song = currentSongModel() ?: return
        val target = LikeToggle.target(isSongLiked(this, song.id.toString()))
        SpotifySync.setLiked(this, song.id, song.spotifyTrackId, target, song) { _ ->
            refreshSystemMediaButtons()
        }
    }

    /** Toggle plain or smart shuffle from a system surface. */
    override fun handleSystemShuffle(smart: Boolean) {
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
        sessionPlayer?.notifyShuffleModeChanged()
        refreshSystemMediaButtons()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) ForegroundWatch.startedByKey(this)
        if (intent?.action == Autoplay.ACTION) Autoplay.started(this, serviceScope, widgetControls::resume, widgetControls::playList)
        return super.onStartCommand(intent, flags, startId)
    }

    private val shownNotification = ShownNotification(this)

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (SpicyNotification.deferUpdate(this, session)) return
        if (shownNotification.isCurrent(session, startInForegroundRequired)) return
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    /** Re-publish the custom system buttons after their state changed. */
    override fun refreshSystemMediaButtons() {
        val session = mediaSession ?: return
        val buttons = buildSystemMediaButtons()
        if (buttons == lastPublishedSystemButtons) return
        lastPublishedSystemButtons = buttons
        session.setMediaButtonPreferences(buttons)
    }

    override fun onCreate() {
        com.music.spotui.AppUse.begin()
        SpicyLyrics.attachService(this)
        super.onCreate()
        sendSnapshotApplyNotifications()
        watchScreenForCover()
        SpicyNotification.attach(this)
        ForegroundWatch.attach(this)
        LikeBus.attach(this)
        Tune.service(this)
        HomeCache.addRetireListener(carLibrary.dropLists)
        if (inCar) {
            HomeCache.addRetireListener(carLibraryChanged)
            CarSignIn.onPagesClosed = carLibraryChanged::run
        }
        restoreLastSession()
        ListEnd.repository = repository
        continueNearListEnd()
        updateWidgets()
        followSong()
        followRepeatAndQueue()
        followPlayState()
        carConnection = CarConnection(this) { carStateChanged() }
        SongPlayer.bindState(currentSongState)
        WidgetCommands.handler = { args -> widgetControls.handle(args) }
        followNativePlayer()
        SongPlayer.ensureCreated(this)
        val base = SongPlayer.exoPlayer ?: return

        SessionAnnouncements.watch(this)
        createSession(base)
        // A Cast speaker's state changes reach the session through the wrapper (see SpeakerCast).
        com.music.spotui.cast.SpeakerCast.onSessionChange = { sessionPlayer?.castChanged() }
        // A DAC that the app drives itself has a volume of its own, which the volume keys change.
        serviceScope.launch { DacVolume.level.drop(1).collect { sessionPlayer?.volumeChanged() } }
        attachLockGlow()
        followPlayerSwaps()
        SongPlayer.onStartChanged = { sessionPlayer?.startChanged() }
        com.music.spotui.audio.PauseFade.onPauseReported = { sessionPlayer?.pauseReported() }
        syncSessionPlayer()
        SpotifyWebPlayer.onPlaybackSourceAvailable = null
        followWebPlayer()
    }

    /** Asks for more songs before the list ends. */
    private fun continueNearListEnd() {
        serviceScope.launch {
            // While music plays: when one of the last two songs of a list starts, or shuffle or an
            // edit of the queue makes the current song one of them, Autoplay asks for
            // recommendations so they are queued before the list ends (see ListEnd).
            snapshotFlow {
                Triple(currentSongState.songId.value, currentSongState.songIndex.value, currentSongState.queue.value.size)
                    .takeIf { currentSongState.playingState.value }
            }.filterNotNull().collect { ListEnd.topUp(currentSongState, applicationContext) }
        }
    }

    /** Keeps the home screen widgets showing the current state. */
    private fun updateWidgets() {
        serviceScope.launch {
            snapshotFlow {
                val queue = currentSongState.queue.value
                val index = currentSongState.songIndex.value
                val songId = currentSongState.songId.value
                // Read so that a shuffle change emits a new snapshot; the shown mode comes from the
                // framework-wide shuffle state below.
                currentSongState.shuffle.value
                val song = queue.firstOrNull { it.id == songId }
                WidgetSnapshot(
                    title = currentSongState.title.value,
                    artist = currentSongState.singer.value,
                    playing = currentSongState.playingState.value,
                    hasPrevious = index > 0,
                    art = currentSongState.coverUri.value,
                    trackId = song?.spotifyTrackId.orEmpty(),
                    songId = songId,
                    liked = isSongLiked(this@PlaybackService, songId.toString()),
                    savable = com.music.spotui.ui.components.SaveSheet.canSave(song?.url),
                    shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode != SpotifyShuffleMode.OFF,
                    repeat = currentSongState.trackRepeat.value.name,
                    preparing = currentSongState.preparingState.value,
                    next = WidgetUpNext.rows(queue, index),
                )
            }.collect { SpotishitWidgets.update(this@PlaybackService, it) }
        }
    }

    /** Shows the details of the current song in the session and loads its cover and those next to it. */
    private fun followSong() {
        serviceScope.launch {
            snapshotFlow {
                listOf(
                    currentSongState.songId.value.toString(),
                    currentSongState.title.value,
                    currentSongState.singer.value,
                    currentSongState.songAlbum.value,
                    currentSongState.coverUri.value,
                )
            }.collect {
                if (!showingWeb) {
                    sessionPlayer?.notifyMetadataChanged()
                }
                covers.load()
                refreshSystemMediaButtons()
                com.music.spotui.lockscreen.LockGlowPublisher.songChanged()
                // A track change while paused reaches BackgroundMemory through one idle check.
                com.music.spotui.lyrics.SpicyIdle.playbackChanged()
            }
        }
        serviceScope.launch {
            // The covers next to the current song are loaded ahead whenever they change: a new
            // queue, a shuffle, or a cover address that was looked up after the queue was set.
            snapshotFlow {
                val queue = currentSongState.queue.value
                val index = currentSongState.songIndex.value
                listOf(index + 1, index + 2, index - 1).map { queue.getOrNull(it)?.coverUri.orEmpty() }
            }.collect {
                covers.prefetchNeighbours()
            }
        }
    }

    /** Passes changes of the repeat mode on, and in a car also those of the queue. */
    private fun followRepeatAndQueue() {
        serviceScope.launch {
            snapshotFlow { currentSongState.trackRepeat.value }
                .collect { mode ->
                    Log.i(TAG, "repeat mode $mode")
                    if (!showingWeb) {
                        sessionPlayer?.notifyRepeatModeChanged()
                    }
                    // The car's Repeat button shows the mode.
                    if (carActive) refreshSystemMediaButtons()
                }
        }
        serviceScope.launch {
            // While a car is connected the session reports the queue around the current song
            // (see CarQueue); a new queue or another current row changes it.
            snapshotFlow {
                Triple(
                    System.identityHashCode(currentSongState.queue.value),
                    currentSongState.songIndex.value,
                    currentSongState.songId.value,
                )
            }.collect {
                if (carActive) {
                    sessionPlayer?.notifyQueueChanged()
                    refreshSystemMediaButtons()
                }
            }
        }
    }

    /** Tells everything that rests while nothing plays that playback started or stopped. */
    private fun followPlayState() {
        serviceScope.launch {
            snapshotFlow { currentSongState.playingState.value }
                .collect {
                    com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
                    ForegroundWatch.playbackChanged()
                    // The listening samplers stop while nothing plays; this starts them again.
                    com.music.spotui.replay.PlaybackObserver.poke()
                    com.music.spotui.play.PlayHistory.playbackChanged()
                    // What the AI DJ says over a song waits while the song is paused.
                    com.music.spotui.dj.DjHook.playbackChanged()
                    // So does the look for changes to show on a watch.
                    com.music.spotui.wear.WearHook.playbackChanged()
                    // The Connect sample loop also stops while nothing plays.
                    com.music.spotui.connect.ConnectManager.wakeSamples()
                    // The Orpheon track poll runs only while music plays as well.
                    com.music.spotui.orpheon.OrpheonRuntime.playbackChanged()
                    // And the look for parts to skip in an episode.
                    com.music.spotui.podcast.SponsorSkip.playbackChanged()
                    // So does the web player idle check, which also reports the track to BackgroundMemory.
                    com.music.spotui.lyrics.SpicyIdle.playbackChanged()
                }
        }
    }

    /** Takes over the state of the app's own player and goes on when a song ends in it. */
    private fun followNativePlayer() {
        SongPlayer.setOnNativePlayingChanged { told ->
            serviceScope.launch {
                // At the end of a song the next one can already play by the time this runs.
                val playing = told || SongPlayer.isPlaying()
                if (!SpotifyWebPlayer.ownsPlayback) {
                    currentSongState.updatePlayingState(playing)
                    currentSongState.updatePreparingState(!playing && SongPlayer.isBufferingOrLoading())
                }
                strayWebAudio.scheduleCheck()
                com.music.spotui.connect.ConnectManager.onPlayerPlayingChanged(playing)
                // The play state may already be set when the player starts, so the collector does not run again.
                com.music.spotui.lyrics.SpicyIdle.playbackChanged()
            }
        }
        SongPlayer.setOnNativePlaybackEnded { completed ->
            serviceScope.launch { handleNativePlaybackEnded(completed) }
        }
    }

    /** Creates the media session with [base] as its player, and the player that stands for the web player. */
    private fun createSession(base: ExoPlayer) {
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            activityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        webPlayer = WebMediaPlayer(
            looper = mainLooper,
            currentSongState = currentSongState,
            onAdvance = { forward -> advance(forward) },
            artworkProvider = { covers.current() },
            onSkipToRow = { row -> skipToRow(row) },
            coverAddress = ::coverAddress,
        )

        val bitmapExecutor = MoreExecutors.listeningDecorator(Workers.pool("spotishit-media-art", 2))
        bitmapLoaderExecutor = bitmapExecutor
        val bitmapLoader = CacheBitmapLoader(
            SessionBitmapLoader(
                applicationContext,
                bitmapExecutor,
                DataSourceBitmapLoader(applicationContext),
                coverKeyOf = { data -> covers.keyOf(data) },
            ),
        )
        PhoneCovers.onAskAgain = { if (!showingWeb) covers.lookAgainOnPhone() }
        val initialButtons = buildSystemMediaButtons()
        lastPublishedSystemButtons = initialButtons
        mediaSession = MediaLibrarySession.Builder(this, wrap(base), LibraryCallback())
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(bitmapLoader)
            .setMediaButtonPreferences(initialButtons)
            .setSessionExtras(buildSessionExtras())
            .apply {
                // A car shows the button to the sign-in only with an error that stops playback.
                if (inCar) setLibraryErrorReplicationMode(MediaLibrarySession.LIBRARY_ERROR_REPLICATION_MODE_FATAL)
            }
            .build()
        if (inCar) carStateChanged()
        mediaSession?.player?.let(::watchPlayingState)
    }

    /** Lets the lock screen player and the live wallpaper follow the player and the current song. */
    private fun attachLockGlow() {
        com.music.spotui.lockscreen.LockPlayer.attach(this)
        com.music.spotui.lockscreen.LockGlowPublisher.attach(this, { mediaSession?.player }, { covers.load() }) {
            val title = currentSongState.title.value
            // The queue entry carries the catalog ID and length; the player may still hold the
            // previous song while the new one loads, so its length is not used.
            val entry = currentSongState.queue.value.getOrNull(currentSongState.songIndex.value)
                ?.takeIf { it.id == currentSongState.songId.value }
            com.music.spotui.lockscreen.LockGlowPublisher.Song(
                key = currentSongState.songId.value.toString() + "|" + title + "|" + currentSongState.singer.value,
                title = title,
                artist = currentSongState.singer.value,
                album = currentSongState.songAlbum.value,
                durationMs = entry?.durationMs?.toLong()?.takeIf { it > 0L } ?: 0L,
                trackId = entry?.spotifyTrackId?.takeIf { it.length == 22 }.orEmpty(),
                cover = normalizeSessionArtworkUriString(currentSongState.coverUri.value).orEmpty(),
            )
        }
    }

    /** Puts a player that takes over, for example after a crossfade, into the session. */
    private fun followPlayerSwaps() {
        SongPlayer.onPlayerSwapped = { newPlayer ->
            if (ProtectedOwnership.nativeOwns()) showingWeb = false
            if (!showingWeb) {
                mediaSession?.let { session ->
                    SpicyNotification.begin()
                    val wrapped = wrap(newPlayer)
                    session.player = wrapped
                    watchPlayingState(wrapped)
                }
                currentSongState.updatePlayingState(newPlayer.isPlaying)
                currentSongState.updatePreparingState(SongPlayer.isBufferingOrLoading())
            }
            strayWebAudio.scheduleCheck()
            com.music.spotui.lyrics.SpicyIdle.playbackChanged()
            com.music.spotui.abloop.AbLoops.playerChanged()
        }
    }

    /** Follows the web player: its state, the end of a song and the song it goes on with by itself. */
    private fun followWebPlayer() {
        SpotifyWebPlayer.onStateChanged = { webStateChanged() }
        webStateChanged()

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

    /** Shows the state of the web player, or that of the player that took over from it. */
    private fun webStateChanged() {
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
        strayWebAudio.scheduleCheck()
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
            sessionPlayer = null
            webPlayer ?: return
        } else {
            wrap(SongPlayer.exoPlayer ?: return)
        }
        showingWeb = wantWeb
        SpicyNotification.begin()
        session.player = nextPlayer
        if (!showingWeb) covers.load()
    }

    /** The covers of the current song and its neighbours, for the session's metadata. */
    internal val covers by lazy { SessionCovers(applicationContext, serviceScope, currentSongState, ::publishCover) }
    private var screenReceiver: android.content.BroadcastReceiver? = null
    private var snapshotWrites: androidx.compose.runtime.snapshots.ObserverHandle? = null

    /** Shows the session's details again after the cover of the current song was loaded. */
    private fun publishCover() {
        if (!showingWeb) {
            sessionPlayer?.notifyMetadataChanged()
        } else {
            webPlayer?.refresh(force = true)
        }
    }

    private companion object {
        const val TAG = "PlaybackService"
        private const val TAG_CAR = "SpotishitCar"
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
                    covers.load(recheckCache = com.music.spotui.update.NetworkNotice.isPoorOrOffline(context))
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
        SessionPlayer(base, this).also { sessionPlayer = it }

    override fun skip(forward: Boolean) {
        if (if (forward) com.music.spotui.room.RoomGate.interceptNext() else com.music.spotui.room.RoomGate.interceptPrevious()) return
        if (forward) advance(true) else previous()
    }

    override fun previousSong() {
        if (!com.music.spotui.room.RoomGate.interceptPrevious()) advance(false)
    }

    /** The Previous button (see [PreviousSong]). A followed device decides by its own position. */
    private fun previous() {
        if (!com.music.spotui.connect.RemoteFollow.live && PreviousSong.restarts()) PreviousSong.startAgain(applicationContext)
        else advance(false)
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
        // A Next or Previous the listener asked for (no expected song: not an automatic advance)
        // counts as a choice at the request, whichever path below plays it.
        if (expectedCurrentSongId == null) {
            currentSongState.noteUserSelection()
            currentSongState.endRepeatCount()
        }
        if (expectedCurrentSongId == null && com.music.spotui.connect.RemoteFollow.forwardSkip(forward)) return
        if (expectedCurrentSongId == null && forward && CrossfadeStart.finishBlend()) return

        if (PlaybackQueue.advance(currentSongState, applicationContext, forward, expectedCurrentSongId) ||
            Tune.advance(applicationContext, currentSongState, forward, expectedCurrentSongId)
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
        val fromRow = currentSongState.currentRow()
        val queue = currentSongState.queue.value
        val excluded = if (automatic) setOf(currentId) else emptySet()
        // The list ends after its last playable row, and starts at its first, unless Repeat list is
        // on. At the end, ListEnd continues with Autoplay or, for an automatic advance, stops with
        // the first row selected; a Next the listener pressed plays the first row. A Previous on the
        // first row starts it again.
        var selection = PlaybackTransitionGuard.adjacent(
            queue,
            currentId,
            currentSongState.songIndex.value,
            forward,
            PlaybackTransitionGuard.skipUnavailable(),
            excluded,
            wrap = currentSongState.repeatList,
        )
        if (automatic && forward && Tune.consumeSkippedAhead(currentSongState, fromRow, selection?.index ?: -1)) {
            com.music.spotui.ui.screens.SleepTimerChanges.count++
            cueStoppedNext(selection)
            return
        }
        if (selection == null && forward) {
            if (ListEnd.reachedEnd(currentSongState, applicationContext, automatic)) return
            selection = PlaybackTransitionGuard.adjacent(
                queue,
                currentId,
                currentSongState.songIndex.value,
                true,
                PlaybackTransitionGuard.skipUnavailable(),
                excluded,
            )
        }
        if (selection == null) {
            if (automatic) currentSongState.updatePlayingState(false)
            else if (!forward) PreviousSong.startAgain(applicationContext)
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
        if (!automatic) SongPlayer.markNextPlayOrigin("media-button")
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
        // Repeat starts the song from its beginning; a restore point or start target held for it
        // (from a handoff or a recovery) does not apply.
        com.music.spotui.abloop.AbLoops.newPlay()
        SongPlayer.discardRestorePoint(song.url)
        SongPlayer.playSong(song.url, applicationContext)
    }

    override fun stopAfterCurrentSong() {
        if (Tune.consumeSongStop(currentSongState)) stopAfterSong(currentSongState.songId.value)
    }

    private fun stopAfterSong(expectedSongId: Int) {
        com.music.spotui.ui.screens.SleepTimerChanges.count++
        val queue = currentSongState.queue.value
        val selection = PlaybackTransitionGuard.adjacent(
            queue,
            expectedSongId,
            currentSongState.songIndex.value,
            forward = true,
            skip = PlaybackTransitionGuard.skipUnavailable(),
            excluded = setOf(expectedSongId),
            wrap = currentSongState.repeatList,
        )
        cueStoppedNext(selection)
    }

    private fun cueStoppedNext(selection: PlaybackTransitionGuard.Selection?) {
        if (selection == null) {
            ListEnd.stop(currentSongState, applicationContext)
            return
        }
        if (SpotifyWebPlayer.ownsPlayback) SpotifyWebPlayer.abandonPlayback()
        val next = selection.song
        SongPlayer.cueAfterListEnd(next.url)
        currentSongState.updateSongState(
            next.coverUri,
            next.title,
            next.singer,
            false,
            next.id,
            selection.index,
            next.album,
        )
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

        if (currentSongState.replaysLeft.value > 0 && currentSongState.consumeTrackReplay()) {
            replayCurrent(expectedSongId)
            return
        }
        if (Tune.consumeSongStop(currentSongState)) {
            stopAfterSong(expectedSongId)
            return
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
        } else if (currentSongState.repeatList) {
            // Repeat list on a list of one song plays it again.
            replayCurrent(expectedSongId)
        } else {
            // A list of one song ended: Autoplay continues, or the song is selected again,
            // paused at its beginning.
            ListEnd.reachedEnd(currentSongState, applicationContext, automatic = true)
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
        if (!SongPlayer.webPlaybackActive()) {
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

        // After the last row the list ends unless Repeat list is on, so nothing is prepared then.
        val next = if (currentSongState.repeat.value) {
            queue[currentIndex]
        } else if (currentIndex < queue.lastIndex) {
            queue[currentIndex + 1]
        } else if (currentSongState.repeatList) {
            queue[0]
        } else {
            return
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
            commands.add(SessionCommand(SessionButtons.ACTION_LIKE, Bundle.EMPTY))
            commands.add(SessionCommand(SessionButtons.ACTION_SHUFFLE, Bundle.EMPTY))
            commands.add(SessionCommand(SessionButtons.ACTION_SMART_SHUFFLE, Bundle.EMPTY))
            commands.add(SessionCommand(SessionButtons.ACTION_REPEAT, Bundle.EMPTY))
            commands.add(SessionCommand(SessionButtons.ACTION_RADIO, Bundle.EMPTY))
            commands.add(SessionCommand(SessionButtons.ACTION_CAR_SHUFFLE, Bundle.EMPTY))
            if (isCarApp(controller)) commands.add(SessionCommand(CarLink.ACTION_TOKEN, Bundle.EMPTY))
            if (controller.packageName == packageName) {
                commands.add(SessionCommand(SpotishitWidgets.TOGGLE_COMMAND, Bundle.EMPTY))
                commands.add(SessionCommand(WidgetCommands.SESSION_COMMAND, Bundle.EMPTY))
            }
            Controls.commands(commands)
            accepted.setAvailableSessionCommands(commands.build())
            accepted.setAvailablePlayerCommands(
                augmentSessionAvailableCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS),
            )
            accepted.setSessionExtras(buildSessionExtras())
            // An in-car Android head unit counts as a car for as long as it is connected; Android
            // Auto on the phone is followed through its connection state (see CarConnection).
            // The templated car screens run only while a car shows them, so they count as a car too.
            if (session.isAutomotiveController(controller) || isCarApp(controller)) {
                carControllers += carKey(controller)
                carStateChanged()
            }
            if (isCar(session, controller)) carLibrary.prewarm()
            val buttons = buildSystemMediaButtons()
            accepted.setMediaButtonPreferences(buttons)
            return accepted.build()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            carLibrary.forget(controllerKey(controller))
            if (carControllers.remove(carKey(controller))) carStateChanged()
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
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    if (currentSongState.playingState.value) SongPlayer.pauseByListener() else SongPlayer.playByListener()
                    0
                }

                WidgetCommands.SESSION_COMMAND -> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    widgetControls.handle(args)
                    0
                }

                SessionButtons.ACTION_LIKE -> {
                    handleSystemLike()
                    0
                }

                SessionButtons.ACTION_SHUFFLE -> {
                    handleSystemShuffle(false)
                    0
                }

                SessionButtons.ACTION_SMART_SHUFFLE -> {
                    handleSystemShuffle(true)
                    0
                }

                SessionButtons.ACTION_REPEAT -> {
                    cycleCarRepeat()
                    0
                }

                SessionButtons.ACTION_RADIO -> {
                    currentSongModel()?.let { song -> carLibrary.startSongRadio(song) { sessionPlayer?.notifyQueueChanged() } }
                    0
                }

                SessionButtons.ACTION_CAR_SHUFFLE -> {
                    cycleCarShuffle()
                    0
                }

                CarLink.ACTION_TOKEN -> {
                    if (!isCarApp(controller)) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    val extras = Bundle().apply { putParcelable(CarLink.TOKEN_KEY, session.platformToken) }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, extras))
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
        ): ListenableFuture<LibraryResult<MediaItem>> = carLibrary.root(params)

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            carLibrary.children(controllerKey(browser), parentId, page, pageSize, params)

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = carLibrary.item(mediaId)

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            carLibrary.start(mediaItems, startIndex, startPositionMs, fromCar = isCar(session, controller))

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            carLibrary.search(controllerKey(browser), query) { found -> session.notifySearchResultChanged(browser, query, found, params) }
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            carLibrary.searchResult(controllerKey(browser), query, page, pageSize, params)

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = carLibrary.resumption(isForPlayback)
    }

    /**
     * True for the media browser of the templated car screens: a controller of this app that set
     * [CarLink.HINT] when it connected.
     */
    private fun isCarApp(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName && controller.connectionHints.getBoolean(CarLink.HINT, false)

    /** True for any car controller: Android Auto, an in-car Android head unit or the templated car screens. */
    private fun isCar(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        session.isAutoCompanionController(controller) || session.isAutomotiveController(controller) || isCarApp(controller)

    /**
     * The key of [controller] in [carControllers]. The templated car screens share the app's uid
     * and package with its other controllers (the app's own screens and widgets), so their key is
     * marked, and those controllers disconnecting does not end the car state.
     */
    private fun carKey(controller: MediaSession.ControllerInfo): String =
        if (isCarApp(controller)) controllerKey(controller) + "#car" else controllerKey(controller)

    /** The key of [controller] for per-browser state: its uid and package. */
    private fun controllerKey(controller: MediaSession.ControllerInfo): String = "${controller.uid}/${controller.packageName}"

    /** The player whose play state is followed (see [watchPlayingState]). */
    private var watchedPlayingPlayer: Player? = null

    /**
     * The listener registered on [watchedPlayingPlayer]. It is removed before another player is
     * watched and when the service is destroyed, so a player that outlives the service (a parked
     * Direct session) does not keep the service.
     */
    private var watchedPlayingListener: Player.Listener? = null

    /**
     * Mirrors the player's play state into the playback state. A restored session starts playing
     * asynchronously and does not always pass through the native playing callback, so the playing
     * state (and the widgets that show it) follows the player itself. Web playback reports its own state.
     */
    private fun watchPlayingState(player: Player) {
        unwatchPlayingState()
        watchedPlayingPlayer = player
        com.music.spotui.connect.ConnectManager.watchPlayer(player)
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (watchedPlayingPlayer !== player) return
                SpotishitWidgets.playingChanged(this@PlaybackService, isPlaying)
                if (!SpotifyWebPlayer.ownsPlayback) currentSongState.updatePlayingState(isPlaying)
                com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
                com.music.spotui.lyrics.SpicyIdle.playbackChanged()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (watchedPlayingPlayer !== player) return
                com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                if (watchedPlayingPlayer !== player) return
                com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
            }
        }
        watchedPlayingListener = listener
        player.addListener(listener)
    }

    /** Removes the listener that [watchPlayingState] registered, when there is one. */
    private fun unwatchPlayingState() {
        val player = watchedPlayingPlayer
        val listener = watchedPlayingListener
        watchedPlayingPlayer = null
        watchedPlayingListener = null
        if (player != null && listener != null) runCatching { player.removeListener(listener) }
        com.music.spotui.connect.ConnectManager.unwatchPlayer()
    }

    /**
     * Puts the saved session back into the playback state when nothing is loaded yet, so that a
     * widget or media button can resume it after the service was stopped or the app was force-stopped.
     * The UI restores the same session when it opens, and that restore is skipped once a title is set.
     * The restore is the one the app's interfaces share (see [SessionStartup.restore]); the whole
     * session is in place when it returns, so commands that follow act on the complete queue.
     */
    private fun restoreLastSession() {
        SessionStartup.restore(this, currentSongState)
        com.music.spotui.connect.RemoteFollow.refresh()
    }

    /** True once the listener swiped the app away and the app is closing (see [onTaskRemoved]). */
    private var closingCompletely = false

    /**
     * The listener swiped Spotishit away from the recent apps. Music that plays on this phone goes
     * on, with its notification. While it is paused, the app closes completely: the position is
     * saved, the service and its session end, and the app's processes exit, so nothing keeps
     * working in the background. The app also stays while a car shows the session or the sound
     * plays on another device (a TV, a speaker or a watch), because the phone's app list is then not what
     * the listener is closing.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val remote = com.music.spotui.tvsync.TvCast.active || com.music.spotui.cast.SpeakerCast.active ||
            com.music.spotui.wear.WearHook.watchPlays()
        if (carActive || remote) {
            super.onTaskRemoved(rootIntent)
            return
        }
        // Another Spotify device that is only shown here needs no app.
        val plays = SongPlayer.playingOrStarting() || SongPlayer.isBufferingOrLoading()
        if (plays && !com.music.spotui.connect.RemoteFollow.live) return
        closingCompletely = true
        // Another Spotify device that is only shown here plays on.
        com.music.spotui.connect.RemoteFollow.release()
        runCatching { SongPlayer.pause() }
        com.music.spotui.di.ResumePoint.saveNow()
        pauseAllPlayersAndStopSelf()
        // A controller that stays bound keeps the service from stopping; the app closes anyway.
        com.music.spotui.power.AppExit.closeAfterStop(applicationContext, delayMs = 2_500L)
    }

    override fun onDestroy() {
        // The static hooks that lead to this service are cleared only when they still name it.
        LikeBus.detach(this)
        Tune.detachService(this)
        HomeCache.removeRetireListener(carLibrary.dropLists)
        if (inCar) {
            HomeCache.removeRetireListener(carLibraryChanged)
            CarSignIn.onPagesClosed = null
        }
        carLibrary.clear()
        carConnection?.release()
        carConnection = null
        com.music.spotui.cast.SpeakerCast.onSessionChange = null
        snapshotWrites?.dispose()
        snapshotWrites = null
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        SessionAnnouncements.unwatch()
        PhoneCovers.onAskAgain = null
        com.music.spotui.lockscreen.LockGlowPublisher.detach(this)
        com.music.spotui.lockscreen.LockPlayer.detach(this)
        strayWebAudio.cancel()
        SpicyNotification.detach(this)
        ForegroundWatch.detach(this)
        spotifyShuffleSuccessorFallback?.cancel()
        spotifyShuffleSuccessorFallback = null
        serviceScope.cancel()
        WidgetCommands.handler = null
        SpotishitWidgets.playbackStopped(this)
        SongPlayer.onPlayerSwapped = null
        SongPlayer.onStartChanged = null
        com.music.spotui.audio.PauseFade.onPauseReported = null
        SongPlayer.setOnNativePlayingChanged(null)
        SongPlayer.setOnNativePlaybackEnded(null)
        SpotifyWebPlayer.onPlaybackSourceAvailable = null
        SpotifyWebPlayer.onStateChanged = null
        SpotifyWebPlayer.onPlaybackEnded = null
        SpotifyWebPlayer.onContextSuccessor = null
        // The position is read while the player still exists, so a later start resumes there.
        com.music.spotui.di.ResumePoint.saveNow()
        // The same song and position are kept in memory for a new service in this process.
        SongPlayer.keepRestorePointBeforeRelease()
        // A Direct attempt keeps the player it prepared; it is ended before that player is
        // released. Parked Direct sessions are separate and stay available.
        ProtectedSpotify.selection()
        unwatchPlayingState()
        SongPlayer.release()
        // The session ends with this service: work that arrives later finds no bound state.
        SongPlayer.unbindState(currentSongState)
        webPlayer?.release()
        webPlayer = null
        sessionPlayer = null
        mediaSession?.release()
        mediaSession = null
        bitmapLoaderExecutor?.shutdown()
        bitmapLoaderExecutor = null
        super.onDestroy()
        if (closingCompletely) com.music.spotui.power.AppExit.closeAfterStop(applicationContext)
    }
}
