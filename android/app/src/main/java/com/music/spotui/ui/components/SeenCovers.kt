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

package com.music.spotui.ui.components

import com.music.spotui.playlistedit.PlaylistEditLogic

/**
 * Under which address each picture was shown last.
 *
 * The catalog names one picture by several addresses, one per size, and a card asks for a smaller
 * size than the page it opens. The page's cover can then stand at once in the size the card
 * showed, which is on the phone, until the page's own size has arrived
 * (see [LeanArtwork.forPage]).
 */
object SeenCovers {
    private const val KEPT = 200

    /** Length of one picture's name: 16 characters for its kind and size, 24 for the picture. */
    private const val NAME = 40
    private const val KIND = 16

    private val byPicture = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > KEPT
    }

    /** Called with the address of every picture that is about to be shown. */
    @JvmStatic
    fun note(url: String) {
        val picture = picture(url) ?: return
        synchronized(byPicture) { byPicture[picture] = url }
    }

    /** The address in which the picture of [url] was shown last, when that is another one. */
    fun other(url: String): String? {
        val picture = picture(url) ?: return null
        return synchronized(byPicture) { byPicture[picture] }?.takeIf { it != url }
    }

    /**
     * What [url] shows, whatever size it asks for, or null when the address does not tell. A cover
     * made of four pictures is told by those four in their order.
     */
    internal fun picture(url: String): String? {
        PlaylistEditLogic.mosaicParts(url)?.let { parts ->
            return parts.map { picture(it) ?: return null }.joinToString("").ifEmpty { null }
        }
        val name = url.substring(url.lastIndexOf('/') + 1)
        if (name.isEmpty() || name.length % NAME != 0 || !name.startsWith("ab67")) return null
        return if (name.length == NAME) name.substring(KIND) else name.chunked(NAME).joinToString("") { it.substring(KIND) }
    }
}
