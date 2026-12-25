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

package com.music.spotui.lossless

/**
 * The [length] bytes of a file or stream, seen through a window that moves along with its reader.
 * Ranges that mostly follow each other cost one read per window, and the whole is never in memory.
 *
 * [read] copies up to `count` bytes that begin at `position` into the given array and returns how
 * many it copied, or a value of 0 or less when it has none.
 */
internal class SlidingBytes(
    val length: Long,
    window: Int = WINDOW_BYTES,
    private val read: (position: Long, into: ByteArray, offset: Int, count: Int) -> Int,
) {
    /** The window. The answer of [at] is a place in it and holds until the next call of [at]. */
    var bytes = ByteArray(minOf(window.toLong(), length.coerceAtLeast(0L)).toInt())
        private set

    /** True once bytes that belong to the stream could not be read. */
    var cut = false
        private set
    private var start = 0L
    private var filled = 0

    /** Where the [size] bytes that begin at [position] lie in [bytes], or -1 when they cannot be had. */
    fun at(position: Long, size: Int): Int {
        if (cut || position < 0L || size < 0 || position + size > length) return -1
        if (position < start || position + size > start + filled) {
            if (size > bytes.size) bytes = ByteArray(size)
            start = position
            filled = 0
            val wanted = minOf(bytes.size.toLong(), length - position).toInt()
            while (filled < wanted) {
                val count = read(position + filled, bytes, filled, wanted - filled)
                if (count <= 0) break
                filled += count
            }
            if (filled < size) {
                cut = true
                return -1
            }
        }
        return (position - start).toInt()
    }

    /** A copy of the [size] bytes that begin at [position], or null when they cannot be had. */
    fun copy(position: Long, size: Int): ByteArray? {
        val at = at(position, size)
        return if (at < 0) null else bytes.copyOfRange(at, at + size)
    }

    companion object {
        const val WINDOW_BYTES = 1 shl 20

        /** All of [data]. */
        fun of(data: ByteArray, length: Int = data.size) = SlidingBytes(length.toLong()) { position, into, offset, count ->
            data.copyInto(into, offset, position.toInt(), position.toInt() + count)
            count
        }
    }
}
