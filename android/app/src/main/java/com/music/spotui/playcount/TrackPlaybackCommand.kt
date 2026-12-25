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

import com.music.spotui.connect.RemoteListAddress
import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.JsonValue
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.math.abs

/**
 * The player state that Spotify sends to the Web Player page as a `track-playback` command
 * (`hm://track-playback/v1/command`, type `replace_state`): which track the page should be on,
 * whether paused, and an optional position. Spotify sends one for each request of another Spotify
 * app, and one in answer to a start Spotishit asked for (see [OwnStarts]). Changes the page makes
 * itself, also when Spotishit asks its player to pause or seek, are not sent.
 */
data class TrackPlaybackCommand(
    /**
     * The track the page is asked to be on; null when Spotify cleared the page's playback. A track
     * that Spotify plays under another id than the one asked for is named by the id asked for, as
     * the page's own player and Spotishit's queue name it.
     */
    val uri: String?,
    val paused: Boolean,
    val seekToMs: Long?,
    /** How the page got to this state from its previous one in the same queue; null for a new queue. */
    val move: Move? = null,
    /** A short description of the raw state for the log. */
    val trace: String = "",
    /** This state's id, and the id of the state Spotify replaced with it. */
    val stateId: String? = null,
    val prevStateId: String? = null,
    /** The tracks this state names as its `skip_next` and `skip_prev` targets. */
    val skipNextUri: String? = null,
    val skipPrevUri: String? = null,
    /** The list the track was started from, and the tracks that follow in it as far as the state names them. */
    val contextUri: String? = null,
    val following: List<String> = emptyList(),
    /** Whether Spotify added the track by itself after the list ("autoplay"). */
    val suggested: Boolean = false,
    val shuffled: Boolean = false,
) {
    /** The page stays on the song it had: a pause, resume or seek, or a change of shuffle or repeat. */
    val transportOnly: Boolean get() = stateId != null && stateId == prevStateId

    /**
     * A song was started from its beginning. When it is the song already heard, it was picked again
     * on another device; the state itself looks the same when only the queue behind it changed, so
     * the page's position decides (see [PlayCountMirror]).
     */
    val startsSong: Boolean get() = !paused && seekToMs == null && move == null &&
        stateId != null && prevStateId != null && stateId != prevStateId

    /** Whether the page has a song before this one, which a skip back near the start leads to. */
    val hasPrevious: Boolean get() = skipPrevUri != null && skipPrevUri != uri

    /** A step within the page's queue. */
    enum class Move { NEXT, PREVIOUS, ADVANCE }

    /** What Spotishit's player does to follow a command. */
    sealed class Follow {
        data object None : Follow()
        data object Pause : Follow()
        data object Resume : Follow()
        data class Seek(val positionMs: Long) : Follow()
        data object Next : Follow()
        data object Previous : Follow()
        /**
         * Another track was picked: Spotishit plays [uri] from [positionMs], paused or not, and goes
         * on with the list [contextUri] it was picked from, or with [following].
         */
        data class Play(
            val uri: String,
            val positionMs: Long,
            val paused: Boolean,
            val contextUri: String? = null,
            val following: List<String> = emptyList(),
            val shuffled: Boolean = false,
        ) : Follow() {
            /** For the log: an address of a list can hold the name of its owner, so only its kind is given. */
            override fun toString(): String =
                "Play(uri=$uri, positionMs=$positionMs, paused=$paused, list=${RemoteListAddress.kind(contextUri)}, " +
                    "following=${following.size}, shuffled=$shuffled)"
        }
    }

    companion object {
        private const val URI_PREFIX = "hm://track-playback/v1/command"

        /** Parses a dealer message; null for any other message or type. */
        fun parse(dealerText: String): TrackPlaybackCommand? {
            val root = JsonCodec.parseObjectOrNull(dealerText) ?: return null
            if (!root.optString("uri").startsWith(URI_PREFIX)) return null
            val payloads = root.optArray("payloads") ?: return null
            val command = when (val first = payloads.getOrNull(0)) {
                is JsonValue.Obj -> first
                is JsonValue.Str -> decode(first.value) ?: return null
                else -> return null
            }
            if (command.optString("type") != "replace_state") return null
            val machine = command.optObject("state_machine")
            val ref = command.optObject("state_ref")
            if (machine == null || ref == null) return TrackPlaybackCommand(null, paused = true, seekToMs = null)
            val seek = if (command.has("seek_to") && !command.isNull("seek_to")) command.optLong("seek_to", -1L).takeIf { it >= 0L } else null
            val index = ref.optInt("state_index", -1)
            val state = machine.optArray("states")?.optObject(index)
            val contextUri = contextUri(machine, index)
            return TrackPlaybackCommand(
                uri = trackUri(machine, index),
                paused = ref.optBoolean("paused", false),
                seekToMs = seek,
                move = move(machine, command.optObject("prev_state_ref"), index),
                trace = trace(machine, command.optObject("prev_state_ref"), index),
                stateId = state?.optStringOrNull("state_id"),
                prevStateId = command.optObject("prev_state_ref")?.optStringOrNull("state_id"),
                skipNextUri = transitionUri(machine, index, "skip_next"),
                skipPrevUri = transitionUri(machine, index, "skip_prev"),
                contextUri = contextUri,
                following = following(machine, index, contextUri),
                suggested = state?.optString("track_provider") == PROVIDER_AUTOPLAY,
                shuffled = options(machine, state)?.optBoolean("shuffling_context", false) == true,
            )
        }

        /** Shuffle and repeat of [state]: on the state itself, or on the queue as a whole. */
        private fun options(machine: JsonValue.Obj, state: JsonValue.Obj?): JsonValue.Obj? =
            state?.optObject("options") ?: machine.optObject("options") ?: machine.optObject("attributes")?.optObject("options")

        /**
         * [current] with its [Move] filled in from [last], the state Spotify sent before it: Spotify
         * sends a new state machine after a skip, so the step is recognised by the previous state
         * being [last] and the new track being one of [last]'s skip targets. A step to the next
         * track while the page was at the end of its track is the track ending, not a skip.
         */
        fun withMove(current: TrackPlaybackCommand, last: TrackPlaybackCommand?, pageNearEnd: Boolean): TrackPlaybackCommand {
            if (current.move != null || last == null || current.uri == null) return current
            if (current.prevStateId == null || current.prevStateId != last.stateId || current.uri == last.uri) return current
            val move = when (current.uri) {
                last.skipNextUri -> if (pageNearEnd) Move.ADVANCE else Move.NEXT
                last.skipPrevUri -> Move.PREVIOUS
                else -> null
            }
            return if (move == null) current else current.copy(move = move)
        }

        private fun transitionUri(machine: JsonValue.Obj, index: Int, key: String): String? {
            val target = machine.optArray("states")?.optObject(index)?.optObject("transitions")?.optObject(key) ?: return null
            val targetIndex = target.optInt("state_index", -1)
            return if (targetIndex < 0) null else trackUri(machine, targetIndex)
        }

        /**
         * A skip or the end of a track keeps the page's queue (its state machine) and moves to the
         * state that the previous state names as its `skip_next`, `skip_prev` or `advance` target.
         */
        private fun move(machine: JsonValue.Obj, prev: JsonValue.Obj?, index: Int): Move? {
            if (prev == null || index < 0) return null
            val id = machine.optString("state_machine_id")
            if (id.isEmpty() || prev.optString("state_machine_id") != id) return null
            val states = machine.optArray("states") ?: return null
            val prevId = prev.optString("state_id")
            val previous = states.items.indexOfFirst { (it as? JsonValue.Obj)?.optString("state_id") == prevId }
            if (previous < 0 || previous == index) return null
            val transitions = states.optObject(previous)?.optObject("transitions")
            fun target(key: String) = transitions?.optObject(key)?.optInt("state_index", -1) ?: -1
            return when (index) {
                target("skip_next") -> Move.NEXT
                target("skip_prev") -> Move.PREVIOUS
                target("advance") -> Move.ADVANCE
                else -> if (index > previous) Move.NEXT else Move.PREVIOUS
            }
        }

        /**
         * How Spotishit's player follows [command], given what it plays now. Only a command that
         * disagrees with Spotishit is followed.
         *
         * [localUri] and [localPlaying] describe Spotishit's player (a song that is still loading
         * counts as playing), [localPositionMs] its position, [nextUri] and [previousUri] its
         * neighbours in the queue. [pageNearEnd]: the page was at the end of its track, so a change
         * of track is the page going on by itself. [ownList]: the list the page was started with
         * from Spotishit's [queue], or null when it was started with one song.
         */
        fun follow(
            command: TrackPlaybackCommand,
            localUri: String?,
            localPlaying: Boolean,
            localPositionMs: Long,
            nextUri: String?,
            previousUri: String?,
            pageNearEnd: Boolean,
            ownList: String? = null,
            queue: List<String> = emptyList(),
        ): Follow {
            val uri = command.uri ?: return Follow.None
            if (!uri.startsWith("spotify:track:")) return Follow.None
            // A pause, resume or skip back is meant for what is heard. The page can be on another
            // song for a moment, while the start of Spotishit's song is on its way to it.
            if (uri == localUri || command.transportOnly) {
                val seekTo = command.seekToMs
                return when {
                    command.paused && localPlaying -> Follow.Pause
                    !command.paused && !localPlaying -> Follow.Resume
                    seekTo == null -> Follow.None
                    // Near the start of a song, a skip back leads to the song before it. A page that
                    // has no song before this one is asked to start the song again instead.
                    seekTo == 0L && !command.hasPrevious && previousUri != null && localPositionMs <= RESTART_MS ->
                        Follow.Previous
                    uri != localUri -> if (seekTo == 0L) Follow.Seek(0L) else Follow.None
                    abs(seekTo - localPositionMs) > SEEK_TOLERANCE_MS -> Follow.Seek(seekTo)
                    else -> Follow.None
                }
            }
            // A skip on the page is a skip of Spotishit's own queue. The page's next song can be
            // another one: with shuffle on, both have an order of their own.
            when (command.move) {
                Move.NEXT -> return Follow.Next
                Move.PREVIOUS -> return Follow.Previous
                Move.ADVANCE -> return Follow.None
                null -> Unit
            }
            // A paused state for another track is never a reason to change Spotishit's song.
            if (command.paused) return Follow.None
            if (localUri != null && pageNearEnd) return Follow.None
            // A song of the list the page was started with is a row of Spotishit's own queue.
            if (localUri != null && ownList != null && command.contextUri == ownList && !command.suggested) {
                return when (uri) {
                    nextUri -> Follow.Next
                    previousUri -> Follow.Previous
                    in queue -> Follow.Play(uri, command.seekToMs ?: 0L, command.paused)
                    else -> pick(command, uri)
                }
            }
            // The page was started with one song. A step past it leads to a song Spotify chose,
            // which nobody picked. The step is not always recognised above, because the page's
            // queue also changes with answers that are not seen here.
            if (localUri != null && (command.suggested || command.contextUri == localUri)) return Follow.Next
            return when (uri) {
                nextUri -> Follow.Next
                previousUri -> Follow.Previous
                else -> pick(command, uri)
            }
        }

        /** The song [uri] was picked on another device, with the list it is in. */
        private fun pick(command: TrackPlaybackCommand, uri: String) = Follow.Play(
            uri = uri,
            positionMs = command.seekToMs ?: 0L,
            paused = command.paused,
            contextUri = command.contextUri,
            following = command.following,
            shuffled = command.shuffled,
        )

        /** A requested position this close to Spotishit's is the same place. */
        const val SEEK_TOLERANCE_MS = 3_000L

        /** A skip back within this time of a song's start leads to the song before it. */
        const val RESTART_MS = 3_000L

        private fun trace(machine: JsonValue.Obj, prev: JsonValue.Obj?, index: Int): String {
            val states = machine.optArray("states")
            val current = states?.optObject(index)
            val transitions = current?.optObject("transitions")?.keys()?.joinToString(",").orEmpty()
            return "machine=${machine.optString("state_machine_id").take(8)} states=${states?.items?.size ?: 0} " +
                "index=$index id=${current?.optString("state_id").orEmpty().take(8)} " +
                "prev=${prev?.optString("state_machine_id").orEmpty().take(8)}/${prev?.optString("state_id").orEmpty().take(8)} " +
                "transitions=$transitions back=${transitionUri(machine, index, "skip_prev")?.takeLast(6)} " +
                "next=${transitionUri(machine, index, "skip_next")?.takeLast(6)} " +
                "options=${options(machine, current)?.let(JsonCodec::stringify)?.take(160)}"
        }

        private fun decode(encoded: String): JsonValue.Obj? = runCatching {
            var data = Base64.getMimeDecoder().decode(encoded)
            if (data.size > 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) data = ConnectHttpClient.gunzip(data)
            JsonCodec.parseObjectOrNull(String(data, StandardCharsets.UTF_8))
        }.getOrNull()

        private const val PROVIDER_AUTOPLAY = "autoplay"

        private fun track(machine: JsonValue.Obj, stateIndex: Int): JsonValue.Obj? {
            val state = machine.optArray("states")?.optObject(stateIndex) ?: return null
            return machine.optArray("tracks")?.optObject(state.optInt("track", -1))
        }

        private fun contextUri(machine: JsonValue.Obj, stateIndex: Int): String? =
            track(machine, stateIndex)?.optObject("metadata")?.optStringOrNull("context_uri")?.takeIf { it.isNotEmpty() }

        /** The track of state [stateIndex] and those after it in the same list, in the order they play. */
        private fun following(machine: JsonValue.Obj, stateIndex: Int, contextUri: String?): List<String> {
            val states = machine.optArray("states") ?: return emptyList()
            val uris = LinkedHashSet<String>()
            val seen = HashSet<Int>()
            var index = stateIndex
            while (index >= 0 && seen.add(index)) {
                val state = states.optObject(index) ?: break
                if (state.optString("track_provider") == PROVIDER_AUTOPLAY || contextUri(machine, index) != contextUri) break
                trackUri(machine, index)?.takeIf { it.startsWith("spotify:track:") }?.let(uris::add)
                val transitions = state.optObject("transitions")
                index = (transitions?.optObject("advance") ?: transitions?.optObject("skip_next"))?.optInt("state_index", -1) ?: -1
            }
            return uris.toList()
        }

        private fun trackUri(machine: JsonValue.Obj, stateIndex: Int): String? {
            val track = track(machine, stateIndex) ?: return null
            val metadata = track.optObject("metadata")
            return metadata?.optStringOrNull("linked_from_uri")?.takeIf { it.isNotEmpty() }
                ?: metadata?.optStringOrNull("uri")?.takeIf { it.isNotEmpty() }
                ?: track.optStringOrNull("uri")?.takeIf { it.isNotEmpty() }
        }
    }
}
