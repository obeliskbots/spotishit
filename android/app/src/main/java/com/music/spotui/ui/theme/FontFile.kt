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

package com.music.spotui.ui.theme

import java.io.File
import java.io.RandomAccessFile

/**
 * What the app needs to know about a font file before using it: its name, the range of weights it
 * can draw and whether its outlines are PostScript ones (an .otf file).
 */
internal class FontFile(val name: String, val lightest: Int, val boldest: Int, val postscript: Boolean) {
    companion object {
        private const val TRUETYPE = 0x00010000
        private const val TRUE = 0x74727565
        private const val OPENTYPE = 0x4F54544F
        private const val MAX_TABLES = 128

        /** Reads the font at [file], or returns null when it is not a single TrueType or OpenType font. */
        fun read(file: File): FontFile? = runCatching {
            RandomAccessFile(file, "r").use { f ->
                val kind = f.readInt()
                if (kind != TRUETYPE && kind != TRUE && kind != OPENTYPE) return null
                val count = f.readUnsignedShort()
                if (count !in 1..MAX_TABLES) return null
                f.skipBytes(6)
                val tables = HashMap<String, LongArray>()
                repeat(count) {
                    val tag = ByteArray(4).also(f::readFully).toString(Charsets.ISO_8859_1)
                    f.readInt()
                    val offset = f.readInt().toLong() and 0xFFFFFFFFL
                    val length = f.readInt().toLong() and 0xFFFFFFFFL
                    if (offset + length > f.length()) return null
                    tables[tag] = longArrayOf(offset, length)
                }
                if ("cmap" !in tables || ("glyf" !in tables && "CFF " !in tables && "CFF2" !in tables)) return null
                val weights = tables["fvar"]?.let { weights(f, it) }
                    ?: tables["OS/2"]?.let { f.seek(it[0] + 4); val w = f.readUnsignedShort().coerceIn(1, 1000); w to w }
                    ?: (400 to 400)
                FontFile(tables["name"]?.let { name(f, it) }.orEmpty(), weights.first, weights.second, kind == OPENTYPE)
            }
        }.getOrNull()

        /** The smallest and largest value of the weight axis of a variable font, or null without one. */
        private fun weights(f: RandomAccessFile, table: LongArray): Pair<Int, Int>? {
            f.seek(table[0] + 4)
            val axes = f.readUnsignedShort()
            f.readUnsignedShort()
            val count = f.readUnsignedShort()
            val size = f.readUnsignedShort()
            repeat(count.coerceAtMost(64)) { i ->
                f.seek(table[0] + axes + i.toLong() * size)
                val tag = ByteArray(4).also(f::readFully).toString(Charsets.ISO_8859_1)
                val min = f.readInt() shr 16
                f.readInt()
                val max = f.readInt() shr 16
                if (tag == "wght" && max > min) return min.coerceIn(1, 1000) to max.coerceIn(1, 1000)
            }
            return null
        }

        /** The family name in the font's name table, in English where it has several. */
        private fun name(f: RandomAccessFile, table: LongArray): String {
            f.seek(table[0] + 2)
            val count = f.readUnsignedShort()
            val strings = table[0] + f.readUnsignedShort()
            var best = ""
            var score = -1
            repeat(count.coerceAtMost(1024)) { i ->
                f.seek(table[0] + 6 + i * 12L)
                val platform = f.readUnsignedShort()
                f.readUnsignedShort()
                val language = f.readUnsignedShort()
                val id = f.readUnsignedShort()
                val length = f.readUnsignedShort()
                val offset = f.readUnsignedShort()
                // 16 is the family name without the weight; 1 is the plain family name.
                if (id != 16 && id != 1) return@repeat
                val rank = (if (id == 16) 4 else 0) + (if (platform == 3) 2 else 0) + (if (language == 0x409) 1 else 0)
                if (rank <= score) return@repeat
                f.seek(strings + offset)
                val bytes = ByteArray(length).also(f::readFully)
                val text = String(bytes, if (platform == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE).trim()
                if (text.isNotEmpty()) {
                    best = text.filter { !it.isISOControl() }.take(40)
                    score = rank
                }
            }
            return best
        }
    }
}
