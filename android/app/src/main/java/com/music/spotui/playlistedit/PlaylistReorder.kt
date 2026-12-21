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

package com.music.spotui.playlistedit

/**
 * Turns a new song order into the moves that produce it.
 *
 * Songs are named by their playlist item ids, which stay unique even when a song appears twice.
 * Each move places one item before another item, or at the bottom of the playlist when the
 * second id is null, which is how the playlist service accepts a move. Items that already sit in
 * the right order relative to each other (the longest run of them, kept in order) stay where
 * they are, so dragging one song produces one move.
 */
object PlaylistReorder {
    /** One move: [item] is placed right before [before], or at the bottom when [before] is null. */
    data class Move(val item: String, val before: String?)

    /**
     * The moves that turn [original] into [wanted]. Both lists must hold the same ids; when they
     * do not, no moves are returned.
     */
    fun moves(original: List<String>, wanted: List<String>): List<Move> {
        if (original.size != wanted.size || original.toSet() != wanted.toSet() || original == wanted) return emptyList()
        val position = original.withIndex().associate { it.value to it.index }
        // The items that keep their places: the longest run of wanted items whose original
        // positions rise. Every other item is moved once.
        val kept = longestRising(wanted.map { position.getValue(it) }).map { wanted[it] }.toHashSet()
        val out = ArrayList<Move>()
        // From the end of the wanted order backwards, each moved item goes right before the item
        // that follows it in the wanted order, which is already in its final place.
        for (i in wanted.indices.reversed()) {
            val item = wanted[i]
            if (item in kept) continue
            out += Move(item, wanted.getOrNull(i + 1))
        }
        return out
    }

    /** Applies [moves] to [order] the way the playlist service does, for checking a plan. */
    fun apply(order: List<String>, moves: List<Move>): List<String> {
        val list = order.toMutableList()
        for (move in moves) {
            list.remove(move.item)
            val at = move.before?.let { list.indexOf(it) }?.takeIf { it >= 0 } ?: list.size
            list.add(at, move.item)
        }
        return list
    }

    /** Moves the item at [from] to [to] in [list], shifting the items between them. */
    fun <T> moved(list: List<T>, from: Int, to: Int): List<T> {
        if (from == to || from !in list.indices || to !in list.indices) return list
        val out = list.toMutableList()
        out.add(to, out.removeAt(from))
        return out
    }

    /** Indices into [values] of one longest strictly rising subsequence, in order. */
    internal fun longestRising(values: List<Int>): List<Int> {
        if (values.isEmpty()) return emptyList()
        val tails = IntArray(values.size)
        val previous = IntArray(values.size) { -1 }
        var length = 0
        for (i in values.indices) {
            var low = 0
            var high = length
            while (low < high) {
                val mid = (low + high) ushr 1
                if (values[tails[mid]] < values[i]) low = mid + 1 else high = mid
            }
            if (low > 0) previous[i] = tails[low - 1]
            tails[low] = i
            if (low == length) length++
        }
        val out = IntArray(length)
        var at = tails[length - 1]
        for (k in length - 1 downTo 0) {
            out[k] = at
            at = previous[at]
        }
        return out.toList()
    }
}
