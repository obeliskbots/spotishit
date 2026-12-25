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

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Unit tests for Spotishit TV pairing cryptography, LAN HTTP range streaming, download catalog
 * key normalization, and sync snapshot serialization.
 */
class TvSyncCryptoAndProtocolTest {

    @Test
    fun aTypedPairingCodeMayHoldSpacesAndDashes() {
        val code = TvSyncCrypto.generatePairingCode()
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
        assertEquals(code, TvSyncCrypto.normalizeCode(" ${code.take(3)}-${code.drop(3)} "))
        assertEquals("405613", TvSyncCrypto.normalizeCode("٤٠٥ ٦١٣"))
    }

    @Test
    fun aesGcmRoundTripAndTamperRejection() {
        val secret = TvSyncCrypto.randomBytes(24)
        val key = TvSyncCrypto.deriveKeyFromSecret(secret, "pair-commit")
        val plain = "spotishit-tv-sync-secret-payload".toByteArray(StandardCharsets.UTF_8)

        val encrypted = TvSyncCrypto.encryptAesGcm(key, plain)
        assertTrue(encrypted.size > plain.size + 16)
        val decrypted = TvSyncCrypto.decryptAesGcm(key, encrypted)
        assertArrayEquals(plain, decrypted)

        // Flipping one ciphertext byte must fail GCM authentication.
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        val failed = runCatching { TvSyncCrypto.decryptAesGcm(key, tampered) }.isFailure
        assertTrue(failed)
    }

    @Test
    fun sixDigitCodeKeyDerivationAndDiscoveryHash() {
        val salt = TvSyncCrypto.randomBytes(16)
        val keyA = TvSyncCrypto.deriveKeyFromCode("482 917", salt)
        val keyB = TvSyncCrypto.deriveKeyFromCode("482917", salt)
        val keyWrong = TvSyncCrypto.deriveKeyFromCode("482918", salt)
        assertArrayEquals(keyA, keyB)
        assertFalse(keyA.contentEquals(keyWrong))

        val hashA = TvSyncCrypto.codeDiscoveryHash("482 917", salt)
        val hashB = TvSyncCrypto.codeDiscoveryHash("482917", salt)
        val hashWrong = TvSyncCrypto.codeDiscoveryHash("482918", salt)
        assertEquals(hashA, hashB)
        assertNotEquals(hashA, hashWrong)
    }

    @Test
    fun hmacRequestSigningChecksSkewAndIntegrity() {
        val key = TvSyncCrypto.randomBytes(32)
        val now = 1_800_000_000L
        val sig = TvSyncCrypto.signRequest(key, "GET", "/v1/downloads/file?spotifyId=abc", now)

        assertTrue(TvSyncCrypto.verifyRequest(key, "GET", "/v1/downloads/file?spotifyId=abc", now, sig, now + 10L))
        assertFalse(TvSyncCrypto.verifyRequest(key, "POST", "/v1/downloads/file?spotifyId=abc", now, sig, now + 10L))
        assertFalse(TvSyncCrypto.verifyRequest(key, "GET", "/v1/downloads/file?spotifyId=xyz", now, sig, now + 10L))
        assertFalse(TvSyncCrypto.verifyRequest(key, "GET", "/v1/downloads/file?spotifyId=abc", now, sig, now + 500L))
    }

    @Test
    fun byteRangeParsingCoversStandardAndEdgeCases() {
        assertEquals(0L to 99L, TvLanHttp.parseByteRange("bytes=0-99", 1000L))
        assertEquals(500L to 999L, TvLanHttp.parseByteRange("bytes=500-", 1000L))
        assertEquals(800L to 999L, TvLanHttp.parseByteRange("bytes=-200", 1000L))
        assertEquals(0L to 999L, TvLanHttp.parseByteRange("bytes=0-5000", 1000L))
        assertNull(TvLanHttp.parseByteRange("bytes=1000-1005", 1000L))
        assertNull(TvLanHttp.parseByteRange("bytes=500-400", 1000L))
        assertNull(TvLanHttp.parseByteRange("items=0-10", 1000L))
    }

