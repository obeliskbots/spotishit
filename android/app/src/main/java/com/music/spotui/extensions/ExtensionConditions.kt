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
package com.music.spotui.extensions

import java.util.concurrent.ConcurrentHashMap

/**
 * What the store knows about single extensions besides their files, by id: the installs that run and
 * the versions that were taken back. Written and read from any thread.
 */
internal class ExtensionConditions {

    /** The installs and updates that run, with their progress. */
    val inFlight = ConcurrentHashMap<String, ExtensionPhase>()

    /** The installed extensions that the catalog lists as revoked, with the text shown for them. */
    val revoked = ConcurrentHashMap<String, String>()
}
