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

package com.music.spotui.stream

import android.content.Context
import com.music.spotui.text.LanguageFile
import com.music.spotui.text.TextCoder
import java.io.File
import org.json.JSONObject

/** The language tables as they stand in the sources, because unit tests run without the app's assets. */
internal object SourceLanguageTables {
    private val folder = listOf("src/main/assets/lang", "app/src/main/assets/lang").map(::File).first { it.isDirectory }

    /** The languages that have a table. */
    val tags: List<String> = folder.listFiles().orEmpty().map { it.nameWithoutExtension }.sorted()

    /** The table of [tag]: English text to translation. */
    fun read(tag: String): Map<String, String> {
        val table = JSONObject(File(folder, "$tag.json").readText())
        return table.keys().asSequence().associateWith(table::getString)
    }

    /** The table of [texts], from English text to translation. */
    fun of(texts: Map<String, String>): TextTable {
        return TextTable(list(texts.keys).toByteArray(), LanguageFile.inOwnAlphabet(list(texts.values)))
    }

    /** Runs [block] with the app in the language [tag], for tests of other packages. */
    fun inLanguage(context: Context, tag: String, block: () -> Unit) {
        val bundled = Lang.bundledTable
        Lang.bundledTable = Lang.TableReader { _, name -> of(read(name)) }
        try {
            Lang.load(context, tag)
            block()
        } finally {
            Lang.load(context, Lang.DEFAULT)
            Lang.bundledTable = bundled
        }
    }

    /** [texts] as one list, in which the build and the app pass them on. */
    fun list(texts: Collection<String>): String = texts.joinToString(TextCoder.BETWEEN.toString())
}
