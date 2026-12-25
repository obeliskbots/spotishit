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

import android.content.ComponentName
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.api.v1.IConnectPlugin
import com.music.spotui.plugin.api.v1.IDownloadProvider
import com.music.spotui.plugin.api.v1.IHostCallback
import com.music.spotui.plugin.api.v1.ILyricsProvider
import com.music.spotui.plugin.api.v1.IMediaSourcePlugin
import com.music.spotui.plugin.api.v1.IPluginSettingsProvider
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.PrefetchHint
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.binding.PluginServiceConnector
import com.music.spotui.plugin.host.binding.ServiceBindingHandle
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.conditions.DeviceConditions
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.discovery.PluginDiscoverySource
import com.music.spotui.plugin.host.dispatch.DispatcherEvent
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BundleRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sitePolicyEnforcesHttpsAndAllowedSuffixes() {
        val sites = listOf("youtube.com", "googlevideo.com")
        assertTrue(SitePolicy.evaluate("https://youtube.com/watch?v=1", sites) is SitePolicy.Decision.Allowed)
        assertTrue(SitePolicy.evaluate("https://music.youtube.com/api", sites) is SitePolicy.Decision.Allowed)
        assertTrue(SitePolicy.evaluate("https://rr1---sn.googlevideo.com/videoplayback", sites) is SitePolicy.Decision.Allowed)

        assertTrue(SitePolicy.evaluate("http://youtube.com/watch?v=1", sites) is SitePolicy.Decision.Denied)
        assertTrue(SitePolicy.evaluate("https://evil-youtube.com/api", sites) is SitePolicy.Decision.Denied)
        assertTrue(SitePolicy.evaluate("https://example.org/secret", sites) is SitePolicy.Decision.Denied)
        assertTrue(SitePolicy.evaluate("https://user:pass@youtube.com/", sites) is SitePolicy.Decision.Denied)
        assertTrue(SitePolicy.evaluate("file:///etc/passwd", sites) is SitePolicy.Decision.Denied)
    }

    @Test
    fun netBrokerRefusesDisallowedHostAndDisallowedRedirect() {
        val deniedLog = mutableListOf<String>()
        val broker = ExtensionNetBroker(
            extensionId = "com.music.spotui.plugin.test",
            allowedSites = listOf("allowed.example"),
            transport = { _, url, headers, _ ->
                if (url.contains("redirect-bad")) {
                    ExtensionNetBroker.HopResponse(
                        statusCode = 302,
                        statusMessage = "Found",
                        headers = listOf(HeaderEntry("Location", "https://evil.example/leak")),
                        bodyStream = null,
                    )
                } else {
                    val body = "ok:${headers.size}".toByteArray(StandardCharsets.UTF_8)
                    ExtensionNetBroker.HopResponse(
                        statusCode = 200,
                        statusMessage = "OK",
                        headers = listOf(HeaderEntry("Content-Type", "text/plain")),
                        bodyStream = ByteArrayInputStream(body),
                    )
                }
            },
            onSiteDenied = { id, url, reason -> deniedLog += "$id:$url:$reason" },
        )

        val blocked = broker.request("GET", "https://forbidden.example/data", mutableListOf(), null)
        assertEquals(0, blocked.statusCode)
        assertTrue(blocked.errorMessage.orEmpty().contains("site policy", ignoreCase = true))
        assertEquals(1, deniedLog.size)

        val blockedRedirect = broker.request("GET", "https://api.allowed.example/redirect-bad", mutableListOf(), null)
        assertEquals(0, blockedRedirect.statusCode)
        assertTrue(blockedRedirect.errorMessage.orEmpty().contains("Redirect blocked", ignoreCase = true))
        assertEquals(2, deniedLog.size)

        val ok = broker.request("GET", "https://api.allowed.example/ok", mutableListOf(), null)
        assertEquals(200, ok.statusCode)
        ok.bodyFd?.close()
    }

    @Test
    fun storageBrokerPersistsKvEnforcesSafePathsAndEvictsCacheOnQuota() {
        val dataDir = tempFolder.newFolder("ext-data")
        val broker = ExtensionStorageBroker(dataDir, quotaBytes = 1024L)

        broker.putString("token", "abc")
        broker.putBoolean("enabled", true)
        broker.putInt("limit", 42)
        assertEquals("abc", broker.getString("token", null))
        assertTrue(broker.getBoolean("enabled", false))
        assertEquals(42, broker.getInt("limit", 0))

        // Reload from disk in a fresh broker instance.
        val reloaded = ExtensionStorageBroker(dataDir, quotaBytes = 1024L)
        assertEquals("abc", reloaded.getString("token", null))
        assertEquals(42, reloaded.getInt("limit", 0))

        // Reject path traversal.
        assertNull(broker.openFile("../escape.txt", "w"))
        assertNull(broker.openFile("/etc/hosts", "r"))

        // Write a 1000-byte cache file (pushing total over 1024B with kv.json), then write a regular file that triggers cache eviction.
        val cacheFd = broker.openFile("cache/old.bin", "w")
        assertNotNull(cacheFd)
        ParcelFileDescriptor.AutoCloseOutputStream(cacheFd).use { it.write(ByteArray(1000)) }
        assertTrue(broker.fileSize("cache/old.bin") == 1000L)

        val dataFd = broker.openFile("state.txt", "w")
        assertNotNull(dataFd)
        ParcelFileDescriptor.AutoCloseOutputStream(dataFd).use { it.write("kept".toByteArray()) }
        assertEquals(-1L, broker.fileSize("cache/old.bin"))
        assertEquals(4L, broker.fileSize("state.txt"))
    }

    @Test
    fun storageBrokerAppendsChangedValuesAndReadsThemBack() {
        val dataDir = tempFolder.newFolder("ext-changes")
        val settings = File(dataDir, "kv.json")
        val broker = ExtensionStorageBroker(dataDir)
        broker.replaceSettings("""{"guid":"g1","old":"x"}""")
        val written = settings.readText()

        broker.putString("song", "first\nline")
        broker.putString("song", "second")
        broker.putLong("until", 5_000_000_000L)
        broker.putBoolean("on", true)
        assertEquals("a changed value leaves the settings file alone", written, settings.readText())

        // A removed value is in neither file any more.
        val changes = File(dataDir, "kv.changes")
        broker.remove("old")
        assertFalse("old" in settings.readText())
        assertFalse(changes.exists())

        // A line that a lost process cut short is skipped, and the change after it is kept.
        changes.appendText("\n{\"guid\":\"g")
        val reopened = ExtensionStorageBroker(dataDir)
        reopened.putInt("count", 3)

        val reloaded = ExtensionStorageBroker(dataDir)
        assertEquals("g1", reloaded.getString("guid", null))
        assertEquals("second", reloaded.getString("song", null))
        assertEquals(5_000_000_000L, reloaded.getLong("until", 0L))
        assertTrue(reloaded.getBoolean("on", false))
        assertEquals(3, reloaded.getInt("count", 0))
        assertFalse("old" in reloaded.keys())

        // The same value again is no change.
        val size = changes.length()
        reloaded.putString("song", "second")
        assertEquals(size, changes.length())

        // Changes that outgrow the settings are folded into them.
        repeat(400) { reloaded.putString("song", "value $it ".padEnd(100, '.')) }
        assertTrue(changes.length() < 20_000L)
        assertEquals(reloaded.settingsJson(), ExtensionStorageBroker(dataDir).settingsJson())
        reloaded.clear()
        assertFalse(changes.exists())
        assertEquals("{}", settings.readText())
    }

    @Test
    fun storageBrokerServesStoredFilesWhenOverQuotaButRefusesNewWrites() {
        val dataDir = tempFolder.newFolder("ext-full")
        val broker = ExtensionStorageBroker(dataDir, quotaBytes = 1024L)

        // Fill the extension's own files (never evicted) past the quota with one write.
        val fill = broker.openFile("track.m4a", "rwt")
        assertNotNull(fill)
        ParcelFileDescriptor.AutoCloseOutputStream(fill).use { it.write(ByteArray(2000)) }
        assertTrue(broker.totalBytes() >= 1024L)

        // A stored file must stay readable at the quota, or the extension can neither play
        // nor trim what it already holds.
        val read = broker.openFile("track.m4a", "r")
        assertNotNull(read)
        ParcelFileDescriptor.AutoCloseInputStream(read).use { assertEquals(2000, it.readBytes().size) }

        // New writes, including read-write opens, are refused while over the quota.
        assertNull(broker.openFile("other.m4a", "rwt"))
        assertNull(broker.openFile("other.m4a", "w"))
        assertNull(broker.openFile("other.m4a", "r"))

        // Once the extension trims its files, writes are accepted again.
        assertTrue(broker.deleteFile("track.m4a"))
        val again = broker.openFile("other.m4a", "rwt")
        assertNotNull(again)
        again?.close()
    }

    @Test
    fun bundleVerifierAcceptsValidRefusesTamperedWrongSignerAndNativeCode() {
        val (sk, pkHex) = testKeyPair(seedByte = 0x11)
        val (_, otherPkHex) = testKeyPair(seedByte = 0x22)
        val manifestJson = """
            {
              "id": "com.music.spotui.plugin.sample",
              "name": "Sample",
              "version": "1.0.0",
              "apiVersion": 3,
              "minHostApiVersion": 1,
              "entryClass": "com.music.spotui.plugin.sample.SampleExtension",
              "features": ["play"],
              "sites": ["example.com"],
              "signIn": "none"
            }
        """.trimIndent()

        val validFile = File(tempFolder.root, "valid.sxt")
        createSignedBundle(
            output = validFile,
            entries = mapOf(
                "extension.json" to manifestJson.toByteArray(StandardCharsets.UTF_8),
                "classes.dex" to "dex\n035\u0000stub".toByteArray(StandardCharsets.UTF_8),
            ),
            secretKey = sk,
            publicKeyHex = pkHex,
        )
        val validSha = BundleVerifier.sha256File(validFile)
        val verifier = BundleVerifier(trustedSignerKeys = setOf(pkHex))

        val ok = verifier.verify(validFile, pkHex, validSha, "com.music.spotui.plugin.sample", "1.0.0")
        assertTrue("Expected Valid, got $ok", ok is BundleVerificationResult.Valid)

        // Tamper 1 byte of the zip -> SHA mismatch AND bad signature if SHA omitted.
        val tampered = File(tempFolder.root, "tampered.sxt")
        val tamperedBytes = validFile.readBytes()
        tamperedBytes[tamperedBytes.size / 2] = (tamperedBytes[tamperedBytes.size / 2].toInt() xor 0xFF).toByte()
        tampered.writeBytes(tamperedBytes)
        val tamperedRes = verifier.verify(tampered, pkHex, validSha)
        assertTrue(tamperedRes is BundleVerificationResult.Invalid)
        assertEquals("sha256_mismatch", (tamperedRes as BundleVerificationResult.Invalid).reasonCode)

        // Modify zip entry content without re-signing -> signature fails even without expectedSha256.
        val unsignedMod = File(tempFolder.root, "unsigned-mod.sxt")
        val badEntries = mapOf(
            "extension.json" to manifestJson.toByteArray(StandardCharsets.UTF_8),
            "classes.dex" to "dex\n035\u0000MODIFIED".toByteArray(StandardCharsets.UTF_8),
            "signature" to ByteArray(64) { 0x01 },
        )
        writeRawZip(unsignedMod, badEntries)
        val badSigRes = verifier.verify(unsignedMod, pkHex, null)
        assertTrue(badSigRes is BundleVerificationResult.Invalid)
        assertEquals("bad_signature", (badSigRes as BundleVerificationResult.Invalid).reasonCode)
        assertEquals("This extension file is damaged", badSigRes.plainMessage)

        // Wrong signer key -> refused as untrusted.
        val wrongSigner = verifier.verify(validFile, otherPkHex, validSha)
        assertTrue(wrongSigner is BundleVerificationResult.Invalid)
        assertEquals("untrusted_signer", (wrongSigner as BundleVerificationResult.Invalid).reasonCode)
        assertEquals(ExternalBundleVerifier.REFUSED_UNTRUSTED_MESSAGE, wrongSigner.plainMessage)

        // Native .so inside bundle -> refused even if validly signed.
        val nativeBundle = File(tempFolder.root, "native.sxt")
        createSignedBundle(
            output = nativeBundle,
            entries = mapOf(
                "extension.json" to manifestJson.toByteArray(StandardCharsets.UTF_8),
                "classes.dex" to "dex".toByteArray(StandardCharsets.UTF_8),
                "lib/arm64-v8a/libbad.so" to ByteArray(8),
            ),
            secretKey = sk,
            publicKeyHex = pkHex,
        )
        val nativeRes = verifier.verify(nativeBundle, pkHex, null)
        assertTrue(nativeRes is BundleVerificationResult.Invalid)
        assertEquals("native_code_forbidden", (nativeRes as BundleVerificationResult.Invalid).reasonCode)
    }

    @Test
    fun repositoryInstallUpdateRollbackAndUninstallKeepOrRemoveDataCorrectly() {
        val (sk, pkHex) = testKeyPair(seedByte = 0x33)
        val new = ArrayList<String>()
        val repo = BundleRepository(tempFolder.newFolder("extensions"), onNew = { new += it })
        val verifier = BundleVerifier(trustedSignerKeys = setOf(pkHex))

        fun buildVersion(ver: String): File {
            val f = File(tempFolder.root, "ext-$ver.sxt")
            val manifest = """
                {
                  "id": "com.music.spotui.plugin.upd",
                  "name": "Updatable",
                  "version": "$ver",
                  "apiVersion": 3,
                  "minHostApiVersion": 1,
                  "entryClass": "com.example.UpdExt",
                  "features": ["play"],
                  "sites": ["example.com"],
                  "signIn": "none"
                }
            """.trimIndent()
            createSignedBundle(
                f,
                mapOf(
                    "extension.json" to manifest.toByteArray(StandardCharsets.UTF_8),
                    "classes.dex" to "dex-$ver".toByteArray(StandardCharsets.UTF_8),
                ),
                sk,
                pkHex,
            )
            return f
        }

        val v1File = buildVersion("1.0.0")
        val v1Valid = verifier.verify(v1File, pkHex) as BundleVerificationResult.Valid
        val installed1 = repo.installVerified(v1File, v1Valid)
        assertEquals("1.0.0", installed1.activeVersion)
        assertNull(installed1.previousVersion)

        // Persist a setting inside data/.
        repo.storageBrokerFor("com.music.spotui.plugin.upd").putString("quality", "high")

        // Update to 1.1.0: keeps settings and remembers 1.0.0 as previousVersion.
        val v2File = buildVersion("1.1.0")
        val v2Valid = verifier.verify(v2File, pkHex) as BundleVerificationResult.Valid
        val installed2 = repo.installVerified(v2File, v2Valid)
        assertEquals("1.1.0", installed2.activeVersion)
        assertEquals("1.0.0", installed2.previousVersion)
        assertEquals("high", repo.storageBrokerFor("com.music.spotui.plugin.upd").getString("quality", null))

        // Rollback restores 1.0.0 and still preserves settings.
        val rolled = repo.rollback("com.music.spotui.plugin.upd")
        assertNotNull(rolled)
        assertEquals("1.0.0", rolled!!.activeVersion)
        assertEquals("high", repo.storageBrokerFor("com.music.spotui.plugin.upd").getString("quality", null))

        // Installing the version that is there already replaces its files and leaves nothing else behind.
        val folder = repo.extensionDirFor("com.music.spotui.plugin.upd")
        File(folder, "1.0.0/leftover").writeText("old")
        val again = repo.installVerified(v1File, v1Valid)
        assertEquals("1.0.0", again.activeVersion)
        assertFalse(File(folder, "1.0.0/leftover").exists())
        assertEquals("dex-1.0.0", File(folder, "1.0.0/classes.dex").readText())
        assertEquals(emptyList<String>(), folder.list().orEmpty().filter { it.startsWith(".") })

        // Uninstall deletes files/extensions/<id> completely.
        assertTrue(repo.uninstall("com.music.spotui.plugin.upd"))
        assertFalse(repo.extensionDirFor("com.music.spotui.plugin.upd").exists())
        assertNull(repo.findInstalled("com.music.spotui.plugin.upd"))

        // What was kept for it elsewhere is forgotten again when it is added anew, but not by an update.
        assertEquals(listOf("com.music.spotui.plugin.upd"), new)
        repo.installVerified(v2File, v2Valid)
        assertEquals(List(2) { "com.music.spotui.plugin.upd" }, new)
    }

    @Test
    fun dispatcherSkipsSignInRequiredExtensionWithoutCallingItAndEmitsSignInNeeded() = runBlocking {
        val pluginCalls = AtomicInteger(0)
        val requiredPlugin = DiscoveredPlugin(
            pluginId = "com.music.spotui.plugin.signinreq",
            packageName = BundleRepository.bundlePackageName("com.music.spotui.plugin.signinreq"),
            serviceClassName = "com.example.SignInExt",
            displayName = "Paid Source",
            versionName = "1.0.0",
            apiVersion = PluginContract.API_VERSION,
            minHostApiVersion = 1,
            capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or PluginContract.Capability.CAP_MEDIA_STREAM,
            signingCertSha256 = "a".repeat(64),
            defaultPriority = 500,
            isSandboxedBundle = true,
            allowedSites = listOf("paid.example"),
            signInRequirement = PluginContract.SignIn.REQUIRED,
        )

        val catalog = PluginCatalog(object : PluginDiscoverySource {
            override fun discoverInstalled(): List<DiscoveredPlugin> = listOf(requiredPlugin)
        }).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage())
        trustStore.approvePlugin(
            requiredPlugin.packageName,
            requiredPlugin.signingCertSha256,
            requiredPlugin.capabilities,
            enabled = true,
        )

        val fallbackBuiltIn = object : BuiltInProvider {
            override val providerId = "builtin.fallback"
            override val displayName = "Fallback"
            override val defaultPriority = 10
            override val capabilities = setOf(ProviderCapability.STREAM)
            override suspend fun resolveStream(
                track: TrackDescriptor,
                previousMatch: MatchResult?,
            ): PluginHostResult<StreamResult> = PluginHostResult.Success(
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://fallback.example/audio.m4a",
                ),
            )
        }

        val connector = object : PluginServiceConnector {
            override suspend fun bind(componentName: ComponentName): ServiceBindingHandle {
                pluginCalls.incrementAndGet()
                val media = object : IMediaSourcePlugin.Stub() {
                    override fun matchTrack(track: TrackDescriptor?): MatchResult {
                        pluginCalls.incrementAndGet()
                        return MatchResult(matched = true, providerTrackId = "x")
                    }
                    override fun resolveStream(track: TrackDescriptor?, previousMatch: MatchResult?): StreamResult {
                        pluginCalls.incrementAndGet()
                        return StreamResult(status = PluginContract.StreamStatus.OK)
                    }
                    override fun prefetchHints(hint: PrefetchHint?) {}
                    override fun prefetchWithConditions(hint: PrefetchHint?, conditions: Bundle?) {}
                    override fun cancelPrefetch(epoch: Long) {}
                    override fun notifyNowPlayingSelected(spotishitTrackId: String?, active: Boolean) {}
                }
                val root = object : ISpotishitPlugin.Stub() {
                    override fun getPluginInfo(hostApiVersion: Int) = PluginInfo(
                        pluginId = requiredPlugin.pluginId,
                        displayName = requiredPlugin.displayName,
                        versionName = "1.0.0",
                        versionCode = 1L,
                        capabilities = requiredPlugin.capabilities,
                        apiVersion = PluginContract.API_VERSION,
                    )
                    override fun getStatus() = PluginStatus(ready = true, authenticated = false)
                    override fun initialize(hostConfig: Bundle?, hostCallback: IHostCallback?) {}
                    override fun shutdown() {}
                    override fun getMediaSource(): IMediaSourcePlugin = media
                    override fun getDownloadProvider(): IDownloadProvider? = null
                    override fun getLyricsProvider(): ILyricsProvider? = null
                    override fun getConnectPlugin(): IConnectPlugin? = null
                    override fun getSettingsProvider(): IPluginSettingsProvider? = null
                    override fun getRadioProvider(): com.music.spotui.plugin.api.v1.IRadioProvider? = null
                    override fun getLibraryProvider(): com.music.spotui.plugin.api.v1.IMusicLibraryProvider? = null
                    override fun onDeviceConditionsChanged(deviceConditions: Bundle?) {}
                    override fun onHostAuthChanged(serviceId: String?, authState: Bundle?) {}
                }
                return object : ServiceBindingHandle {
                    override val rootBinder: ISpotishitPlugin = root
                    override fun linkToDeath(recipient: IBinder.DeathRecipient) {}
                    override fun unlinkToDeath(recipient: IBinder.DeathRecipient) {}
                    override fun unbind() {}
                }
            }
        }

        val conditions = object : DeviceConditionsProvider {
            override val conditions: StateFlow<DeviceConditions> = MutableStateFlow(DeviceConditions())
            override fun current(): DeviceConditions = DeviceConditions()
            override fun start() {}
            override fun close() {}
        }

        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard(checker = { false }),
            ipcDispatcher = Dispatchers.Unconfined,
            timerDispatcher = Dispatchers.Unconfined,
        )
        // Record signed-out status as reported by the extension.
        bindingManager.recordStatus(requiredPlugin.pluginId, PluginStatus(ready = true, authenticated = false))

        val registry = ProviderRegistry(
            catalog = catalog,
            trustStore = trustStore,
            orderingStore = ProviderOrderingStore(),
            builtInProviders = listOf(fallbackBuiltIn),
        )
        val dispatcher = PluginDispatcher(
            registry = registry,
            bindingManager = bindingManager,
            trustStore = trustStore,
            catalog = catalog,
            deviceConditionsProvider = conditions,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val collected = mutableListOf<DispatcherEvent>()
        val collectJob = launch(Dispatchers.Unconfined) {
            dispatcher.events.collect { collected += it }
        }

        val result = dispatcher.resolvePlayback(
            TrackDescriptor(
                spotishitTrackId = "spotify:track:test123",
                title = "Test Song",
                artists = listOf("Artist"),
            ),
        )

        collectJob.cancel()
        assertTrue("Expected fallback stream to succeed", result is PluginHostResult.Success)
        assertEquals("builtin.fallback", (result as PluginHostResult.Success).value.providerId)
        assertEquals("Signed-out required extension must not be called", 0, pluginCalls.get())
        val signInEvents = collected.filterIsInstance<DispatcherEvent.SignInNeeded>()
        assertEquals(1, signInEvents.size)
        assertEquals(requiredPlugin.pluginId, signInEvents.first().pluginId)
        assertEquals("Paid Source", signInEvents.first().displayName)
        assertEquals("spotify:track:test123", signInEvents.first().trackKey)
        bindingManager.close()
    }

    // ---- Test-only RFC 8032 Ed25519 signer mirroring scripts/sign_extension.py ----

    private fun testKeyPair(seedByte: Byte): Pair<ByteArray, String> {
        val sk = ByteArray(32) { idx -> (seedByte.toInt() + idx).toByte() }
        val pk = ed25519PublicKey(sk)
        return sk to pk.joinToString("") { "%02x".format(it) }
    }

    private fun createSignedBundle(
        output: File,
        entries: Map<String, ByteArray>,
        secretKey: ByteArray,
        publicKeyHex: String,
    ) {
        val digests = sortedMapOf<String, String>()
        for ((k, v) in entries) {
            digests[k] = BundleVerifier.sha256Bytes(v)
        }
        val canonical = BundleVerifier.buildCanonicalManifest(digests)
        val sig = ed25519Sign(canonical, secretKey, Ed25519Verifier.hexToBytes(publicKeyHex)!!)
        writeRawZip(output, entries + ("signature" to sig))
    }

    private fun writeRawZip(output: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(output)).use { zout ->
            for (name in entries.keys.sorted()) {
                zout.putNextEntry(ZipEntry(name))
                zout.write(entries.getValue(name))
                zout.closeEntry()
            }
        }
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
