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

package com.music.spotui.net

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Remembers where a server sent the requests for an address, so the next request for it goes
 * there at once. Media is read in many ranges of one address; a server that answers each of them
 * with the same redirect, and closes its connection, otherwise costs two connections per range.
 * When the remembered address does not deliver, the original one is asked again.
 */
internal class KnownRedirects : Interceptor {
    private val targets = object : LinkedHashMap<HttpUrl, HttpUrl>(MAX_KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<HttpUrl, HttpUrl>?): Boolean = size > MAX_KEPT
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val address = request.url
        val known = synchronized(targets) { targets[address] }
        if (known != null) {
            val answer = try {
                chain.proceed(request.newBuilder().url(known).build())
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
                null
            }
            if (answer != null && answer.isSuccessful) return answer.also { keep(address, it) }
            answer?.close()
            synchronized(targets) { targets.remove(address) }
        }
        return chain.proceed(request).also { keep(address, it) }
    }

    private fun keep(address: HttpUrl, answer: Response) {
        val target = answer.request.url
        if (answer.isSuccessful && target != address) synchronized(targets) { targets[address] = target }
    }

    private companion object {
        const val MAX_KEPT = 64
    }
}
