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
package com.music.spotui.cache

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener

/**
 * Reads files on the phone directly and every other address through the playback cache.
 *
 * A saved song is written again in place when its tags or lyrics change. The cache knows a file
 * only by its path, so it would join the bytes it kept of the earlier version with the new ones
 * and end the song at the earlier length. A file on the phone also gains nothing from a second copy.
 */
@OptIn(UnstableApi::class)
internal class SavedFileDataSource private constructor(
    private val files: DataSource,
    private val streams: DataSource,
) : DataSource {

    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        files.addTransferListener(transferListener)
        streams.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = if (onPhone(dataSpec.uri)) files else streams
        current = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(current).read(buffer, offset, length)

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty()

    override fun close() {
        val source = current ?: return
        current = null
        source.close()
    }

    private fun onPhone(uri: Uri): Boolean = Util.isLocalFileUri(uri) || uri.scheme == "content"

    /** Creates sources that read streams with [streams] and files on the phone without it. */
    class Factory(context: Context, private val streams: DataSource.Factory) : DataSource.Factory {
        private val files = DefaultDataSource.Factory(context)

        override fun createDataSource(): DataSource =
            SavedFileDataSource(files.createDataSource(), streams.createDataSource())
    }
}
