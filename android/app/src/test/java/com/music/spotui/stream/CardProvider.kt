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

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/**
 * An SD card for tests: a document provider with the authority of Android's own storage whose folder
 * "Music" lies in a folder of the computer. As on exFAT, some characters are not allowed in names. The
 * card can be taken [out], be [full], lose bytes ([cut]) or refuse to [rename].
 */
class CardProvider : DocumentsProvider() {
    var out = false
    var full = false
    var cut = false
    var renames = true
    var writable = true

    /** Runs after a file was made and before its address is told. */
    var made: () -> Unit = {}

    /** Runs before a file is opened. */
    var opening: () -> Unit = {}
    lateinit var root: File
    val music get() = File(root, "Music")
    val names get() = music.list().orEmpty().sorted()

    override fun onCreate() = true

    private fun file(id: String): File {
        if (out) throw FileNotFoundException("No card")
        return File(root, id.substringAfter(':'))
    }

    private fun id(file: File) = "$CARD:" + file.relativeTo(root).invariantSeparatorsPath

    private fun MatrixCursor.add(file: File) {
        if (!file.exists()) throw FileNotFoundException(file.name)
        val row = newRow()
        for (column in columnNames) row.add(
            column,
            when (column) {
                Document.COLUMN_DOCUMENT_ID -> id(file)
                Document.COLUMN_DISPLAY_NAME -> file.name
                Document.COLUMN_SIZE -> file.length()
                Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                Document.COLUMN_FLAGS -> if (writable) Document.FLAG_DIR_SUPPORTS_CREATE else 0
                Document.COLUMN_MIME_TYPE -> if (file.isDirectory) Document.MIME_TYPE_DIR else "audio/flac"
                else -> null
            },
        )
    }

    private fun table(columns: Array<out String>?) =
        MatrixCursor(columns ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE))

    override fun queryRoots(columns: Array<out String>?): Cursor = MatrixCursor(columns ?: arrayOf(Root.COLUMN_ROOT_ID))

    override fun queryDocument(id: String, columns: Array<out String>?): Cursor = table(columns).apply { add(file(id)) }

    override fun queryChildDocuments(id: String, columns: Array<out String>?, order: String?): Cursor =
        table(columns).apply { file(id).listFiles().orEmpty().forEach { add(it) } }

    override fun isChildDocument(parent: String, id: String) = id.startsWith(parent)

    override fun createDocument(parent: String, type: String, name: String): String {
        check(name.none { it in "\"*/:<>?\\|" }) { "exFAT refuses $name" }
        val folder = file(parent)
        // Like Android's storage, a taken name gets a number.
        val base = name.substringBeforeLast('.')
        val end = name.substringAfterLast('.')
        val file = generateSequence(0) { it + 1 }.map { File(folder, if (it == 0) name else "$base ($it).$end") }.first { !it.exists() }
        file.createNewFile()
        made()
        return id(file)
    }

    override fun renameDocument(id: String, name: String): String {
        if (!renames) throw UnsupportedOperationException("Rename not supported")
        val from = file(id)
        val base = name.substringBeforeLast('.')
        val end = name.substringAfterLast('.')
        val to = generateSequence(0) { it + 1 }.map { File(from.parentFile, if (it == 0) name else "$base ($it).$end") }.first { !it.exists() }
        check(from.renameTo(to))
        return id(to)
    }

    override fun deleteDocument(id: String) {
        if (!file(id).delete()) throw FileNotFoundException(id)
    }

    override fun openDocument(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = file(id)
        if (!file.exists()) throw FileNotFoundException(id)
        opening()
        if (mode == "r") {
            if (cut && file.length() > 1) java.io.RandomAccessFile(file, "rw").use { it.setLength(file.length() / 2) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        if (full) throw FileNotFoundException("No space left on device")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    companion object {
        private const val AUTHORITY = "com.android.externalstorage.documents"
        private const val CARD = "1A2B-3C4D"

        /** The folder "Music" of the card, as the folder picker names it. */
        val TREE: Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "$CARD:Music")

        /** Puts a card in whose files lie in [root]. */
        fun insert(root: File): CardProvider {
            val info = ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = "android.permission.MANAGE_DOCUMENTS"
            }
            val card = Robolectric.buildContentProvider(CardProvider::class.java).create(info).get()
            card.root = root
            card.music.mkdirs()
            return card
        }
    }
}
