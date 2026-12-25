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

package com.music.spotui.di

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.PluginRoutes
import java.util.concurrent.ConcurrentHashMap

/**
 * Chooses the next or previous track when playback moves between queue entries, and decides
 * which rows a playlist shows and which row a tap or a failed request moves past.
 *
 * Rows fall into three groups:
 * - Blank: no title, no singer and no artwork. Playlists drop these rows and playback never
 *   starts one.
 * - Unavailable: a row with metadata that cannot start, because it has no source URL, Spotify
 *   reports it as unplayable and no search source is configured, or it failed earlier in this session.
 * - Playable: every other row.
 *
 * While the "Skip unavailable tracks" switch is on, automatic advance, next and previous pass
 * over unavailable rows. While Offline mode is on they always pass over rows with no copy on the
 * phone (see [offlineMissing]), since no connection will come to start them. A tap can retry a track with a playback address. A request that fails to start moves on to the next row that is
 * neither blank nor unavailable and has not failed in the current run when the switch is on,
 * so a queue where nothing plays stops after one pass.
 *
 * Every function locates the current track first, by its index hint when that hint still
 * points at the same song and otherwise by a linear search of the queue. Functions return null
 * when no safe transition exists, so the caller keeps its current state.
 */
object PlaybackTransitionGuard {
    /**
     * Time without audio progress after which a dispatched request is treated as failed. The web
     * route schedules its unexpected-stop recoveries 1.5 s, 7.5 s and 13.5 s after a stop, so the
     * last of them has time to produce progress before the request is failed. Any progress resets
     * the window, including progress made while Spotify plays a real advertisement.
     */
    const val START_STALL_MS = 18000L
    private const val EARLY_FALLBACK_MS = 8_000L

    internal fun shouldFallBackEarly(
        elapsedMs: Long,
        directStarting: Boolean,
        advertisementHold: Boolean,
        routePreparedAfterMs: Long = 0L,
        arriving: Boolean = false,
    ): Boolean =
        elapsedMs - routePreparedAfterMs >= EARLY_FALLBACK_MS && !directStarting && !advertisementHold && !arriving

    /** Outcome of one start-watchdog check. */
    internal enum class StartVerdict { WAITING, STARTED, FAILED }

    /** Returns [now] when [progressed] is true, otherwise [lastProgress]. */
    internal fun advanceStartClock(now: Long, lastProgress: Long, progressed: Boolean): Long =
        if (progressed) now else lastProgress

    /**
     * Decides one start-watchdog check. [started] is true when audio is confirmed playing on the
     * route that took the request. A request that has not started fails only after
     * [START_STALL_MS] without progress.
     */
    internal fun startVerdict(now: Long, lastProgress: Long, started: Boolean): StartVerdict = when {
        started -> StartVerdict.STARTED
        now - lastProgress >= START_STALL_MS -> StartVerdict.FAILED
        else -> StartVerdict.WAITING
    }

    /**
     * Returns true while a held advertisement still counts as playing: its clock moved [msSinceProgress]
     * milliseconds ago, which is less than [START_STALL_MS]. A clock that has been frozen for the full limit
     * releases the hold, and the request then fails like any other stalled start.
     */
    internal fun advertisementHoldsRequest(msSinceProgress: Long): Boolean =
        msSinceProgress >= 0L && msSinceProgress < START_STALL_MS

    private val SPOTIFY_TRACK_ID = Regex("[A-Za-z0-9]{22}")

    /** Shared preferences file that holds the "Skip unavailable tracks" switch. */
    const val PREFERENCES = "settings_prefs"

    /** Preference key of the "Skip unavailable tracks" switch. The switch is on when the key is absent. */
    const val PREFERENCE_SKIP_UNAVAILABLE = "skip_unavailable"

    /** The switch value read by the last [refresh]. Used by navigation paths that have no context. */
    @Volatile
    private var switchOn = true

