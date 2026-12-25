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

package com.metrolist.spotify

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** An album is read whole: the catalog answers at most fifty of its songs at a time. */
class SpotifyAlbumPagesTest {
    private val defaultHooks = Spotify.hooks
    private val offsets = CopyOnWriteArrayList<Int>()

    @After
    fun tearDown() {
        Spotify.hooks = defaultHooks
    }

    @Test
    fun `an album of 136 songs has all of them in their order`() {
        answerAlbumOf(136)
        val album = runBlocking { Spotify.album("long") }.getOrThrow()
        assertEquals((1..136).map { "Song $it" }, album.tracks?.items?.map { it.name })
        assertEquals(136, album.totalTracks)
        assertEquals(listOf(0, 50, 100), offsets.sorted())
    }

    @Test
    fun `an album of up to fifty songs takes one request`() {
        answerAlbumOf(50)
        assertEquals(50, runBlocking { Spotify.album("short") }.getOrThrow().tracks?.items?.size)
        assertEquals(listOf(0), offsets.toList())
    }

    @Test
    fun `an album whose second part fails is not given as a whole one`() {
        answerAlbumOf(60, failFrom = 50)
        assertTrue(runBlocking { Spotify.album("cut") }.isFailure)
    }

    private fun answerAlbumOf(songs: Int, failFrom: Int = Int.MAX_VALUE) {
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                assertEquals("getAlbum", operationName)
                val offset = variables.getValue("offset").jsonPrimitive.int
                val limit = variables.getValue("limit").jsonPrimitive.int
                offsets += offset
                if (offset >= failFrom) throw java.io.IOException("connection lost")
                val items = (offset + 1..minOf(offset + limit, songs)).joinToString(",") {
                    """{"track":{"uri":"spotify:track:${"%022d".format(it)}","name":"Song $it"}}"""
                }
                return Json.parseToJsonElement(
                    """{"data":{"albumUnion":{"name":"Album","tracksV2":{"totalCount":$songs,"items":[$items]}}}}""",
                ).jsonObject
            }
        }
    }
}
