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

package com.metrolist.spotify

/** Reads the character references (`&amp;`, `&#34;`, `&#x1f3a7;`) in descriptions sent as HTML. */
object HtmlEntities {
    private val REFERENCE = Regex("&(?:#(\\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([a-zA-Z]{2,6}));")

    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "lsquo" to "\u2018", "rsquo" to "\u2019", "ldquo" to "\u201c", "rdquo" to "\u201d",
        "ndash" to "\u2013", "mdash" to "\u2014", "hellip" to "\u2026", "bull" to "\u2022",
    )

    /** [text] with its references replaced by their characters; unknown references stay as they are. */
    @JvmStatic
    fun decode(text: String): String {
        if ('&' !in text) return text
        return REFERENCE.replace(text) { match ->
            val (decimal, hex, name) = match.destructured
            val code = if (decimal.isNotEmpty()) decimal.toInt() else if (hex.isNotEmpty()) hex.toInt(16) else 0
            when {
                name.isNotEmpty() -> NAMED[name]
                code == 0xA0 -> " "
                code > 0 && Character.isValidCodePoint(code) -> String(Character.toChars(code))
                else -> null
            } ?: match.value
        }
    }
}
