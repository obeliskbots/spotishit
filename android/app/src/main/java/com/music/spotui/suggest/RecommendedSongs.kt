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

package com.music.spotui.suggest

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifySuggestions
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.dj.DjReelTaste
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.preview.ReelTaste
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What the "Recommended Songs" part of a playlist page shows. */
enum class SuggestionPhase { LOADING, READY, EMPTY, FAILED }

/**
 * The songs recommended under one playlist. A longer list is read and ranked at once and shown
 * [SongRanking.SHOWN] at a time, so "Refresh" answers at once with songs that were not shown
 * before; the next list is read when the current one runs out. [source] reads such a list for the
 * playlist, without the songs offered before; its last argument counts the lists read so far.
 */
@Stable
class RecommendedSongs internal constructor(
    private val source: suspend (Subject, Set<String>, Int) -> Result<List<AddCandidate>>,
) {
    /** The songs shown now, best first. */
    var rows by mutableStateOf<List<AddCandidate>>(emptyList())
        private set

    var phase by mutableStateOf(SuggestionPhase.LOADING)
        private set

    /** True while "Refresh" waits for new songs. */
    var refreshing by mutableStateOf(false)
        private set

    /** The ids of songs just added, which keep their rows for a moment to show it. */
    val added: List<String> get() = marked

    private val marked = mutableStateListOf<String>()

    private val waiting = ArrayDeque<AddCandidate>()

    /** Every song offered so far, so that none is offered twice. */
    private val offered = LinkedHashSet<String>()
    private var round = 0
    private var reading = false

    /** What the recommendations are made for: the playlist's name and its songs as shown. */
    class Subject(val name: String, val songs: List<SongsModel>) {
        internal val ids: List<String> by lazy { songs.map { it.spotifyTrackId }.filter { it.isNotBlank() } }
    }

    /** The songs that play when one of the rows is tapped: the rows and those that would come next. */
    fun upNext(): List<AddCandidate> = rows + waiting

    /** Fills the rows that are empty, or whose songs got into the playlist in another way. */
    suspend fun fill(subject: Subject) = reading {
        val present = subject.ids.toHashSet()
        fun missing() = rows.filter { it.id !in present || it.id in marked }
        if (rows.any { it.id in present && it.id !in marked }) rows = missing()
        if (missing().size >= SongRanking.SHOWN) return@reading
        if (rows.isEmpty()) phase = SuggestionPhase.LOADING
        show(::missing, subject)
    }

    /** Replaces the songs shown with others that were not shown before. */
    suspend fun refresh(subject: Subject) = reading {
        refreshing = true
        try {
            show({ emptyList() }, subject)
        } finally {
            refreshing = false
        }
    }

    /** Marks [song] as [added] for a moment, then puts the next one in its place. */
    suspend fun taken(song: AddCandidate) {
        marked += song.id
        try {
            delay(MARKED_MS)
            if (song.id !in marked) return
            val next = nextSong(rows.mapTo(HashSet()) { it.id })
            rows = rows.mapNotNull { if (it.id == song.id) next else it }
        } finally {
            marked -= song.id
        }
    }

    /** Offers [song] again, as when the playlist service refused it. */
    fun restore(song: AddCandidate) {
        marked -= song.id
        if (rows.none { it.id == song.id }) rows = (listOf(song) + rows).take(SongRanking.SHOWN)
    }

    /** Runs [block] unless songs are being read already. */
    private suspend fun reading(block: suspend () -> Unit) {
        if (reading) return
        reading = true
        try {
            block()
        } finally {
            reading = false
        }
    }

    /** Shows the rows of [keep] followed by as many new songs as there is room for. */
    private suspend fun show(keep: () -> List<AddCandidate>, subject: Subject) {
        if (waiting.size < SongRanking.SHOWN - keep().size) {
            read(subject).onSuccess { waiting += it }.onFailure {
                if (rows.isNotEmpty() || waiting.isEmpty()) {
                    phase = if (rows.isEmpty()) SuggestionPhase.FAILED else SuggestionPhase.READY
                    return
                }
            }
        }
        val kept = keep()
        val present = (subject.ids + kept.map { it.id }).toHashSet()
        val next = generateSequence { nextSong(present) }.take(SongRanking.SHOWN - kept.size).toList()
        if (next.isNotEmpty() || kept.isNotEmpty()) rows = kept + next
        phase = if (rows.isEmpty()) SuggestionPhase.EMPTY else SuggestionPhase.READY
    }

    private fun nextSong(exclude: Set<String>): AddCandidate? {
        while (waiting.isNotEmpty()) {
            val song = waiting.removeFirst()
            if (song.id in exclude) continue
            offered += song.id
            return song
        }
        return null
    }

    /** The next songs that were not offered yet; when there are none left, the first ones come again. */
    private suspend fun read(subject: Subject): Result<List<AddCandidate>> {
        suspend fun next() = source(subject, offered + waiting.map { it.id }, round++)
        val answer = next()
        if (answer.getOrNull()?.isEmpty() != true || offered.isEmpty()) return answer
        offered.clear()
        rows.mapTo(offered) { it.id }
        return next()
    }

    companion object {
        private const val TAG = "SpotishitSuggest"

        /** How long an added song shows its check before the next one takes its place. */
        private const val MARKED_MS = 700L

        /** How many playlists keep their recommendations while other pages are open. */
        private const val KEPT = 6

        /** How long the ranking waits for the listening model; without it the catalogue's order counts. */
        private const val TASTE_MS = 3_000L

        /** Songs asked for at once. */
        private const val ASKED = 40

        private val kept = object : LinkedHashMap<String, RecommendedSongs>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, RecommendedSongs>) = size > KEPT
        }

        init {
            HomeCache.addRetireListener(Runnable { synchronized(kept) { kept.clear() } })
        }

        /** The recommendations of [playlistId], the same ones when its page is opened again. */
        fun of(context: Context, playlistId: String): RecommendedSongs {
            val app = context.applicationContext
            return synchronized(kept) {
                kept.getOrPut(playlistId) {
                    RecommendedSongs { subject, offered, round -> songs(app, playlistId, subject, offered, round) }
                }
            }
        }

        /**
         * Songs for [subject] that are neither in it nor in [offered]: the catalogue's own proposals
         * for the playlist and for a few of its songs (others in each [round]), ranked with the DJ's
         * listening model.
         */
        private suspend fun songs(
            app: Context,
            playlistId: String,
            subject: Subject,
            offered: Set<String>,
            round: Int,
        ): Result<List<AddCandidate>> = withContext(Dispatchers.IO) {
            runCatching {
                check(SpotifyTokenProvider.ensureToken(app)) { "not signed in" }
                coroutineScope {
                    val taste = async { runCatching { DjReelTaste.load(app, TASTE_MS) }.getOrNull() ?: ReelTaste.None }
                    val whole = async { SpotifySuggestions.songsFor(playlistId, subject.name, subject.ids, offered, ASKED) }
                    val alike = PlaylistEditLogic.seeds(subject.ids, round = round).map { async { Spotify.recommendedTracks(it) } }.awaitAll()
                    val answers = listOf(whole.await()) + alike
                    if (answers.all { it.isFailure }) throw checkNotNull(answers.first().exceptionOrNull())
                    val lists = answers.mapIndexed { index, answer ->
                        SongRanking.Source(answer.getOrNull().orEmpty().mapNotNull(PlaylistEdit::candidate), if (index == 0) 1.0 else 0.45)
                    }
                    SongRanking.order(
                        lists,
                        exclude = offered + subject.ids,
                        present = subject.songs.map { it.title to it.singer },
                        artists = subject.songs.map { it.singer },
                        taste = taste.await(),
                    )
                }
            }.onFailure {
                if (it is kotlin.coroutines.cancellation.CancellationException) throw it
                Log.w(TAG, "songs for $playlistId failed: ${it.message}")
            }
        }
    }
}