    /**
     * Ids of tracks that failed to start, with the time of the failure. Automatic navigation
     * passes over them for [FAILED_TTL_MS]. A failure can come from a temporary condition (a source
     * refusing every request for a while), so it neither lasts for the whole session nor stops the
     * user from starting the track by tapping it.
     */
    private val failedThisSession = ConcurrentHashMap<Int, Long>()

    private const val FAILED_TTL_MS = 10L * 60L * 1000L

    private fun recentlyFailed(songId: Int): Boolean {
        val at = failedThisSession[songId] ?: return false
        if ((System.nanoTime() / 1_000_000L) - at <= FAILED_TTL_MS) return true
        failedThisSession.remove(songId, at)
        return false
    }

    /** A queue position and the song at that position. */
    data class Selection(
        val index: Int,
        val song: SongsModel,
    )

    private fun currentIndex(queue: List<SongsModel>, currentSongId: Int, fallbackIndex: Int): Int {
        if (queue.isEmpty()) return -1
        if (fallbackIndex in queue.indices && queue[fallbackIndex].id == currentSongId) return fallbackIndex
        return queue.indexOfFirst { it.id == currentSongId }
    }

    /**
     * Reads the "Skip unavailable tracks" switch from [context], stores it for the navigation
     * paths and returns it. Playback calls this before each request and each transition, so a
     * change in Settings applies to the next move.
     */
    @JvmStatic
    fun refresh(context: Context): Boolean {
        val value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(PREFERENCE_SKIP_UNAVAILABLE, true)
        switchOn = value
        val appContext = context.applicationContext
        savedCopyCheck = { song -> SavedCopy.exists(appContext, song) }
        searchSourceCheck = { song -> PluginRoutes.hasSearchSource(appContext, song) }
        // The complete extension cache copies are listed once per refresh, and only when a row
        // is checked while Offline mode is on.
        val completeCopies = lazy { com.music.spotui.cache.PlaybackCache.completeSpotifyTrackIds(appContext) }
        installOfflineChecks(
            offline = { com.music.spotui.net.DataMode.offlineNow() },
            completeCopy = { song -> song.spotifyTrackId.isNotBlank() && song.spotifyTrackId in completeCopies.value },
        )
        return value
    }

    /** Reports whether Offline mode is on. Installed by [refresh]; the default reports it off. */
    @Volatile
    private var offlineModeCheck: () -> Boolean = { false }

    /**
     * Reports whether a row has a complete copy in the extension playback cache. Installed by
     * [refresh]; the default reports none.
     */
    @Volatile
    private var completeCopyCheck: (SongsModel) -> Boolean = { false }

    /** Replaces the Offline mode checks. Used by [refresh] and by tests. */
    @JvmStatic
    fun installOfflineChecks(offline: () -> Boolean, completeCopy: (SongsModel) -> Boolean) {
        offlineModeCheck = offline
        completeCopyCheck = completeCopy
    }

    /**
     * Returns true while Offline mode is on and [song] has no copy on the phone: it is not a local
     * file and has no saved download, no playback cache entry and no complete extension cache copy.
     * No connection will come to start such a row, so navigation passes over it whatever the
     * "Skip unavailable tracks" switch says, and playback does not wait for one.
     */
    @JvmStatic
    fun offlineMissing(song: SongsModel): Boolean =
        offlineModeCheck() && !blank(song) && !isLocalFile(song.url) && !completeCopyCheck(song) && !hasSavedCopy(song)

    /** Whether a row is a file of the listener's own library, which plays from its own address. */
    internal fun isLocalFile(url: String): Boolean =
        url.startsWith("content://") || url.startsWith("file://") || url.startsWith(".file")

    /**
     * Reports whether a local copy of a row exists that playback plays before any other route. It is
     * installed by [refresh], which has a context; the default reports no copy.
     */
    @Volatile
    private var savedCopyCheck: (SongsModel) -> Boolean = { false }

