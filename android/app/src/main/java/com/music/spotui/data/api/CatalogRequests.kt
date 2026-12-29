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


package com.music.spotui.data.api

import android.content.Context
import android.os.SystemClock
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPaging
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkQualityEngine
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

private const val TOKEN_WAIT_MS = 8_000L

/** Whether the token of the signed-in account is ready within the time a page waits for it. */
internal suspend fun hasAccountToken(context: Context): Boolean =
    withTimeoutOrNull(TOKEN_WAIT_MS) { SpotifyTokenProvider.ensureToken(context) } == true

/** Like [hasAccountToken], for requests that also work without an account. */
internal suspend fun hasCatalogToken(context: Context): Boolean =
    withTimeoutOrNull(TOKEN_WAIT_MS) { SpotifyTokenProvider.ensurePublicCatalogToken(context) } == true

/** Shows the copy an earlier visit left, or that the page is loading when there is none. */
internal suspend fun <T> FlowCollector<Response<T>>.emitHeld(held: T?) =
    emit(if (held != null) Response.Success(held) else Response.Loading())

/**
 * Sends one catalog request and tells the connection notice how long the answer took. The request is
 * given up when no data arrives for a time that suits the connection; a slow answer is waited for.
 */
internal suspend fun <T> catalogRequest(context: Context, request: suspend () -> Result<T>): Result<T> {
    if (NetworkNotice.isOffline(context)) return Result.failure(IOException("Internet unavailable"))
    val started = SystemClock.elapsedRealtime()
    val quietMs = if (NetworkNotice.isPoorOrOffline(context)) 5_000L else 10_000L
    val result = Spotify.whileDataArrives(quietMs) { request() }
    if (result == null) {
        NetworkNotice.recordTimeout("library")
        return Result.failure(SocketTimeoutException("The connection took too long"))
    }
    val elapsed = SystemClock.elapsedRealtime() - started
    if (result.isSuccess) {
        if (elapsed >= NetworkQualityEngine.DEFAULT_SLOW_FIRST_BYTE_MS) {
            NetworkNotice.recordSlowFirstBytes("library", elapsed)
        } else if (elapsed < NetworkQualityEngine.DEFAULT_HEALTHY_TRANSFER_MS) {
            NetworkNotice.recordHealthyTransfer("library", elapsed)
        }
    }
    return result
}

/** The items of all pages that [fetch] gives, or a failure when one of them is missing or incomplete. */
internal suspend fun <T> fetchAllPages(fetch: suspend (offset: Int) -> Result<SpotifyPaging<T>>): Result<List<T>> {
    val first: SpotifyPaging<T> = try {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        fetch(0).getOrThrow()
    } catch (error: Throwable) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (error is kotlinx.coroutines.CancellationException) throw error
        return Result.failure(error)
    }
    if (first.total > 0 && first.consumedRows == 0) {
        return Result.failure(IllegalStateException("Spotify returned an incomplete first page"))
    }
    val items = first.items.toMutableList()
    var offset = first.nextOffset
    while (offset < first.total) {
        val page: SpotifyPaging<T> = try {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            fetch(offset).getOrThrow()
        } catch (error: Throwable) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (error is kotlinx.coroutines.CancellationException) throw error
            return Result.failure(error)
        }
        val next = page.nextOffset
        if (page.consumedRows == 0 || next <= offset) {
            return Result.failure(IllegalStateException("Spotify returned an incomplete page at offset $offset"))
        }
        items += page.items
        offset = next
    }
    kotlinx.coroutines.currentCoroutineContext().ensureActive()
    return Result.success(items)
}

/** The rows of Spotify's list this page accounts for, also those without an item in them. */
internal val SpotifyPaging<*>.consumedRows: Int get() = consumedCount.takeIf { it > 0 } ?: items.size

/** Where the next page starts. */
internal val SpotifyPaging<*>.nextOffset: Int get() = offset + consumedRows
