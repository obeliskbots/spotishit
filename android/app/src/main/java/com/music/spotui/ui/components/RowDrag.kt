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

package com.music.spotui.ui.components

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Follows one drag on a list: which row is held and where the finger has put its top edge, in
 * the list's own coordinates. The row is drawn there, and it changes place with a neighbour once
 * its middle passes over that neighbour. Used by the playlist Reorder page and the Home editor.
 */
internal class RowDrag(private val list: LazyListState) {
    var key by mutableStateOf<Any?>(null)
        private set
    var top by mutableFloatStateOf(0f)
        private set

    fun held(): LazyListItemInfo? = key?.let { k -> list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k } }

    /** How far the held row is drawn from its place in the list. */
    fun shift(): Float = held()?.let { top - it.offset } ?: 0f

    /** The gesture that moves the row. */
    private var gesture: Any? = null

    /** Takes the row [itemKey] in the hand of [by], also from another gesture that held it. */
    fun start(itemKey: Any, by: Any): Boolean {
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == itemKey } ?: return false
        key = itemKey
        gesture = by
        top = info.offset.toFloat()
        return true
    }

    /** Puts the row down and returns true, unless another gesture than [by] holds it by now. */
    fun end(by: Any): Boolean {
        if (gesture != by) return false
        key = null
        gesture = null
        return true
    }

    /**
     * Moves the held row by [dy] and returns the move to make, as list indexes (from, to), or
     * null. Rows whose key fails [canDropOn] are never swapped with, so fixed rows stay put.
     */
    fun drag(dy: Float, canDropOn: (Any) -> Boolean = { true }): Pair<Int, Int>? {
        top += dy
        val info = held() ?: return null
        val middle = top + info.size / 2f
        val over = list.layoutInfo.visibleItemsInfo.firstOrNull {
            it.key != key && canDropOn(it.key) && middle >= it.offset && middle < it.offset + it.size
        } ?: return null
        return info.index to over.index
    }

    /** Scroll speed near the list's edges while a row is held, in pixels per frame. */
    fun edgeSpeed(edge: Float, fastest: Float): Float {
        val info = held() ?: return 0f
        val start = list.layoutInfo.viewportStartOffset.toFloat()
        val end = list.layoutInfo.viewportEndOffset.toFloat()
        val bottom = top + info.size
        return when {
            top < start + edge -> -fastest * ((start + edge - top) / edge).coerceIn(0f, 1f)
            bottom > end - edge -> fastest * ((bottom - (end - edge)) / edge).coerceIn(0f, 1f)
            else -> 0f
        }
    }
}
