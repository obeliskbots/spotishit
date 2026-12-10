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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CatalogV2AndExternalVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesV2CatalogFieldsAndFallsBackCleanlyForV1() {
        val (officialSk, officialPk) = testKeyPair(0x10)
        val (_, devPk) = testKeyPair(0x20)
        val (_, revokedPk) = testKeyPair(0x30)

        val v2Json = """
            {
              "version": 2,
              "generatedAt": "2026-11-21T00:00:00Z",
              "publishers": [
                { "id": "obeliskbots", "name": "Obelisk Bots", "kind": "official", "keys": ["$officialPk"] },
                { "id": "gh-12345", "name": "Jane Dev", "kind": "community", "url": "https://github.com/janedev", "keys": ["$devPk"] }
              ],
              "revoked": { "keys": ["$revokedPk"], "bundles": ["deadbeef"] },
              "extensions": [
                {
                  "id": "com.music.spotui.plugin.monochrome",
                  "name": "Monochrome",
                  "tagline": "Lossless FLAC",
                  "description": "Long description",
                  "publisher": "obeliskbots",
                  "icon": "https://obeliskbots.us/spotishit/extensions/com.music.spotui.plugin.monochrome/icon.png",
                  "screenshots": ["https://obeliskbots.us/spotishit/extensions/com.music.spotui.plugin.monochrome/screenshots/1.png"],
                  "brandColor": "#FF2BB3A3",
                  "version": "1.0.0",
                  "bundleUrl": "https://obeliskbots.us/spotishit/extensions/com.music.spotui.plugin.monochrome/1.0.0.sxt",
                  "sha256": "aaaa",
                  "size": 12345,
                  "signerKey": "$officialPk",
                  "minHostApi": 1,
                  "features": ["play", "lyrics"],
                  "sites": ["tracks.monochrome.st"],
                  "signIn": "none",
                  "updatedAt": "2026-11-21T00:00:00Z",
                  "installs": 420
                },
                {
                  "id": "org.example.radio",
                  "name": "Community Radio",
                  "tagline": "Live stations",
                  "description": "Streams community radio.",
                  "publisher": "gh-12345",
                  "icon": "https://obeliskbots.us/spotishit/extensions/org.example.radio/icon.png",
                  "screenshots": [],
                  "brandColor": "#FF4488FF",
                  "version": "1.2.0",
                  "bundleUrl": "https://obeliskbots.us/spotishit/extensions/org.example.radio/1.2.0.sxt",
                  "sha256": "bbbb",
                  "size": 5555,
                  "signerKey": "$devPk",
                  "minHostApi": 1,
                  "features": ["play"],
                  "sites": ["radio.example.org"],
                  "signIn": "none",
                  "updatedAt": "2026-11-21T01:00:00Z",
                  "installs": 17
                }
              ]
            }
        """.trimIndent()

        val v2 = ExtensionCatalogClient.parseIndex(v2Json)
        assertEquals(2, v2.version)
        assertEquals("2026-11-21T00:00:00Z", v2.generatedAt)
        assertEquals(2, v2.publishers.size)
        assertTrue(revokedPk in v2.revoked.keys)
        assertTrue("deadbeef" in v2.revoked.bundles)

        val mono = v2.extensions[0]
        assertEquals("obeliskbots", mono.publisherId)
        assertEquals(1, mono.screenshots.size)
        assertEquals("2026-11-21T00:00:00Z", mono.updatedAt)
        assertEquals(420L, mono.installs)
        assertEquals(PublisherKind.OFFICIAL, v2.publisherFor(mono)?.kind)
        assertEquals("Obelisk Bots", v2.publisherFor(mono)?.name)
        assertTrue(v2.isEntryValid(mono, setOf(officialPk)))

        val radio = v2.extensions[1]
        assertEquals(PublisherKind.COMMUNITY, v2.publisherFor(radio)?.kind)
        assertEquals("Jane Dev", v2.publisherFor(radio)?.name)
        assertTrue(v2.isEntryValid(radio, setOf(officialPk)))
        assertEquals(17L, radio.installs)

        // Mismatched signerKey vs publisher's keys is rejected.
        val spoofed = radio.copy(publisherId = "obeliskbots")
        assertFalse(v2.isEntryValid(spoofed, setOf(officialPk)))

        // V1 catalog treats all entries as Official.
        val v1Json = """
            {
              "version": 1,
              "extensions": [
                {
                  "id": "com.music.spotui.plugin.youtube",
                  "name": "YouTube",
                  "tagline": "Streaming",
                  "version": "1.0.0",
                  "bundleUrl": "https://obeliskbots.us/yt.sxt",
                  "sha256": "cccc",
                  "size": 100,
                  "signerKey": "$officialPk",
                  "features": ["play"],
                  "sites": ["youtube.com"],
                  "signIn": "none"
                }
              ]
            }
        """.trimIndent()
        val v1 = ExtensionCatalogClient.parseIndex(v1Json)
        val yt = v1.extensions.first()
        assertEquals(PublisherKind.OFFICIAL, v1.publisherFor(yt)?.kind)
        assertEquals("Obelisk Bots", v1.publisherFor(yt)?.name)
        assertTrue(v1.isEntryValid(yt, setOf(officialPk)))
        assertFalse(v1.isEntryValid(yt.copy(signerKey = devPk), setOf(officialPk)))
        assertNotNull(officialSk)

        // Entries specifying minHostApi = 4 and iconUrl (without "icon") parse and validate.
        val nbJson = """
            {
              "version": 2,
              "publishers": [
                { "id": "obeliskbots", "name": "Obelisk Bots", "kind": "official", "keys": ["$officialPk"] }
              ],
              "extensions": [
                {
                  "id": "com.music.spotui.plugin.noteburner",
                  "name": "NoteBurner",
                  "tagline": "Offline downloads",
                  "publisher": "obeliskbots",
                  "iconUrl": "https://obeliskbots.us/spotishit/extensions/com.music.spotui.plugin.noteburner/icon.png",
                  "version": "1.0.0",
                  "bundleUrl": "https://obeliskbots.us/spotishit/extensions/com.music.spotui.plugin.noteburner/1.0.0.sxt",
                  "sha256": "dddd",
                  "size": 819686,
                  "signerKey": "$officialPk",
                  "minHostApi": 4,
                  "features": ["play", "download"],
                  "sites": ["spotify.com"],
                  "hostAccounts": ["spotify"],
                  "signIn": "none"
                }
              ]
            }
        """.trimIndent()
        val nbCatalog = ExtensionCatalogClient.parseIndex(nbJson)
        val nb = nbCatalog.extensions.single()
        assertEquals(
            "https://obeliskbots.us/spotishit/extensions/com.music.spotui.plugin.noteburner/icon.png",
            nb.iconUrl,
        )
        assertEquals(4, nb.minHostApi)
        assertEquals(listOf("spotify"), nb.hostAccounts)
        assertTrue(nbCatalog.isEntryValid(nb, setOf(officialPk)))
    }

    @Test
    fun catalogSignatureVerificationAcceptsValidAndRejectsTamperedOrWrongKey() {
        val (catalogSk, catalogPk) = testKeyPair(0x41)
        val (_, otherPk) = testKeyPair(0x42)
        val payload = """{"version":2,"publishers":[],"revoked":{"keys":[],"bundles":[]},"extensions":[]}"""
            .toByteArray(StandardCharsets.UTF_8)
        val sigBytes = ed25519Sign(payload, catalogSk, Ed25519Verifier.hexToBytes(catalogPk)!!)
        val sigBase64 = Base64.getEncoder().encodeToString(sigBytes)

        assertTrue(ExtensionCatalogClient.verifyCatalogSignature(payload, sigBase64, setOf(catalogPk)))
        assertFalse(ExtensionCatalogClient.verifyCatalogSignature(payload, sigBase64, setOf(otherPk)))
        assertFalse(ExtensionCatalogClient.verifyCatalogSignature(payload, "not-valid-base64!", setOf(catalogPk)))

        val modified = payload.copyOf().apply { this[payload.size - 2] = ' '.code.toByte() }
        assertFalse(ExtensionCatalogClient.verifyCatalogSignature(modified, sigBase64, setOf(catalogPk)))
    }

    @Test
    fun revocationDetectsRevokedKeysAndRevokedBundles() {
        val (_, devPk) = testKeyPair(0x51)
        val (_, activePk) = testKeyPair(0x52)
        val json = """
            {
              "version": 2,
              "publishers": [
                { "id": "gh-1", "name": "Dev One", "kind": "community", "keys": ["$devPk", "$activePk"] }
              ],
              "revoked": { "keys": ["$devPk"], "bundles": ["badsha256"] },
              "extensions": [
                {
                  "id": "org.example.ext1",
                  "name": "Ext 1",
                  "publisher": "gh-1",
                  "version": "1.0.0",
                  "bundleUrl": "https://obeliskbots.us/ext1.sxt",
                  "sha256": "goodsha256",
                  "size": 10,
                  "signerKey": "$devPk",
                  "features": ["play"],
                  "sites": ["example.org"]
                },
                {
                  "id": "org.example.ext2",
                  "name": "Ext 2",
                  "publisher": "gh-1",
                  "version": "1.0.0",
                  "bundleUrl": "https://obeliskbots.us/ext2.sxt",
                  "sha256": "badsha256",
                  "size": 10,
                  "signerKey": "$activePk",
                  "features": ["play"],
                  "sites": ["example.org"]
                },
                {
                  "id": "org.example.ext3",
                  "name": "Ext 3",
                  "publisher": "gh-1",
                  "version": "1.0.1",
                  "bundleUrl": "https://obeliskbots.us/ext3.sxt",
                  "sha256": "oksha256",
                  "size": 10,
                  "signerKey": "$activePk",
                  "features": ["play"],
                  "sites": ["example.org"]
                }
              ]
            }
        """.trimIndent()
        val index = ExtensionCatalogClient.parseIndex(json)
        assertFalse(index.isEntryValid(index.extensions[0]))
        assertFalse(index.isEntryValid(index.extensions[1]))
        assertTrue(index.isEntryValid(index.extensions[2]))
        assertTrue(index.isBundleRevoked(devPk, "any"))
        assertTrue(index.isBundleRevoked(activePk, "badsha256"))
        assertFalse(index.isBundleRevoked(activePk, "oksha256"))
    }

    @Test
    fun externalInstallVerifierEnforcesOfficialCommunityDeveloperModeAndRevocations() {
        val (officialSk, officialPk) = testKeyPair(0x61)
        val (communitySk, communityPk) = testKeyPair(0x62)
        val (unknownSk, unknownPk) = testKeyPair(0x63)
        val (revokedSk, revokedPk) = testKeyPair(0x64)

        val communityBundle = createBundleFile("community.sxt", "org.janedev.radio", "Jane Radio", communitySk, communityPk)
        val officialBundle = createBundleFile("official.sxt", "com.music.spotui.plugin.off", "Official Ext", officialSk, officialPk)
        val unknownBundle = createBundleFile("unknown.sxt", "org.unknown.ext", "Unknown Ext", unknownSk, unknownPk)
        val revokedKeyBundle = createBundleFile("revkey.sxt", "org.bad.ext", "Revoked Key Ext", revokedSk, revokedPk)
        val revokedShaBundle = createBundleFile("revsha.sxt", "org.janedev.old", "Revoked Version", communitySk, communityPk)
        val revokedSha = BundleVerifier.sha256File(revokedShaBundle)
        val spoofedReservedIdBundle = createBundleFile("spoof.sxt", "com.music.spotui.plugin.fake", "Fake Official", communitySk, communityPk)

        val catalogJson = """
            {
              "version": 2,
              "publishers": [
                { "id": "obeliskbots", "name": "Obelisk Bots", "kind": "official", "keys": ["$officialPk"] },
                { "id": "gh-jane", "name": "Jane Dev", "kind": "community", "keys": ["$communityPk"] }
              ],
              "revoked": { "keys": ["$revokedPk"], "bundles": ["$revokedSha"] },
              "extensions": [
                {
                  "id": "org.janedev.radio",
                  "name": "Jane Radio",
                  "tagline": "Stations",
                  "publisher": "gh-jane",
                  "version": "1.0.0",
                  "bundleUrl": "https://obeliskbots.us/radio.sxt",
                  "sha256": "${BundleVerifier.sha256File(communityBundle)}",
                  "size": ${communityBundle.length()},
                  "signerKey": "$communityPk",
                  "features": ["play"],
                  "sites": ["example.org"]
                }
              ]
            }
        """.trimIndent()
        val catalog = ExtensionCatalogClient.parseIndex(catalogJson)

        // Official bundle accepted even without Developer mode.
        val offRes = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = officialBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = false,
        )
        assertTrue(offRes is ExternalBundleDecision.Allowed)
        offRes as ExternalBundleDecision.Allowed
        assertEquals(ResolvedPublisherKind.OFFICIAL, offRes.publisherKind)
        assertEquals("Obelisk Bots", offRes.publisherName)

        // Community bundle signed by key in signed catalog accepted with developer's name.
        val comRes = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = communityBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = false,
        )
        assertTrue(comRes is ExternalBundleDecision.Allowed)
        comRes as ExternalBundleDecision.Allowed
        assertEquals(ResolvedPublisherKind.COMMUNITY, comRes.publisherKind)
        assertEquals("Jane Dev", comRes.publisherName)

        // Community key signing a reserved com.music.spotui.* ID is refused.
        val spoofRes = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = spoofedReservedIdBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = false,
        )
        assertTrue(spoofRes is ExternalBundleDecision.Refused)
        assertEquals(ExternalBundleVerifier.REFUSED_UNTRUSTED_MESSAGE, (spoofRes as ExternalBundleDecision.Refused).reason)

        // Unknown key refused when Developer mode is OFF.
        val unknownOff = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = unknownBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = false,
        )
        assertTrue(unknownOff is ExternalBundleDecision.Refused)
        assertEquals(ExternalBundleVerifier.REFUSED_UNTRUSTED_MESSAGE, (unknownOff as ExternalBundleDecision.Refused).reason)

        // Unknown key allowed as Unverified ONLY when Developer mode is ON.
        val unknownOn = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = unknownBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = true,
        )
        assertTrue(unknownOn is ExternalBundleDecision.Allowed)
        unknownOn as ExternalBundleDecision.Allowed
        assertEquals(ResolvedPublisherKind.UNVERIFIED, unknownOn.publisherKind)

        // Revoked key and revoked bundle SHA are refused even when Developer mode is ON.
        val revKeyRes = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = revokedKeyBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = true,
        )
        assertTrue(revKeyRes is ExternalBundleDecision.Refused)
        assertEquals(ExternalBundleVerifier.REFUSED_REVOKED_KEY_MESSAGE, (revKeyRes as ExternalBundleDecision.Refused).reason)

        val revShaRes = ExternalBundleVerifier.verifyBundleFile(
            bundleFile = revokedShaBundle,
            catalog = catalog,
            officialKeys = setOf(officialPk),
            developerMode = true,
        )
        assertTrue(revShaRes is ExternalBundleDecision.Refused)
        assertEquals(ExternalBundleVerifier.REFUSED_REVOKED_VERSION_MESSAGE, (revShaRes as ExternalBundleDecision.Refused).reason)

        // Deep link verification.
        val linkOk = ExternalBundleVerifier.verifyCatalogLink("org.janedev.radio", catalog, setOf(officialPk))
        assertTrue(linkOk is ExternalLinkDecision.Allowed)
        assertEquals(ResolvedPublisherKind.COMMUNITY, (linkOk as ExternalLinkDecision.Allowed).publisherKind)
        assertEquals("Jane Dev", linkOk.publisherName)

        val linkMissing = ExternalBundleVerifier.verifyCatalogLink("org.missing.ext", catalog, setOf(officialPk))
        assertTrue(linkMissing is ExternalLinkDecision.Refused)
        assertEquals(ExternalBundleVerifier.REFUSED_NOT_IN_CATALOG_MESSAGE, (linkMissing as ExternalLinkDecision.Refused).reason)
    }

    @Test
    fun parsesAndValidatesOrpheonUiStyleAndBlocksManifests() {
        val sunsetJson = """
            {
              "id": "com.music.spotui.plugin.orpheon.sunsetlook",
              "name": "Sunset Look",
              "version": "1.0.0",
              "versionCode": 1,
              "apiVersion": 4,
              "minHostApiVersion": 4,
              "entryClass": "com.music.spotui.plugin.orpheon.sunsetlook.SunsetLookSandboxedExtension",
              "category": "look",
              "features": ["look"],
              "sites": [],
              "signIn": "none",
              "author": "Orpheon",
              "origin": "From Orpheon, GPL-3.0, https://github.com/kota-zo/Orpheon",
              "ui": {
                "colors": { "accent": "#FF9E3D", "background": "#140C08", "surface": "#2A1A12" },
                "hide": ["home.dj"],
                "order": { "nav": ["library", "home", "search"] },
                "styles": { "text": { "scale": 1.05 } },
                "blocks": {
                  "home": [
                    { "type": "card", "title": "Sunset mix", "subtitle": "Your evening playlist", "open": "spotify:playlist:37i9dQZF1DX6R7QUWePReA" }
                  ]
                }
              }
            }
        """.trimIndent()
        val sunset = BundleManifest.parse(sunsetJson)
        assertTrue(sunset.validate().isEmpty())
        assertEquals("look", sunset.category)
        assertEquals("From Orpheon, GPL-3.0, https://github.com/kota-zo/Orpheon", sunset.origin)
        assertEquals("#FF9E3D", sunset.uiStyle?.accentHex)
        assertEquals(listOf("library", "home", "search"), sunset.uiStyle?.navOrder)
        assertEquals(1.05f, sunset.uiStyle?.textScale ?: 0f, 0.001f)
        assertEquals("Sunset mix", sunset.uiStyle?.homeCards?.single()?.title)

        // Unsafe URI schemes in ui.blocks.home must be rejected.
        val badCardJson = sunsetJson.replace("spotify:playlist:37i9dQZF1DX6R7QUWePReA", "javascript:alert(1)")
        assertTrue(BundleManifest.parse(badCardJson).validate().any { it.contains("unsafe open URI") })

        val blocksJson = """
            {
              "id": "com.music.spotui.plugin.orpheon.blocks",
              "name": "Blocks Demo",
              "version": "1.0.0",
              "versionCode": 1,
              "apiVersion": 4,
              "minHostApiVersion": 4,
              "entryClass": "com.music.spotui.plugin.orpheon.blocks.BlocksSandboxedExtension",
              "category": "player",
              "features": ["blocks"],
              "sites": [],
              "signIn": "none",
              "author": "Orpheon",
              "origin": "From Orpheon, GPL-3.0, https://github.com/kota-zo/Orpheon",
              "blocks": {
                "homeSectionTitle": "Counted here",
                "songMenuLabel": "Count a play",
                "trackInfoLabel": "Counted plays in Credits"
              }
            }
        """.trimIndent()
        val blocks = BundleManifest.parse(blocksJson)
        assertTrue(blocks.validate().isEmpty())
        assertEquals("Counted here", blocks.declarativeBlocks?.homeSectionTitle)
        assertEquals("Count a play", blocks.declarativeBlocks?.songMenuLabel)
    }

    private fun createBundleFile(
        filename: String,
        id: String,
        name: String,
        sk: ByteArray,
        pkHex: String,
    ): File {
        val manifest = """
            {
              "id": "$id",
              "name": "$name",
              "version": "1.0.0",
              "apiVersion": 3,
              "minHostApiVersion": 1,
              "entryClass": "com.example.TestExt",
              "features": ["play"],
              "sites": ["example.org"],
              "signIn": "none",
              "author": "Test Author"
            }
        """.trimIndent()
        val entries = mapOf(
            "extension.json" to manifest.toByteArray(StandardCharsets.UTF_8),
            "classes.dex" to "dex\n035\u0000stub-$id".toByteArray(StandardCharsets.UTF_8),
        )
        val digests = sortedMapOf<String, String>()
        for ((k, v) in entries) digests[k] = BundleVerifier.sha256Bytes(v)
        val canonical = BundleVerifier.buildCanonicalManifest(digests)
        val sig = ed25519Sign(canonical, sk, Ed25519Verifier.hexToBytes(pkHex)!!)
        val out = File(tempFolder.root, filename)
        ZipOutputStream(FileOutputStream(out)).use { zout ->
            for (entryName in (entries + ("signature" to sig)).keys.sorted()) {
                zout.putNextEntry(ZipEntry(entryName))
                zout.write((entries + ("signature" to sig)).getValue(entryName))
                zout.closeEntry()
            }
        }
        return out
    }

    private fun testKeyPair(seedByte: Byte): Pair<ByteArray, String> {
        val sk = ByteArray(32) { idx -> (seedByte.toInt() + idx).toByte() }
        val pk = ed25519PublicKey(sk)
        return sk to pk.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val Q = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        val L = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
        fun inv(x: BigInteger) = x.mod(Q).modPow(Q.subtract(BigInteger.valueOf(2)), Q)
        val D = BigInteger.valueOf(-121665).multiply(inv(BigInteger.valueOf(121666))).mod(Q)
        val I = BigInteger.valueOf(2).modPow(Q.subtract(BigInteger.ONE).shiftRight(2), Q)
        val BY = BigInteger.valueOf(4).multiply(inv(BigInteger.valueOf(5))).mod(Q)
        val BX = run {
            val xx = BY.multiply(BY).subtract(BigInteger.ONE).multiply(inv(D.multiply(BY).multiply(BY).add(BigInteger.ONE))).mod(Q)
            var x = xx.modPow(Q.add(BigInteger.valueOf(3)).shiftRight(3), Q)
            if (x.multiply(x).subtract(xx).mod(Q) != BigInteger.ZERO) x = x.multiply(I).mod(Q)
            if (x.testBit(0)) Q.subtract(x) else x
        }
        val B = BX to BY

        fun edwards(p: Pair<BigInteger, BigInteger>, q: Pair<BigInteger, BigInteger>): Pair<BigInteger, BigInteger> {
            val (x1, y1) = p
            val (x2, y2) = q
            val dxy = D.multiply(x1).mod(Q).multiply(x2).mod(Q).multiply(y1).mod(Q).multiply(y2).mod(Q)
            val x3 = x1.multiply(y2).add(x2.multiply(y1)).multiply(inv(BigInteger.ONE.add(dxy))).mod(Q)
            val y3 = y1.multiply(y2).add(x1.multiply(x2)).multiply(inv(BigInteger.ONE.subtract(dxy))).mod(Q)
            return x3 to y3
        }

        fun scalarMult(p: Pair<BigInteger, BigInteger>, e: BigInteger): Pair<BigInteger, BigInteger> {
            var res = BigInteger.ZERO to BigInteger.ONE
            var add = p
            var k = e
            while (k > BigInteger.ZERO) {
                if (k.testBit(0)) res = edwards(res, add)
                add = edwards(add, add)
                k = k.shiftRight(1)
            }
            return res
        }

        fun encodePoint(p: Pair<BigInteger, BigInteger>): ByteArray {
            val (x, y) = p
            val out = encodeInt(y)
            if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }

        fun encodeInt(v: BigInteger): ByteArray {
            val out = ByteArray(32)
            val be = v.toByteArray()
            for (i in 0 until minOf(32, be.size)) {
                out[i] = be[be.size - 1 - i]
            }
            return out
        }

        fun hint(bytes: ByteArray): BigInteger {
            val h = MessageDigest.getInstance("SHA-512").digest(bytes)
            val rev = ByteArray(h.size) { i -> h[h.size - 1 - i] }
            return BigInteger(1, rev)
        }

        fun clampScalar(sk: ByteArray): Pair<BigInteger, ByteArray> {
            val h = MessageDigest.getInstance("SHA-512").digest(sk)
            val clamped = h.copyOfRange(0, 32)
            clamped[0] = (clamped[0].toInt() and 248).toByte()
            clamped[31] = (clamped[31].toInt() and 127).toByte()
            clamped[31] = (clamped[31].toInt() or 64).toByte()
            val rev = ByteArray(32) { i -> clamped[31 - i] }
            return BigInteger(1, rev) to h.copyOfRange(32, 64)
        }

        fun ed25519PublicKey(sk: ByteArray): ByteArray {
            val (a, _) = clampScalar(sk)
            return encodePoint(scalarMult(B, a))
        }

        fun ed25519Sign(msg: ByteArray, sk: ByteArray, pk: ByteArray): ByteArray {
            val (a, prefix) = clampScalar(sk)
            val r = hint(prefix + msg)
            val rEnc = encodePoint(scalarMult(B, r))
            val s = r.add(hint(rEnc + pk + msg).multiply(a)).mod(L)
            return rEnc + encodeInt(s)
        }
    }
}
