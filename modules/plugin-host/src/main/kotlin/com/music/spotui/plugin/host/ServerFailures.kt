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
package com.music.spotui.plugin.host

/**
 * Recognises, in the text of an error, a server that failed, was silent or was asked too often. Extensions
 * report an answer such as "HTTP 503" under different error codes, also as "not found", although it
 * says nothing about the song that was asked for.
 */
object ServerFailures {
    private val STATUS = Regex(
        """\b(?:http(?:/\d(?:\.\d)?)?|status|code|error|server|answered|returned|responded)\b[^0-9\n]{0,16}(?:5\d\d|408|429)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PHRASES = listOf(
        "service unavailable", "bad gateway", "gateway time", "internal server error", "did not answer", "could not be reached",
    )

    /** Whether the HTTP status [code] is the answer of a server that has a fault of its own or is asked too often. */
    fun isStatus(code: Int): Boolean = code == 408 || code == 429 || code in 500..599

    /** Whether [text] names a server failure. */
    fun named(text: String): Boolean = STATUS.containsMatchIn(text) || PHRASES.any { text.contains(it, ignoreCase = true) }
}
