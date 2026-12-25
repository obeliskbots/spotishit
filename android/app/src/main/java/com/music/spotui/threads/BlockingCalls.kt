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

package com.music.spotui.threads

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Lets Java code on a background thread wait for a suspend function. Never call it on the main
 * thread.
 */
internal object BlockingCalls {
    private val requests = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The answer of [request]. Throws what the request throws, and a timeout after [timeoutMs].
     * The request itself then still finishes, so a value it stores is there for the next caller.
     */
    fun <T> await(timeoutMs: Long, request: suspend () -> T): T {
        val answer = requests.async { request() }
        return runBlocking { withTimeout(timeoutMs) { answer.await() } }
    }

    /** The answer of [request], or null when it fails or takes longer than [timeoutMs]. */
    fun <T> awaitOrNull(timeoutMs: Long, request: suspend () -> T): T? =
        runCatching { await(timeoutMs, request) }.getOrNull()
}
