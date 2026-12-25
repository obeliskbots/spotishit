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

/**
 * True when [candidate] is a later dotted version than [current] ("1.0.10" is later than
 * "1.0.9"). Parts that are not numbers compare as 0; a missing value is never later.
 */
internal fun isNewerVersion(candidate: String?, current: String?): Boolean {
    if (candidate.isNullOrBlank() || current.isNullOrBlank()) return false
    val a = candidate.trim().removePrefix("v").split('.', '-', '+')
    val b = current.trim().removePrefix("v").split('.', '-', '+')
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrNull(i)?.toIntOrNull() ?: 0
        val y = b.getOrNull(i)?.toIntOrNull() ?: 0
        if (x != y) return x > y
    }
    return false
}
