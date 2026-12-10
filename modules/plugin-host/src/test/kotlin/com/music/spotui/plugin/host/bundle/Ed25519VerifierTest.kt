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
package com.music.spotui.plugin.host.bundle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [Ed25519Verifier] against official RFC 8032 Section 7.1 test vectors.
 */
class Ed25519VerifierTest {

    @Test
    fun rfc8032Vector1EmptyMessageVerifies() {
        val pk = Ed25519Verifier.hexToBytes(
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
        )!!
        val sig = Ed25519Verifier.hexToBytes(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )!!
        assertTrue(Ed25519Verifier.verify(ByteArray(0), sig, pk))

        // Flip one bit in signature -> must fail.
        val badSig = sig.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        assertFalse(Ed25519Verifier.verify(ByteArray(0), badSig, pk))

        // Non-empty message -> must fail.
        assertFalse(Ed25519Verifier.verify(byteArrayOf(0x00), sig, pk))
    }

    @Test
    fun rfc8032Vector2SingleByteVerifies() {
        val pk = Ed25519Verifier.hexToBytes(
            "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
        )!!
        val msg = Ed25519Verifier.hexToBytes("72")!!
        val sig = Ed25519Verifier.hexToBytes(
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        )!!
        assertTrue(Ed25519Verifier.verify(msg, sig, pk))

        val wrongPk = Ed25519Verifier.hexToBytes(
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
        )!!
        assertFalse(Ed25519Verifier.verify(msg, sig, wrongPk))
    }
}
