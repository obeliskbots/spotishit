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

package com.music.spotui.browser

/**
 * Page mode and viewport width for a browser tab.
 *
 * The requested width is clamped to the supported range when it is read.
 */
data class DesktopPlusPolicy(
    val mode: SiteMode = SiteMode.MOBILE,
    val widthCssPx: Int = DEFAULT_WIDTH_CSS_PX,
) {
    /** The configured width within the supported range. */
    val normalizedWidthCssPx: Int
        get() = widthCssPx.coerceIn(MIN_WIDTH_CSS_PX, MAX_WIDTH_CSS_PX)

    companion object {
        /** Width used when no value has been stored. */
        const val DEFAULT_WIDTH_CSS_PX = 1200

        /** Smallest accepted desktop-plus viewport. */
        const val MIN_WIDTH_CSS_PX = 980

        /** Largest accepted desktop-plus viewport. */
        const val MAX_WIDTH_CSS_PX = 1280
    }
}
