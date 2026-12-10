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

package com.music.spotui.ui.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/**
 * The compact player widget: one row with artwork, title, artist, previous, play or pause, next
 * and the app icon. The launcher calls [onUpdate] when the widget is placed, after a reboot and when
 * the app or the device refreshes it; the widget is never refreshed on a timer.
 */
class CompactWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        widgetIds.forEach { SpotishitWidgets.render(context, manager, it, large = false) }
        SpotishitWidgets.loadCurrentArtwork(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        widgetId: Int,
        newOptions: Bundle,
    ) {
        SpotishitWidgets.render(context, manager, widgetId, large = false)
    }
}

/**
 * The player widget with library shortcuts: the compact player above a grid of tiles that starts
 * with Liked Songs, followed by pinned and recently opened Library items. The grid shows one row,
 * or two when the widget is tall enough.
 */
class LibraryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
        widgetIds.forEach { SpotishitWidgets.render(context, manager, it, large = true) }
        SpotishitWidgets.loadCurrentArtwork(context)
        SpotishitWidgets.loadShortcutArt(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        widgetId: Int,
        newOptions: Bundle,
    ) {
        SpotishitWidgets.render(context, manager, widgetId, large = true)
        SpotishitWidgets.loadShortcutArt(context)
    }
}
