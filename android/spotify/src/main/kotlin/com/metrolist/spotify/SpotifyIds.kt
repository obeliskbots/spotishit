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

import java.math.BigInteger

/**
 * The two spellings of a catalog id: the 22 characters of a URI, and the 16-byte number ("gid")
 * by which the metadata service and Spotify Connect name the same entry.
 */
object SpotifyIds {
    private const val ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val ID_LENGTH = 22
    private const val GID_LENGTH = 32
    private val RADIX = BigInteger.valueOf(ALPHABET.length.toLong())

    /** The gid of [id] in hexadecimal, or null when [id] is not a catalog id. */
    fun toGid(id: String): String? {
        if (id.length != ID_LENGTH) return null
        val value = id.fold(BigInteger.ZERO) { sum, char ->
            val digit = ALPHABET.indexOf(char)
            if (digit < 0) return null
            sum * RADIX + BigInteger.valueOf(digit.toLong())
        }
        return value.toString(16).padStart(GID_LENGTH, '0').takeIf { it.length == GID_LENGTH }
    }

    /** The id whose gid is [hex], or null when [hex] is not a gid. */
    fun fromGid(hex: String?): String? =
        hex?.takeIf { it.length == GID_LENGTH }?.toBigIntegerOrNull(16)?.takeIf { it.signum() >= 0 }?.let(::idOf)

    /** The id whose gid is [bytes], or null when [bytes] is not a gid. */
    fun fromGid(bytes: ByteArray?): String? =
        bytes?.takeIf { it.size == GID_LENGTH / 2 }?.let { idOf(BigInteger(1, it)) }

    private fun idOf(gid: BigInteger): String {
        var rest = gid
        val id = CharArray(ID_LENGTH)
        for (index in id.indices.reversed()) {
            val (quotient, digit) = rest.divideAndRemainder(RADIX)
            id[index] = ALPHABET[digit.toInt()]
            rest = quotient
        }
        return String(id)
    }
}
