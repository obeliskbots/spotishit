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

package com.music.spotui.additions

/** What the engines are called where the listener chooses one. */
internal object EngineNames {
    /**
     * [name] as it stands beside the mark of its service: the mark already says "YouTube" or
     * "Apple", so "Music" is left of a name that ends with it.
     */
    fun besideMark(name: String): String = if (name.endsWith(" $MUSIC")) MUSIC else name

    private const val MUSIC = "Music"
}
