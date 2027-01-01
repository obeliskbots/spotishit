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

package com.music.spotui.ui.screens

/**
 * Ordering applied to the Library. [RECENTS]
 * keeps the order in which the entries were supplied, [ALPHABETICAL] sorts by
 * title, and [CREATOR] sorts by the creator named in the subtitle, then by title.
 * [ADDED] puts what was added last first and is offered in a car only.
 * [UPDATED] puts the podcast with the latest episode first and is offered for podcasts only.
 * [CUSTOM] uses the listener's order across all items.
 */
enum class LibrarySortOrder(val label: String) {
    RECENTS("Recents"),
    ADDED("Recently added"),
    UPDATED("Recently updated"),
    ALPHABETICAL("Alphabetical"),
    CREATOR("Creator"),
    CUSTOM("Custom order"),
}
