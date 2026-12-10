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
package com.music.spotui.plugin.host.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec

/** Reads a cached prefix by absolute position, then opens upstream at the first unread byte. */
@OptIn(UnstableApi::class)
internal class IntroPrefixDataSource(
    private val upstream: DataSource,
    private val prefixLength: Long,
    private val contentLength: Long,
    private val readPrefix: (ByteArray, Int, Int, Long) -> Int,
) : BaseDataSource(false) {
    private var spec: DataSpec? = null
    private var offset = 0L
    private var remaining = 0L
    private var usingPrefix = false
    private var upstreamOpened = false
    private var localTransfer = false

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        offset = dataSpec.position
        remaining = dataSpec.length
        usingPrefix = offset < prefixLength && dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET
        if (!usingPrefix) return openUpstream()

        transferInitializing(dataSpec)
        localTransfer = true
        transferStarted(dataSpec)
        return when {
            remaining != C.LENGTH_UNSET.toLong() -> remaining
            contentLength >= prefixLength -> contentLength - offset
            else -> C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (usingPrefix && this.offset < prefixLength) {
            val wanted = minOf(prefixLength - this.offset, length.toLong(),
                if (remaining < 0) Long.MAX_VALUE else remaining).toInt()
            val count = readPrefix(buffer, offset, wanted, this.offset)
            if (count > 0) {
                this.offset += count
                if (remaining >= 0) remaining -= count
                bytesTransferred(count)
                return count
            }
        }
        if (!upstreamOpened) openUpstream()
        return upstream.read(buffer, offset, length)
    }

    private fun openUpstream(): Long {
        usingPrefix = false
        endLocalTransfer()
        upstreamOpened = true
        android.util.Log.d("IntroPrefix", "openUpstream offset=$offset remaining=$remaining prefix=$prefixLength")
        return upstream.open(checkNotNull(spec).buildUpon().setPosition(offset).setLength(remaining).build())
    }

    override fun getUri(): Uri? = if (upstreamOpened) upstream.uri else spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (upstreamOpened) upstream.responseHeaders else emptyMap()

    override fun close() {
        try {
            if (upstreamOpened) upstream.close()
        } finally {
            upstreamOpened = false
            spec = null
            endLocalTransfer()
        }
    }

    private fun endLocalTransfer() {
        if (localTransfer) {
            localTransfer = false
            transferEnded()
        }
    }
}
