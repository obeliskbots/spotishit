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
import java.nio.ByteBuffer

/**
 * The details of a song of the listening history, in one array. The history keeps up to 8,000 songs
 * for as long as the app runs, and each of them takes about a third of the bytes of its [SongsModel].
 *
 * The array holds the song's number, its length, [flags][EXPLICIT] and its texts, each of which ends
 * with [END], a byte that UTF-8 never uses. An address that follows from the song's id is left out,
 * and the cover comes last: as the twenty bytes that its number stands for, or as a text.
 */
@JvmInline
internal value class KeptSong(val bytes: ByteArray) {

    constructor(song: SongsModel) : this(pack(song))

    /** The song with the Spotify id [trackId], which is the one it was kept under. */
    fun song(trackId: String): SongsModel {
        val data = ByteBuffer.wrap(bytes)
        val id = data.getInt()
        val durationMs = data.getInt()
        val flags = data.get().toInt()
        return SongsModel(
            id = id,
            title = data.text(),
            album = data.text(),
            singer = data.text(),
            url = if (flags and OWN_ADDRESS != 0) ADDRESS + trackId else data.text(),
            coverUri = if (flags and COVER_NUMBER != 0) data.cover() else data.rest(),
            spotifyTrackId = trackId,
            explicit = flags and EXPLICIT != 0,
            durationMs = durationMs,
            spotifyPlayable = if (flags and (PLAYABLE or UNPLAYABLE) == 0) null else flags and PLAYABLE != 0,
        )
    }

    /** True while [song] brings nothing new: the same title and address, and no length that was missing. */
    fun covers(song: SongsModel): Boolean {
        if (!titleIs(song.title)) return false
        val data = ByteBuffer.wrap(bytes)
        if (data.getInt(DURATION_AT) <= 0 && song.durationMs > 0) return false
        val ownAddress = hasOwnAddress(song)
        if (ownAddress != (bytes[FLAGS_AT].toInt() and OWN_ADDRESS != 0)) return false
        if (ownAddress) return true
        data.position(TEXTS_AT)
        repeat(3) { data.text() }
        return data.text() == song.url
    }

    /** Compares the title without making a text of it, because every row of an opened list asks. */
    private fun titleIs(title: String): Boolean {
        for (i in title.indices) {
            if (title[i] >= '\u0080') return ByteBuffer.wrap(bytes).apply { position(TEXTS_AT) }.text() == title
            if (bytes[TEXTS_AT + i] != title[i].code.toByte()) return false
        }
        return bytes[TEXTS_AT + title.length] == END
    }

    private companion object {
        const val DURATION_AT = 4
        const val FLAGS_AT = 8
        const val TEXTS_AT = 9
        const val END: Byte = -1

        const val EXPLICIT = 1
        const val OWN_ADDRESS = 2
        const val COVER_NUMBER = 4
        const val PLAYABLE = 8
        const val UNPLAYABLE = 16

        const val ADDRESS = "spotify:track:"
        const val COVER = "https://i.scdn.co/image/"
        const val COVER_DIGITS = 40

        fun pack(song: SongsModel): ByteArray {
            val ownAddress = hasOwnAddress(song)
            val cover = coverNumber(song.coverUri)
            var flags = 0
            if (song.explicit) flags = flags or EXPLICIT
            if (ownAddress) flags = flags or OWN_ADDRESS
            if (cover != null) flags = flags or COVER_NUMBER
            song.spotifyPlayable?.let { flags = flags or if (it) PLAYABLE else UNPLAYABLE }
            val packed = ByteArrayOutputStream(160)
            DataOutputStream(packed).run {
                writeInt(song.id)
                writeInt(song.durationMs)
                writeByte(flags)
                text(song.title)
                text(song.album)
                text(song.singer)
                if (!ownAddress) text(song.url)
                write(cover ?: song.coverUri.toByteArray())
            }
            return packed.toByteArray()
        }

        fun DataOutputStream.text(value: String) {
            write(value.toByteArray())
            writeByte(END.toInt())
        }

        fun hasOwnAddress(song: SongsModel): Boolean =
            song.url.length == ADDRESS.length + song.spotifyTrackId.length &&
                song.url.startsWith(ADDRESS) && song.url.endsWith(song.spotifyTrackId)

        /** The bytes of the number that ends the address of a cover, or null for any other address. */
        fun coverNumber(address: String): ByteArray? {
            if (address.length != COVER.length + COVER_DIGITS || !address.startsWith(COVER)) return null
            val number = ByteArray(COVER_DIGITS / 2)
            for (i in 0 until COVER_DIGITS) {
                val digit = DIGITS.indexOf(address[COVER.length + i])
                if (digit < 0) return null
                number[i / 2] = (number[i / 2].toInt() shl 4 or digit).toByte()
            }
            return number
        }

        const val DIGITS = "0123456789abcdef"

        fun ByteBuffer.cover(): String = buildString(COVER.length + COVER_DIGITS) {
            append(COVER)
            while (hasRemaining()) {
                val value = get().toInt()
                append(DIGITS[value shr 4 and 15]).append(DIGITS[value and 15])
            }
        }

        /** The text up to the next [END], which is passed over. */
        fun ByteBuffer.text(): String {
            val first = position()
            while (get() != END) Unit
            return String(array(), first, position() - 1 - first, Charsets.UTF_8)
        }

        fun ByteBuffer.rest(): String = String(array(), position(), remaining(), Charsets.UTF_8)
    }
}
