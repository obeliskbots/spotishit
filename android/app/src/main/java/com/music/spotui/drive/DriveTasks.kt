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
package com.music.spotui.drive

import android.content.Context
import android.util.Log
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.KeptDownloadSync
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.downloads.KeptList
import com.music.spotui.downloads.KeptLists
import com.music.spotui.stream.PluginRoutes
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** The lists whose songs are kept in Google Drive; their new songs follow by themselves ([DriveTasks]). */
internal object DriveLists : KeptLists("spotishit_drive_lists", { DriveJobs.listsChanged(it) })

/**
 * The work with Google Drive that nobody waits for: [DriveJob] and the night
 * ([com.music.spotui.bedtime.BedtimeJob]) do it. Each part ends early when its coroutine is
 * cancelled, and returns whether it was finished.
 */
internal object DriveTasks {
    private const val TAG = "SpotishitDrive"

    /** A list that is kept in Drive is read again after this time. */
    private val LIST_PAUSE_MS = TimeUnit.HOURS.toMillis(6)

    /** The most playlists and songs of theirs that go to Drive in one part of a night. */
    private const val OFTEN_PLAYED = 5
    private const val SONGS_AT_ONCE = 100

    private val worker = Drive.worker.asCoroutineDispatcher()

    /** Whether a song of this night stayed out while one of its sources had asked for a pause. */
    @Volatile
    internal var sourcePaused = false
        private set

    suspend fun backup(context: Context): Boolean = blocking(context, "backup") { api, _ -> DriveBackup.save(context, api) }

    /** Sends the played songs that took long to start, then those that are new in the lists kept in Drive. */
    suspend fun songs(context: Context): Boolean =
        blocking(context, "songs") { api, stopped -> DriveSongs.send(context, api, stopped) } && wishes(context) && keptLists(context, LIST_PAUSE_MS)

    /**
     * Saves the backup and sends every song that belongs in Drive, also of the playlists that are played
     * often. A night in which a source asked for a pause is not finished, and goes on after a while.
     */
    suspend fun night(context: Context): Boolean {
        sourcePaused = false
        val saved = backup(context)
        return blocking(context, "songs") { api, stopped -> DriveSongs.send(context, api, stopped) } &&
            wishes(context) && keptLists(context, 0L) && oftenPlayed(context) && saved && !sourcePaused
    }

    /** Fetches a copy of each song in [DriveWishes], as good as it is played or was to be played, and sends it. */
    private suspend fun wishes(context: Context): Boolean {
        val tier = PluginRoutes.playbackTier(context)
        for ((song, waitedMs, missed) in DriveWishes.all(context)) {
            if (!DriveStore.now(context).keepsSongs) return true
            if (DriveWishes.rests(song)) {
                sourcePaused = true
                continue
            }
            val wish = DriveWish(missed ?: tier, chosen = false, waitedMs = waitedMs)
            when (sendOne(context, song, wish)) {
                Sent.NOT_REACHED -> return false
                Sent.FAILED -> DriveWishes.rest(context, song, DriveSongs.sourcePauseMs(context, song, wish))
                Sent.DONE, Sent.NOT_WANTED, Sent.NO_ROOM -> DriveWishes.remove(context, song)
            }
        }
        return true
    }

    private suspend fun blocking(context: Context, what: String, work: (DriveApi, () -> Boolean) -> Unit): Boolean = withContext(worker) {
        val job = currentCoroutineContext()
        Drive.attempt(context, what) { api -> work(api) { !job.isActive } }
    }

    /** Brings the lists that are kept in Drive up to date when that was not done for [pauseMs]. */
    private suspend fun keptLists(context: Context, pauseMs: Long): Boolean {
        // The download sheet sends the same songs right now. The app may be closed before it is done.
        if (DriveDownloads.board.batch.value?.active == true) return false
        val tier = PluginRoutes.downloadTier(context)
        for (list in DriveLists.all(context)) {
            if (list.checkedWithin(pauseMs, System.currentTimeMillis()) || DriveLists.paused(context, list.kind, list.id)) continue
            val songs = KeptDownloadSync.fetch(context, Api(context), list) ?: continue
            // The listener may take the list out, or stop its download, while its songs are sent.
            fun wanted() = DriveLists.isKept(context, list.kind, list.id) && !DriveLists.paused(context, list.kind, list.id)
            val sent = send(context, songs, DriveWish(tier, chosen = true), most = Int.MAX_VALUE, ::wanted) ?: return false
            val there = DriveDownloads.saved(context, songs)
            DriveLists.record(context, list.kind, list.id, songs.size, songs.count { it.id in there }, sent, null)
        }
        return true
    }

