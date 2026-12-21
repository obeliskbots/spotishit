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
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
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
import com.music.spotui.R
import com.music.spotui.auto.CarConnection
import com.music.spotui.auto.CarIds
import com.music.spotui.auto.CarLink
import com.music.spotui.auto.CarQueue
import com.music.spotui.auto.CarTree
import com.music.spotui.auto.CarVoice
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.isAutoDownloadAfterPlayEnabled
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.play.ListEnd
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
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.ui.widget.SpotishitWidgets
import com.music.spotui.ui.widget.WidgetCommands
import com.music.spotui.ui.widget.WidgetFeed
import com.music.spotui.ui.widget.WidgetLinks
import com.music.spotui.ui.widget.WidgetSnapshot
import com.music.spotui.ui.widget.WidgetState
import com.music.spotui.ui.widget.WidgetUpNext
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private var lastPublishedSystemButtons: List<CommandButton>? = null
    private var pendingSpotifyShuffleEndSongId: Int? = null
    private var preparedWebTransitionKey: String? = null
    private var spotifyShuffleSuccessorFallback: Job? = null
    private var lastHandledNativeCompletionToken = Long.MIN_VALUE
    private var lastAutoCacheCurrentSongId = Int.MIN_VALUE
    private val strayWebAudioHandler = Handler(Looper.getMainLooper())
    private var strayWebAudioCheck: Runnable? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /**
     * Track lists most recently browsed by a media browser (for example Android Auto). A picked
     * song and its queue are looked up here; only the last few lists are kept, so browsing many
     * playlists does not keep every one of them in memory, and a pick from an evicted list loads
     * that list again. The scope is the account data generation, which changes with every
     * sign-in, sign-out and language change (see Api.HomeCache.retireAccount), so lists of a
     * previous account or language are never shown or started. Reading it is a memory read, so
     * the scope checks on the main thread do no disk work.
     */
    private val browsedLists = BrowserLists(
        BROWSED_LISTS,
        scope = { Api.HomeCache.generation().toString() },
        load = { parentId -> carTree.tracks(parentId) },
    )

    /** The Android Auto library tree and the lookups behind car search and voice requests. */
    private val carTree by lazy { CarTree(applicationContext, repository) }

    /** Follows whether the phone projects to a car through Android Auto. */
    private var carConnection: CarConnection? = null

    /**
     * Car controllers connected to the session, by [carKey]: in-car Android head units and the
     * templated car screens.
     */
    private val carControllers = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * True while a car shows the session: Android Auto projecting, or an automotive controller or
     * the templated car screens connected. The car buttons and the car queue are offered only then.
     */
    private val carActive: Boolean
        get() = carConnection?.isConnected == true || carControllers.isNotEmpty()

    /** The running load of what the car's first screens show (see [prewarmCar]). */
    private var carPrewarm: Job? = null
    private var lastCarPrewarmMs = 0L

    /** The latest car search results, by browser ("uid/package") and query. */
    private val carSearches = ConcurrentHashMap<String, Pair<String, List<MediaItem>>>()

    /** The list choice whose queue is a song radio started with the car's radio button. */
    private var carRadioChoice = -1L

    /** Drops the browsed lists as soon as the account data is retired, so they are not kept in memory. */
    private val dropBrowsedLists = Runnable { browsedLists.clear() }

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

    /** The like and shuffle actions shown on the notification, lock screen and connected watches. */
    fun buildSystemMediaButtons(): List<CommandButton> {
        val buttons = ArrayList<CommandButton>(3)
        val song = currentSongModel()
        val liked = song != null && isSongLiked(this, song.id.toString())
        buttons += CommandButton.Builder(
            if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
        )
            .setDisplayName(if (liked) "Unlike" else "Like")
            .setSessionCommand(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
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
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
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
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

        if (carActive) return carButtons(liked)
        @Suppress("UNCHECKED_CAST")
        val arranged = Controls.buttons(PlaybackButtons.spotify(buttons, this), this) as List<CommandButton>
        return ensureSecondaryButtonSlots(arranged)
    }

    /**
     * The buttons shown while a car is connected, in this order: Like, Shuffle, Repeat and Start
     * song radio. Shuffle is one button that steps through off, shuffle and Smart Shuffle, so the
     * car never shows two shuffle buttons. Each icon shows its state the way Now Playing does: a
     * dot under Shuffle, Repeat and Song radio when they are on, a spark for Smart Shuffle and a
     * 1 for repeating the song. Android Auto reads the buttons of the phone's media session, so
     * the phone's notification lists them too while the car is connected.
     */
    private fun carButtons(liked: Boolean): List<CommandButton> {
        val like = CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setCustomIconResId(if (liked) R.drawable.spotishit_np_added else R.drawable.spotishit_np_add)
            .setDisplayName(if (liked) "Remove from Liked Songs" else "Add to Liked Songs")
            .setSessionCommand(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        val mode = SpotifyWebPlayer.displayedSpotifyShuffleMode
        val shuffle = CommandButton.Builder(
            when (mode) {
                SpotifyShuffleMode.SHUFFLE -> CommandButton.ICON_SHUFFLE_ON
                SpotifyShuffleMode.SMART_SHUFFLE -> CommandButton.ICON_SHUFFLE_STAR
                else -> CommandButton.ICON_SHUFFLE_OFF
            },
        )
            .setCustomIconResId(
                when (mode) {
                    SpotifyShuffleMode.SHUFFLE -> R.drawable.car_btn_shuffle_on
                    SpotifyShuffleMode.SMART_SHUFFLE -> R.drawable.car_btn_smart_shuffle_on
                    else -> R.drawable.spotishit_np_shuffle
                },
            )
            .setDisplayName(
                when (mode) {
                    SpotifyShuffleMode.SHUFFLE -> "Shuffle on"
                    SpotifyShuffleMode.SMART_SHUFFLE -> "Smart Shuffle on"
                    else -> "Shuffle off"
                },
            )
            .setSessionCommand(SessionCommand(ACTION_CAR_SHUFFLE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        val repeat = currentSongState.trackRepeat.value
        val repeatButton = CommandButton.Builder(
            when (repeat) {
                TrackRepeat.OFF -> CommandButton.ICON_REPEAT_OFF
                TrackRepeat.LIST -> CommandButton.ICON_REPEAT_ALL
                TrackRepeat.ONCE, TrackRepeat.ON -> CommandButton.ICON_REPEAT_ONE
            },
        )
            .setCustomIconResId(
                when (repeat) {
                    TrackRepeat.OFF -> R.drawable.car_btn_repeat
                    TrackRepeat.LIST -> R.drawable.car_btn_repeat_all
                    TrackRepeat.ONCE, TrackRepeat.ON -> R.drawable.car_btn_repeat_one
                },
            )
            .setDisplayName(repeat.label)
            .setSessionCommand(SessionCommand(ACTION_REPEAT, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        val radioOn = carRadioChoice == currentSongState.latestUserChoice()
        val radioButton = CommandButton.Builder(CommandButton.ICON_RADIO)
            .setCustomIconResId(if (radioOn) R.drawable.car_btn_radio_on else R.drawable.car_btn_radio)
            .setDisplayName(if (radioOn) "Song radio on" else "Start song radio")
            .setSessionCommand(SessionCommand(ACTION_RADIO, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        return listOf(like, shuffle, repeatButton, radioButton)
    }

    /** The car's Shuffle button: off, then shuffle, then Smart Shuffle, then off again. */
    private fun cycleCarShuffle() {
        val next = when (SpotifyWebPlayer.displayedSpotifyShuffleMode) {
            SpotifyShuffleMode.SHUFFLE -> SpotifyShuffleMode.SMART_SHUFFLE
            SpotifyShuffleMode.SMART_SHUFFLE -> SpotifyShuffleMode.OFF
            else -> SpotifyShuffleMode.SHUFFLE
        }
        SpotifyWebPlayer.setSpotifyShuffleMode(next)
        currentSongState.updateShuffleState(false)
        sessionPlayerWrapper?.notifyShuffleModeChanged()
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
        sessionPlayerWrapper?.notifyRepeatModeChanged()
        refreshSystemMediaButtons()
    }

    /**
     * The car's radio button: the current song keeps playing and a song radio station seeded with
     * it follows in the queue, continuing with more radio when it ends. Pressed again while the
     * station plays, it starts a new station from the song that is playing then.
     */
    private fun startCarSongRadio() {
        val song = currentSongModel() ?: return
        val seed = song.spotifyTrackId
        if (seed.isBlank()) {
            Log.i(TAG_CAR, "Song radio: the current song has no catalog id")
            return
        }
        val choice = currentSongState.noteUserChoice()
        serviceScope.launch {
            val station = carTree.station(CarIds.Radio(CarIds.Seed.TRACK, seed, song.title)).orEmpty()
                .filter { it.id != song.id }
            if (station.isEmpty()) {
                Log.i(TAG_CAR, "Song radio: no station found")
                return@launch
            }
            // Another choice was made while the station loaded, or the song changed: nothing changes.
            if (!currentSongState.isLatestPendingChoice(choice) || currentSongState.songId.value != song.id) return@launch
            currentSongState.replaceQueueByUser(listOf(song) + station)
            currentSongState.updateSongState(
                song.coverUri,
                song.title,
                song.singer,
                currentSongState.playingState.value,
                song.id,
                0,
                song.album,
            )
            ListEnd.continueWithRadio(currentSongState)
            carRadioChoice = currentSongState.latestUserChoice()
            Log.i(TAG_CAR, "Song radio: ${station.size} songs follow the current song")
            refreshSystemMediaButtons()
            sessionPlayerWrapper?.notifyQueueChanged()
        }
    }

    /** The song a resume plays: the selected row of the queue, after the stored session is read. */
    private fun resumeSong(): SongsModel? {
        if (currentSongState.queue.value.isEmpty()) SessionStartup.restore(this, currentSongState)
        val queue = currentSongState.queue.value
        val index = currentSongState.songIndex.value
        val songId = currentSongState.songId.value
        return queue.getOrNull(index)?.takeIf { it.id == songId } ?: queue.firstOrNull { it.id == songId }
    }

    /**
     * Starts loading what the car's first screens show (library, Home feed, followed shows and
     * Liked Songs), at most once a minute, so browsing does not wait for the network when the
     * car connects.
     */
    private fun prewarmCar() {
        val now = SystemClock.elapsedRealtime()
        if (carPrewarm?.isActive == true || now - lastCarPrewarmMs < CAR_PREWARM_INTERVAL_MS) return
        lastCarPrewarmMs = now
        carPrewarm = serviceScope.launch {
            runCatching { carTree.prewarm() }
            runCatching { browsedLists.reload(CarIds.LIKED) }
        }
    }

    /** A car connected or disconnected: the buttons and the queue the session reports change. */
    private fun carStateChanged() {
        Log.i(TAG_CAR, "Car ${if (carActive) "connected" else "disconnected"}")
        if (carActive) prewarmCar()
        refreshSystemMediaButtons()
        sessionPlayerWrapper?.notifyQueueChanged()
    }

    /** The catalog context of the track list [listId], for lists the web player can also name. */
    private fun contextOf(listId: String): SpotifyPlaybackContext? = when {
        listId == CarIds.LIKED -> SpotifyPlaybackContext.likedSongs()
        CarIds.parsePlaylist(listId) != null -> SpotifyPlaybackContext.playlist(CarIds.parsePlaylist(listId)!!)
        else -> null
    }

    /**
     * Starts [start] when [choice] is still the latest choice and the account scope is still
     * [scope]: the list in order from its row, or shuffled, continuing with song radio at its end
     * when [CarTree.Start.radio] is set. Runs on the main thread. Returns false when nothing started.
     */
    private fun startCarList(start: CarTree.Start, choice: Long, scope: String): Boolean {
        if (!currentSongState.isLatestPendingChoice(choice) || !browsedLists.inScope(scope)) return false
        if (start.songs.isEmpty()) return false
        val song: SongsModel
        val index: Int
        if (start.shuffle) {
            song = currentSongState.startShuffled(start.songs, start.context) ?: return false
            index = currentSongState.queue.value.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        } else {
            currentSongState.replaceQueueByUser(start.songs, start.context)
            val queue = currentSongState.queue.value
            var row = start.index.coerceIn(queue.indices)
            if (row == 0) {
                val playable = PlaybackTransitionGuard.firstPlayableIndex(queue, PlaybackTransitionGuard.skipUnavailable())
                if (playable >= 0) row = playable
            }
            index = row
            song = queue[row]
        }
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        if (start.radio) ListEnd.continueWithRadio(currentSongState)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, applicationContext)
        return true
    }

    /** Running load of a playlist, album or artist that a widget tap asked to play. */
    private var widgetLoad: Job? = null

    /**
     * Carries out a command from a home screen widget (see [WidgetCommands]). Runs on the main
     * thread, either called directly by the widget's broadcast receiver or as a custom session
     * command from this package.
     */
    private fun handleWidgetCommand(args: Bundle) {
        when (args.getString(WidgetCommands.EXTRA_ACTION)) {
            WidgetCommands.TOGGLE -> {
                if (DjWidgetBridge.talking()) {
                    // The widget shows the DJ's talk as playing, so its pause button ends the
                    // talk and pauses the song it introduced.
                    DjWidgetBridge.skipTalk()
                    SongPlayer.pause()
                } else if (currentSongState.queue.value.isEmpty() && !currentSongState.playingState.value) {
                    // The picks start only on a first launch; a stored session that could not be
                    // read is kept (see SessionStartup.playWithEmptyQueue).
                    when (SessionStartup.playWithEmptyQueue(this, currentSongState)) {
                        SessionStartup.EmptyQueuePlay.RESUME -> {
                            val player = sessionPlayerWrapper
                            if (player != null) player.play() else SongPlayer.play()
                        }
                        SessionStartup.EmptyQueuePlay.KEEP ->
                            Log.w(TAG_WIDGET, "Widget Play: the stored session could not be read; it is kept and nothing is started")
                        SessionStartup.EmptyQueuePlay.NOTHING_STORED -> startWidgetPicks()
                    }
                } else {
                    val player = sessionPlayerWrapper
                    val playing = currentSongState.playingState.value
                    when {
                        player != null && playing -> player.pause()
                        player != null -> player.play()
                        playing -> SongPlayer.pause()
                        else -> SongPlayer.play()
                    }
                }
            }
            WidgetCommands.NEXT -> advance(true)
            WidgetCommands.PREVIOUS -> advance(false)
            WidgetCommands.LIKE -> handleSystemLike()
            WidgetCommands.SHUFFLE -> handleSystemShuffle(false)
            WidgetCommands.REPEAT -> currentSongState.cycleTrackRepeat()
            WidgetCommands.SKIP_TO -> skipToQueued(args.getString(WidgetCommands.EXTRA_ID).orEmpty())
            WidgetCommands.PLAY_TRACKS -> playWidgetTracks(
                args.getStringArray(WidgetCommands.EXTRA_IDS)?.toList().orEmpty(),
                args.getInt(WidgetCommands.EXTRA_INDEX, 0),
            )
            WidgetCommands.PLAY_ITEM -> playWidgetItem(
                args.getString(WidgetCommands.EXTRA_KIND).orEmpty(),
                args.getString(WidgetCommands.EXTRA_ID).orEmpty(),
                args.getString(WidgetCommands.EXTRA_NAME).orEmpty(),
                args.getString(WidgetCommands.EXTRA_ARTIST).orEmpty(),
            )
            WidgetCommands.DJ_SKIP -> DjWidgetBridge.skipTalk()
            WidgetCommands.DJ -> {
                if (DjWidgetBridge.active()) {
                    DjWidgetBridge.stop()
                } else {
                    DjWidgetBridge.start(this, args.getString(WidgetCommands.EXTRA_PRESET))
                }
            }
        }
        // Like, shuffle, repeat and the DJ change state the snapshot does not follow on its own.
        SpotishitWidgets.feedChanged(this)
    }

    /** Plays the stored picks for this time of day, or starts the DJ when there are none. */
    private fun startWidgetPicks() {
        val ids = WidgetState.picks(this).second.map { it.id }
        if (ids.isNotEmpty() && playWidgetTracks(ids, 0)) return
        DjWidgetBridge.start(this, DjWidgetBridge.presetForNow(System.currentTimeMillis()))
    }

    /**
     * Plays the queued row that [key] names: an up-next row of the widget ("row:songId", see
     * [WidgetUpNext.resolve]) or a plain song id.
     */
    private fun skipToQueued(key: String) {
        val queue = currentSongState.queue.value
        skipToRow(WidgetUpNext.resolve(queue, key, currentSongState.songIndex.value))
    }

    /** Plays row [index] of the queue, the occurrence the listener chose. */
    private fun skipToRow(index: Int) {
        val queue = currentSongState.queue.value
        if (index !in queue.indices) return
        val song = queue[index]
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, applicationContext)
    }

    /**
     * Plays the songs with the Spotify ids [trackIds] from the listening history, starting with
     * the one at [index]. Returns false when none of them is known.
     */
    private fun playWidgetTracks(trackIds: List<String>, index: Int): Boolean {
        val songs = WidgetFeed.songs(this, trackIds)
        if (songs.isEmpty()) return false
        val target = trackIds.getOrNull(index)
        val start = songs.indexOfFirst { it.spotifyTrackId == target }.coerceAtLeast(0)
        val song = songs[start]
        // A widget pick starts a new list.
        currentSongState.replaceQueueByUser(songs)
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, start, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, applicationContext)
        return true
    }

    /**
     * Loads a playlist, album, artist or Liked Songs and plays it from the first playable song,
     * shuffled when shuffle is on. The first list the repository returns is used, which is the
     * cached copy when there is one, so a widget tap starts without waiting for the network.
     */
    private fun playWidgetItem(kind: String, id: String, name: String, artist: String) {
        widgetLoad?.cancel()
        // The choice is recorded when the tap arrives, not when the list has loaded, so a choice
        // made after the tap (a browser pick, a list started on the phone) is kept, and a slower
        // widget load does not replace it.
        val choice = currentSongState.noteUserChoice()
        // The account the tap was made under; a list that finishes loading after another account
        // signed in, or after a sign-out, is not started.
        val account = Api.HomeCache.scope(this)
        widgetLoad = serviceScope.launch {
            val (source, context) = when (kind) {
                WidgetLinks.KIND_LIKED -> repository.provideLikedSongs() to SpotifyPlaybackContext.likedSongs()
                WidgetLinks.KIND_PLAYLIST -> repository.providePlaylistSongs(id) to SpotifyPlaybackContext.playlist(id)
                WidgetLinks.KIND_ALBUM -> repository.provideAlbumSongs(name, artist) to null
                WidgetLinks.KIND_ARTIST -> repository.provideArtistSongs(name) to null
                else -> return@launch
            }
            if (!currentSongState.isLatestPendingChoice(choice)) return@launch
            currentSongState.updatePreparingState(true)
            var songs: List<SongsModel> = emptyList()
            withTimeoutOrNull(WIDGET_LOAD_TIMEOUT_MS) {
                // The list is read from the offline catalog or the network away from the main thread.
                source.flowOn(Dispatchers.IO).firstOrNull { response ->
                    if (response is Response.Success && response.data.isNotEmpty()) {
                        songs = response.data
                        true
                    } else {
                        false
                    }
                }
            }
            // Another choice was made while the list loaded. When that choice started a song, the
            // start owns the preparing indicator and it is left as it is; when nothing is starting
            // (for example a browser pick that found nothing), the indicator this load set is
            // cleared.
            if (!currentSongState.isLatestPendingChoice(choice)) {
                if (!SongPlayer.startPending()) currentSongState.updatePreparingState(false)
                return@launch
            }
            if (!Api.HomeCache.isUnchanged(applicationContext, account.key, account.generation)) songs = emptyList()
            if (songs.isEmpty()) {
                currentSongState.updatePreparingState(false)
                Log.w(TAG_WIDGET, "Nothing to play from the widget for $kind")
                return@launch
            }
            val shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode != SpotifyShuffleMode.OFF
            val first = if (shuffle) {
                currentSongState.startShuffled(songs, context)
            } else {
                currentSongState.startOrdered(songs, context)
            } ?: return@launch
            val queue = currentSongState.queue.value
            var index = queue.indexOfFirst { it.id == first.id }.coerceAtLeast(0)
            var song = first
            if (!shuffle) {
                val playable = PlaybackTransitionGuard.firstPlayableIndex(queue, PlaybackTransitionGuard.skipUnavailable())
                if (playable >= 0) {
                    index = playable
                    song = queue[playable]
                }
            }
            currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, applicationContext)
        }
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
        sessionPlayerWrapper?.notifyShuffleModeChanged()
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
        if (buttons == lastPublishedSystemButtons) return
        lastPublishedSystemButtons = buttons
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
        Api.HomeCache.addRetireListener(dropBrowsedLists)
        restoreLastSession()
        ListEnd.repository = repository
        serviceScope.launch {
            // When one of the last two songs of a list starts, Autoplay asks for recommendations
            // so they are queued before the list ends (see ListEnd).
            snapshotFlow { currentSongState.songId.value to currentSongState.queue.value.size }
                .collect { ListEnd.topUpCurrent(currentSongState, applicationContext) }
        }
        serviceScope.launch {
            snapshotFlow {
                val queue = currentSongState.queue.value
                val index = currentSongState.songIndex.value
                val songId = currentSongState.songId.value
                // Read so that a shuffle change emits a new snapshot; the shown mode comes from the
                // framework-wide shuffle state below.
                currentSongState.shuffle.value
                WidgetSnapshot(
                    title = currentSongState.title.value,
                    artist = currentSongState.singer.value,
                    playing = currentSongState.playingState.value,
                    hasPrevious = index > 0,
                    art = currentSongState.coverUri.value,
                    trackId = queue.firstOrNull { it.id == songId }?.spotifyTrackId.orEmpty(),
                    songId = songId,
                    liked = isSongLiked(this@PlaybackService, songId.toString()),
                    shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode != SpotifyShuffleMode.OFF,
                    repeat = currentSongState.trackRepeat.value.name,
                    preparing = currentSongState.preparingState.value,
                    next = WidgetUpNext.rows(queue, index),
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
                }
                loadEmbeddedCover()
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
                prefetchNeighbourCovers()
            }
        }
        serviceScope.launch {
            snapshotFlow { currentSongState.trackRepeat.value }
                .collect {
                    if (!showingWeb) {
                        sessionPlayerWrapper?.notifyRepeatModeChanged()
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
                    sessionPlayerWrapper?.notifyQueueChanged()
                    refreshSystemMediaButtons()
                }
            }
        }
        serviceScope.launch {
            snapshotFlow { currentSongState.playingState.value }
                .collect {
                    com.music.spotui.lockscreen.LockGlowPublisher.playbackChanged()
                    // The listening samplers stop while nothing plays; this starts them again.
                    com.music.spotui.replay.PlaybackObserver.poke()
                    com.music.spotui.play.PlayHistory.playbackChanged()
                    // The Connect sample loop also stops while nothing plays.
                    com.music.spotui.connect.ConnectManager.wakeSamples()
                    // The Orpheon track poll runs only while music plays as well.
                    com.music.spotui.orpheon.OrpheonRuntime.playbackChanged()
                    // So does the web player idle check, which also reports the track to BackgroundMemory.
                    com.music.spotui.lyrics.SpicyIdle.playbackChanged()
                }
        }
        carConnection = CarConnection(this) { carStateChanged() }
        SongPlayer.bindState(currentSongState)
        WidgetCommands.handler = { args -> handleWidgetCommand(args) }
        SongPlayer.setOnNativePlayingChanged { playing ->
            serviceScope.launch {
                if (!SpotifyWebPlayer.ownsPlayback) {
                    currentSongState.updatePlayingState(playing)
                    currentSongState.updatePreparingState(!playing && SongPlayer.isBufferingOrLoading())
                }
                scheduleStrayWebAudioCheck()
                com.music.spotui.connect.ConnectManager.onPlayerPlayingChanged(playing)
                // The play state may already be set when the player starts, so the collector does not run again.
                com.music.spotui.lyrics.SpicyIdle.playbackChanged()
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

        webPlayer = WebMediaPlayer(
            looper = mainLooper,
            currentSongState = currentSongState,
            onAdvance = { forward -> advance(forward) },
            artworkProvider = { embeddedArtwork() },
            onSkipToRow = { row -> skipToRow(row) },
        )

        val bitmapExecutor = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))
        bitmapLoaderExecutor = bitmapExecutor
        val bitmapLoader = CacheBitmapLoader(
            SpotishitBitmapLoader(
                applicationContext,
                bitmapExecutor,
                DataSourceBitmapLoader(applicationContext),
                coverKeyOf = { data ->
                    embeddedCovers.snapshot().entries
                        .firstOrNull { it.value.size == data.size && it.value.contentEquals(data) }?.key
                },
            ),
        )
        val initialButtons = buildSystemMediaButtons()
        lastPublishedSystemButtons = initialButtons
        mediaSession = MediaLibrarySession.Builder(this, wrap(base), LibraryCallback())
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(bitmapLoader)
            .setMediaButtonPreferences(initialButtons)
            .setSessionExtras(buildSessionExtras())
            .build()
        mediaSession?.player?.let(::watchPlayingState)
        // A Cast speaker's state changes reach the session through the wrapper (see SpeakerCast).
        com.music.spotui.cast.SpeakerCast.onSessionChange = { sessionPlayerWrapper?.castChanged() }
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
            com.music.spotui.lyrics.SpicyIdle.playbackChanged()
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
     * times while the track is still current, and again when the screen turns on. The covers of the
     * neighbouring queue entries are loaded at the same time, so a skip from the lock screen or the
     * next track finds its cover already decoded.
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
        // The next songs' covers are loaded alongside this one, so a skip or the next track
        // finds its cover decoded even when this one is slow to arrive.
        prefetchNeighbourCovers()
        coverJob = serviceScope.launch {
            for ((attempt, wait) in COVER_RETRY_DELAYS_MS.withIndex()) {
                if (wait > 0L) delay(wait)
                if (normalizeSessionArtworkUriString(currentSongState.coverUri.value) != key) return@launch
                val bytes = runInterruptible(Dispatchers.IO) { coverBytes(key) }
                if (bytes != null) {
                    embeddedCovers.put(key, bytes)
                    if (normalizeSessionArtworkUriString(currentSongState.coverUri.value) == key) {
                        if (!showingWeb) {
                            sessionPlayerWrapper?.notifyMetadataChanged()
                        } else {
                            webPlayer?.refresh(force = true)
                        }
                    }
                    com.music.spotui.lockscreen.LockGlowPublisher.cover(applicationContext, key, bytes)
                    prefetchNeighbourCovers()
                    return@launch
                }
                if (!com.music.spotui.update.NetworkNotice.isUnvalidatedOrOffline(applicationContext)) {
                    Log.w(TAG, "session cover not loaded (attempt ${attempt + 1} of ${COVER_RETRY_DELAYS_MS.size}) ${coverDiagnosis(key)}")
                }
            }
            // After the quick attempts, keep trying slowly while the track stays current and the
            // screen is on, so a cover that could not be loaded at the track change still appears.
            val power = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            repeat(COVER_SLOW_RETRIES) { slow ->
                delay(COVER_SLOW_RETRY_MS)
                if (normalizeSessionArtworkUriString(currentSongState.coverUri.value) != key) return@launch
                if (power?.isInteractive == false) return@repeat
                val bytes = runInterruptible(Dispatchers.IO) { coverBytes(key) } ?: run {
                    Log.w(TAG, "session cover still not loaded (slow attempt ${slow + 1} of $COVER_SLOW_RETRIES) ${coverDiagnosis(key)}")
                    return@repeat
                }
                embeddedCovers.put(key, bytes)
                if (!showingWeb) sessionPlayerWrapper?.notifyMetadataChanged() else webPlayer?.refresh(force = true)
                com.music.spotui.lockscreen.LockGlowPublisher.cover(applicationContext, key, bytes)
                return@launch
            }
        }
    }

    /**
     * A short description of why a cover could not be loaded, for the log: the image host,
     * whether a stored or cached copy exists, and the connection state. Contains no track names.
     */
    private fun coverDiagnosis(key: String): String {
        val host = runCatching { Uri.parse(key).host ?: Uri.parse(key).scheme }.getOrNull() ?: "?"
        val stored = com.music.spotui.stream.PlaybackArtwork.existingArtwork(key) != null
        val variants = com.music.spotui.stream.NowArtwork.cacheUrls(key).size
        val network = com.music.spotui.update.NetworkNoticeStore.state.value
        return "host=$host stored=$stored variants=$variants offline=${network.offline}"
    }

    /**
     * Loads the covers of the entries next to the current one into [embeddedCovers]. An entry
     * whose cover address is not known yet has it looked up, and the queue change that follows
     * runs this again.
     */
    private fun prefetchNeighbourCovers() {
        if (neighbourCoverJob?.isActive == true) return
        val queue = currentSongState.queue.value
        val index = currentSongState.songIndex.value
        val neighbours = listOf(index + 1, index + 2, index - 1).mapNotNull { queue.getOrNull(it) }
        neighbours.filter { it.coverUri.isBlank() }.forEach { song ->
            com.music.spotui.di.ArtworkBackfill.resolveIfMissing(
                applicationContext,
                currentSongState,
                song.id,
                com.music.spotui.di.ArtworkBackfill.extractSpotifyTrackId(song),
                song.title,
                song.singer,
            )
        }
        val keys = neighbours
            .map { it.coverUri }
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
                    if (!showingWeb) {
                        sessionPlayerWrapper?.notifyMetadataChanged()
                    } else {
                        webPlayer?.refresh(force = true)
                    }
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
        /** Longest time a widget tap waits for a playlist, album or artist to load. */
        const val WIDGET_LOAD_TIMEOUT_MS = 20_000L
        const val TAG_WIDGET = "SpotishitWidgets"

        const val TAG = "PlaybackService"
        /** Largest edge of the cover attached to the session metadata. */
        const val EMBEDDED_COVER_PX = 720
        /** Waits before each attempt to load the session cover while its track is current. */
        val COVER_RETRY_DELAYS_MS = longArrayOf(0L, 2_000L, 6_000L, 15_000L, 40_000L)
        /** Wait between the slow attempts that follow [COVER_RETRY_DELAYS_MS]. */
        const val COVER_SLOW_RETRY_MS = 60_000L
        /** Number of slow attempts while the same track stays current. */
        const val COVER_SLOW_RETRIES = 10
        /** How long web player audio may differ from the presented song before it is paused. */
        private const val STRAY_WEB_AUDIO_GRACE_MS = 3000L
        /** Number of browsed track lists kept for picks from a media browser. */
        const val BROWSED_LISTS = 4
        const val ACTION_LIKE = "com.music.spotishit.LIKE"
        const val ACTION_SHUFFLE = "com.music.spotishit.SHUFFLE"
        const val ACTION_SMART_SHUFFLE = "com.music.spotishit.SMART_SHUFFLE"
        /** Car button: steps Repeat through off, list and track. */
        const val ACTION_REPEAT = "com.music.spotishit.REPEAT"
        /** Car button: starts a song radio station after the current song. */
        const val ACTION_RADIO = "com.music.spotishit.RADIO"
        /** Car button: steps Shuffle through off, shuffle and Smart Shuffle. */
        const val ACTION_CAR_SHUFFLE = "com.music.spotishit.CAR_SHUFFLE"
        private const val TAG_CAR = "SpotishitCar"
        private const val CAR_PREWARM_INTERVAL_MS = 60_000L

        fun loadSessionCover(
            context: Context,
            manager: com.bumptech.glide.RequestManager,
            uri: String,
            allowNetwork: Boolean = true,
        ): Bitmap? = SessionCover.load(context, manager, uri, EMBEDDED_COVER_PX, allowNetwork)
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
        private val listenerProxies = ConcurrentHashMap<Player.Listener, Player.Listener>()
        private val mainHandler = Handler(Looper.getMainLooper())

        /**
         * Wraps each registered [Player.Listener] so callbacks driven by the single-item
         * [ExoPlayer] never overwrite the wrapper's augmented transport commands, resolved track
         * metadata, or framework-managed shuffle and repeat state.
         */
        private inner class ListenerProxy(
            private val delegate: Player.Listener,
        ) : Player.Listener by delegate {

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                delegate.onAvailableCommandsChanged(augmentSessionAvailableCommands(availableCommands))
            }

            override fun onEvents(player: Player, events: Player.Events) {
                delegate.onEvents(this@SessionPlayerWrapper, events)
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                delegate.onMediaMetadataChanged(getMediaMetadata())
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                delegate.onMediaItemTransition(getCurrentMediaItem() ?: mediaItem, reason)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                delegate.onPlaybackStateChanged(getPlaybackState())
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                delegate.onPlayWhenReadyChanged(getPlayWhenReady(), reason)
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                delegate.onShuffleModeEnabledChanged(getShuffleModeEnabled())
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                delegate.onRepeatModeChanged(getRepeatMode())
            }

            // While a car is connected the session reports the queue timeline (see
            // carQueueTimeline); the player's own single-item timeline and positions are mapped
            // onto it, so the timeline, the current index and the positions always agree.
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                delegate.onTimelineChanged(getCurrentTimeline(), reason)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                delegate.onPositionDiscontinuity(carPosition(oldPosition), carPosition(newPosition), reason)
            }
        }

        // ------------------------------------------------------------------------------------
        // Car queue

        /** The queue timeline last built, and what it was built from. */
        private var carTimeline: CarQueue.QueueTimeline? = null
        private var carTimelineQueue: List<SongsModel>? = null
        private var carTimelineKey: List<Any?>? = null

        /** The queue row of the timeline's first window. */
        private var carWindowStart = 0

        /**
         * The queue around the current song as a timeline, while a car is connected and the
         * player holds a song; null otherwise, when the player's own timeline is reported.
         * Rebuilt only when the queue, the current row, its length or its metadata change.
         */
        private fun carQueueTimeline(): CarQueue.QueueTimeline? {
            if (!carActive || showingWeb) return null
            if (super.getCurrentTimeline().isEmpty) return null
            val queue = currentSongState.queue.value
            val songId = currentSongState.songId.value
            val stored = currentSongState.songIndex.value
            val row = if (stored in queue.indices && queue[stored].id == songId) stored else queue.indexOfFirst { it.id == songId }
            if (row < 0) return null
            val range = CarQueue.window(queue.size, row)
            if (range.isEmpty()) return null
            val reported = getDuration()
            val durationUs = if (reported == C.TIME_UNSET || reported <= 0L) C.TIME_UNSET else reported * 1000L
            val seekable = super.isCurrentMediaItemSeekable()
            val key = listOf(
                row,
                songId,
                range.first,
                range.last,
                durationUs,
                seekable,
                currentSongState.title.value,
                currentSongState.coverUri.value,
            )
            val cached = carTimeline
            if (cached != null && carTimelineQueue === queue && carTimelineKey == key) return cached
            val items = ArrayList<MediaItem>(range.count())
            val lengths = LongArray(range.count())
            val ids = ArrayList<Any>(range.count())
            val current = getCurrentMediaItem()
            for ((position, index) in range.withIndex()) {
                val song = queue[index]
                items += if (index == row && current != null) {
                    // The playing row is the session's current item, with a cover the car can read.
                    val art = com.music.spotui.auto.CarArtwork.uri(this@PlaybackService, currentSongState.coverUri.value)
                    current.buildUpon().setMediaMetadata(current.mediaMetadata.buildUpon().setArtworkUri(art).build()).build()
                } else {
                    carTree.queueItem(song, index)
                }
                lengths[position] = if (song.durationMs > 0) song.durationMs * 1000L else C.TIME_UNSET
                ids += CarQueue.RowId(index, song.id)
            }
            val timeline = CarQueue.QueueTimeline(items, lengths, row - range.first, durationUs, seekable, ids)
            carTimeline = timeline
            carTimelineQueue = queue
            carTimelineKey = key
            carWindowStart = range.first
            return timeline
        }

        /** [position] of the player's own timeline, moved onto the car queue timeline when it is reported. */
        private fun carPosition(position: Player.PositionInfo): Player.PositionInfo {
            val timeline = carQueueTimeline() ?: return position
            val index = timeline.currentIndex
            val uid = timeline.getUidOfPeriod(index)
            return Player.PositionInfo(
                uid,
                index,
                getCurrentMediaItem(),
                uid,
                index,
                position.positionMs,
                position.contentPositionMs,
                position.adGroupIndex,
                position.adIndexInAdGroup,
            )
        }

        /** Plays the queue row shown at [windowIndex] of the car queue timeline. */
        private fun playCarQueueRow(windowIndex: Int) {
            val row = carWindowStart + windowIndex
            currentSongState.noteUserSelection()
            com.music.spotui.di.ResumePoint.noteSeek()
            skipToRow(row)
        }

        /** Tells the session that the queue it reports changed (a new queue, another row, a car). */
        fun notifyQueueChanged() {
            val emit = Runnable {
                val timeline = getCurrentTimeline()
                sessionListeners.forEach { listener ->
                    listener.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) emit.run() else mainHandler.post(emit)
        }

        override fun getCurrentTimeline(): Timeline = carQueueTimeline() ?: super.getCurrentTimeline()

        override fun getCurrentMediaItemIndex(): Int = carQueueTimeline()?.currentIndex ?: super.getCurrentMediaItemIndex()

        @Deprecated("Deprecated in Player")
        override fun getCurrentWindowIndex(): Int = getCurrentMediaItemIndex()

        override fun getCurrentPeriodIndex(): Int = carQueueTimeline()?.currentIndex ?: super.getCurrentPeriodIndex()

        override fun getMediaItemCount(): Int = carQueueTimeline()?.windowCount ?: super.getMediaItemCount()

        override fun getNextMediaItemIndex(): Int {
            val timeline = carQueueTimeline() ?: return super.getNextMediaItemIndex()
            return (timeline.currentIndex + 1).takeIf { it < timeline.windowCount } ?: C.INDEX_UNSET
        }

        override fun getPreviousMediaItemIndex(): Int {
            val timeline = carQueueTimeline() ?: return super.getPreviousMediaItemIndex()
            return (timeline.currentIndex - 1).takeIf { it >= 0 } ?: C.INDEX_UNSET
        }

        // A browser pick, a voice request or a resume is started by the service itself, which
        // answers the session's request with no items (see LibraryCallback). The session then
        // sets that empty list on the player; it is ignored, so the start is not cleared.
        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
            if (mediaItems.isEmpty()) return
            super.setMediaItems(mediaItems, resetPosition)
        }

        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
            if (mediaItems.isEmpty()) return
            super.setMediaItems(mediaItems, startIndex, startPositionMs)
        }

        private fun catalogDurationMs(): Int {
            val queue = currentSongState.queue.value
            val songId = currentSongState.songId.value
            val index = currentSongState.songIndex.value
            val current = queue.getOrNull(index)?.takeIf { it.id == songId }
                ?: queue.firstOrNull { it.id == songId }
            return current?.durationMs ?: 0
        }

        // While the local player still holds the song before the current one (the current song
        // is prepared, or its start failed or was paused first), its length and position are that
        // song's; the current song's catalog length and start position are reported instead.
        private fun currentSongLength(reported: Long): Long =
            if (SongPlayer.showsPreviousSong()) C.TIME_UNSET else reported

        override fun getDuration(): Long =
            com.music.spotui.cast.SpeakerCast.durationMs()?.takeIf { it > 0L }
                ?: resolveSessionDurationMs(currentSongLength(super.getDuration()), catalogDurationMs())

        override fun getContentDuration(): Long =
            com.music.spotui.cast.SpeakerCast.durationMs()?.takeIf { it > 0L }
                ?: resolveSessionDurationMs(currentSongLength(super.getContentDuration()), catalogDurationMs())

        // While a Cast speaker is the output (see SpeakerCast), the session reports the speaker's
        // play state, position and volume, so the notification and lock screen follow it, the
        // playback service stays in the foreground while it plays, and volume keys reach it.

        override fun isPlaying(): Boolean =
            com.music.spotui.cast.SpeakerCast.isPlaying() ?: super.isPlaying()

        override fun getCurrentPosition(): Long =
            com.music.spotui.cast.SpeakerCast.positionMs()
                ?: if (SongPlayer.showsPreviousSong()) SongPlayer.getCurrentPosition() else super.getCurrentPosition()

        override fun getContentPosition(): Long =
            com.music.spotui.cast.SpeakerCast.positionMs()
                ?: if (SongPlayer.showsPreviousSong()) SongPlayer.getCurrentPosition() else super.getContentPosition()

        override fun getBufferedPosition(): Long =
            com.music.spotui.cast.SpeakerCast.positionMs() ?: super.getBufferedPosition()

        override fun getDeviceInfo(): DeviceInfo =
            if (com.music.spotui.cast.SpeakerCast.active) {
                DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(CAST_VOLUME_STEPS).build()
            } else {
                super.getDeviceInfo()
            }

        override fun getDeviceVolume(): Int =
            if (com.music.spotui.cast.SpeakerCast.active) {
                com.music.spotui.cast.SpeakerCast.volumeSteps(CAST_VOLUME_STEPS)
            } else {
                super.getDeviceVolume()
            }

        override fun isDeviceMuted(): Boolean =
            if (com.music.spotui.cast.SpeakerCast.active) false else super.isDeviceMuted()

        @Deprecated("Deprecated in Player")
        override fun setDeviceVolume(volume: Int) {
            if (com.music.spotui.cast.SpeakerCast.active) {
                com.music.spotui.cast.SpeakerCast.setVolume(volume / CAST_VOLUME_STEPS.toFloat())
            } else {
                @Suppress("DEPRECATION")
                super.setDeviceVolume(volume)
            }
        }

        override fun setDeviceVolume(volume: Int, flags: Int) {
            if (com.music.spotui.cast.SpeakerCast.active) {
                com.music.spotui.cast.SpeakerCast.setVolume(volume / CAST_VOLUME_STEPS.toFloat())
            } else {
                super.setDeviceVolume(volume, flags)
            }
        }

        @Deprecated("Deprecated in Player")
        override fun increaseDeviceVolume() {
            @Suppress("DEPRECATION")
            if (!com.music.spotui.cast.SpeakerCast.adjustVolume(true)) super.increaseDeviceVolume()
        }

        override fun increaseDeviceVolume(flags: Int) {
            if (!com.music.spotui.cast.SpeakerCast.adjustVolume(true)) super.increaseDeviceVolume(flags)
        }

        @Deprecated("Deprecated in Player")
        override fun decreaseDeviceVolume() {
            @Suppress("DEPRECATION")
            if (!com.music.spotui.cast.SpeakerCast.adjustVolume(false)) super.decreaseDeviceVolume()
        }

        override fun decreaseDeviceVolume(flags: Int) {
            if (!com.music.spotui.cast.SpeakerCast.adjustVolume(false)) super.decreaseDeviceVolume(flags)
        }

        /** Tells the session that the Cast speaker's state, the output or its volume changed. */
        fun castChanged() {
            val emit = Runnable {
                val playing = isPlaying()
                val state = getPlaybackState()
                val playWhenReady = getPlayWhenReady()
                val info = getDeviceInfo()
                val volume = getDeviceVolume()
                val commands = getAvailableCommands()
                sessionListeners.forEach { listener ->
                    listener.onAvailableCommandsChanged(commands)
                    listener.onDeviceInfoChanged(info)
                    listener.onDeviceVolumeChanged(volume, false)
                    listener.onPlaybackStateChanged(state)
                    listener.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
                    listener.onIsPlayingChanged(playing)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) emit.run() else mainHandler.post(emit)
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
            carQueueTimeline()?.let { timeline ->
                return timeline.getWindow(index, Timeline.Window()).mediaItem
            }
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
            val proxy = ListenerProxy(listener)
            val previous = listenerProxies.put(listener, proxy)
            if (previous != null) {
                super.removeListener(previous)
            }
            super.addListener(proxy)
        }

        override fun removeListener(listener: Player.Listener) {
            sessionListeners.remove(listener)
            val proxy = listenerProxies.remove(listener)
            super.removeListener(proxy ?: listener)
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

        fun notifyShuffleModeChanged() {
            val emit = Runnable {
                val enabled = getShuffleModeEnabled()
                sessionListeners.forEach { listener ->
                    listener.onShuffleModeEnabledChanged(enabled)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                emit.run()
            } else {
                mainHandler.post(emit)
            }
        }

        fun notifyRepeatModeChanged() {
            val emit = Runnable {
                val mode = getRepeatMode()
                sessionListeners.forEach { listener ->
                    listener.onRepeatModeChanged(mode)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                emit.run()
            } else {
                mainHandler.post(emit)
            }
        }

        override fun getShuffleModeEnabled(): Boolean =
            SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled() || currentSongState.shuffle.value

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            val target = if (shuffleModeEnabled) SpotifyShuffleMode.SHUFFLE else SpotifyShuffleMode.OFF
            SpotifyWebPlayer.setSpotifyShuffleMode(target)
            currentSongState.updateShuffleState(false)
            notifyShuffleModeChanged()
            refreshSystemMediaButtons()
        }

        override fun getRepeatMode(): Int = when (currentSongState.trackRepeat.value) {
            TrackRepeat.OFF -> Player.REPEAT_MODE_OFF
            TrackRepeat.LIST -> Player.REPEAT_MODE_ALL
            TrackRepeat.ONCE, TrackRepeat.ON -> Player.REPEAT_MODE_ONE
        }

        override fun setRepeatMode(repeatMode: Int) {
            val target = when (repeatMode) {
                Player.REPEAT_MODE_ONE -> TrackRepeat.ON
                Player.REPEAT_MODE_ALL -> TrackRepeat.LIST
                else -> TrackRepeat.OFF
            }
            currentSongState.setTrackRepeat(target)
            notifyRepeatModeChanged()
        }

        override fun getPlaybackState(): Int {
            if (com.music.spotui.cast.SpeakerCast.active) {
                return if (com.music.spotui.cast.SpeakerCast.isBuffering()) Player.STATE_BUFFERING else Player.STATE_READY
            }
            val state = super.getPlaybackState()
            if (state == Player.STATE_IDLE && SongPlayer.awaitingStart && currentSongState.title.value.isNotBlank()) {
                return Player.STATE_BUFFERING
            }
            return state
        }

        override fun getPlayWhenReady(): Boolean {
            com.music.spotui.cast.SpeakerCast.isPlaying()?.let { return it }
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

        /**
         * Seeks the current song to [positionMs]. While the session wraps the phone's own player,
         * the seek goes through [SongPlayer.seekTo], which sends it to an active remote output (a
         * paired TV or a Cast speaker), a Direct attempt, the start target of a song that is
         * still being started (the player may still hold the previous song then), or the player.
         * Otherwise the remote output, a Direct attempt and then [local] take it. Only seeks
         * applied on this phone are saved for a cold start.
         */
        private fun seekCurrentItem(positionMs: Long, local: () -> Unit) {
            val own = SongPlayer.activeExoPlayer()
            if (own == null || wrappedPlayer === own) {
                SongPlayer.seekTo(positionMs)
                return
            }
            if (SongPlayer.forwardSeekToRemote(positionMs)) return
            com.music.spotui.di.ResumePoint.noteSeek()
            if (SongPlayer.seekDirect(positionMs)) return
            local()
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            carQueueTimeline()?.let { timeline ->
                if (mediaItemIndex == timeline.currentIndex) {
                    seekCurrentItem(positionMs) { super.seekTo(super.getCurrentMediaItemIndex(), positionMs) }
                } else if (mediaItemIndex in 0 until timeline.windowCount) {
                    playCarQueueRow(mediaItemIndex)
                }
                return
            }
            if (mediaItemIndex == 0 || mediaItemIndex == currentMediaItemIndex) {
                seekCurrentItem(positionMs) { super.seekTo(mediaItemIndex, positionMs) }
                return
            }
            // Another item of the session's window: queue navigation, left to the wrapped player.
            com.music.spotui.di.ResumePoint.noteSeek()
            if (wrappedPlayer === SongPlayer.activeExoPlayer()) SongPlayer.holdOffloadForSeek()
            super.seekTo(mediaItemIndex, positionMs)
        }

        override fun seekTo(positionMs: Long) {
            seekCurrentItem(positionMs) { super.seekTo(positionMs) }
        }

        // ForwardingPlayer passes the relative and default-position seeks straight to the wrapped
        // player. They are routed through the seeks above so a remote output receives them,
        // Direct keeps its own transport and the native player gets the offload seek hold. The
        // start position and the length come from the current song even while the player still
        // holds the previous one (see SongPlayer.relativeSeekBase and relativeSeekBound).
        override fun seekBack() {
            seekTo((SongPlayer.relativeSeekBase(currentPosition) - seekBackIncrement).coerceAtLeast(0L))
        }

        override fun seekForward() {
            val target = SongPlayer.relativeSeekBase(currentPosition) + seekForwardIncrement
            val length = SongPlayer.relativeSeekBound(duration, catalogDurationMs().toLong())
            seekTo(if (length != C.TIME_UNSET && length > 0L) target.coerceAtMost(length) else target)
        }

        override fun seekToDefaultPosition() {
            seekCurrentItem(0L) { super.seekToDefaultPosition() }
        }

        override fun seekToDefaultPosition(mediaItemIndex: Int) {
            carQueueTimeline()?.let { timeline ->
                if (mediaItemIndex == timeline.currentIndex) {
                    seekCurrentItem(0L) { super.seekToDefaultPosition(super.getCurrentMediaItemIndex()) }
                } else if (mediaItemIndex in 0 until timeline.windowCount) {
                    // A tap on a song of the car's queue.
                    playCarQueueRow(mediaItemIndex)
                }
                return
            }
            if (mediaItemIndex == 0 || mediaItemIndex == currentMediaItemIndex) {
                seekCurrentItem(0L) { super.seekToDefaultPosition(mediaItemIndex) }
                return
            }
            com.music.spotui.di.ResumePoint.noteSeek()
            if (wrappedPlayer === SongPlayer.activeExoPlayer()) SongPlayer.holdOffloadForSeek()
            super.seekToDefaultPosition(mediaItemIndex)
        }

        override fun getAvailableCommands(): Player.Commands {
            val base = augmentSessionAvailableCommands(super.getAvailableCommands())
            if (!com.music.spotui.cast.SpeakerCast.active) return base
            return base.buildUpon().apply { for (command in CAST_VOLUME_COMMANDS) add(command) }.build()
        }

        override fun isCommandAvailable(command: Int): Boolean =
            isForcedSessionTransportCommand(command) ||
                (com.music.spotui.cast.SpeakerCast.active && command in CAST_VOLUME_COMMANDS) ||
                super.isCommandAvailable(command)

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
        // A Next or Previous the listener asked for (no expected song: not an automatic advance)
        // counts as a choice at the request, whichever path below plays it.
        if (expectedCurrentSongId == null) currentSongState.noteUserSelection()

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
        val queue = currentSongState.queue.value
        val excluded = if (automatic) setOf(currentId) else emptySet()
        // Going forward, the list ends after its last playable row unless Repeat list is on.
        // ListEnd then continues with Autoplay or, for an automatic advance, stops with the first
        // row selected; a Next the listener pressed plays the first row.
        var selection = PlaybackTransitionGuard.adjacent(
            queue,
            currentId,
            currentSongState.songIndex.value,
            forward,
            PlaybackTransitionGuard.skipUnavailable(),
            excluded,
            wrap = !forward || currentSongState.repeatList,
        )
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
        SongPlayer.discardRestorePoint(song.url)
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
            commands.add(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_SMART_SHUFFLE, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_REPEAT, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_RADIO, Bundle.EMPTY))
            commands.add(SessionCommand(ACTION_CAR_SHUFFLE, Bundle.EMPTY))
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
            if (isCar(session, controller)) prewarmCar()
            val buttons = buildSystemMediaButtons()
            accepted.setMediaButtonPreferences(buttons)
            return accepted.build()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            carSearches.remove(controllerKey(controller))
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
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
                    }
                    if (currentSongState.playingState.value) SongPlayer.pause() else SongPlayer.play()
                    0
                }

                WidgetCommands.SESSION_COMMAND -> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
                    }
                    handleWidgetCommand(args)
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

                ACTION_REPEAT -> {
                    cycleCarRepeat()
                    0
                }

                ACTION_RADIO -> {
                    startCarSongRadio()
                    0
                }

                ACTION_CAR_SHUFFLE -> {
                    cycleCarShuffle()
                    0
                }

                CarLink.ACTION_TOKEN -> {
                    if (!isCarApp(controller)) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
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
        ): ListenableFuture<LibraryResult<MediaItem>> {
            // A browser asking for the root is about to show the library; what its first screens
            // show starts loading now.
            prewarmCar()
            // The recent root holds the last song, which a car offers to resume when it connects.
            if (params?.isRecent == true) {
                if (resumeSong() == null) {
                    return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_NOT_SUPPORTED))
                }
                return Futures.immediateFuture(LibraryResult.ofItem(carTree.recentRoot(), params))
            }
            val rootParams = LibraryParams.Builder()
                .setExtras(carTree.rootExtras())
                .setOffline(params?.isOffline == true)
                .setSuggested(params?.isSuggested == true)
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(carTree.root(), rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            // Browsers that ask for pages get only the requested page; later pages of a track
            // list reuse the list loaded for the first page. Browsers that do not page (page
            // size Int.MAX_VALUE) get the whole list as before. Rows are turned into media
            // items only for the requested page.
            // The later pages of one browser come from the list it loaded for its first page.
            val paged = page >= 0 && pageSize in 1 until Int.MAX_VALUE
            val owner = "${browser.uid}/${browser.packageName}"
            // Read before any list is loaded; rows loaded or built across an account change are
            // not returned (see the check below).
            val scopeAtStart = browsedLists.scopeNow()
            val songs = if (CarIds.isTrackList(parentId)) {
                if (paged && page > 0) browsedLists.listOf(parentId, owner) else browsedLists.reload(parentId, owner)
            } else {
                null
            }
            // The song the recent root offers is read here, on the main thread, where the stored
            // session may be restored.
            val resumable = if (parentId == CarIds.RECENT) resumeSong() else null
            // Folder lists are loaded and media items are built off the main thread, and song
            // rows only for the rows that are returned. A track list starts with its Shuffle row.
            val shown = withContext(Dispatchers.Default) {
                if (songs != null) {
                    val lead = carTree.lead(parentId, songs)
                    val range = BrowserLists.pageRange(lead.size + songs.size, page, pageSize)
                    range.map { row ->
                        if (row < lead.size) lead[row] else carTree.song(songs[row - lead.size], parentId, row - lead.size)
                    }
                } else {
                    val all = carTree.nodes(
                        parentId,
                        trackList = { listId -> browsedLists.reload(listId, owner) },
                        resume = { resumable },
                    )
                    val range = BrowserLists.pageRange(all.size, page, pageSize)
                    range.map { all[it] }
                }
            }
            // A sign-in, sign-out or language change while the rows were loaded or built: the
            // rows belong to the previous account, so the browser gets an empty page and asks
            // again when it next shows the folder.
            if (!browsedLists.inScope(scopeAtStart)) return@future LibraryResult.ofItemList(ImmutableList.of<MediaItem>(), params)
            LibraryResult.ofItemList(ImmutableList.copyOf(shown), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = future {
            val pick = browsedLists.resolve(mediaId)
            val parentId = BrowserLists.parse(mediaId)?.parentId
            if (pick != null) {
                val item = if (parentId != null) {
                    carTree.song(pick.song, parentId, pick.index)
                } else {
                    carTree.playable(pick.song, "song/${pick.song.id}")
                }
                LibraryResult.ofItem(item, null)
            } else {
                LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            }
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val requested = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull()
            val requestedId = requested?.mediaId.orEmpty()
            val fromCar = isCar(session, controller)
            // The car's own items: a Shuffle row, a radio station, the resume item, and requests
            // without a media id, which are voice requests ("play ... on Spotishit").
            if (requestedId == CarIds.RESUME) return resumeFromCar()
            CarIds.parseShuffle(requestedId)?.let { listId -> return startCarShuffle(listId) }
            CarIds.parseRadio(requestedId)?.let { radio -> return startCarRadio(radio) }
            if (requested != null && requestedId.isEmpty() && requested.requestMetadata.searchQuery != null) {
                return startVoiceRequest(requested.requestMetadata.searchQuery, requested.requestMetadata.extras)
            }
            // The media id names the list the song was shown in; a list that is no longer
            // held is loaded again, so the pick starts the list the listener browsed. A request
            // without a media id this service issued starts nothing and is not counted as a
            // choice, so it cannot cancel a pick that is still loading. The choice is recorded
            // here, when the request arrives on the main thread, before the coroutine that
            // handles it is dispatched, so a choice made after the request wins over it.
            val valid = requested != null && BrowserLists.parse(requested.mediaId) != null
            val choice = if (valid) currentSongState.noteUserChoice() else -1L
            // The account the request was made under is read beside the choice, so an account
            // change before the coroutine runs cannot make another account's list the pick's.
            val scopeAtPick = if (valid) browsedLists.scopeNow() else ""
            return future { startBrowserPick(requested, valid, choice, scopeAtPick, startPositionMs, fromCar) }
        }

        /** No items for the session to set: the service starts playback itself (see the player wrapper). */
        private fun nothingToSet(): MediaSession.MediaItemsWithStartPosition =
            MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)

        /**
         * The resume item of the recent root: the stored session is read when nothing is queued,
         * and the session's play request that follows resumes it where it stopped.
         */
        private fun resumeFromCar(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            resumeSong()
            return Futures.immediateFuture(nothingToSet())
        }

        /** A Shuffle row: the track list [listId] in random order, continuing with radio at its end. */
        private fun startCarShuffle(listId: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val choice = currentSongState.noteUserChoice()
            val scope = browsedLists.scopeNow()
            return future {
                val songs = browsedLists.listOf(listId) ?: browsedLists.reload(listId).orEmpty()
                val music = CarIds.parseShow(listId) == null && listId != CarIds.NEW_EPISODES
                startCarList(CarTree.Start(songs, 0, shuffle = true, context = contextOf(listId), radio = music, trackList = listId), choice, scope)
                nothingToSet()
            }
        }

        /** A radio item: the station's songs, continuing with more radio when they end. */
        private fun startCarRadio(radio: CarIds.Radio): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val choice = currentSongState.noteUserChoice()
            val scope = browsedLists.scopeNow()
            return future {
                val songs = carTree.station(radio).orEmpty()
                if (startCarList(CarTree.Start(songs, 0, radio = true), choice, scope)) {
                    carRadioChoice = currentSongState.latestUserChoice()
                    refreshSystemMediaButtons()
                } else if (songs.isEmpty()) {
                    Log.i(TAG_CAR, "Radio: no station found")
                }
                nothingToSet()
            }
        }

        /**
         * A voice request ("play my road trip playlist", "shuffle Liked Songs"). The words are
         * matched against the library first and the catalog second (see [CarTree.voice]); "play
         * music" resumes the last song, or starts Liked Songs when nothing is stored. The
         * request itself is not logged.
         */
        private fun startVoiceRequest(query: String?, extras: Bundle?): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val request = CarVoice.parse(
                query,
                focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS),
                title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
                artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
                album = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
                // The value of MediaStore.EXTRA_MEDIA_PLAYLIST, which the platform deprecated; assistants still send it.
                playlist = extras?.getString("android.intent.extra.playlist"),
            )
            Log.i(TAG_CAR, "Voice request: kind=${request.kind} shuffle=${request.shuffle}")
            val general = request.kind == CarVoice.Kind.ANY && request.text.isBlank()
            // "Play music" with something to resume: the session's play request that follows
            // resumes it, unless shuffle was asked for.
            if (general && !request.shuffle && resumeSong() != null) return Futures.immediateFuture(nothingToSet())
            val choice = currentSongState.noteUserChoice()
            val scope = browsedLists.scopeNow()
            return future {
                val start = if (general) {
                    carTree.voice(request.copy(kind = CarVoice.Kind.LIKED))
                } else {
                    carTree.voice(request)
                }
                if (start == null) {
                    Log.i(TAG_CAR, "Voice request: nothing matched")
                } else {
                    startCarList(start, choice, scope)
                }
                nothingToSet()
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val owner = controllerKey(browser)
            serviceScope.launch {
                val items = runCatching {
                    withContext(Dispatchers.Default) {
                        carTree.searchItems(query) { listId -> browsedLists.reload(listId, owner) }
                    }
                }.getOrDefault(emptyList())
                carSearches[owner] = query to items
                session.notifySearchResultChanged(browser, query, items.size, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            val owner = controllerKey(browser)
            val items = carSearches[owner]?.takeIf { it.first == query }?.second
                ?: withContext(Dispatchers.Default) {
                    carTree.searchItems(query) { listId -> browsedLists.reload(listId, owner) }
                }.also { carSearches[owner] = query to it }
            val range = BrowserLists.pageRange(items.size, page, pageSize)
            LibraryResult.ofItemList(ImmutableList.copyOf(range.map { items[it] }), params)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val song = resumeSong()
            // For playback, the session's play request that follows resumes the stored song at
            // its stored position (SongPlayer.play). For display (the system's media controls
            // after a restart) the song is described without starting anything.
            if (isForPlayback || song == null) return Futures.immediateFuture(nothingToSet())
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(listOf(carTree.playable(song, CarIds.RESUME)), 0, C.TIME_UNSET),
            )
        }

        /**
         * Starts the browser pick [requested] when it is [valid], [choice] is still the latest
         * and the account scope is still [scopeAtPick]. A positive [startPositionMs] is where
         * the song starts; otherwise it starts at the beginning.
         */
        private suspend fun startBrowserPick(
            requested: MediaItem?,
            valid: Boolean,
            choice: Long,
            scopeAtPick: String,
            startPositionMs: Long,
            fromCar: Boolean,
        ): MediaSession.MediaItemsWithStartPosition {
            val picked = if (valid && browsedLists.inScope(scopeAtPick)) {
                requested?.let { browsedLists.resolve(it.mediaId) }
            } else {
                null
            }
            // Loading an evicted list can take a while. The pick is dropped when the listener
            // chose something else meanwhile (another browser pick, a widget pick, a list
            // started on the phone, or a queue row, Next, Previous or another start the listener
            // asked for; see CurrentSongState.isLatestPendingChoice), or when the account
            // changed. The check and the queue change run on the main thread without a pause.
            if (picked != null && currentSongState.isLatestPendingChoice(choice) && browsedLists.inScope(scopeAtPick)) {
                val song = picked.song
                val queue = picked.list
                // A browser pick starts the browsed list. A music list started from the car
                // continues with song radio when it ends.
                val parentId = requested?.let { BrowserLists.parse(it.mediaId)?.parentId }.orEmpty()
                currentSongState.replaceQueueByUser(queue, contextOf(parentId))
                val index = picked.index
                currentSongState.updateSongState(
                    song.coverUri,
                    song.title,
                    song.singer,
                    true,
                    song.id,
                    index,
                    song.album,
                )
                // The pick is a new start chosen by the listener, so a position stored earlier
                // for the same song is not taken; a position the request names is.
                if (startPositionMs > 0L) SongPlayer.handOverStart(song.url, startPositionMs)
                if (fromCar && CarIds.parseShow(parentId) == null && parentId != CarIds.NEW_EPISODES) {
                    ListEnd.continueWithRadio(currentSongState)
                }
                SongPlayer.markNextPlayOrigin("user")
                SongPlayer.playSong(song.url, applicationContext)
            }
            return MediaSession.MediaItemsWithStartPosition(
                emptyList(),
                C.INDEX_UNSET,
                C.TIME_UNSET,
            )
        }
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

    /**
     * The listener registered on [watchedPlayingPlayer]. It is removed before another player is
     * watched and when the service is destroyed, so a player that outlives the service (a parked
     * Direct session) does not keep the service.
     */
    private var watchedPlayingListener: Player.Listener? = null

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
    }

    /** True once the listener swiped the app away and the app is closing (see [onTaskRemoved]). */
    private var closingCompletely = false

    /**
     * The listener swiped Spotishit away from the recent apps. Playback stops and the app closes
     * completely: the position is saved, the service and its session end, and the app's processes
     * exit, so nothing keeps playing or working in the background. Playback goes on only while a
     * car shows the session or the sound plays on another device (a TV or a speaker), because the
     * phone's app list is then not what the listener is closing.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val remote = com.music.spotui.tvsync.TvCast.active || com.music.spotui.cast.SpeakerCast.active
        if (carActive || remote) {
            super.onTaskRemoved(rootIntent)
            return
        }
        closingCompletely = true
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
        Api.HomeCache.removeRetireListener(dropBrowsedLists)
        browsedLists.clear()
        carConnection?.release()
        carConnection = null
        carSearches.clear()
        com.music.spotui.cast.SpeakerCast.onSessionChange = null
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
        WidgetCommands.handler = null
        SpotishitWidgets.playbackStopped(this)
        SongPlayer.onPlayerSwapped = null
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
        sessionPlayerWrapper = null
        mediaSession?.release()
        mediaSession = null
        bitmapLoaderExecutor?.shutdown()
        bitmapLoaderExecutor = null
        super.onDestroy()
        if (closingCompletely) com.music.spotui.power.AppExit.closeAfterStop(applicationContext)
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
        /** The artwork address whose loaded cover has exactly these bytes, if any. */
        private val coverKeyOf: (ByteArray) -> String?,
    ) : BitmapLoader {
        /**
         * The session asks for the current cover twice: by its address while no cover is attached
         * to the metadata, and by the attached bytes afterwards. Both describe the same image, so
         * the last decoded cover is kept with its address and handed out for either request, and
         * one decoded copy stays in memory instead of two.
         */
        private var lastKey: String? = null
        private var lastCover: ListenableFuture<Bitmap>? = null

        @Synchronized
        private fun shared(key: String?, load: () -> ListenableFuture<Bitmap>): ListenableFuture<Bitmap> {
            val last = lastCover
            if (key != null && key == lastKey && last != null && (!last.isDone || loaded(last))) return last
            val future = Futures.transform(load(), ::inSharedMemory, MoreExecutors.directExecutor())
            if (key != null) {
                lastKey = key
                lastCover = future
            }
            return future
        }

        /**
         * The session's own size-limiting loader moves every cover into shared memory before it is
         * sent to the system, copying any bitmap that is not there yet. Handing it a cover that
         * already lives in shared memory lets it keep that object, so the copy made here replaces
         * the decoded bitmap instead of existing next to it.
         */
        private fun inSharedMemory(bitmap: Bitmap): Bitmap {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return bitmap
            val shared = bitmap.asShared()
            if (shared !== bitmap) bitmap.recycle()
            return shared
        }

        private fun loaded(future: ListenableFuture<Bitmap>): Boolean =
            !future.isCancelled && runCatching { future.get() }.getOrNull()?.isRecycled == false

        override fun supportsMimeType(mimeType: String): Boolean = delegate.supportsMimeType(mimeType)

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
            shared(coverKeyOf(data)) { delegate.decodeBitmap(data) }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val normalized = normalizeSessionArtworkUri(uri.toString()) ?: uri
            val scheme = normalized.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                return Futures.transform(delegate.loadBitmap(normalized), ::inSharedMemory, MoreExecutors.directExecutor())
            }
            return shared(normalized.toString()) {
                executor.submit<Bitmap> {
                    val manager = com.bumptech.glide.Glide.with(context)
                    loadSessionCover(context, manager, normalized.toString())
                        ?: throw java.io.IOException("Artwork unavailable")
                }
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

/**
 * Transport commands that the media session always exposes even while the underlying ExoPlayer
 * holds a single media item.
 */
internal val SESSION_TRANSPORT_COMMANDS: IntArray = intArrayOf(
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
)

internal fun isForcedSessionTransportCommand(command: Int): Boolean =
    command in SESSION_TRANSPORT_COMMANDS

/**
 * Returns [base] with all [SESSION_TRANSPORT_COMMANDS] present so Media3 and legacy controllers
 * always keep previous and next enabled across track transitions.
 */
/** Volume steps the session offers for a Cast speaker. */
private const val CAST_VOLUME_STEPS = 20

/** Device volume commands offered while a Cast speaker is the output. */
@Suppress("DEPRECATION")
private val CAST_VOLUME_COMMANDS = intArrayOf(
    Player.COMMAND_GET_DEVICE_VOLUME,
    Player.COMMAND_SET_DEVICE_VOLUME,
    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
    Player.COMMAND_ADJUST_DEVICE_VOLUME,
    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
)

internal fun augmentSessionAvailableCommands(base: Player.Commands): Player.Commands {
    if (SESSION_TRANSPORT_COMMANDS.all(base::contains)) return base
    return base.buildUpon().apply {
        for (command in SESSION_TRANSPORT_COMMANDS) add(command)
    }.build()
}

/**
 * Session extras that reserve the skip-to-previous and skip-to-next transport slots on Wear OS,
 * Android Auto and other system controllers so custom actions stay in secondary or overflow slots.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun buildSessionExtras(): Bundle = Bundle().apply {
    putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
    putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
}

/**
 * Keeps only secondary and overflow slot constants ([CommandButton.SLOT_BACK_SECONDARY],
 * [CommandButton.SLOT_FORWARD_SECONDARY], [CommandButton.SLOT_OVERFLOW]) and ensures overflow is
 * always included as a fallback so custom actions never displace primary transport controls.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun sanitizeSecondaryButtonSlots(rawSlots: IntArray): IntArray {
    val safeSlots = rawSlots.filter { slot ->
        slot == CommandButton.SLOT_BACK_SECONDARY ||
            slot == CommandButton.SLOT_FORWARD_SECONDARY ||
            slot == CommandButton.SLOT_OVERFLOW
    }
    return when {
        safeSlots.isEmpty() -> intArrayOf(CommandButton.SLOT_OVERFLOW)
        CommandButton.SLOT_OVERFLOW !in safeSlots -> (safeSlots + CommandButton.SLOT_OVERFLOW).toIntArray()
        else -> safeSlots.toIntArray()
    }
}

/**
 * Restricts custom command buttons to secondary and overflow slots so no custom action can occupy
 * the primary play/pause, back or forward transport slots on watches, cars or notifications.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun ensureSecondaryButtonSlots(buttons: List<CommandButton>): List<CommandButton> =
    buttons.map { button ->
        val rawSlots = button.slots.toArray()
        val normalized = sanitizeSecondaryButtonSlots(rawSlots)
        if (normalized.contentEquals(rawSlots)) {
            button
        } else {
            CommandButton.Builder(button.icon)
                .setDisplayName(button.displayName)
                .setEnabled(button.isEnabled)
                .setExtras(button.extras)
                .setSlots(*normalized)
                .apply {
                    if (button.iconResId != 0) setCustomIconResId(button.iconResId)
                    button.iconUri?.let(::setIconUri)
                    if (button.sessionCommand != null) {
                        setSessionCommand(button.sessionCommand!!)
                    } else if (button.playerCommand != Player.COMMAND_INVALID) {
                        setPlayerCommand(button.playerCommand)
                    }
                }
                .build()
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
