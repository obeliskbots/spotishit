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

package com.music.spotui.playcount

import com.music.spotui.connect.ConnectCommand
import com.music.spotui.connect.ConnectCommandType
import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectRepeatMode
import com.music.spotui.connect.ConnectSnapshot
import kotlin.random.Random

/**
 * Spotishit's player: a queue with shuffle, repeat, crossfade, speed and Autoplay. What is heard is
 * written to [ledger]. [changed] runs after each change, as `ConnectManager.notifyPlaybackChanged` does.
 */
internal class SimPlayer(
    private val time: SimTime,
    private val random: Random,
    private val catalogue: List<SimSong>,
    private val changed: () -> Unit,
    private val log: (String) -> Unit,
) {
    val ledger = SimLedger(time)
    var queue: List<SimSong> = emptyList()
        private set
    private var plain: List<SimSong> = emptyList()
    var index = 0
        private set
    var contextUri = ""
        private set
    var shuffle = false
        private set
    var repeat = ConnectRepeatMode.OFF
        private set
    var speed = 1f
        private set
    var crossfadeMs = 0L
    var autoplay = true

    /** How long a song may take to begin. */
    var slowLoads = 0.05

    /** False while the app is not running: nothing can play. */
    var running = true
    private var wanted = false
    private var loadingUntil = 0L
    private var positionMs = 0L
    private var positionAt = 0L
    private var sounding = false
    private var watch = 0

    val song: SimSong? get() = queue.getOrNull(index)
    val next: SimSong? get() = queue.getOrNull(index + 1)
    val loading: Boolean get() = wanted && time.now < loadingUntil
    val playing: Boolean get() = wanted && song != null && !loading

    fun position(): Long = (positionMs + if (sounding) ((time.now - positionAt) * speed).toLong() else 0L).coerceAtMost(song?.localMs ?: 0L)

    fun snapshot(): ConnectSnapshot {
        val song = song ?: return ConnectSnapshot(timestampElapsedMs = time.now)
        return ConnectSnapshot(
            state = if (playing) ConnectPlaybackState.PLAYING else ConnectPlaybackState.PAUSED,
            spotifyTrackId = song.id.takeIf { song.kind != SimSong.Kind.FILE },
            trackUri = if (song.kind == SimSong.Kind.FILE) "file://${song.id}" else song.uri,
            positionMs = position(),
            durationMs = song.pageMs,
            shuffleEnabled = shuffle,
            repeatMode = repeat,
            providerLabel = "Test",
            reportableToExternalSync = song.kind != SimSong.Kind.FILE,
            queueUris = queue.map { if (it.kind == SimSong.Kind.FILE) "file://${it.id}" else it.uri },
            queueIndex = index,
            contextUri = contextUri.ifEmpty { song.uri },
            timestampElapsedMs = time.now,
            endMs = if (loading) 0L else song.localMs,
        )
    }

    private fun settle() {
        positionMs = position()
        positionAt = time.now
    }

    private fun refresh() {
        settle()
        sounding = playing
        ledger.sound(if (sounding) speed else 0f)
        val mine = ++watch
        if (!wanted || song == null) return
        val wait = when {
            loading -> loadingUntil - time.now
            else -> ((song!!.localMs - fade() - positionMs).coerceAtLeast(0L) / speed).toLong()
        }
        time.after(wait + 1) {
            if (mine != watch) return@after
            if (sounding && position() >= song!!.localMs - fade() - 2) over() else {
                refresh()
                changed()
            }
        }
    }

    /** The next song begins this long before the current one ends. */
    private fun fade(): Long = if (repeat != ConnectRepeatMode.TRACK && next != null) crossfadeMs else 0L

    private fun over() {
        ledger.begin(null)
        when {
            repeat == ConnectRepeatMode.TRACK -> select(index, 0L, wait = 30L)
            index + 1 < queue.size -> select(index + 1, 0L, wait = if (random.nextBoolean()) 0L else random.between(50, 700))
            repeat == ConnectRepeatMode.CONTEXT -> select(0, 0L, wait = 200L)
            autoplay -> {
                queue = queue + List(5) { catalogue.random(random) }
                select(index + 1, 0L, wait = random.between(100, 900))
            }
            else -> {
                wanted = false
                refresh()
                changed()
            }
        }
    }

    /** Song [row] of the queue starts at [position]. */
    fun select(row: Int, position: Long = 0L, wait: Long = loadTime(), play: Boolean = true) {
        settle()
        sounding = false
        // Picking the song that plays is a jump back in it. It is heard again when it follows itself.
        val another = row == index + 1 || isEnding(positionMs)
        index = row
        if (another || ledger.current?.uri != song?.uri) ledger.begin(song?.uri)
        positionMs = position
        positionAt = time.now
        wanted = play && running
        loadingUntil = time.now + wait
        log("LOCAL ${song} ${song?.kind} at $position${if (play) "" else " paused"} (row $index of ${queue.size}, next $next)")
        refresh()
        changed()
    }

    private fun loadTime(): Long = if (random.chance(slowLoads)) random.between(2_000, 15_000) else random.between(80, 900)

    fun play() {
        if (wanted || song == null || !running) return
        log("LOCAL play")
        if (ledger.current == null) return select(index)
        wanted = true
        refresh()
        changed()
    }

    fun pause() {
        if (!wanted) return
        log("LOCAL pause at ${position()}")
        settle()
        wanted = false
        refresh()
        changed()
    }

    fun seek(to: Long) {
        val song = song ?: return
        val from = position()
        log("LOCAL seek $from -> $to")
        sounding = false
        if (isEnding(from) && to < 3_000L) {
            ledger.begin(null)
            ledger.begin(song.uri)
        } else {
            ledger.reopen()
        }
        positionMs = to.coerceIn(0L, song.localMs - 500)
        positionAt = time.now
        if (random.chance(0.5)) loadingUntil = time.now + random.between(50, 900)
        refresh()
        changed()
    }

    /** A song that is taken back to its beginning at its end is heard a second time. */
    private fun isEnding(position: Long): Boolean = song?.let { position >= minOf(it.localMs, it.pageMs) - 5_000L } == true

    fun setSpeed(value: Float) {
        log("LOCAL speed $value")
        settle()
        speed = value
        refresh()
        changed()
    }

    fun setRepeat(mode: Int) {
        log("LOCAL repeat $mode")
        repeat = mode
        refresh()
        changed()
    }

    fun setShuffle(on: Boolean) {
        if (shuffle == on) return
        log("LOCAL shuffle $on")
        shuffle = on
        val song = song ?: return
        if (on) {
            queue = queue.take(index + 1) + queue.drop(index + 1).shuffled(random)
        } else {
            val row = plain.indexOf(song)
            if (row >= 0) {
                queue = plain
                index = row
            }
        }
        refresh()
        changed()
    }

    fun skip(forward: Boolean) {
        if (!forward && position() > 3_000L) return seek(0L)
        move(forward)
    }

    private fun move(forward: Boolean) {
        if (queue.isEmpty()) return
        val row = index + if (forward) 1 else -1
        when {
            row < 0 -> seek(0L)
            row < queue.size -> select(row)
            autoplay -> {
                queue = queue + List(5) { catalogue.random(random) }
                select(row)
            }
            else -> select(0)
        }
    }

    fun startList(songs: List<SimSong>, row: Int, from: String, position: Long = 0L, play: Boolean = true) {
        plain = songs
        contextUri = from
        queue = songs
        index = if (shuffle) 0 else row
        if (shuffle) {
            queue = listOf(songs[row]) + songs.filterIndexed { i, _ -> i != row }.shuffled(random)
        }
        select(if (shuffle) 0 else row, position, play = play)
    }

    fun playNext(song: SimSong) {
        log("LOCAL queue add $song")
        queue = queue.take(index + 1) + song + queue.drop(index + 1)
        plain = plain + song
        refresh()
        changed()
    }

    fun moveRow() {
        if (queue.size - index < 3) return
        val from = random.nextInt(index + 1, queue.size)
        val song = queue[from]
        val rest = queue.filterIndexed { i, _ -> i != from }
        val to = random.nextInt(index + 1, rest.size + 1)
        log("LOCAL queue move $song from $from to $to")
        queue = rest.take(to) + song + rest.drop(to)
        refresh()
        changed()
    }

    /** Runs [command] as `ConnectPlayerBridge` does. */
    fun follow(command: ConnectCommand) {
        when (command.commandType) {
            ConnectCommandType.PAUSE -> pause()
            ConnectCommandType.RESUME -> play()
            ConnectCommandType.SEEK -> seek(command.positionMs)
            ConnectCommandType.SKIP_NEXT -> {
                val id = command.spotifyTrackId
                val row = (index + 1 until queue.size).firstOrNull { queue[it].id == id } ?: queue.indexOfFirst { it.id == id }
                when {
                    row < 0 -> move(true)
                    shuffle && row > index + 1 -> {
                        val song = queue[row]
                        val rest = queue.filterIndexed { i, _ -> i != row }
                        queue = rest.take(index + 1) + song + rest.drop(index + 1)
                        select(index + 1)
                    }
                    else -> select(row)
                }
            }
            ConnectCommandType.SKIP_PREV -> if (command.boolValue && index > 0) select(index - 1) else skip(false)
            ConnectCommandType.SET_OPTIONS -> {
                command.shuffle?.let(::setShuffle)
                command.repeatMode?.let(::setRepeat)
            }
            ConnectCommandType.PLAY -> {
                val id = command.spotifyTrackId
                val row = queue.indexOfFirst { it.id == id }
                when {
                    song?.id == id -> {
                        if (kotlin.math.abs(position() - command.positionMs) > 2_000L) seek(command.positionMs)
                        play()
                    }
                    row >= 0 -> {
                        command.shuffle?.let(::setShuffle)
                        select(queue.indexOfFirst { it.id == id }, command.positionMs)
                    }
                    else -> {
                        val songs = (listOf(command.trackUri) + command.queueTrackUris).distinct().mapNotNull { uri -> catalogue.firstOrNull { it.uri == uri } }
                        time.after(random.between(200, 1_500)) {
                            if (songs.isNotEmpty()) startList(songs, 0, command.contextUri.orEmpty(), command.positionMs)
                        }
                    }
                }
            }
        }
    }

    /** The process ended: the player comes back paused, on the same song. */
    fun stopped() {
        running = false
        settle()
        wanted = false
        sounding = false
        ledger.sound(0f)
        watch++
    }
}
