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

import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.playcount.TrackPlaybackCommand.Follow
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackPlaybackCommandTest {
    private val a = "spotify:track:3tbNLG96G6GNbNVhWJWjqR"
    private val b = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
    private val c = "spotify:track:1XUM96MfeyhUx68XzsGket"

    private fun replace(index: Int, paused: Boolean, seekTo: Long? = null): Any {
        val command = mutableListOf<Pair<String, Any?>>(
            "type" to "replace_state",
            "state_machine" to JsonCodec.obj(
                "tracks" to JsonCodec.arr(
                    JsonCodec.obj("metadata" to JsonCodec.obj("uri" to a)),
                    JsonCodec.obj("metadata" to JsonCodec.obj("uri" to b)),
                ),
                "states" to JsonCodec.arr(
                    JsonCodec.obj("state_id" to "s0", "track" to 0),
                    JsonCodec.obj("state_id" to "s1", "track" to 1),
                ),
            ),
            "state_ref" to JsonCodec.obj("state_index" to index, "paused" to paused),
        )
        if (seekTo != null) command += "seek_to" to seekTo
        return JsonCodec.obj(*command.toTypedArray())
    }

    private fun message(payload: Any) = JsonCodec.stringify(
        JsonCodec.obj("type" to "message", "uri" to "hm://track-playback/v1/command", "payloads" to JsonCodec.arr(payload)),
    )

    @Test
    fun parsesPlainAndCompressedStates() {
        val plain = TrackPlaybackCommand.parse(message(replace(1, true, 42_000L)))!!
        assertEquals(Triple(b, true, 42_000L), Triple(plain.uri, plain.paused, plain.seekToMs))
        assertEquals("s1", plain.stateId)

        val raw = JsonCodec.stringify(replace(0, false) as com.music.spotui.connect.protocol.JsonValue).toByteArray()
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(raw) } }.toByteArray()
        val parsed = TrackPlaybackCommand.parse(message(Base64.getEncoder().encodeToString(zipped)))!!
        assertEquals(Triple(a, false, null as Long?), Triple(parsed.uri, parsed.paused, parsed.seekToMs))
    }

    @Test
    fun ignoresOtherMessages() {
        assertNull(TrackPlaybackCommand.parse(JsonCodec.stringify(JsonCodec.obj("type" to "message", "uri" to "hm://connect-state/v1/cluster"))))
        assertNull(TrackPlaybackCommand.parse(message(JsonCodec.obj("type" to "ping"))))
        assertEquals(TrackPlaybackCommand(null, true, null), TrackPlaybackCommand.parse(message(JsonCodec.obj("type" to "replace_state"))))
    }

    private fun follow(command: TrackPlaybackCommand, playing: Boolean = true, position: Long = 30_000L, nearEnd: Boolean = false) =
        TrackPlaybackCommand.follow(command, localUri = a, localPlaying = playing, localPositionMs = position, nextUri = b, previousUri = c, pageNearEnd = nearEnd)

    @Test
    fun answersThatAgreeWithSpotishitChangeNothing() {
        assertEquals(Follow.None, follow(TrackPlaybackCommand(a, paused = false, seekToMs = 31_000L)))
        assertEquals(Follow.None, follow(TrackPlaybackCommand(a, paused = true, seekToMs = null), playing = false))
        assertEquals(Follow.None, follow(TrackPlaybackCommand(null, paused = true, seekToMs = null)))
    }

    @Test
    fun requestsFromOtherAppsAreFollowed() {
        assertEquals(Follow.Pause, follow(TrackPlaybackCommand(a, paused = true, seekToMs = null)))
        assertEquals(Follow.Resume, follow(TrackPlaybackCommand(a, paused = false, seekToMs = null), playing = false))
        assertEquals(Follow.Seek(90_000L), follow(TrackPlaybackCommand(a, paused = false, seekToMs = 90_000L)))
        assertEquals(Follow.Next, follow(TrackPlaybackCommand(b, paused = false, seekToMs = null)))
        assertEquals(Follow.Previous, follow(TrackPlaybackCommand(c, paused = false, seekToMs = null)))
        val other = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b"
        assertEquals(Follow.Play(other, 0L, false), follow(TrackPlaybackCommand(other, paused = false, seekToMs = null)))
    }

    private fun queueMessage(prevState: String, index: Int) = message(
        JsonCodec.obj(
            "type" to "replace_state",
            "state_machine" to JsonCodec.obj(
                "state_machine_id" to "m1",
                "tracks" to JsonCodec.arr(
                    JsonCodec.obj("metadata" to JsonCodec.obj("uri" to a)),
                    JsonCodec.obj("metadata" to JsonCodec.obj("uri" to "spotify:track:0VjIjW4GlUZAMYd2vXMi3b")),
                ),
                "states" to JsonCodec.arr(
                    JsonCodec.obj(
                        "state_id" to "s0", "track" to 0,
                        "transitions" to JsonCodec.obj(
                            "skip_next" to JsonCodec.obj("state_index" to 1),
                            "advance" to JsonCodec.obj("state_index" to 2),
                        ),
                    ),
                    JsonCodec.obj("state_id" to "s1", "track" to 1, "transitions" to JsonCodec.obj("skip_prev" to JsonCodec.obj("state_index" to 0))),
                    JsonCodec.obj("state_id" to "s2", "track" to 1),
                ),
            ),
            "state_ref" to JsonCodec.obj("state_index" to index, "paused" to false),
            "prev_state_ref" to JsonCodec.obj("state_machine_id" to "m1", "state_id" to prevState, "paused" to false),
        ),
    )

    @Test
    fun skipsOnThePageAreSkipsOfSpotishitsQueue() {
        val next = TrackPlaybackCommand.parse(queueMessage("s0", 1))!!
        assertEquals(TrackPlaybackCommand.Move.NEXT, next.move)
        assertEquals(Follow.Next, follow(next))

        val previous = TrackPlaybackCommand.parse(queueMessage("s1", 0))!!
        assertEquals(TrackPlaybackCommand.Move.PREVIOUS, previous.move)

        val advance = TrackPlaybackCommand.parse(queueMessage("s0", 2))!!
        assertEquals(TrackPlaybackCommand.Move.ADVANCE, advance.move)
        assertEquals(Follow.None, follow(advance))

        assertNull("a new queue is not a skip", TrackPlaybackCommand.parse(message(replace(1, false)))!!.move)
    }

    @Test
    fun aSkipInANewStateMachineIsRecognisedFromThePreviousState() {
        val last = TrackPlaybackCommand(a, false, null, stateId = "s0", skipNextUri = b, skipPrevUri = c)
        val skipped = TrackPlaybackCommand(b, false, null, stateId = "t5", prevStateId = "s0")
        assertEquals(TrackPlaybackCommand.Move.NEXT, TrackPlaybackCommand.withMove(skipped, last, pageNearEnd = false).move)
        assertEquals(TrackPlaybackCommand.Move.ADVANCE, TrackPlaybackCommand.withMove(skipped, last, pageNearEnd = true).move)
        val back = TrackPlaybackCommand(c, false, null, stateId = "t6", prevStateId = "s0")
        assertEquals(TrackPlaybackCommand.Move.PREVIOUS, TrackPlaybackCommand.withMove(back, last, pageNearEnd = false).move)
        val unrelated = TrackPlaybackCommand(b, false, null, stateId = "t7", prevStateId = "other")
        assertNull(TrackPlaybackCommand.withMove(unrelated, last, pageNearEnd = false).move)
    }

    @Test
    fun thePageGoingOnByItselfOrAPausedOtherTrackIsNotFollowed() {
        assertEquals(Follow.None, follow(TrackPlaybackCommand(b, paused = false, seekToMs = null), nearEnd = true))
        assertEquals(Follow.None, follow(TrackPlaybackCommand(b, paused = true, seekToMs = null)))
        assertEquals(Follow.None, follow(TrackPlaybackCommand("spotify:episode:x", paused = false, seekToMs = null)))
    }
}
