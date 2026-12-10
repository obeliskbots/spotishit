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

/** What a Back press should do while the browser surface is open. */
enum class BrowserBackDecision {
    /** Move back through the page history. */
    NAVIGATE_WEB_CONTENTS,

    /** Leave the browser and show the native screens. */
    SHOW_SPOTUI,

    /** Let the activity handle Back. */
    DELEGATE_TO_ANDROID,
}
