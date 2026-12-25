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

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.music.spotui.plugin.host.bundle.CatalogEntry
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.CatalogPublisher
import com.music.spotui.plugin.host.bundle.PublisherKind
import com.music.spotui.plugin.host.bundle.VerifiedCatalog
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class BundleExtensionStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** The page is left while a newer list loads: the store keeps neither its loading state nor the old list. */
    @Test
    fun `leaving the page while the list loads still finishes it`() = runBlocking {
        val key = "a".repeat(64)
        val gate = CompletableDeferred<Unit>()
        var fetched = 0
        val store = BundleExtensionStore(
            context = testContext(tempFolder.newFolder("files")),
            hostProvider = { null },
            chartsEnabled = false,
            trustedKeysProvider = { setOf(key) },
            trustedCatalogKeysProvider = { setOf(key) },
            catalogFetcher = { _, _ ->
                if (++fetched == 2) runBlocking { gate.await() }
                VerifiedCatalog(
                    index = CatalogIndex(
                        version = 2,
                        extensions = listOf(sampleEntry(id = "com.music.spotui.plugin.youtube", name = "YouTube", version = "1.0.$fetched", key = key)),
                        publishers = listOf(CatalogPublisher("obeliskbots", "Obelisk Bots", PublisherKind.OFFICIAL, keys = setOf(key))),
                    ),
                    rawBytes = """{"version":2,"extensions":[]}""".toByteArray(),
                    signatureBase64 = "sig",
                )
            },
        )
        store.refreshCatalog(force = false)
        val page = async(kotlinx.coroutines.Dispatchers.Default) { store.refreshCatalog(force = true) }
        while (store.state.value.catalogStatus !is CatalogStatus.Loading) kotlinx.coroutines.delay(5)
        page.cancel()
        gate.complete(Unit)
        page.join()
        store.refreshCatalog(force = false)
        assertEquals(CatalogStatus.Idle, store.state.value.catalogStatus)
        assertEquals(listOf("1.0.2"), store.state.value.discover.map { it.latestVersion })
    }

    /** A list that is built slowly from the old catalog must not replace the one of the new catalog. */
    @Test
    fun `a list that was begun earlier does not replace a later one`() = runBlocking {
        val key = "a".repeat(64)
        val begun = CountDownLatch(1)
        val gate = CountDownLatch(1)
        var fetched = 0
        var slow: Thread? = null
        val store = BundleExtensionStore(
            context = testContext(tempFolder.newFolder("files")),
            hostProvider = { null },
            chartsEnabled = false,
            trustedKeysProvider = {
                // Asked while the list is built, after the catalog has been read.
                if (Thread.currentThread() === slow) {
                    begun.countDown()
                    gate.await(10, TimeUnit.SECONDS)
                }
                setOf(key)
            },
            trustedCatalogKeysProvider = { setOf(key) },
            catalogFetcher = { _, _ ->
                fetched++
                VerifiedCatalog(
                    index = CatalogIndex(
                        version = 2,
                        extensions = listOf(sampleEntry(id = "com.music.spotui.plugin.youtube", name = "YouTube", version = "1.0.$fetched", key = key)),
                        publishers = listOf(CatalogPublisher("obeliskbots", "Obelisk Bots", PublisherKind.OFFICIAL, keys = setOf(key))),
                    ),
                    rawBytes = """{"version":2,"extensions":[]}""".toByteArray(),
                    signatureBase64 = "sig",
                )
            },
        )
        store.refreshCatalog(force = false)
        val older = Thread { runBlocking { store.setDeveloperMode(true) } }.also { slow = it }
        older.start()
        assertTrue(begun.await(10, TimeUnit.SECONDS))
        store.refreshCatalog(force = true)
        gate.countDown()
        older.join()
        assertEquals(listOf("1.0.2"), store.state.value.discover.map { it.latestVersion })
    }

    @Test
    fun `refreshCatalog uses 10-minute stale-while-revalidate and coalesces concurrent calls`() = runBlocking {
        val nowMs = AtomicLong(1_000_000L)
        val fetches = AtomicInteger(0)
        val key = "a".repeat(64)
        val v1Entry = sampleEntry(id = "com.music.spotui.plugin.youtube", name = "YouTube", version = "1.0.1", key = key)
        val v2Entry = sampleEntry(id = "com.music.spotui.plugin.noteburner", name = "NoteBurner", version = "1.0.0", key = key, minHostApi = 4, hostAccounts = listOf("spotify"))
        val gate = CompletableDeferred<Unit>()
        var useGate = false

        val store = BundleExtensionStore(
            context = testContext(tempFolder.newFolder("files")),
            hostProvider = { null },
            chartsEnabled = false,
            trustedKeysProvider = { setOf(key) },
            trustedCatalogKeysProvider = { setOf(key) },
            clockMs = { nowMs.get() },
            catalogFetcher = { _, _ ->
                val n = fetches.incrementAndGet()
                if (useGate && n == 2) {
                    runBlocking { gate.await() }
                }
                val entries = if (n == 1) listOf(v1Entry) else listOf(v1Entry, v2Entry)
                VerifiedCatalog(
                    index = CatalogIndex(
                        version = 2,
                        extensions = entries,
                        publishers = listOf(CatalogPublisher("obeliskbots", "Obelisk Bots", PublisherKind.OFFICIAL, keys = setOf(key))),
                    ),
                    rawBytes = """{"version":2,"extensions":[]}""".toByteArray(),
                    signatureBase64 = "sig",
                )
            },
        )

        // Initial fetch populates cache.
        store.refreshCatalog(force = false)
        assertEquals(1, fetches.get())
        assertEquals(listOf("com.music.spotui.plugin.youtube"), store.state.value.discover.map { it.id })

        // Within 10-minute TTL, non-forced refresh is skipped.
        nowMs.addAndGet(9 * 60_000L)
        store.refreshCatalog(force = false)
        assertEquals(1, fetches.get())

        // After 10 minutes, SWR keeps v1 visible while fetching v2, and coalesces concurrent callers.
        nowMs.addAndGet(2 * 60_000L)
        useGate = true
        val first = async { store.refreshCatalog(force = false) }
        val second = async { store.refreshCatalog(force = false) }

        // Poll briefly until in-flight Loading state is observable while stale entries remain listed.
        repeat(40) {
            if (store.state.value.catalogStatus is CatalogStatus.Loading) return@repeat
            kotlinx.coroutines.delay(10)
        }
        assertEquals(CatalogStatus.Loading, store.state.value.catalogStatus)
        assertEquals(listOf("com.music.spotui.plugin.youtube"), store.state.value.discover.map { it.id })

        gate.complete(Unit)
        awaitAll(first, second)

        assertEquals(2, fetches.get())
        assertEquals(CatalogStatus.Idle, store.state.value.catalogStatus)
        assertEquals(
            listOf("com.music.spotui.plugin.youtube", "com.music.spotui.plugin.noteburner"),
            store.state.value.discover.map { it.id },
        )
    }

    @Test
    fun `NoteBurner with minHostApi 4 is available on API 4 host and gated on API 3 host`() = runBlocking {
        val key = "b".repeat(64)
        val nb = sampleEntry(
            id = "com.music.spotui.plugin.noteburner",
            name = "NoteBurner",
            version = "1.0.0",
            key = key,
            minHostApi = 4,
            hostAccounts = listOf("spotify"),
        )
        val catalog = VerifiedCatalog(
            index = CatalogIndex(
                version = 2,
                extensions = listOf(nb),
                publishers = listOf(CatalogPublisher("obeliskbots", "Obelisk Bots", PublisherKind.OFFICIAL, keys = setOf(key))),
            ),
            rawBytes = """{"version":2,"extensions":[]}""".toByteArray(),
            signatureBase64 = "sig",
        )

        val api4Store = BundleExtensionStore(
            context = testContext(tempFolder.newFolder("files-api4")),
            hostProvider = { null },
            chartsEnabled = false,
            trustedKeysProvider = { setOf(key) },
            trustedCatalogKeysProvider = { setOf(key) },
            catalogFetcher = { _, _ -> catalog },
            compatibilityChecker = ApiCompatibilityChecker(hostApiVersion = 4),
        )
        api4Store.refreshCatalog(force = true)
        val api4Listing = api4Store.state.value.discover.single()
        assertEquals(ExtensionPhase.NotInstalled(available = true), api4Listing.phase)
        assertEquals(listOf("spotify"), api4Listing.hostAccounts)
        assertEquals("https://obeliskbots.us/icon.png", api4Listing.iconUrl)

        val api3Store = BundleExtensionStore(
            context = testContext(tempFolder.newFolder("files-api3")),
            hostProvider = { null },
            chartsEnabled = false,
            trustedKeysProvider = { setOf(key) },
            trustedCatalogKeysProvider = { setOf(key) },
            catalogFetcher = { _, _ -> catalog },
            compatibilityChecker = ApiCompatibilityChecker(hostApiVersion = 3),
        )
        api3Store.refreshCatalog(force = true)
        val api3Listing = api3Store.state.value.discover.single()
        assertEquals(ExtensionPhase.NotInstalled(available = false), api3Listing.phase)
    }

    private fun sampleEntry(
        id: String,
        name: String,
        version: String,
        key: String,
        minHostApi: Int = 1,
        hostAccounts: List<String> = emptyList(),
    ) = CatalogEntry(
        id = id,
        name = name,
        tagline = "Tagline",
        description = "Description",
        author = "Obelisk Bots",
        iconUrl = "https://obeliskbots.us/icon.png",
        brandColor = 0xFF6366F1L,
        version = version,
        bundleUrl = "https://obeliskbots.us/$id/$version.sxt",
        sha256 = "deadbeef",
        sizeBytes = 819_686L,
        signerKey = key,
        minHostApi = minHostApi,
        features = listOf("play", "download"),
        sites = listOf("spotify.com"),
        signIn = "none",
        publisherId = "obeliskbots",
        hostAccounts = hostAccounts,
    )

    private fun testContext(filesDir: File): Context {
        val prefs = inMemoryPrefs()
        return object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getFilesDir(): File = filesDir
            override fun getExternalFilesDir(type: String?): File? = null
            override fun getPackageName(): String = "com.music.spotishit"
            override fun getSystemService(name: String): Any? = null
        }
    }

    private fun inMemoryPrefs(): SharedPreferences {
        val data = LinkedHashMap<String, Any?>()
        return Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> data[args[0] as String] as? String ?: args[1] as? String
                "getLong" -> (data[args[0] as String] as? Long) ?: (args[1] as Long)
                "getBoolean" -> (data[args[0] as String] as? Boolean) ?: (args[1] as Boolean)
                "getInt" -> (data[args[0] as String] as? Int) ?: (args[1] as Int)
                "contains" -> data.containsKey(args[0] as String)
                "edit" -> inMemoryEditor(data)
                else -> defaultReturn(method.returnType)
            }
        } as SharedPreferences
    }

    private fun inMemoryEditor(data: MutableMap<String, Any?>): SharedPreferences.Editor {
        val pending = LinkedHashMap<String, Any?>()
        var clear = false
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { _, method, args ->
            when (method.name) {
                "putString", "putLong", "putBoolean", "putInt" -> {
                    pending[args[0] as String] = args[1]
                    editor
                }
                "remove" -> {
                    pending[args[0] as String] = null
                    editor
                }
                "clear" -> {
                    clear = true
                    editor
                }
                "apply", "commit" -> {
                    if (clear) data.clear()
                    pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                    if (method.name == "commit") true else Unit
                }
                else -> editor
            }
        } as SharedPreferences.Editor
        return editor
    }

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        else -> null
    }
}
