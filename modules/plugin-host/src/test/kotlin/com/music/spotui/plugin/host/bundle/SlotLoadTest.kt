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

import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.v1.IExtensionNet
import com.music.spotui.plugin.api.v1.IExtensionSlot
import com.music.spotui.plugin.api.v1.IExtensionStorage
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Runs real slot loads against in-process slots and checks that a load its bind gave up on never
 * reaches another bind's instance, and that loads that do not return stay bounded and leave
 * nothing behind once they return.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SlotLoadTest {

    /** An in-process slot service; [gate] holds a load before it reaches the slot. */
    private class FakeSlot(val index: Int, var gate: CountDownLatch? = null) : IExtensionSlot.Stub() {
        /** Loads the host asked for, those behind the [gate] included. */
        val asked = AtomicInteger(0)
        val loads = AtomicInteger(0)
        val unloads = AtomicInteger(0)
        val unbinds = AtomicInteger(0)
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile var loaded: ISpotishitPlugin? = null

        /** Receives one element for each file with the app's own code that the host has sent. */
        val appCode = Channel<Unit>(Channel.UNLIMITED)

        /** Whether the slot says that it holds copies of the app's code, and how often it was asked. */
        @Volatile var holdsAppCode = true
        val appCodeQuestions = Channel<Unit>(Channel.UNLIMITED)

        val rests = AtomicInteger(0)

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                ExtensionSlotService.HOLDS_APP_CODE -> {
                    data.enforceInterface(interfaceDescriptor.orEmpty())
                    reply?.writeInt(if (holdsAppCode) 1 else 0)
                    appCodeQuestions.trySend(Unit)
                }
                ExtensionSlotService.APP_CODE -> {
                    data.enforceInterface(interfaceDescriptor.orEmpty())
                    data.readFileDescriptor()?.use { appCode.trySend(Unit) }
                }
                ExtensionSlotService.REST -> {
                    data.enforceInterface(interfaceDescriptor.orEmpty())
                    rests.incrementAndGet()
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }

        override fun loadExtension(
            extensionId: String?,
            entryClass: String?,
            dexFds: MutableList<ParcelFileDescriptor>?,
            net: IExtensionNet?,
            storage: IExtensionStorage?,
        ): ISpotishitPlugin {
            asked.incrementAndGet()
            gate?.await()
            loads.incrementAndGet()
            return ExampleTonePluginFixtureBinder(pluginId = extensionId.orEmpty()).also { loaded = it }
        }

        override fun unloadExtension() {
            unloads.incrementAndGet()
            loaded = null
        }
    }

    private val tempDir = kotlin.io.path.createTempDirectory("slot-load-test").toFile()

    private fun bundle(id: String) = InstalledBundle(
        manifest = BundleManifest(
            id = id, name = id, version = "1.0.0", apiVersion = 1,
            entryClass = "test.Entry", features = emptyList(), sites = emptyList(),
        ),
        signerKeyHex = "", bundleSha256 = "", activeVersion = "1.0.0", previousVersion = null,
        activeDir = tempDir, dataDir = tempDir, iconFile = null, dexFiles = emptyList(),
    )

    private val storage = ExtensionStorageBroker(tempDir, quotaBytes = 1024L)

    /** A manager over [count] in-process slots; [gates] holds loads of chosen slots. */
    private fun manager(
        count: Int, slots: ConcurrentHashMap<Int, FakeSlot>, gates: Map<Int, CountDownLatch> = emptyMap(), holdAppCode: Boolean = true,
    ) =
        ExtensionSlotManager(
            RuntimeEnvironment.getApplication(),
            slotClassNames = (0 until count).map { "Slot$it" },
        ).apply {
            connectSlot = { component ->
                val index = component.className.removePrefix("Slot").toInt()
                val slot = FakeSlot(index, gates[index]).apply { holdsAppCode = holdAppCode }
                slots[index] = slot
                // Like the real connection release, a connection is released once.
                ExtensionSlotManager.SlotConnection(slot, slot) {
                    if (slot.released.compareAndSet(false, true)) slot.unbinds.incrementAndGet()
                }
            }
        }

    /** Binds [id], which goes to the slot [index], and gives up once that slot was asked to load it. */
    private suspend fun CoroutineScope.abandonLoad(
        manager: ExtensionSlotManager, slots: Map<Int, FakeSlot>, index: Int, id: String,
    ) {
        val bind = async(Dispatchers.Default) { manager.bindBundle(bundle(id), storage) }
        withTimeout(WAIT_MS) { while ((slots[index]?.asked?.get() ?: 0) == 0) delay(5L) }
        bind.cancelAndJoin()
    }

    @Test
    @Config(sdk = [26, 28, 34])
    fun abandonedLoadHeldBeforeTheSlotCannotReplaceALaterBind() = runBlocking {
        val slots = ConcurrentHashMap<Int, FakeSlot>()
        val gateA = CountDownLatch(1)
        val manager = manager(3, slots, mapOf(0 to gateA))
        manager.unloadWaitMs = 100L
        try {
            // A's load is held before it reaches its slot, and its bind gives up.
            abandonLoad(manager, slots, 0, "x")
            val slotA = slots.getValue(0)
            assertEquals(0, slotA.loads.get())
            assertEquals(1, slotA.unbinds.get())

            // B binds the same extension meanwhile; it gets a slot of its own and publishes.
            val handleB = manager.bindBundle(bundle("x"), storage)
            val slotB = slots.values.single { it.loaded != null }
            assertNotEquals(slotA.index, slotB.index)

            // A resumes: it loads into its own slot, is unloaded there and gives the slot back.
            gateA.countDown()
            withTimeout(WAIT_MS) { while (manager.takenSlotCount() > 1) delay(10L) }
            assertEquals(1, slotA.loads.get())
            assertEquals(1, slotA.unloads.get())
            assertEquals(0, slotB.unloads.get())
            assertTrue(slotB.loaded === handleB.rootBinder)
            assertEquals(slotB.index, manager.slotFor("x"))
            handleB.unbind()
            assertEquals(1, slotB.unloads.get())
            withTimeout(WAIT_MS) { while (manager.takenSlotCount() > 0) delay(10L) }
        } finally {
            gateA.countDown()
            tempDir.deleteRecursively()
        }
    }

    /** Makes the app one that is installed from an APK with two compressed dex files. */
    private fun installApk() {
        val apk = tempDir.resolve("base.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(ByteArray(100_000))
            zip.putNextEntry(ZipEntry("classes2.dex"))
            zip.write(ByteArray(50_000))
        }
        RuntimeEnvironment.getApplication().applicationInfo.sourceDir = apk.path
    }

    @Test
    fun aSlotThatReadsTheCompiledAppGetsNoCopiesAndNoneAreWritten() = runBlocking {
        installApk()
        val slots = ConcurrentHashMap<Int, FakeSlot>()
        try {
            val handle = manager(1, slots, holdAppCode = false).bindBundle(bundle("x"), storage)
            val slot = slots.getValue(0)
            withTimeout(WAIT_MS) {
                slot.appCodeQuestions.receive()
                while (Thread.getAllStackTraces().keys.any { it.name == "ExtensionAppCode" }) delay(5L)
            }
            assertTrue(slot.appCode.tryReceive().isFailure)
            assertEquals(emptyList<String>(), RuntimeEnvironment.getApplication().codeCacheDir.list().orEmpty().filter { it.endsWith(".dex") })
            handle.unbind()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(sdk = [26, 28, 34])
    fun aSlotReceivesTheAppsUnpackedCode() = runBlocking {
        installApk()
        val slots = ConcurrentHashMap<Int, FakeSlot>()
        try {
            val handle = manager(1, slots).bindBundle(bundle("x"), storage)
            withTimeout(WAIT_MS) { repeat(2) { slots.getValue(0).appCode.receive() } }
            handle.unbind()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun aRestReachesTheSlotAndLeavesTheExtensionLoaded() = runBlocking {
        val slots = ConcurrentHashMap<Int, FakeSlot>()
        try {
            val handle = manager(1, slots).bindBundle(bundle("x"), storage)
            handle.rest()
            val slot = slots.getValue(0)
            assertEquals(1, slot.rests.get())
            assertEquals(handle.rootBinder, slot.loaded)
            handle.unbind()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun loadsThatDoNotReturnStayBoundedAndLeaveNothingBehind() = runBlocking {
        val slots = ConcurrentHashMap<Int, FakeSlot>()
        val stall = CountDownLatch(1)
        // Slots 0 and 1 hold their loads; slot 2 answers.
        val manager = manager(3, slots, mapOf(0 to stall, 1 to stall))
        manager.unloadWaitMs = 100L
        try {
            // Two abandoned loads of the stalled extension each keep their slot until they return.
            repeat(2) { index -> abandonLoad(manager, slots, index, "stalled") }
            assertEquals(2, manager.takenSlotCount())
            // Further binds are refused at once instead of adding loads and connections.
            repeat(3) {
                try {
                    manager.bindBundle(bundle("stalled"), storage)
                    fail("A third load of the stalled extension was started")
                } catch (expected: IllegalStateException) {
                }
            }
            assertEquals(2, slots.size)

            // Another extension loads in the free slot meanwhile.
            val other = manager.bindBundle(bundle("other"), storage)
            assertEquals(2, manager.slotFor("other"))

            // When the stalled loads return, each is unloaded, its connection was dropped once,
            // and its slot is free again; the extension then loads normally.
            stall.countDown()
            withTimeout(WAIT_MS) { while (manager.takenSlotCount() > 1) delay(10L) }
            listOf(0, 1).forEach { index ->
                val slot = slots.getValue(index)
                assertEquals(1, slot.loads.get())
                assertEquals(1, slot.unloads.get())
                assertEquals(1, slot.unbinds.get())
                assertNull(slot.loaded)
            }
            val recovered = async(Dispatchers.Default) { manager.bindBundle(bundle("stalled"), storage) }.await()
            assertTrue(recovered.rootBinder.asBinder() != null)
            recovered.unbind()
            other.unbind()
            withTimeout(WAIT_MS) { while (manager.takenSlotCount() > 0) delay(10L) }
        } finally {
            stall.countDown()
            tempDir.deleteRecursively()
        }
    }

    private companion object {
        /** An upper limit for something that happens for certain, long enough for a busy computer. */
        const val WAIT_MS = 20_000L
    }
}
