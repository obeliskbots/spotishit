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

import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.JsonValue
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.math.abs

/**
 * The player state that Spotify sends to the Web Player page as a `track-playback` command
 * (`hm://track-playback/v1/command`, type `replace_state`): which track the page should be on,
 * whether paused, and an optional position. Spotify sends one after every change of the page's
 * playback, whether the page itself, Spotishit or another Spotify app asked for it.
 */
data class TrackPlaybackCommand(
    /** The track the page is asked to be on; null when Spotify cleared the page's playback. */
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
) {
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
        /** Another track was picked: Spotishit plays [uri] from [positionMs], paused or not. */
        data class Play(val uri: String, val positionMs: Long, val paused: Boolean) : Follow()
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
            return TrackPlaybackCommand(
                uri = trackUri(machine, index),
                paused = ref.optBoolean("paused", false),
                seekToMs = seek,
                move = move(machine, command.optObject("prev_state_ref"), index),
                trace = trace(machine, command.optObject("prev_state_ref"), index),
                stateId = machine.optArray("states")?.optObject(index)?.optStringOrNull("state_id"),
                prevStateId = command.optObject("prev_state_ref")?.optStringOrNull("state_id"),
                skipNextUri = transitionUri(machine, index, "skip_next"),
                skipPrevUri = transitionUri(machine, index, "skip_prev"),
            )
        }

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
         * disagrees with Spotishit is followed: the page's answers to Spotishit's own starts,
         * pauses and alignments agree with it and change nothing.
         *
         * [localUri] and [localPlaying] describe Spotishit's player, [localPositionMs] its position,
         * [nextUri] and [previousUri] its neighbours in the queue. [pageNearEnd]: the page was at
         * the end of its track, so a change of track is the page going on by itself.
         */
        fun follow(
            command: TrackPlaybackCommand,
            localUri: String?,
            localPlaying: Boolean,
            localPositionMs: Long,
            nextUri: String?,
            previousUri: String?,
            pageNearEnd: Boolean,
        ): Follow {
            val uri = command.uri ?: return Follow.None
            if (!uri.startsWith("spotify:track:")) return Follow.None
            if (uri == localUri) {
                return when {
                    command.paused && localPlaying -> Follow.Pause
                    !command.paused && !localPlaying -> Follow.Resume
                    command.seekToMs != null && abs(command.seekToMs - localPositionMs) > SEEK_TOLERANCE_MS ->
                        Follow.Seek(command.seekToMs)
                    else -> Follow.None
                }
            }
            // A skip on the page is a skip of Spotishit's own queue; the page's queue holds only
            // the one track it was started with, so its next track is not Spotishit's.
            when (command.move) {
                Move.NEXT -> return Follow.Next
                Move.PREVIOUS -> return Follow.Previous
                Move.ADVANCE -> return Follow.None
                null -> Unit
            }
            // A paused state for another track is never a reason to change Spotishit's song.
            if (command.paused) return Follow.None
            if (localUri != null && pageNearEnd) return Follow.None
            return when (uri) {
                nextUri -> Follow.Next
                previousUri -> Follow.Previous
                else -> Follow.Play(uri, command.seekToMs ?: 0L, command.paused)
            }
        }

        /** A requested position this close to Spotishit's is the same place. */
        const val SEEK_TOLERANCE_MS = 3_000L

        private fun trace(machine: JsonValue.Obj, prev: JsonValue.Obj?, index: Int): String {
            val states = machine.optArray("states")
            val current = states?.optObject(index)
            val transitions = current?.optObject("transitions")?.keys()?.joinToString(",").orEmpty()
            return "machine=${machine.optString("state_machine_id").take(8)} states=${states?.items?.size ?: 0} " +
                "index=$index id=${current?.optString("state_id").orEmpty().take(8)} " +
                "prev=${prev?.optString("state_machine_id").orEmpty().take(8)}/${prev?.optString("state_id").orEmpty().take(8)} " +
                "transitions=$transitions"
        }

        private fun decode(encoded: String): JsonValue.Obj? = runCatching {
            var data = Base64.getMimeDecoder().decode(encoded)
            if (data.size > 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) data = ConnectHttpClient.gunzip(data)
            JsonCodec.parseObjectOrNull(String(data, StandardCharsets.UTF_8))
        }.getOrNull()

        private fun trackUri(machine: JsonValue.Obj, stateIndex: Int): String? {
            val state = machine.optArray("states")?.optObject(stateIndex) ?: return null
            val track = machine.optArray("tracks")?.optObject(state.optInt("track", -1)) ?: return null
            return track.optObject("metadata")?.optStringOrNull("uri")?.takeIf { it.isNotEmpty() }
                ?: track.optStringOrNull("uri")?.takeIf { it.isNotEmpty() }
        }
    }
}