    @Volatile
    private var searchSourceCheck: (SongsModel) -> Boolean = { false }

    /** Replaces the saved-copy check. Used by [refresh] and by tests. */
    @JvmStatic
    fun installSavedCopyCheck(check: (SongsModel) -> Boolean) {
        savedCopyCheck = check
    }

    /**
     * Returns true when a playable local copy of [song] exists. A row with a saved copy is playable
     * whatever the switch says, whatever Spotify reports for the track, and after a failed start,
     * because the saved copy is played before the other routes.
     */
    @JvmStatic
    fun hasSavedCopy(song: SongsModel): Boolean = savedCopyCheck(song)

    /** Returns the value of the "Skip unavailable tracks" switch as last read by [refresh]. */
    @JvmStatic
    fun skipUnavailable(): Boolean = switchOn

    /** Records that the track with [songId] failed to start, so it counts as unavailable for the rest of this session. */
    @JvmStatic
    fun noteFailed(songId: Int) {
        failedThisSession[songId] = (System.nanoTime() / 1_000_000L)
    }

    /** Forgets an earlier failed start of [songId], for example when the user taps it again. */
    @JvmStatic
    fun clearFailed(songId: Int) {
        failedThisSession.remove(songId)
    }

    /**
     * Returns true for a row with no title, no singer and no artwork. Such a row carries no
     * metadata, so playlists drop it and playback never starts it.
     */
    @JvmStatic
    fun blank(song: SongsModel): Boolean =
        song.title.isBlank() && song.singer.isBlank() && song.coverUri.isBlank()

    /**
     * Returns true for a row that has metadata but cannot start: it has no source URL, Spotify
     * reports it as unplayable without a search source, or it failed earlier in this session. A row with a saved
     * copy is never unavailable, and a blank row is not reported as unavailable; it is blank.
     */
    @JvmStatic
    fun unavailable(song: SongsModel): Boolean =
        !blank(song) &&
            (song.url.isBlank() || recentlyFailed(song.id) ||
                (song.spotifyPlayable == false && !searchSourceCheck(song))) &&
            // Last, because it searches the downloads and the cache, and navigation asks this for
            // every row of a list on the main thread.
            !hasSavedCopy(song)

    /**
     * Returns true for a row with metadata and no playback address or saved copy. A catalog
     * availability flag leaves a direct selection eligible for extension search.
     */
    @JvmStatic
    fun unavailableForTap(song: SongsModel): Boolean =
        !blank(song) && song.url.isBlank() && !hasSavedCopy(song)

    /**
     * Returns true when navigation may start [song] under the switch as last read by [refresh]:
     * the row is not blank and, while the switch is on, not unavailable.
     */
    @JvmStatic
    fun playable(song: SongsModel): Boolean = playable(song, switchOn)

    /**
     * Returns true when navigation may start [song] with [skip] as the value of the switch. A row
     * with no copy on the phone is never playable while Offline mode is on.
     */
    @JvmStatic
    fun playable(song: SongsModel, skip: Boolean): Boolean =
        !blank(song) && (!skip || !unavailable(song)) && !offlineMissing(song)

    /** Returns [songs] without blank rows. The same list is returned when nothing is removed. */
    @JvmStatic
    fun withoutBlankRows(songs: List<SongsModel>): List<SongsModel> =
        if (songs.none { blank(it) }) songs else songs.filterNot { blank(it) }

    /**
     * Returns true when [song] is the track that is playing: its id equals [currentSongId] and the
     * row has a title, artwork or a valid Spotify track id. A row with an empty id and title never matches.
     */
    @JvmStatic
    fun isCurrent(song: SongsModel, currentSongId: Int): Boolean =
        song.id == currentSongId &&
            (song.title.isNotBlank() || song.coverUri.isNotBlank() || SPOTIFY_TRACK_ID.matches(song.spotifyTrackId))

