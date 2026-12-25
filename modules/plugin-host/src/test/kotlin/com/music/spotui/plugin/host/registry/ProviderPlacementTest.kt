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
package com.music.spotui.plugin.host.registry

import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks where a newly installed provider lands in saved play and download orders. */
class ProviderPlacementTest {

    private val direct = ProviderDefaults.DIRECT_ID
    private val youtube = ProviderDefaults.YOUTUBE_ID
    private val saavn = ProviderDefaults.JIOSAAVN_ID
    private val noteburner = ProviderDefaults.NOTEBURNER_ID

    @Test
    fun goesBetweenDirectAndYouTube() {
        val order = listOf(noteburner, direct, youtube)
        assertEquals(listOf(noteburner, direct, saavn, youtube), ProviderOrderingStore.placed(order, saavn, direct, youtube))
    }

    @Test
    fun followsDirectWhenYouTubeIsAboveItOrMissing() {
        assertEquals(listOf(youtube, direct, saavn), ProviderOrderingStore.placed(listOf(youtube, direct), saavn, direct, youtube))
        assertEquals(listOf(direct, saavn, noteburner), ProviderOrderingStore.placed(listOf(direct, noteburner), saavn, direct, youtube))
        assertEquals(listOf(noteburner, saavn, youtube), ProviderOrderingStore.placed(listOf(noteburner, youtube), saavn, direct, youtube))
        assertEquals(listOf(noteburner, saavn), ProviderOrderingStore.placed(listOf(noteburner), saavn, direct, youtube))
    }

    @Test
    fun changesOnlySavedOrdersThatLackIt() {
        val store = ProviderOrderingStore()
        store.setProviderOrder(ProviderCapability.STREAM, listOf(direct, youtube))
        store.setProviderOrder(ProviderCapability.STREAM, listOf(youtube, saavn, direct), "320")
        val changed = store.placeNewProvider(ProviderCapability.STREAM, saavn, direct, youtube, listOf("320", "lossless"))
        assertEquals(1, changed)
        assertEquals(listOf(direct, saavn, youtube), store.getPreferredOrder(ProviderCapability.STREAM))
        // The user's own arrangement stays as it was.
        assertEquals(listOf(youtube, saavn, direct), store.getPreferredOrder(ProviderCapability.STREAM, "320"))
        // A tier without its own saved order falls back to the capability-wide order.
        assertEquals(listOf(direct, saavn, youtube), store.getPreferredOrder(ProviderCapability.STREAM, "lossless"))
    }

    @Test
    fun seedPlacesItAfterDirectAndBeforeYouTubeAtTheStandardTiersOnly() {
        for (capability in listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)) {
            val seed = ProviderDefaults.seedFor(capability, "320")
            assert(seed.indexOf(saavn) > seed.indexOf(direct)) { "$capability $seed" }
            assertEquals(seed.indexOf(youtube) - 1, seed.indexOf(saavn))
            assert(saavn !in ProviderDefaults.seedFor(capability, "lossless")) { "$capability" }
        }
    }

    @Test
    fun theLosslessSeedsLeadWithTheSetupLosslessSourcesAndTheStandardSeedsDoNot() {
        val lead = listOf(
            ProviderDefaults.AK1RA_ID,
            ProviderDefaults.CYAN_ID,
            ProviderDefaults.LOSSLESS_FLAC_ID,
            ProviderDefaults.ARCOD_ID,
            ProviderDefaults.MONOCHROME_ID,
            ProviderDefaults.SPOTIFLAC_ID,
        )
        assertEquals(lead, ProviderDefaults.LOSSLESS_SEED)
        for (capability in listOf(ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)) {
            assertEquals(lead, ProviderDefaults.seedFor(capability, "lossless").take(lead.size))
            assertEquals(direct, ProviderDefaults.seedFor(capability, "320").first())
        }
    }
}
