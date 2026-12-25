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

package com.music.spotui.play

import android.content.Context
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjHook
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.threads.BlockingCalls
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Decides what happens when the list that is playing (a playlist, an album, Liked Songs, search
 * results) reaches its end with Repeat list off.
 *
 * - With Autoplay on (Settings > Playback > Autoplay similar songs, on by default), the Spotify
 *   mode enabled and catalog ids in the list, recommended songs are appended and playback
 *   continues into them. The radio of a song (a search result) and the lists started from the
 *   car continue whatever that switch says. The songs are requested when the last or
 *   second-to-last song starts, so the list usually continues without a gap.
 * - Otherwise an automatic advance stops: the first playable song of the list is selected,
 *   paused at its beginning, and its stream is resolved only when the listener presses Play
 *   (see [SongPlayer.cueAfterListEnd]). A Next the listener presses on the last song plays the
 *   first song instead.
 *
 * Repeat list (see [com.music.spotui.di.TrackRepeat.LIST]) starts the list again; the callers
 * handle it before they get here. All functions run on the main thread.
 */
object ListEnd {
    private const val TAG = "SpotishitListEnd"

    /** Preference key of the Autoplay switch in [PlaybackTransitionGuard.PREFERENCES]; on when absent. */
    const val PREFERENCE_AUTOPLAY = "autoplay_similar"

    /** Number of times the radio wait checks for appended songs, [RADIO_POLL_MS] apart. */
    private const val RADIO_POLLS = 40
    private const val RADIO_POLL_MS = 250L

    /** How many of the last songs are asked for their radio until one has songs the queue does not hold. */
    private const val MAX_SEEDS = 3

    /** The longest [recommendationsBlocking] waits. */
    private const val RECOMMENDATIONS_TIMEOUT_MS = 20_000L

    /** The catalog repository that provides recommendations; set by the playback service and Now Playing. */
    @Volatile
    var repository: AppRepository? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * The running recommendation request and the list choice it was started for (see
     * [CurrentSongState.latestUserChoice]). A request belongs to one list: a new list cancels the
     * request of the previous one and starts its own.
     */
    private var radioFetch: Pair<Long, Job>? = null

    /** The running wait for appended recommendations and the list choice it was started for. */
    private var radioContinue: Pair<Long, Job>? = null

    /**
     * Songs the catalog recommends for the song [seed]. Waits for the answer, so it belongs on a
     * background thread; the list is empty when there is no answer in time.
     */
    @JvmStatic
    fun recommendationsBlocking(seed: String): List<SongsModel> =
        BlockingCalls.awaitOrNull(RECOMMENDATIONS_TIMEOUT_MS) {
            repository?.provideRecommendations(listOf(seed))
        }.orEmpty()

