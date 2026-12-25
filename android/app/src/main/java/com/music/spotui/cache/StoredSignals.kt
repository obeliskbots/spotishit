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

import androidx.collection.MutableObjectIntMap
import com.music.spotui.data.entity.SongsModel
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream

/**
 * The listening history of [ListeningSignals] as it is stored. It is read at every start with up to
 * 8,000 songs, so the file holds plain numbers, the songs' details as they are in memory
 * ([KeptSong]), and a text that occurs many times (a song id, a context) only once: a text is
 * written as its number, followed by its characters the first time. The last eight bytes are the
 * checksum of everything before them.
 */
internal class StoredSignals(
    val tracks: Map<String, ListeningSignals.Track>,
    val contexts: Map<String, ListeningSignals.Ctx>,
    val recent: List<String>,
    val lastContext: String?,
    val lastTrack: String?,
) {
    /**
     * Writes the history to [target], which stays open. [afterTracks] runs once the songs were
     * passed on. [tracks] may change meanwhile when every change holds [guard]: the songs known at
     * the beginning are written, a few at a time, so that a change waits only shortly.
     */
    fun write(target: OutputStream, guard: Any = this, afterTracks: () -> Unit) {
        val songs = synchronized(guard) { tracks.entries.toTypedArray() }
        val checked = CheckedOutputStream(target, CRC32())
        val out = Writer(checked, songs.size)
        out.int(FORMAT)
        out.int(songs.size)
        for (first in songs.indices step SONGS_AT_ONCE) synchronized(guard) {
            for (i in first until minOf(first + SONGS_AT_ONCE, songs.size)) out.track(songs[i].key, songs[i].value)
        }
        afterTracks()
        out.each(contexts.entries) { (id, context) -> out.context(id, context) }
        out.each(recent, out::text)
        out.text(lastContext.orEmpty())
        out.text(lastTrack.orEmpty())
        out.flush()
        out.long(checked.checksum.value)
        out.flush()
        target.flush()
    }

    /**
     * Collects everything in one buffer, which goes to [target] whenever it is full. The history is
     * written again and again while songs play, so its texts are not copied on their way.
     */
    private class Writer(private val target: OutputStream, songs: Int) {
        private val buffer = ByteBuffer.allocate(16 * 1024)

        // A song brings one text of its own, so the table hardly grows while it is filled.
        private val texts = MutableObjectIntMap<String>(songs + songs / 8)

        fun int(value: Int) {
            room(Int.SIZE_BYTES).putInt(value)
        }

        fun long(value: Long) {
            room(Long.SIZE_BYTES).putLong(value)
        }

        fun flag(value: Boolean) {
            room(1).put(if (value) 1 else 0)
        }

        fun text(value: String) {
            val number = texts.getOrDefault(value, texts.size)
            int(number)
            if (number < texts.size) return
            texts[value] = number
            if (!ascii(value)) bytes(value.toByteArray())
        }

        private fun bytes(value: ByteArray) {
            int(value.size)
            if (value.size <= buffer.capacity()) {
                room(value.size).put(value)
            } else {
                flush()
                target.write(value)
            }
        }

        /** Writes a text of ASCII characters only, as ids and addresses are; false for any other. */
        private fun ascii(value: String): Boolean {
            val size = Int.SIZE_BYTES + value.length
            if (size > buffer.capacity()) return false
            val bytes = room(size).array()
            val first = buffer.position() + Int.SIZE_BYTES
            for (i in value.indices) {
                val character = value[i]
                if (character >= '\u0080') return false
                bytes[first + i] = character.code.toByte()
            }
            buffer.putInt(value.length)
            buffer.position(first + value.length)
            return true
        }

        inline fun <T> each(items: Collection<T>, item: (T) -> Unit) {
            int(items.size)
            items.forEach(item)
        }

        fun track(id: String, track: ListeningSignals.Track) {
            text(id)
            score(track.playScore, track.playAt)
            score(track.seenScore, track.seenAt)
            int(track.plays)
            int(track.completes)
            int(track.skips)
            long(track.lastPlayed)
            long(track.lastSeen)
            each(track.contexts, ::text)
            flag(track.song != null)
            track.song?.let { bytes(it.bytes) }
        }

        fun context(id: String, context: ListeningSignals.Ctx) {
            text(id)
            score(context.visitScore, context.visitAt)
            score(context.playScore, context.playAt)
            long(context.lastVisit)
            long(context.lastPlay)
            each(context.tracks, ::text)
        }

        private fun score(value: Double, at: Long) {
            room(Double.SIZE_BYTES).putDouble(if (value.isFinite()) value else 0.0)
            long(at)
        }

        fun flush() {
            target.write(buffer.array(), 0, buffer.position())
            buffer.clear()
        }

        /** The buffer, with at least [bytes] of it free. */
        private fun room(bytes: Int): ByteBuffer {
            if (buffer.remaining() < bytes) flush()
            return buffer
        }
    }

    private class Reader(private val bytes: ByteArray) {
        val data: ByteBuffer = ByteBuffer.wrap(bytes, 0, bytes.size - CHECKSUM_BYTES)
        val format: Int = data.getInt()
        private val texts = ArrayList<String>()

        fun text(): String {
            val number = data.getInt()
            if (number < texts.size) return texts[number]
            val length = data.getInt()
            val value = String(bytes, data.position(), length, Charsets.UTF_8)
            data.position(data.position() + length)
            texts.add(value)
            return value
        }

        fun texts(): List<String> {
            val count = data.getInt()
            return if (count == 0) emptyList() else List(count) { text() }
        }

        inline fun <T> map(item: (String) -> T): Map<String, T> {
            val count = data.getInt()
            val map = HashMap<String, T>(count + count / 3 + 1)
            repeat(count) {
                val id = text()
                map[id] = item(id)
            }
            return map
        }

        fun track(id: String) = ListeningSignals.Track(
            playScore = data.getDouble(),
            playAt = data.getLong(),
            seenScore = data.getDouble(),
            seenAt = data.getLong(),
            plays = data.getInt(),
            completes = data.getInt(),
            skips = data.getInt(),
            lastPlayed = data.getLong(),
            lastSeen = data.getLong(),
            contexts = texts(),
            song = if (!flag()) null else if (format == FORMAT) song() else KeptSong(songOfTexts(id)),
        )

        private fun song() = KeptSong(ByteArray(data.getInt()).also { data.get(it) })

        /** A song in the first version of the form, which had its details as texts and numbers. */
        private fun songOfTexts(id: String) = SongsModel(
            id = data.getInt(),
            title = text(),
            album = text(),
            singer = text(),
            coverUri = text(),
            url = text(),
            spotifyTrackId = id,
            explicit = flag(),
            durationMs = data.getInt(),
        )

        fun context() = ListeningSignals.Ctx(
            visitScore = data.getDouble(),
            visitAt = data.getLong(),
            playScore = data.getDouble(),
            playAt = data.getLong(),
            lastVisit = data.getLong(),
            lastPlay = data.getLong(),
            tracks = texts(),
        )

        private fun flag(): Boolean = data.get() != 0.toByte()
    }

    companion object {
        /** The first four bytes of the file: "SIG" and the version of the form. */
        private const val FORMAT = 0x53494702
        private const val FORMAT_OF_TEXTS = 0x53494701
        private const val CHECKSUM_BYTES = 8
        private const val SONGS_AT_ONCE = 256

        /** Reads what [write] wrote, or returns null when [bytes] are not a complete history. */
        fun read(bytes: ByteArray): StoredSignals? {
            val length = bytes.size - CHECKSUM_BYTES
            if (length < Int.SIZE_BYTES) return null
            val checksum = CRC32().apply { update(bytes, 0, length) }.value
            if (ByteBuffer.wrap(bytes).getLong(length) != checksum) return null
            val reader = Reader(bytes)
            if (reader.format != FORMAT && reader.format != FORMAT_OF_TEXTS) return null
            return StoredSignals(
                tracks = reader.map(reader::track),
                contexts = reader.map { reader.context() },
                recent = reader.texts(),
                lastContext = reader.text().ifBlank { null },
                lastTrack = reader.text().ifBlank { null },
            )
        }
    }
}
