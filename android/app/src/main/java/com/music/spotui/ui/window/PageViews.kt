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

@file:JvmName("PageViews")

package com.music.spotui.ui.window

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ScrollView

/*
 * The same page width for pages built of Android views, such as Settings: their content stays in
 * the middle of a wide window, no wider than ReadingWidth. In any other window they behave like
 * the views they extend.
 */

/** The [WindowLayout] of the window that [context] belongs to. */
fun windowLayoutOf(context: Context): WindowLayout =
    context.resources.configuration.run { WindowLayout(screenWidthDp, screenHeightDp) }

private fun widest(context: Context): Int = (ReadingWidth.value * context.resources.displayMetrics.density).toInt()

/** The width for the window of a sheet at the bottom: the whole width, or [ReadingWidth] in a wide window. */
fun sheetWidth(context: Context): Int =
    if (windowLayoutOf(context).wide) widest(context) else ViewGroup.LayoutParams.MATCH_PARENT

/** The space at each side of a page that is [width] pixels wide. */
private fun View.sideOfPage(width: Int): Int =
    if (windowLayoutOf(context).wide) ((width - widest(context)) / 2).coerceAtLeast(0) else 0

/** Sets the side padding for the width in [widthSpec] and leaves the padding above and below as it is. */
private fun View.keepInMiddle(widthSpec: Int) {
    val side = sideOfPage(View.MeasureSpec.getSize(widthSpec))
    if (paddingLeft != side || paddingRight != side) setPadding(side, paddingTop, side, paddingBottom)
}

/** A page that scrolls. */
class PageScrollView(context: Context) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        keepInMiddle(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** A page that is a list. */
class PageListView(context: Context) : ListView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        keepInMiddle(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** A page, or a part of one, that does not scroll as a whole. */
class PageFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        keepInMiddle(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
