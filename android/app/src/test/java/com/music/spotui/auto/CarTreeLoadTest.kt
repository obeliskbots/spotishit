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

package com.music.spotui.auto

import com.music.spotui.data.api.Response
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarTreeLoadTest {
    @Test
    fun theStoredListIsShownWhenItsRefreshTakesTooLong() = runBlocking {
        val library = flow {
            emit(Response.Success(listOf("stored")))
            awaitCancellation()
        }
        assertEquals(listOf("stored"), lastSuccess(library, withinMs = 50))
    }

    @Test
    fun theLastListOfAFlowIsReturned() = runBlocking {
        val pages = flow {
            emit(Response.Loading())
            emit(Response.Success(listOf(1)))
            emit(Response.Success(listOf(1, 2)))
        }
        assertEquals(listOf(1, 2), lastSuccess(pages))
        assertNull(lastSuccess(flow<Response<Int>> { emit(Response.Error("no")) }, withinMs = 50))
    }
}
