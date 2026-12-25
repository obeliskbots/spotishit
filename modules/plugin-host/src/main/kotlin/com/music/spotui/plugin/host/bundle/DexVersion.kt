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
package com.music.spotui.plugin.host.bundle

import android.os.Build
import java.nio.ByteBuffer

/**
 * The format version at the start of a dex file.
 *
 * The build tools write the newest version that an extension's lowest Android version knows, which
 * is 039 from Android 9 on, whatever the file contains. Android 8 knows versions up to 038 and
 * refuses a file by this number alone. Version 039 differs from 038 in two instructions for method
 * handles, which Java and Kotlin compilers do not write, and is the same in everything else.
 */
internal object DexVersion {
    private const val FIRST_DIGIT = 4
    private val MAGIC = "dex\n".toByteArray(Charsets.US_ASCII)
    private val V038 = "038".toByteArray(Charsets.US_ASCII)
    private val V039 = "039".toByteArray(Charsets.US_ASCII)

    /** Whether this Android version loads files of version 039 as they are. */
    val fitsSystem: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    /** Marks a dex file of version 039 as 038 where the system needs that. The checksum leaves the version out. */
    fun fitToSystem(dex: ByteBuffer) {
        if (fitsSystem || dex.limit() < FIRST_DIGIT + V039.size) return
        if (!dex.holds(0, MAGIC) || !dex.holds(FIRST_DIGIT, V039)) return
        V038.forEachIndexed { index, digit -> dex.put(FIRST_DIGIT + index, digit) }
    }

    private fun ByteBuffer.holds(at: Int, bytes: ByteArray) = bytes.indices.all { get(at + it) == bytes[it] }
}
