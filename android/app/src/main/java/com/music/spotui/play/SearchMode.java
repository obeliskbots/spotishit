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

package com.music.spotui.play;

/** What an opened search shows. The order is part of the saved state, see {@link SavedSearch}. */
enum SearchMode {
    /** Nothing is typed: the recent searches. */
    RECENTS,

    /** The listener is typing: suggestions for the text so far. */
    SUGGESTIONS,

    /** The search was sent: all its results, with a filter for each kind. */
    RESULTS
}
