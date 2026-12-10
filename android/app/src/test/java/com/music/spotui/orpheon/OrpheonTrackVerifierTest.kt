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
package com.music.spotui.orpheon

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [OrpheonTrackVerifier] FLAC header parsing and Spotify track verification. */
class OrpheonTrackVerifierTest {

    @Test
    fun parsesFlacHeaderAndValidatesMatchingSpotifyMetadata() {
        val bytes = buildFlacHeader(
            sampleRate = 44_100,
            channels = 2,
            bitsPerSample = 16,
            totalSamples = 44_100L * 200L, // 200 seconds = 200_000 ms
            isrc = "USRC17607839",
        )
        val parsed = OrpheonTrackVerifier.parseFlacHeader(bytes)
        assertNotNull(parsed)
        assertEquals(44_100, parsed!!.sampleRateHz)
        assertEquals(2, parsed.channels)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(200_000L, parsed.durationMs)
        assertEquals("USRC17607839", parsed.isrc)
        assertEquals(bytes.size, parsed.audioDataOffset)
        assertNull(OrpheonTrackVerifier.verifyFlacHeader(parsed, expectedDurationMs = 201_500L, expectedIsrc = "USRC17607839"))
    }

    @Test
    fun tracksFlacAudioDataOffsetPastLargePictureMetadataBlock() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
        // STREAMINFO (not last, 34 bytes)
        out.write(0x00)
        out.write(0)
        out.write(0)
        out.write(34)
        val streamInfo = ByteArray(34)
        val packed = ((44_100L and 0xFFFFFL) shl 44) or
            ((1L and 0x7L) shl 41) or
            ((15L and 0x1FL) shl 36) or
            ((44_100L * 180L) and 0xFFFFFFFFFL)
        for (i in 0 until 8) {
            streamInfo[10 + i] = ((packed ushr (56 - i * 8)) and 0xffL).toByte()
        }
        out.write(streamInfo)
        // PICTURE block (last, declared length 900_000 bytes, truncated in probe buffer)
        val pictureLength = 900_000
        out.write(0x86) // last block + PICTURE (type 6)
        out.write((pictureLength ushr 16) and 0xff)
        out.write((pictureLength ushr 8) and 0xff)
        out.write(pictureLength and 0xff)
        out.write(ByteArray(128))
        val parsed = OrpheonTrackVerifier.parseFlacHeader(out.toByteArray())
        assertNotNull(parsed)
        assertEquals(4 + 4 + 34 + 4 + pictureLength, parsed!!.audioDataOffset)
    }

    @Test
    fun rejectsMismatchedIsrc() {
        val bytes = buildFlacHeader(
            sampleRate = 96_000,
            channels = 2,
            bitsPerSample = 24,
            totalSamples = 96_000L * 180L,
            isrc = "GBAYE0601498",
        )
        val parsed = OrpheonTrackVerifier.parseFlacHeader(bytes)!!
        val reason = OrpheonTrackVerifier.verifyFlacHeader(parsed, expectedDurationMs = 180_000L, expectedIsrc = "USRC17607839")
        assertNotNull(reason)
        assertTrue(reason!!.contains("ISRC"))
    }

    @Test
    fun rejectsMismatchedDuration() {
        val bytes = buildFlacHeader(
            sampleRate = 44_100,
            channels = 2,
            bitsPerSample = 16,
            totalSamples = 44_100L * 30L, // 30s preview
            isrc = "",
        )
        val parsed = OrpheonTrackVerifier.parseFlacHeader(bytes)!!
        val reason = OrpheonTrackVerifier.verifyFlacHeader(parsed, expectedDurationMs = 210_000L, expectedIsrc = "USRC17607839")
        assertNotNull(reason)
        assertTrue(reason!!.contains("duration"))
    }

    @Test
    fun jsToKotlinConvertsRhinoConsStringToJavaString() {
        val cons = org.mozilla.javascript.ConsString("https://tracks.monochrome.st", "/search/tracks?q=test")
        val converted = jsToKotlin(cons)
        assertTrue(converted is String)
        assertEquals("https://tracks.monochrome.st/search/tracks?q=test", converted)
    }

    @Test
    fun hookAbortedErrorUnwindsThroughRhinoJsTryCatch() {
        val cx = org.mozilla.javascript.Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope = cx.initStandardObjects()
            var continuedAfterCatch = false
            val abortFn = object : org.mozilla.javascript.BaseFunction(scope, scope) {
                override fun call(
                    cx: org.mozilla.javascript.Context,
                    scope: org.mozilla.javascript.Scriptable,
                    thisObj: org.mozilla.javascript.Scriptable,
                    args: Array<out Any?>,
                ): Any? {
                    throw OrpheonEngine.HookAbortedError()
                }
            }
            val markerFn = object : org.mozilla.javascript.BaseFunction(scope, scope) {
                override fun call(
                    cx: org.mozilla.javascript.Context,
                    scope: org.mozilla.javascript.Scriptable,
                    thisObj: org.mozilla.javascript.Scriptable,
                    args: Array<out Any?>,
                ): Any? {
                    continuedAfterCatch = true
                    return null
                }
            }
            org.mozilla.javascript.ScriptableObject.putProperty(scope, "abortCall", abortFn)
            org.mozilla.javascript.ScriptableObject.putProperty(scope, "markFallback", markerFn)
            var unwound = false
            try {
                cx.evaluateString(
                    scope,
                    "try { abortCall(); } catch (e) { markFallback(); }",
                    "abort-test",
                    1,
                    null,
                )
            } catch (_: OrpheonEngine.HookAbortedError) {
                unwound = true
            }
            assertTrue("HookAbortedError must unwind out of JS try/catch", unwound)
            assertEquals("JS catch block must not run fallback calls after abort", false, continuedAfterCatch)
        } finally {
            org.mozilla.javascript.Context.exit()
        }
    }

    @Test
    fun transientRejectionsAreNotCatalogMisses() {
        assertEquals(true, OrpheonProvider.isTransientRejection("HTTP 403"))
        assertEquals(true, OrpheonProvider.isTransientRejection("probe failed: timeout"))
        assertEquals(true, OrpheonProvider.isTransientRejection("empty response body"))
        assertEquals(true, OrpheonProvider.isTransientRejection("unexpected content-type text/html"))
        assertEquals(false, OrpheonProvider.isTransientRejection("duration differs by 41 s"))
        assertEquals(false, OrpheonProvider.isTransientRejection("invalid FLAC header"))
        assertEquals(false, OrpheonProvider.isTransientRejection("ISRC USRC11700001 differs"))
    }

    @Test
    fun circuitBreakerSkipsInteractiveOnlyWhileCooldownIsOpen() {
        assertEquals(120_000L, OrpheonProvider.circuitCooldownForTrip(1))
        assertEquals(300_000L, OrpheonProvider.circuitCooldownForTrip(2))
        assertEquals(900_000L, OrpheonProvider.circuitCooldownForTrip(3))
        assertEquals(1_800_000L, OrpheonProvider.circuitCooldownForTrip(4))
        assertEquals(1_800_000L, OrpheonProvider.circuitCooldownForTrip(9))

        // Healthy provider runs interactive lookups normally.
        assertEquals(
            false,
            OrpheonProvider.shouldSkipInteractiveForCircuit(
                pinned = false,
                nowMs = 1_000L,
                circuitOpenUntilMs = 0L,
                consecutiveMisses = 2,
            ),
        )
        // A tripped provider is skipped while its cooldown is open...
        assertEquals(
            true,
            OrpheonProvider.shouldSkipInteractiveForCircuit(
                pinned = false,
                nowMs = 100_000L,
                circuitOpenUntilMs = 121_000L,
                consecutiveMisses = OrpheonProvider.CIRCUIT_BREAKER_THRESHOLD,
            ),
        )
        // ...and asked again as a trial once the cooldown has ended.
        assertEquals(
            false,
            OrpheonProvider.shouldSkipInteractiveForCircuit(
                pinned = false,
                nowMs = 500_000L,
                circuitOpenUntilMs = 121_000L,
                consecutiveMisses = OrpheonProvider.CIRCUIT_BREAKER_THRESHOLD,
            ),
        )
        // Pinned tracks still query the pinned provider directly.
        assertEquals(
            false,
            OrpheonProvider.shouldSkipInteractiveForCircuit(
                pinned = true,
                nowMs = 10_000L,
                circuitOpenUntilMs = 121_000L,
                consecutiveMisses = OrpheonProvider.CIRCUIT_BREAKER_THRESHOLD,
            ),
        )
    }

    private fun buildFlacHeader(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        totalSamples: Long,
        isrc: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
        val hasVorbis = isrc.isNotEmpty()
        // STREAMINFO block (type 0, length 34)
        out.write(if (hasVorbis) 0x00 else 0x80)
        out.write(0)
        out.write(0)
        out.write(34)
        val streamInfo = ByteArray(34)
        val packed = ((sampleRate.toLong() and 0xFFFFFL) shl 44) or
            (((channels - 1).toLong() and 0x7L) shl 41) or
            (((bitsPerSample - 1).toLong() and 0x1FL) shl 36) or
            (totalSamples and 0xFFFFFFFFFL)
        for (i in 0 until 8) {
            streamInfo[10 + i] = ((packed ushr (56 - i * 8)) and 0xffL).toByte()
        }
        out.write(streamInfo)
        if (hasVorbis) {
            val vc = ByteArrayOutputStream()
            val vendor = "spotishit".toByteArray(StandardCharsets.UTF_8)
            writeLeInt(vc, vendor.size)
            vc.write(vendor)
            writeLeInt(vc, 1)
            val tag = "ISRC=$isrc".toByteArray(StandardCharsets.UTF_8)
            writeLeInt(vc, tag.size)
            vc.write(tag)
            val vcBytes = vc.toByteArray()
            out.write(0x84) // last block + VORBIS_COMMENT (type 4)
            out.write((vcBytes.size ushr 16) and 0xff)
            out.write((vcBytes.size ushr 8) and 0xff)
            out.write(vcBytes.size and 0xff)
            out.write(vcBytes)
        }
        return out.toByteArray()
    }

    private fun writeLeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff)
        out.write((value ushr 8) and 0xff)
        out.write((value ushr 16) and 0xff)
        out.write((value ushr 24) and 0xff)
    }
}