    /** Returns the index of the first row that playback can start under [skip], or -1 when there is none. */
    @JvmStatic
    fun firstPlayableIndex(songs: List<SongsModel>, skip: Boolean): Int =
        songs.indexOfFirst { playable(it, skip) }

    /**
     * Returns the row a list's Play button starts from: a random playable row while shuffle is on,
     * so a shuffled list does not open with its first song every time, otherwise the first
     * playable row. Returns -1 when no row is playable. The rows are tried in a random order until
     * one is playable, which gives every playable row the same chance without checking them all.
     */
    fun startIndex(songs: List<SongsModel>, skip: Boolean, random: kotlin.random.Random = kotlin.random.Random.Default): Int {
        if (!com.music.spotui.play.LocalShuffle.enabled()) return firstPlayableIndex(songs, skip)
        return songs.indices.shuffled(random).firstOrNull { playable(songs[it], skip) } ?: -1
    }

    /**
     * Returns the index of the row that a tap plays under [skip]. A playable row plays itself. An
     * unavailable row plays itself while [skip] is off; while it is on, the first playable row after
     * it plays instead. Returns null for a blank row, or when no playable row follows.
     */
    @JvmStatic
    fun tapIndex(songs: List<SongsModel>, index: Int, skip: Boolean): Int? {
        if (index !in songs.indices || blank(songs[index])) return null
        if (!skip || !unavailableForTap(songs[index])) return index
        return nextPlayableIndex(songs, index)
    }

    internal fun nextPlayableIndex(songs: List<SongsModel>, index: Int): Int? {
        for (next in index + 1 until songs.size) {
            if (playable(songs[next], skip = true)) return next
        }
        return null
    }

    /**
     * Returns the playable track after the current one ([forward] true) or before it, under the
     * switch as last read by [refresh]. The end of the queue wraps to the first track going forward,
     * and the start wraps to the last track going back. Rows that cannot be played are skipped in the
     * direction of travel. Returns null for an empty queue or when no row in the queue is playable,
     * so callers stop instead of looping.
     */
    fun adjacent(
        queue: List<SongsModel>,
        currentSongId: Int,
        fallbackIndex: Int,
        forward: Boolean,
    ): Selection? = adjacent(queue, currentSongId, fallbackIndex, forward, switchOn, emptySet())

    /**
     * Returns the playable track after the current one or before it, as [adjacent], with the switch
     * given explicitly and the rows in [excluded] passed over. With [wrap] false, the search
     * stops at the end or the start of the queue: null is returned when no playable row comes
     * after (or before) the current one, so an automatic advance can end the list instead of
     * starting it again, and Previous can start the first song again.
     */
    fun adjacent(
        queue: List<SongsModel>,
        currentSongId: Int,
        fallbackIndex: Int,
        forward: Boolean,
        skip: Boolean,
        excluded: Set<Int>,
        wrap: Boolean = true,
    ): Selection? {
        if (queue.isEmpty()) return null
        val current = currentIndex(queue, currentSongId, fallbackIndex)
        val base = (if (current >= 0) current else fallbackIndex).coerceIn(0, queue.lastIndex)
        val size = queue.size
        for (step in 1..size) {
            if (!wrap && if (forward) base + step >= size else base - step < 0) return null
            val candidate = if (forward) (base + step) % size else ((base - step) % size + size) % size
            val song = queue[candidate]
            if (song.id !in excluded && playable(song, skip)) return Selection(candidate, song)
        }
        return null
    }

    /**
     * Returns the row that follows a request which failed to start: the next row that is not blank,
     * not unavailable and not in [failedRun], when [skip] is true. [failedRun] holds the queue ids
     * that failed during the current run of automatic skips, and it includes [failedSongId]. Returns
     * null when every row has been tried, so the caller stops once.
     */
    fun afterFailure(
        queue: List<SongsModel>,
        failedSongId: Int,
        fallbackIndex: Int,
        failedRun: Set<Int>,
        skip: Boolean = true,
    ): Selection? = if (skip) adjacent(queue, failedSongId, fallbackIndex, true, true, failedRun + failedSongId) else null

