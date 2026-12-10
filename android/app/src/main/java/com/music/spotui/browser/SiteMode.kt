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

/** Display width requested for a browser page. */
enum class SiteMode {
    /** Use the next mode that is configured. */
    INHERIT,

    /** Request the mobile layout. */
    MOBILE,

    /** Request the desktop layout. */
    DESKTOP,

    /** Request the desktop layout at the configurable wide viewport. */
    DESKTOP_PLUS,
}