    @Test
    fun loopbackLanHttpServesPartialContentRanges() {
        val tmp = File.createTempFile("spotishit-tv-range-", ".flac")
        try {
            val content = ByteArray(10_000) { i -> (i % 251).toByte() }
            tmp.writeBytes(content)

            val server = ServerSocket(0)
            val port = server.localPort
            val pool = Executors.newSingleThreadExecutor()
            pool.execute {
                server.use { ss ->
                    repeat(2) {
                        ss.accept().use { sock ->
                            val req = TvLanHttp.readRequest(BufferedInputStream(sock.getInputStream()))!!
                            val out = BufferedOutputStream(sock.getOutputStream())
                            TvLanHttp.writeFileResponse(
                                output = out,
                                file = tmp,
                                contentType = "audio/flac",
                                rangeHeader = req.header("range"),
                                headOnly = req.method == "HEAD",
                                extraHeaders = mapOf(TvLanHttp.HEADER_QUALITY to "FLAC · From Phone"),
                            )
                        }
                    }
                }
            }

            val head = TvLanHttp.execute("127.0.0.1", port, "HEAD", "/v1/downloads/file?spotifyId=test")
            assertEquals(200, head.statusCode)
            assertEquals("10000", head.header("content-length"))
            assertEquals("FLAC · From Phone", head.header("x-spotishit-quality"))

            val partial = TvLanHttp.execute(
                host = "127.0.0.1",
                port = port,
                method = "GET",
                pathAndQuery = "/v1/downloads/file?spotifyId=test",
                headers = mapOf("Range" to "bytes=1234-2233"),
            )
            assertEquals(206, partial.statusCode)
            assertEquals("bytes 1234-2233/10000", partial.header("content-range"))
            assertEquals(1000, partial.body.size)
            assertArrayEquals(content.copyOfRange(1234, 2234), partial.body)
            pool.shutdownNow()
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun syncSnapshotRoundTripPreservesExtensionsOrderThemeAndDownloads() {
        val snapshot = TvSyncSnapshot(
            revision = 7L,
            exportedAtMs = 1_750_000_000_000L,
            phoneDeviceId = "phone-1",
            phoneName = "Galaxy S25",
            phoneHost = "192.168.1.42",
            phonePort = 47891,
            streamDownloadsEnabled = true,
            account = SyncedAccount(spDc = "cookie-dc", spKey = "cookie-key", spotifyMode = true),
            theme = SyncedTheme(name = "Midnight Iris", palette = "10101C 191928", amoled = true, languageCode = "en-US"),
            providerOrder = mapOf(
                "cap_STREAM_tier_lossless" to listOf("orpheon.audio.lossless.flac", "builtin:direct"),
            ),
            extensions = SyncedExtensions(
                allowHostAccounts = true,
                bundles = listOf(SyncedBundleExtension(id = "com.example.ext", version = "1.2.0", enabled = true)),
                orpheon = listOf(
                    SyncedOrpheonExtension(
                        id = "audio.lossless.flac",
                        name = "Monochrome FLAC",
                        version = "1.0.0",
                        enabled = true,
                        settings = mapOf("quality" to "LOSSLESS"),
                    ),
                ),
            ),
            downloads = listOf(
                RemoteDownloadEntry(
                    songId = 42,
                    spotifyTrackId = "3n3Ppam7vgaVa1iaRUc9Lp",
                    title = "1-800",
                    singer = "bbno$, Ironmouse",
                    ext = "flac",
                    mimeType = "audio/flac",
                    qualityLabel = "FLAC · From Phone",
                ),
            ),
        )

        val encoded = TvSyncStore.json.encodeToString(snapshot)
        val decoded = TvSyncStore.json.decodeFromString<TvSyncSnapshot>(encoded)
        assertEquals(snapshot, decoded)
        assertNotNull(decoded.extensions)
        assertEquals(1, decoded.downloads.size)
        assertEquals(
            "1 800|bbno",
            PhoneDownloadCatalog.titleArtistKey("1-800", "bbno$, Ironmouse"),
        )
    }

    @Test
    fun theLanAnswererSleepsUntilAskedOrClosed() {
        val socket = TvLanDiscovery.bindResponderSocket()!!
        assertEquals("a wait without a limit", 0, socket.soTimeout)
        val waiting = Thread { runCatching { socket.receive(java.net.DatagramPacket(ByteArray(8), 8)) } }.apply { start() }
        Thread.sleep(100)
        socket.close()
        waiting.join(5_000)
        assertFalse("closing the socket ends the wait", waiting.isAlive)
    }
}
