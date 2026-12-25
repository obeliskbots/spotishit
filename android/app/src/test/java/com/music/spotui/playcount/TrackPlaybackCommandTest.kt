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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /**
     * Spotify keeps some recordings under two ids and plays the one it offers in the listener's
     * country. On 2026-12-23 its answers to such songs were taken for skips on another device.
     */
    @Test
    fun aSongPlayedUnderAnotherIdIsTheSongAskedFor() {
        val linked = message(
            JsonCodec.obj(
                "type" to "replace_state",
                "state_machine" to JsonCodec.obj(
                    "tracks" to JsonCodec.arr(
                        JsonCodec.obj("metadata" to JsonCodec.obj("uri" to "spotify:track:7kw4A6aQsAaEh1aemSAcWw", "linked_from_uri" to a, "context_uri" to a)),
                    ),
                    "states" to JsonCodec.arr(JsonCodec.obj("state_id" to "s0", "track" to 0, "track_provider" to "context")),
                ),
                "state_ref" to JsonCodec.obj("state_index" to 0, "paused" to false),
            ),
        )
        val state = TrackPlaybackCommand.parse(linked)!!
        assertEquals(a, state.uri)
        assertEquals(listOf(a), state.following)
        assertEquals(Follow.None, follow(state))
        val starts = OwnStarts().apply { sent(a, 0L, null, now = 1_000L) }
        assertEquals(OwnStarts.Match.ANSWER, starts.match(state, 1_400L))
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

    /**
     * A new queue from Spotify, in the form it sends: every track names the list it comes from, and
     * every state says whether its track is of that list or was added after it ("autoplay").
     */
    private fun newQueue(uri: String, provider: String, listUri: String, prevState: String? = null) = message(
        JsonCodec.obj(
            "type" to "replace_state",
            "prev_state_ref" to prevState?.let { JsonCodec.obj("state_machine_id" to "unseen", "state_id" to it) },
            "state_machine" to JsonCodec.obj(
                "state_machine_id" to "m9",
                "tracks" to JsonCodec.arr(
                    JsonCodec.obj("metadata" to JsonCodec.obj("uri" to uri, "context_uri" to listUri), "content_type" to "TRACK"),
                ),
                "states" to JsonCodec.arr(JsonCodec.obj("state_id" to "n0", "track" to 0, "track_provider" to provider)),
            ),
            "state_ref" to JsonCodec.obj("state_index" to 0, "paused" to false),
        ),
    )

    /**
     * Next pressed on a desktop while the page plays the one song it was started with: the page
     * goes to a song Spotify chose for it. The page's queue also changes with answers that are not
     * seen here, so the state before it can be unknown. Spotishit moves in its own queue.
     */
    @Test
    fun aSkipToASongThePageAddedByItselfIsNotTakenForAPick() {
        val suggested = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b"
        val skip = TrackPlaybackCommand.parse(newQueue(suggested, "autoplay", "spotify:station:track:x", prevState = "unseen"))!!
        assertNull("the step is not recognised from its previous state", skip.move)
        assertEquals(Follow.Next, follow(skip))
    }

    /** A song picked in a playlist on a desktop: the playlist and the songs after it come along. */
    @Test
    fun aPickInAPlaylistNamesThePlaylistAndTheSongsAfterIt() {
        val list = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"
        val picked = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b"
        fun track(uri: String) = JsonCodec.obj("metadata" to JsonCodec.obj("uri" to uri, "context_uri" to list))
        fun state(track: Int, next: Int?, provider: String = "context") = JsonCodec.obj(
            "state_id" to "n$track", "track" to track, "track_provider" to provider,
            "options" to JsonCodec.obj("shuffling_context" to true),
            "transitions" to JsonCodec.obj("advance" to next?.let { JsonCodec.obj("state_index" to it) }),
        )
        val pick = TrackPlaybackCommand.parse(
            message(
                JsonCodec.obj(
                    "type" to "replace_state",
                    "state_machine" to JsonCodec.obj(
                        "tracks" to JsonCodec.arr(track(picked), track(b), track(c)),
                        "states" to JsonCodec.arr(state(0, 2), state(1, null, "autoplay"), state(2, 1)),
                    ),
                    "state_ref" to JsonCodec.obj("state_index" to 0, "paused" to false),
                ),
            ),
        )!!
        assertEquals(Follow.Play(picked, 0L, false, contextUri = list, following = listOf(picked, c), shuffled = true), follow(pick))
    }

    /** A step past the one song the page was started with is a step in Spotishit's own queue. */
    @Test
    fun aSongOfTheSameSingleSongContextIsNotAPick() {
        val other = "spotify:track:0VjIjW4GlUZAMYd2vXMi3b"
        assertEquals(Follow.Next, follow(TrackPlaybackCommand.parse(newQueue(other, "context", a))!!))
        assertEquals(
            Follow.Play(other, 0L, false, contextUri = other, following = listOf(other)),
            follow(TrackPlaybackCommand.parse(newQueue(other, "context", other))!!),
        )
    }

    /** What is followed is written to the log, where the owner's name in a list address does not belong. */
    @Test
    fun theLogDoesNotNameTheOwnerOfAList() {
        val line = Follow.Play(a, 0L, false, contextUri = "spotify:user:someone:collection", following = listOf(a)).toString()
        assertFalse(line, "someone" in line)
        assertTrue(line, a in line && "collection" in line)
    }
}