    /** Whether the Autoplay switch is on. */
    @JvmStatic
    fun autoplay(context: Context): Boolean =
        context.getSharedPreferences(PlaybackTransitionGuard.PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(PREFERENCE_AUTOPLAY, true)

    /** Turns the Autoplay switch on or off. */
    @JvmStatic
    fun setAutoplay(context: Context, on: Boolean) {
        context.getSharedPreferences(PlaybackTransitionGuard.PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(PREFERENCE_AUTOPLAY, on).apply()
    }

    /**
     * Whether recommendations can continue the list: Autoplay on (or the list goes on with radio,
     * see [CurrentSongState.radio]), the Spotify mode on and catalog ids present.
     */
    private fun radioAvailable(context: Context, state: CurrentSongState): Boolean =
        repository != null &&
            (autoplay(context) || state.radio != null) &&
            com.music.spotui.modes.AppModes.spotifyEnabled(context) &&
            seeds(state).isNotEmpty()

    /** The last catalog songs of the list, the last one first; songs added by hand are not part of it. */
    private fun seeds(state: CurrentSongState): List<String> =
        PlaybackQueue.list(state).asReversed().asSequence()
            .map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct().take(MAX_SEEDS).toList()

    /** True while the last or second-to-last song of the list plays; songs that cannot play do not count. */
    private fun nearEnd(state: CurrentSongState): Boolean {
        val list = PlaybackQueue.list(state)
        val following = list.subList(PlaybackQueue.row(state) + 1, list.size).asSequence()
        return following.filter { PlaybackTransitionGuard.playable(it) }.take(2).count() < 2
    }

    /**
     * Makes the list that was just started, [song] alone, the radio of that song: songs like it
     * follow as soon as they are known, and more of them whenever the list comes to its end.
     */
    @JvmStatic
    fun startRadio(state: CurrentSongState, song: SongsModel) {
        if (song.spotifyTrackId.isBlank()) return
        state.continueWithRadio(song.title)
        requestRadio(state)
    }

    /**
     * Asks for recommendations while the last or second-to-last song of the list plays and
     * Autoplay can continue it, so the songs are in the queue before the list ends. Called when
     * a song starts and when the queue changes.
     */
    @JvmStatic
    fun topUp(state: CurrentSongState, context: Context) {
        // The DJ adds to its list by itself.
        if (state.repeatList || DjHook.playing() || !nearEnd(state) || !radioAvailable(context, state)) return
        requestRadio(state)
    }

    /**
     * Handles the end of the list when no playable row follows the current one. Returns true when
     * it took over: Autoplay continues into recommendations, or, for an [automatic] advance, the
     * list stops with its first playable song selected and paused. Returns false for a Next the
     * listener pressed while Autoplay cannot continue, so the caller plays the first row.
     */
    @JvmStatic
    fun reachedEnd(state: CurrentSongState, context: Context, automatic: Boolean): Boolean {
        if (radioAvailable(context, state)) {
            requestRadio(state)
            continueIntoRadio(state, context, automatic)
            return true
        }
        if (!automatic) return false
        stop(state, context)
        return true
    }

    /**
     * Stops at the end of the list: the first playable row is selected, paused at its beginning,
     * without resolving its stream. When no row can play, playback is only shown as paused.
     */
    @JvmStatic
    fun stop(state: CurrentSongState, context: Context) {
        val queue = state.queue.value
        val index = PlaybackTransitionGuard.firstPlayableIndex(queue, PlaybackTransitionGuard.refresh(context))
        if (SpotifyWebPlayer.ownsPlayback) SpotifyWebPlayer.abandonPlayback()
        if (index < 0) {
            state.updatePlayingState(false)
            return
        }
        val first = queue[index]
        SongPlayer.cueAfterListEnd(first.url)
        state.updateSongState(first.coverUri, first.title, first.singer, false, first.id, index, first.album)
        Log.i(TAG, "list ended; first row selected, paused (index=$index of ${queue.size})")
    }

    private fun requestRadio(state: CurrentSongState) {
        val repo = repository ?: return
        // A list the listener starts meanwhile can hold the same songs; it is not extended.
        val choice = state.latestUserChoice()
        radioFetch?.let { (owner, job) -> if (owner == choice && job.isActive) return }
        val seeds = seeds(state)
        radioFetch?.second?.cancel()
        radioFetch = choice to scope.launch {
            // The radio of the last song can hold only songs the queue has; then the one before it is asked for.
            for (seed in seeds) {
                val found = runCatching { withContext(Dispatchers.IO) { repo.provideRecommendations(listOf(seed)) } }
                    .onFailure { Log.w(TAG, "recommendations failed: ${it.javaClass.simpleName}") }
                    .getOrNull() ?: return@launch
                // Shuffle can have been switched on meanwhile, with many songs to come again.
                if (!state.isLatestUserChoice(choice) || !nearEnd(state)) return@launch
                val fresh = unheard(found, state.queue.value)
                if (fresh.isEmpty()) continue
                state.noteRecommended(fresh)
                PlaybackQueue.extend(state, fresh)
                Log.i(TAG, "autoplay appended ${fresh.size} recommended songs")
                return@launch
            }
        }
    }

    /**
     * The songs of [found] that [queue] does not hold, each once. The same song on another release
     * has an id of its own, so the title and the first artist are compared as well.
     */
    internal fun unheard(found: List<SongsModel>, queue: List<SongsModel>): List<SongsModel> {
        fun name(song: SongsModel) = song.title.trim().lowercase() to PlayHistory.lead(song.singer)
        val ids = queue.mapTo(HashSet()) { it.id }
        val names = queue.mapTo(HashSet(), ::name)
        return found.filter { ids.add(it.id) && names.add(name(it)) }
    }

    /**
     * Waits up to about 10 s for recommendations to be appended after the current song and plays
     * the first one that can play. When the request ends without any, as it does at once without
     * a connection, an [automatic] advance stops as in [stop] and a Next the listener pressed
     * plays the first playable row of the list.
     */
    private fun continueIntoRadio(state: CurrentSongState, context: Context, automatic: Boolean) {
        val choice = state.latestUserChoice()
        radioContinue?.let { (owner, job) -> if (owner == choice && job.isActive) return }
        radioContinue?.second?.cancel()
        val endedId = state.songId.value
        val endedIndex = state.songIndex.value
        // Whether the listener chose nothing else. The row is compared too, because a queue can
        // hold the same song more than once.
        fun stillExpected(): Boolean = state.isLatestUserChoice(choice) &&
            state.songId.value == endedId && state.songIndex.value == endedIndex
        fun play(index: Int) {
            val song = state.queue.value[index]
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
            SongPlayer.playSong(song.url, context)
        }
        if (automatic) state.updatePlayingState(false)
        radioContinue = choice to scope.launch {
            val skip = PlaybackTransitionGuard.refresh(context)
            for (poll in 1..RADIO_POLLS) {
                if (!stillExpected()) return@launch
                // Read before the queue: a request adds its songs before it ends.
                val answered = radioFetch?.second?.isActive != true
                val queue = state.queue.value
                val appended = (endedIndex + 1 until queue.size).firstOrNull { PlaybackTransitionGuard.playable(queue[it], skip) }
                if (appended != null) {
                    play(appended)
                    return@launch
                }
                if (answered) break
                delay(RADIO_POLL_MS)
            }
            if (!stillExpected()) return@launch
            Log.i(TAG, "no recommendations arrived; ${if (automatic) "stopping" else "starting the list again"}")
            if (automatic) {
                stop(state, context)
                return@launch
            }
            val index = PlaybackTransitionGuard.firstPlayableIndex(state.queue.value, skip)
            if (index >= 0) play(index)
        }
    }
}
