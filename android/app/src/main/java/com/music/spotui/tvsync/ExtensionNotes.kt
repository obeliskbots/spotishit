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

package com.music.spotui.tvsync

import org.json.JSONObject

/**
 * Extensions keep notes about songs, such as the number a song has in their catalogue, among their
 * settings. Nearly every song adds one. The names of all notes of a kind begin with the same word.
 */
internal object ExtensionNotes {
    /** An extension has fewer settings whose names begin with the same word. */
    private const val MANY = 20

    /** The longest text of settings that is sent to another device or saved, in characters. */
    private const val LONGEST = 256_000

    /**
     * What another device or a backup gets of [settings]: all of it, or, when it is too long, the
     * settings without the notes, which the extension makes again there. Null when even they are
     * too long.
     */
    fun toCarry(settings: String): String? =
        if (settings.length <= LONGEST) settings else without(settings).takeIf { it.length <= LONGEST }

    /** [settings], the text of a JSON object, without the notes. */
    fun without(settings: String): String {
        val all = runCatching { JSONObject(settings) }.getOrNull() ?: return settings
        all.keys().asSequence().toList().groupBy { name -> name.takeWhile { it !in ".:/" } }
            .values.filter { it.size > MANY }.flatten().forEach(all::remove)
        return all.toString()
    }
}
