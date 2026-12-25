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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/** The next request for an address goes where the server sent the last one. */
class KnownRedirectsTest {
    private val address = "https://near.example.invalid/file?id=1".toHttpUrl()
    private val target = "https://far.example.invalid/file?id=1&moved=1".toHttpUrl()

    /** Stands for the network: [near] sends every request to [far]. */
    private val asked = mutableListOf<HttpUrl>()
    private var far: () -> Int = { 206 }
    private val network = Interceptor { chain ->
        val request = chain.request()
        asked += request.url
        val served = if (request.url == address) request.newBuilder().url(target).build().also { asked += target } else request
        Response.Builder().request(served).protocol(Protocol.HTTP_1_1).code(far()).message("").body("x".toResponseBody()).build()
    }
    private val client = OkHttpClient.Builder().addInterceptor(KnownRedirects()).addInterceptor(network).build()

    private fun ask(): Int = client.newCall(Request.Builder().url(address).build()).execute().use { it.code }

    @Test
    fun aKnownTargetIsAskedAtOnce() {
        assertEquals(206, ask())
        assertEquals(206, ask())
        assertEquals(listOf(address, target, target), asked)
    }

    @Test
    fun aTargetThatNoLongerDeliversIsForgotten() {
        ask()
        asked.clear()
        val answers = ArrayDeque(listOf(403, 206, 206))
        far = { answers.removeFirst() }
        assertEquals(206, ask())
        assertEquals(206, ask())
        assertEquals("the address itself is asked again", listOf(target, address, target, target), asked)
    }

    @Test
    fun aTargetThatCannotBeReachedIsForgotten() {
        ask()
        asked.clear()
        var first = true
        far = { if (first) { first = false; throw IOException("unreachable") } else 206 }
        assertEquals(206, ask())
        assertEquals(listOf(target, address, target), asked)
    }

    @Test
    fun aRefusedAddressIsNotRemembered() {
        far = { 403 }
        assertEquals(403, ask())
        assertEquals(403, ask())
        assertEquals(listOf(address, target, address, target), asked)
    }
}