    /**
     * Returns the current track when the player reports that [completedKind] `track` with
     * [completedId] finished, or the episode equivalent. Returns null when the Spotify id does
     * not match the queued song.
     */
    fun spotifyCompletion(
        queue: List<SongsModel>,
        currentSongId: Int,
        completedKind: String,
        completedId: String,
        currentSongIndex: Int = -1,
    ): Selection? {
        if (completedId.isBlank()) return null
        val index = currentIndex(queue, currentSongId, currentSongIndex)
        if (index < 0) return null
        val song = queue[index]
        val matches = when (completedKind) {
            "track" -> song.spotifyTrackId == completedId
            "episode" -> song.url == "episode:$completedId"
            else -> false
        }
        return if (matches) Selection(index, song) else null
    }

    /**
     * Returns the next track in a supported Spotify context after a completed track, when the
     * context is not shuffled or repeated, the next queue entry has a valid Spotify track id and
     * that entry is playable under the switch. Otherwise returns null, and the caller moves on
     * through the queue.
     */
    fun spotifyContextSuccessor(
        queue: List<SongsModel>,
        currentSongId: Int,
        currentSongIndex: Int,
        completedKind: String,
        completedId: String,
        context: SpotifyPlaybackContext?,
        shuffle: Boolean,
        repeat: Boolean,
    ): Selection? {
        if (context == null || !context.isSupported() || shuffle || repeat) return null
        if (completedKind != "track") return null
        val completion = spotifyCompletion(queue, currentSongId, completedKind, completedId, currentSongIndex)
            ?: return null
        if (completion.index >= queue.lastIndex) return null
        val nextIndex = completion.index + 1
        val next = queue[nextIndex]
        return if (SPOTIFY_TRACK_ID.matches(next.spotifyTrackId) && playable(next)) {
            Selection(nextIndex, next)
        } else {
            null
        }
    }

    /**
     * Returns the queue entry for [candidateSpotifyId] when the Spotify player's previous track
     * matches the current queue entry and the candidate is a different, valid track elsewhere in
     * the queue. Returns null otherwise.
     */
    fun spotifyShuffledQueueCandidate(
        queue: List<SongsModel>,
        currentSongId: Int,
        currentSongIndex: Int,
        previousSpotifyId: String,
        candidateSpotifyId: String,
    ): Selection? {
        if (!SPOTIFY_TRACK_ID.matches(previousSpotifyId)) return null
        if (!SPOTIFY_TRACK_ID.matches(candidateSpotifyId)) return null
        if (previousSpotifyId == candidateSpotifyId) return null
        val current = currentIndex(queue, currentSongId, currentSongIndex)
        if (current < 0 || current >= queue.size) return null
        if (queue[current].spotifyTrackId != previousSpotifyId) return null
        val candidate = queue.indexOfFirst { it.spotifyTrackId == candidateSpotifyId }
        if (candidate < 0 || candidate >= queue.size || candidate == current) return null
        return Selection(candidate, queue[candidate])
    }

    /**
     * Returns the current queue entry when the native player reports completion of the same song.
     * [completedSongId] is checked only when it is not null, and [completedQuery] must be non-blank
     * and equal to the song's URL.
     */
    fun nativeCompletion(
        queue: List<SongsModel>,
        currentSongId: Int,
        completedSongId: Int?,
        completedQuery: String,
    ): Selection? {
        val index = queue.indexOfFirst { it.id == currentSongId }
        if (index < 0) return null
        val song = queue[index]
        val idMatches = completedSongId == null || song.id == completedSongId
        return if (idMatches && completedQuery.isNotBlank() && song.url == completedQuery) {
            Selection(index, song)
        } else {
            null
        }
    }
}
