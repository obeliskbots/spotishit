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

package com.music.spotui.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32

/**
 * The changes of a large [file] since it was written, in a short file beside it.
 *
 * What the app knows of the listening is kept in files of up to 1.5 MB, and a song that plays
 * changes a few numbers in each. Such a change is added here as one line, and whoever reads the
 * large file applies the lines to it. The large file itself is written only when [add] asks for it.
 *
 * The first line names the length, the time and the checksum of the large file. Changes are therefore
 * never applied to a file that holds them already or that was replaced. The checksum counts where the
 * time differs, because Android's transfer to another phone gives the files other times.
 *
 * For one thread at a time.
 */
internal class ChangeList(val file: File) {
    private val list = File(file.path + ".changes")

    /** The state of [file] that [list] was last seen to belong to, and how many lines it has. */
    private var known: String? = null
    private var lines = 0

    /** The changes since [file] was written, oldest first. A line that was cut off is left out. */
    fun read(): List<String> {
        known = null
        lines = 0
        val state = state() ?: return emptyList()
        if (!list.isFile) return emptyList()
        val stored = try {
            list.readText().split('\n').takeIf { belongs(it.first(), state) } ?: return emptyList()
        } catch (_: IOException) {
            return emptyList()
        }
        return stored.drop(1).filter { it.endsWith(END) }.map { it.dropLast(1) }.also {
            known = state
            lines = it.size
        }
    }

    /**
     * Adds [changes], each of them one line, and brings them to the storage. Returns false when the
     * large file has to be written as a whole instead: there is none yet, the list is full, or it
     * cannot be written.
     */
    fun add(changes: List<String>): Boolean {
        val state = state() ?: return false
        if (state != known || !list.isFile) read()
        val goesOn = state == known
        val before = if (goesOn) lines else 0
        if (before + changes.size > MOST_LINES || changes.any { '\n' in it }) return false
        return try {
            FileOutputStream(list, goesOn).use { out ->
                val added = changes.joinToString("") { "\n$it$END" }
                out.write((if (goesOn) added else "$state ${checksum()}$added").toByteArray())
                out.fd.sync()
            }
            known = state
            lines = before + changes.size
            true
        } catch (_: IOException) {
            false
        }
    }

    /** Whether [file] lacks changes that lie here. */
    fun isNotEmpty(): Boolean = list.exists() && read().isNotEmpty()

    /** To be called when [file] was written as a whole. */
    fun clear() {
        known = null
        list.delete()
    }

    private fun state(): String? = if (file.isFile) "${file.length()} ${file.lastModified()}" else null

    /** Whether the list with the first line [head] was begun for [file] as it is now. */
    private fun belongs(head: String, state: String): Boolean {
        val fields = head.split(' ')
        return fields.size == 3 && fields.first() == state.substringBefore(' ') && fields.last() == checksum().toString()
    }

    private fun checksum(): Long {
        val sum = CRC32()
        file.forEachBlock { block, size -> sum.update(block, 0, size) }
        return sum.value
    }

    companion object {
        /** So few that reading them takes no time beside the large file. */
        const val MOST_LINES = 100

        /** Ends each line, which shows that all of it was written. */
        private const val END = ';'
    }
}
