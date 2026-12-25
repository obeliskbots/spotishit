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

package com.music.spotui.cache

import com.music.spotui.data.entity.SongsModel
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks that the stored history gives back every text and number, and that a damaged file is refused. */
class StoredSignalsTest {

    private val titles = listOf(
        "Plain", "", "F\u00FCr Elise", "\u590F\u65E5\u6F2B\u6B65", "\uD83C\uDFB5 one", "\u007F\u0080", "Plain",
        "a".repeat(40_000), "\u00E9".repeat(20_000), "b".repeat(16 * 1024 - 4),
    )

    private val history = StoredSignals(
        tracks = titles.withIndex().associate { (i, title) -> "id$i" to track(i, title) },
        contexts = mapOf("playlist:\u0434" to ListeningSignals.Ctx(visitScore = 1.5, visitAt = 7, lastPlay = -1, tracks = listOf("id1", "id0"))),
        recent = listOf("playlist:\u0434", "liked"),
        lastContext = "liked",
        lastTrack = null,
    )

    @Test
    fun everyTextAndNumberComesBack() {
        val read = StoredSignals.read(stored())!!
        assertEquals(withoutSongs(history), withoutSongs(read))
        assertEquals(songs(history), songs(read))
        assertEquals(history.contexts, read.contexts)
        assertEquals(history.recent, read.recent)
        assertEquals("liked", read.lastContext)
        assertNull(read.lastTrack)
    }

    @Test
    fun aDamagedOrShortenedFileIsRefused() {
        val bytes = stored()
        assertNull(StoredSignals.read(bytes.copyOf(bytes.size - 1)))
        assertNull(StoredSignals.read(bytes.also { it[bytes.size / 2]++ }))
        assertNull(StoredSignals.read(ByteArray(3)))
    }

    @Test
    fun aSongThatIsPlayedDuringTheWriteDoesNotDisturbIt() {
        val songs = HashMap((0 until 1_000).associate { i -> "id$i" to track(i, "Song $i") })
        val before = HashMap(songs)
        val target = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                super.write(bytes, offset, length)
                songs["during${songs.size}"] = track(1, "During")
            }
        }
        StoredSignals(songs, emptyMap(), emptyList(), null, null).write(target) {}
        assertEquals(before.mapValues { it.value.copy(song = null) }, withoutSongs(StoredSignals.read(target.toByteArray())!!))
    }

    /** Builds of 2026-12-22 stored the details of a song as texts and numbers. */
    @Test
    fun theFirstFormIsStillRead() {
        val content = ByteArrayOutputStream()
        val out = DataOutputStream(content)
        val texts = ArrayList<String>()
        fun text(value: String) {
            val number = texts.indexOf(value).let { if (it < 0) texts.size else it }
            out.writeInt(number)
            if (number < texts.size) return
            texts.add(value)
            out.writeInt(value.toByteArray().size)
            out.write(value.toByteArray())
        }
        out.writeInt(0x53494701)
        out.writeInt(history.tracks.size)
        for ((id, track) in history.tracks) {
            text(id)
            out.writeDouble(track.playScore)
            out.writeLong(track.playAt)
            out.writeDouble(track.seenScore)
            out.writeLong(track.seenAt)
            listOf(track.plays, track.completes, track.skips).forEach(out::writeInt)
            out.writeLong(track.lastPlayed)
            out.writeLong(track.lastSeen)
            out.writeInt(track.contexts.size)
            track.contexts.forEach(::text)
            out.writeByte(1)
            val song = track.song!!.song(id)
            out.writeInt(song.id)
            listOf(song.title, song.album, song.singer, song.coverUri, song.url).forEach(::text)
            out.writeBoolean(song.explicit)
            out.writeInt(song.durationMs)
        }
        repeat(2) { out.writeInt(0) }
        repeat(2) { text("") }
        out.writeLong(CRC32().apply { update(content.toByteArray()) }.value)

        val read = StoredSignals.read(content.toByteArray())!!
        assertEquals(withoutSongs(history), withoutSongs(read))
        assertEquals(songs(history), songs(read))
    }

    private fun songs(signals: StoredSignals) = signals.tracks.mapValues { (id, track) -> track.song?.song(id) }

    private fun withoutSongs(signals: StoredSignals) = signals.tracks.mapValues { (_, track) -> track.copy(song = null) }

    private fun stored(): ByteArray = ByteArrayOutputStream().also { history.write(it) {} }.toByteArray()

    private fun track(i: Int, title: String) = ListeningSignals.Track(
        playScore = i / 3.0,
        playAt = Long.MAX_VALUE - i,
        plays = i,
        lastSeen = -5L * i,
        contexts = listOf("liked", "album:$title"),
        song = KeptSong(SongsModel(i, title, "Album", "Artist", "", "spotify:track:id$i", "id$i", i % 2 == 0, 180_000)),
    )
}