    /**
     * Sends songs of the playlists that the listener opens most, in the quality they are played in.
     * Those that the phone plays by itself need no copy.
     */
    private suspend fun oftenPlayed(context: Context): Boolean {
        ListeningSignals.initialize(context)
        val tier = PluginRoutes.playbackTier(context)
        var left = SONGS_AT_ONCE
        for (id in ListeningSignals.frequentPlaylists(count = OFTEN_PLAYED)) {
            val songs = KeptDownloadSync.fetch(context, Api(context), KeptList(KeptDownloads.PLAYLIST, id, "", "", 0L)) ?: continue
            // Those worth most go first: one that has no room leaves none for the others.
            val inTurn = songs.filterNot { DriveSongs.onPhone(context, it) }.sortedByDescending { DriveCopy.worth(it.spotifyTrackId, 0L) }
            left -= send(context, inTurn, DriveWish(tier, chosen = false), most = left) ?: return false
            if (left <= 0) return false
        }
        return true
    }

    /**
     * Sends the [songs] that Drive does not hold as [wish] says, at most [most] and only while they are
     * [wanted], and returns how many arrived, or null when Drive could not be reached. The first one
     * without room is the last. Songs that no source had lately and songs the listener took out of Drive
     * are left out. Those that are there already become chosen ones when they were asked for by hand.
     */
    internal suspend fun send(
        context: Context, songs: List<SongsModel>, wish: DriveWish, most: Int, wanted: () -> Boolean = { true },
    ): Int? {
        var sent = 0
        for (song in songs) {
            currentCoroutineContext().ensureActive()
            if (sent >= most || !wanted()) break
            when (sendOne(context, song, wish)) {
                Sent.DONE -> sent++
                Sent.NO_ROOM -> break
                Sent.NOT_REACHED -> return null
                // Those that failed are tried with the next look at the list.
                Sent.NOT_WANTED, Sent.FAILED -> Unit
            }
        }
        return sent
    }

    /** What became of a song that was to be sent. */
    private enum class Sent {
        DONE,

        /** Drive holds it already, the listener took it out, or no source has it. */
        NOT_WANTED,
        NO_ROOM,

        /** Drive could not be reached. */
        NOT_REACHED,

        /** Its sources failed or take no requests at the moment. */
        FAILED,
    }

    private suspend fun sendOne(context: Context, song: SongsModel, wish: DriveWish): Sent {
        val id = song.spotifyTrackId
        if (!DriveDownloads.hasPlace(song)) return Sent.NOT_WANTED
        if (if (wish.chosen) DriveDownloads.holdsChosen(context, song) else DriveDownloads.holds(context, song, wish.tier)) return Sent.NOT_WANTED
        if (DriveLeftOut.contains(context, id) || DriveNotFound.contains(context, id)) return Sent.NOT_WANTED
        return when (val why = DriveDownloads.putByItself(context, song, wish)) {
            null -> Sent.DONE
            DriveDownloads.FULL, DriveDownloads.LIMIT -> Sent.NO_ROOM
            DriveDownloads.NOT_REACHED -> Sent.NOT_REACHED
            else -> {
                Log.i(TAG, "'${song.title}' stays out: $why")
                if (DriveNotFound.contains(context, id)) return Sent.NOT_WANTED
                if (DriveSongs.sourcePauseMs(context, song, wish) > 0L) sourcePaused = true
                Sent.FAILED
            }
        }
    }
}

/** The songs that no source had for Drive. Each is looked for again after a while. */
internal object DriveNotFound {
    private val PAUSE_MS = TimeUnit.DAYS.toMillis(14)

    fun add(context: Context, trackId: String) = prefs(context).edit().putLong(trackId, System.currentTimeMillis()).apply()

    fun contains(context: Context, trackId: String): Boolean =
        System.currentTimeMillis() - prefs(context).getLong(trackId, 0L) < PAUSE_MS

    private fun prefs(context: Context) = context.getSharedPreferences("spotishit_drive_not_found", Context.MODE_PRIVATE)
}
