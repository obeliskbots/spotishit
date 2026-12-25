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
package com.music.spotui.extensions

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.BundleInspectionResult
import com.music.spotui.plugin.host.bundle.BundleRepository
import com.music.spotui.plugin.host.bundle.BundleVerifier
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.CatalogPublisher
import com.music.spotui.plugin.host.bundle.PublisherKind
import com.music.spotui.plugin.host.bundle.VerifiedCatalog
import com.music.spotui.update.AppNotice
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.util.ReflectionHelpers
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

/** What becomes of an installed extension whose newer version can't be downloaded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtensionUpdateTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")
    private val key = "a".repeat(64)
    private val host = PluginHost(context)

    @Before
    fun installTheOldVersion() {
        waiting.clear()
        installOld(ID)
        connectToWifi()
    }

    private fun files(id: String, version: String): Map<String, ByteArray> {
        val manifest = """{"id":"$id","name":"Sample","version":"$version","apiVersion":3,"minHostApiVersion":1,""" +
            """"entryClass":"org.sample.Extension","features":["play"],"sites":["example.com"],"signIn":"none"}"""
        return mapOf(
            "extension.json" to manifest.toByteArray(),
            "classes.dex" to "dex\n035\u0000stub".toByteArray(),
            "signature" to ByteArray(64),
        )
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    /** Lets the app carry a copy of [spec], as the build packs it; unit tests have no packed assets. */
    private fun carry(spec: BundledExtensions.Spec) {
        val archive = zip(files(spec.id, spec.version).mapKeys { "${spec.fileName}/${it.key}" })
        val packed = ByteArrayOutputStream().also { out -> XZOutputStream(out, LZMA2Options(0)).use { it.write(archive) } }.toByteArray()
        val apk = File(context.cacheDir, "carried.apk")
        apk.writeBytes(
            zip(mapOf("assets/bundled/extensions.txt" to "${spec.fileName} ${spec.sha256}".toByteArray(), "assets/bundled/extensions.zip.xz" to packed)),
        )
        AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(context.assets, apk.path)
    }

    private fun installOld(id: String, signer: String = key, kind: String = "") {
        val file = File(context.cacheDir, "old.sxt")
        file.writeBytes(zip(files(id, "1.0.0")))
        val inspected = BundleVerifier().inspect(file) as BundleInspectionResult.Ready
        val installed = host.bundleRepository.installVerified(file, inspected.toValid(signer), publisherId = "sample", publisherKind = kind)
        host.trustStore.approvePlugin(installed.packageName, signer, installed.manifest.capabilitiesMask(), enabled = true)
        host.refreshDiscoveryAndReconcile()
    }

    @After
    fun close() {
        waiting.clear()
        host.close()
    }

    @Test
    fun aFailedUpdateLeavesTheExtensionAsItWasAndOnlyAnswersTheListener() = runBlocking {
        val store = store(catalog())
        val preferences = ExtensionPreferences(context)
        assertEquals("the daily update is due", 0L, preferences.lastAutoUpdateMs)
        store.refreshCatalog(force = true)
        withTimeout(10_000L) { while (preferences.lastAutoUpdateMs == 0L || host.bundleRepository.isDownloading()) delay(20L) }
        store.awaitUpdateOffered()
        assertEquals("nobody asked for the automatic update", emptyList<String>(), notices())

        store.update(ID)
        store.awaitUpdateOffered()
        assertEquals(listOf("Couldn't download the extension."), notices())
        assertEquals("1.0.0", host.bundleRepository.findInstalled(ID)?.activeVersion)
    }

    @Test
    fun anExtensionThatIsRemovedWhileAnotherOneUpdatesIsNotFetchedAgain() = runBlocking {
        installOld(OTHER)
        // Both servers take a connection and say nothing, so the first download lasts until that is closed.
        val servers = mapOf(ID to ServerSocket(0), OTHER to ServerSocket(0))
        val asked = ConcurrentHashMap<String, Socket>()
        servers.forEach { (id, server) -> thread(isDaemon = true) { runCatching { asked[id] = server.accept() } } }
        val store = store(catalog(servers.map { (id, server) -> entry(id, server.localPort) }))
        store.refreshCatalog(force = true)
        withTimeout(20_000L) { while (asked.isEmpty()) delay(20L) }
        val first = asked.keys.single()
        val second = servers.keys.single { it != first }

        store.uninstall(second)
        servers.getValue(first).close()
        asked.getValue(first).close()
        withTimeoutOrNull(3_000L) { while (!asked.containsKey(second)) delay(20L) }
        servers.getValue(second).close()
        asked[second]?.close()

        assertEquals("only the extension that is still installed is fetched", setOf(first), asked.keys.toSet())
        assertNull(host.bundleRepository.findInstalled(second))
    }

    /** "Update all" goes through the list it was tapped with. */
    @Test
    fun updatingAnExtensionThatIsGoneSaysNothing() = runBlocking {
        val store = store(catalog())
        store.refreshCatalog(force = true)
        store.awaitUpdateOffered()
        store.uninstall(ID)
        withTimeout(10_000L) { while (store.state.value.installed.any { it.id == ID }) delay(20L) }

        store.update(ID)

        assertEquals(emptyList<String>(), notices())
        assertNull(host.bundleRepository.findInstalled(ID))
    }

    /** The app can end after a copy was written and before it was approved, which its signer needs anew each time. */
    @Test
    fun aCopyOfTheAppWhoseUpdateWasCutOffIsSwitchedOnAtTheNextStart() = runBlocking {
        val spec = BundledExtensions.SPOTIFLAC
        installOld(spec.id, signer = "bundled:old", kind = ExtensionPublisherKind.Official.recorded)
        carry(spec)
        val (file, verified) = BundledExtensions.stageAndVerify(context, spec, host.compatibilityChecker)
        val written = host.bundleRepository.installVerified(
            file, verified, publisherId = CatalogIndex.OFFICIAL_PUBLISHER_ID, publisherKind = ExtensionPublisherKind.Official.recorded,
        )
        host.refreshDiscoveryAndReconcile()
        assertEquals("without the approval it is switched off", false, host.trustStore.getRecord(written.packageName)?.enabled)

        store(catalog())
        withTimeout(10_000L) { while (host.trustStore.getRecord(written.packageName)?.enabled != true) delay(20L) }

        assertEquals(spec.version, host.bundleRepository.findInstalled(spec.id)?.activeVersion)
    }

    private fun store(index: CatalogIndex) = BundleExtensionStore(
        context = context,
        hostProvider = { host },
        chartsEnabled = false,
        trustedKeysProvider = { setOf(key) },
        trustedCatalogKeysProvider = { setOf(key) },
        catalogFetcher = { _, _ -> VerifiedCatalog(index, """{"version":2,"extensions":[]}""".toByteArray(), "sig") },
    )

    /** Automatic updates wait for a network that is not metered. */
    private fun connectToWifi() {
        val wifi = ShadowNetworkInfo.newInstance(
            NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED,
        )
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(wifi)
    }

    /** Waits until the list shows the extension switched on, with its newer version on offer. */
    private suspend fun BundleExtensionStore.awaitUpdateOffered() = withTimeout(10_000L) {
        while (state.value.installed.none { it.id == ID && it.enabled && it.phase is ExtensionPhase.UpdateAvailable }) delay(20L)
    }

    private fun BundleRepository.isDownloading(): Boolean =
        extensionDirFor(ID).listFiles().orEmpty().any { it.name.startsWith(".download") }

    private fun notices(): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        val current = AppNotice::class.java.getDeclaredField("current").apply { isAccessible = true }.get(AppNotice) as? AppNotice.Item
        return listOfNotNull(current).plus(waiting).map { it.text }
    }

    // Nothing listens on this port, so the download fails at once.
    private fun catalog(entries: List<CatalogEntry> = listOf(entry(ID, port = 1))) = CatalogIndex(
        version = 2,
        extensions = entries,
        publishers = listOf(CatalogPublisher("sample", "Sample", PublisherKind.OFFICIAL, keys = setOf(key))),
    )

    private fun entry(id: String, port: Int) = CatalogEntry(
        id = id,
        name = "Sample",
        tagline = "",
        description = "",
        author = "Sample",
        iconUrl = "",
        brandColor = null,
        version = "1.1.0",
        bundleUrl = "https://127.0.0.1:$port/sample.sxt",
        sha256 = "deadbeef",
        sizeBytes = 1_000L,
        signerKey = key,
        minHostApi = 1,
        features = listOf("play"),
        sites = listOf("example.com"),
        signIn = "none",
        publisherId = "sample",
    )

    private companion object {
        const val ID = "org.sample.extension"
        const val OTHER = "org.sample.other"
    }
}
