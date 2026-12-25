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

package com.music.spotui.tvsync

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic helpers for Spotishit Mobile and Spotishit TV pairing, authenticated LAN
 * requests, and AES-256-GCM encryption of synced configuration and session payloads.
 */
object TvSyncCrypto {

    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 10_000
    private const val KEY_BITS = 256
    private const val MAX_CLOCK_SKEW_SECONDS = 180L

    private val random = SecureRandom()

    /** Generates a 6-digit numeric pairing code (000000..999999). */
    fun generatePairingCode(): String {
        val number = random.nextInt(1_000_000)
        return String.format(java.util.Locale.ROOT, "%06d", number)
    }

    /** The digits of a user-entered pairing code as 0 to 9, whatever digits the keyboard writes. */
    fun normalizeCode(raw: String): String =
        raw.filter { it.isDigit() }.map { it.digitToInt() }.joinToString("")

    /** Returns [length] cryptographically random bytes. */
    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { random.nextBytes(it) }

    /** URL-safe Base64 encoding without padding. */
    fun encodeBase64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Decodes URL-safe or standard Base64. */
    fun decodeBase64Url(text: String): ByteArray = try {
        Base64.getUrlDecoder().decode(text.trim())
    } catch (_: IllegalArgumentException) {
        Base64.getDecoder().decode(text.trim())
    }

    /**
     * Derives a 256-bit symmetric key from a high-entropy pairing secret and domain [purpose].
     */
    fun deriveKeyFromSecret(secret: ByteArray, purpose: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("spotishit-tv-sync-v1:".toByteArray(StandardCharsets.UTF_8))
        digest.update(purpose.toByteArray(StandardCharsets.UTF_8))
        digest.update(0)
        digest.update(secret)
        return digest.digest()
    }

    /**
     * Derives a 256-bit key from a 6-digit pairing [code] and per-session [salt] for code-entry
     * pairing over the local network.
     */
    fun deriveKeyFromCode(code: String, salt: ByteArray): ByteArray {
        val normalized = normalizeCode(code)
        val spec = PBEKeySpec(normalized.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    /**
     * Non-reversible discovery fingerprint of a pairing [code] with [salt] so a mobile client can
     * identify which discovered TV matches the code without exposing the code on UDP broadcasts.
     */
    fun codeDiscoveryHash(code: String, salt: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("spotishit-code-id-v1:".toByteArray(StandardCharsets.UTF_8))
        digest.update(salt)
        digest.update(normalizeCode(code).toByteArray(StandardCharsets.UTF_8))
        return digest.digest().take(12).joinToString("") { "%02x".format(it) }
    }

    /** Encrypts [plaintext] using AES-256-GCM and prepends the 12-byte random IV. */
    fun encryptAesGcm(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(key.size == 32) { "Expected 32-byte AES-256 key" }
        val iv = randomBytes(GCM_IV_BYTES)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(iv.size + ciphertext.size)
            .put(iv)
            .put(ciphertext)
            .array()
    }

    /** Decrypts an AES-256-GCM blob produced by [encryptAesGcm]. */
    fun decryptAesGcm(key: ByteArray, blob: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(key.size == 32) { "Expected 32-byte AES-256 key" }
        require(blob.size > GCM_IV_BYTES + 16) { "Encrypted payload is truncated" }
        val iv = blob.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = blob.copyOfRange(GCM_IV_BYTES, blob.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    /** Computes a lowercase hex HMAC-SHA256 tag over [message]. */
    fun hmacSha256Hex(key: ByteArray, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val tag = mac.doFinal(message.toByteArray(StandardCharsets.UTF_8))
        return tag.joinToString("") { "%02x".format(it) }
    }

    /** Signs a LAN HTTP request line and timestamp with the shared pairing key. */
    fun signRequest(key: ByteArray, method: String, pathAndQuery: String, timestampSec: Long): String =
        hmacSha256Hex(key, "${method.uppercase(java.util.Locale.ROOT)}\n$pathAndQuery\n$timestampSec")

    /** Verifies a LAN HTTP request signature within [MAX_CLOCK_SKEW_SECONDS]. */
    fun verifyRequest(
        key: ByteArray,
        method: String,
        pathAndQuery: String,
        timestampSec: Long,
        providedHex: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): Boolean {
        if (!isTimely(timestampSec, nowSec)) return false
        val expected = signRequest(key, method, pathAndQuery, timestampSec)
        return constantTimeEquals(expected, providedHex.trim().lowercase(java.util.Locale.ROOT))
    }

    /** Whether a request signed at [timestampSec] is recent enough to be answered at [nowSec]. */
    fun isTimely(timestampSec: Long, nowSec: Long = System.currentTimeMillis() / 1000L): Boolean =
        kotlin.math.abs(nowSec - timestampSec) <= MAX_CLOCK_SKEW_SECONDS

    /** Constant-time string comparison for MAC and token verification. */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(StandardCharsets.UTF_8)
        val bb = b.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(ab, bb)
    }
}
