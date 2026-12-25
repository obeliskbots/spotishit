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
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.util.Log
import com.music.spotui.plugin.api.v1.IExtensionSlot
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.host.binding.ConnectionRelease
import com.music.spotui.plugin.host.binding.PluginServiceConnector
import com.music.spotui.plugin.host.binding.ServiceBindingHandle
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.plugin.host.match.VersionWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Manages the pool of eight isolated process service slots (`ExtensionSlot0`..`ExtensionSlot7`),
 * assigning one slot per running sandboxed extension bundle.
 *
 * Each physical slot holds one load at a time. A bind takes a slot before it connects, and the
 * slot is given back only when the load has finished and its instance, if any, has been unloaded
 * and its connection dropped; it is never handed to another bind meanwhile. A load that its bind
 * gave up on therefore cannot reach an instance that a later bind loaded, because that bind runs
 * in another slot. Loads are bound to slots, so at most one load per slot is outstanding, and one
 * extension holds at most [MAX_SLOTS_PER_EXTENSION] slots, so loads of an extension that do not
 * return hold up only that extension.
 */
class ExtensionSlotManager(
    context: Context,
    private val slotClassNames: List<String> = DEFAULT_SLOT_CLASSES,
    private val onSiteDenied: ((extensionId: String, url: String, reason: String) -> Unit)? = null,
) {
    /** Whether an extension may request a file from the given byte to its end now. */
    @Volatile
    var mayFetchRest: (extensionId: String, from: Long) -> Boolean = { _, _ -> true }

    private val appContext = context.applicationContext
    private val appCode = AppCodeCopy(appContext)
    private val lock = Any()
    private val assignedSlots = mutableMapOf<Int, String>()

    /** The bind that holds each slot. Only that bind's load or handle gives the slot back. */
    private val slotOwners = mutableMapOf<Int, Any>()

    /**
     * Slots whose instance is being retired: unloaded by its handle, or loaded by a bind that gave
     * up on the load. A bind of the same extension waits a bounded time for these to end, so the
     * extension does not run in two processes at once in the usual case.
     */
    private val unloads = mutableMapOf<Int, SlotUnload>()

    /** A retirement in progress and the time it started, which bounds how long a bind waits for it. */
    private class SlotUnload(val done: CompletableDeferred<Unit>, val startedAtMs: Long)

    /**
     * Runs unload calls into slot processes. Each unload is a call into another process, and an
     * extension that does not answer must not hold up the thread that unbinds it.
     */
    private val unloadExecutor = Executors.newCachedThreadPool { task ->
        Thread(task, "ExtensionSlotUnload").apply { isDaemon = true }
    }

    /**
     * Runs load calls into slot processes, one thread per slot. A load is a call into another
     * process; the bind waits for its result in a way that its own timeout and cancellation can
     * end, and a load that returns after that is retired on this thread before its slot is given
     * back.
     */
    private val loadExecutor = ThreadPoolExecutor(
        slotClassNames.size, slotClassNames.size, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task -> Thread(task, "ExtensionSlotLoad").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }

    /** Connects to a slot's service. Tests replace it with an in-process slot. */
    internal var connectSlot: suspend (ComponentName) -> SlotConnection = { bindSlotService(it) }

    /** Longest wait of a bind for a retiring slot of the same extension. Tests shorten it. */
    @Volatile
    internal var unloadWaitMs: Long = UNLOAD_WAIT_MS

    /**
     * Returns the slot index currently occupied by [extensionId], or `null` if not running. A slot
     * whose extension is being retired does not count.
     */
    fun slotFor(extensionId: String): Int? = synchronized(lock) {
        assignedSlots.entries.firstOrNull { it.value == extensionId && it.key !in unloads }?.key
    }

    /** Slots that are taken, including slots whose load or unload has not finished. Tests only. */
    internal fun takenSlotCount(): Int = synchronized(lock) { assignedSlots.size }

    /** Allocates a free slot, binds the isolated process, loads the bundle's dex files, and returns a handle. */
    suspend fun bindBundle(
        bundle: InstalledBundle,
        storageBroker: ExtensionStorageBroker,
    ): ServiceBindingHandle {
        val owner = Any()
        val extensionId = bundle.manifest.id
        val slotIndex = allocateSlot(extensionId, owner)
        val slotClass = slotClassNames[slotIndex]
        val loadStarted = System.currentTimeMillis()
        ExtensionDebug.noteSlot(slotIndex, extensionId)
        ExtensionDebug.registerExtensionLog(extensionId, storageBroker.hostFile(ExtensionDebug.EXTENSION_LOG_FILE))
        val component = ComponentName(appContext.packageName, slotClass)

        // The songs an extension finds are compared with the wanted ones by word lists, which take
        // about 50 ms to prepare the first time. That happens here while the process starts, and not
        // on the thread that waits for the first song.
        thread(name = "VersionWords", isDaemon = true) { VersionWords.of("") }

        val slotConn = try {
            connectSlot(component)
        } catch (err: Throwable) {
            releaseSlot(slotIndex, extensionId, owner)
            throw err
        }

        thread(name = "ExtensionAppCode", isDaemon = true) { giveAppCode(slotConn.rawBinder) }

        fun handleFor(rootBinder: ISpotishitPlugin): ServiceBindingHandle = SlotHandle(
            rootBinder, slotConn, slotIndex, extensionId, owner,
        )

        // The load moves from queued to running to its result. The bind may abandon it while it is
        // queued (it is then never sent) or running (it is retired by the load thread when it
        // returns); whichever side moves the state second cleans up.
        val handoff = AtomicReference<Any?>(LOAD_QUEUED)
        val loadReturned = CompletableDeferred<Unit>()
        val loadTask = Runnable {
            if (!handoff.compareAndSet(LOAD_QUEUED, LOAD_RUNNING)) return@Runnable
            val dexFds = mutableListOf<ParcelFileDescriptor>()
            val result = runCatching {
                for (dexFile in bundle.dexFiles) {
                    dexFds += ParcelFileDescriptor.open(dexFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                val listenerSites: () -> List<String> = if (bundle.manifest.listenerSites) {
                    { ListenerSites.hosts(appContext, extensionId) }
                } else {
                    { emptyList() }
                }
                val rest = { from: Long -> mayFetchRest(extensionId, from) }
                val local = { host: String -> LocalNetworkAccess.refuses(appContext, host) }
                val netBroker = if (onSiteDenied != null) {
                    ExtensionNetBroker(extensionId, bundle.manifest.sites, listenerSites, rest, local, onSiteDenied = onSiteDenied)
                } else {
                    ExtensionNetBroker(extensionId, bundle.manifest.sites, listenerSites, rest, local)
                }
                slotConn.slotBinder.loadExtension(
                    extensionId,
                    bundle.manifest.entryClass,
                    dexFds,
                    netBroker,
                    storageBroker,
                ) ?: throw IllegalStateException("Slot returned null ISpotishitPlugin for $extensionId")
            }
            dexFds.forEach { runCatching { it.close() } }
            if (handoff.compareAndSet(LOAD_RUNNING, result)) {
                loadReturned.complete(Unit)
            } else {
                // The bind gave up while the load ran. Nothing will use the instance, so it is
                // unloaded here, and the slot is given back only after that.
                result.onSuccess { runCatching { slotConn.slotBinder.unloadExtension() } }
                slotConn.unbind()
                finishSlot(slotIndex, extensionId, owner)
                ExtensionDebug.record(
                    extensionId, ExtensionDebug.Kind.LIFECYCLE, ExtensionDebug.Level.INFO,
                    "A load in isolated slot $slotIndex returned after its bind ended and was released",
                    System.currentTimeMillis() - loadStarted,
                )
            }
        }
        try {
            loadExecutor.execute(loadTask)
        } catch (err: RejectedExecutionException) {
            slotConn.unbind()
            releaseSlot(slotIndex, extensionId, owner)
            throw err
        }
        try {
            try {
                loadReturned.await()
            } catch (cancel: CancellationException) {
                when {
                    handoff.compareAndSet(LOAD_QUEUED, LOAD_ABANDONED) -> {
                        // The load had not started; it is withdrawn and never reaches the service.
                        loadExecutor.remove(loadTask)
                        slotConn.unbind()
                        releaseSlot(slotIndex, extensionId, owner)
                    }
                    handoff.compareAndSet(LOAD_RUNNING, LOAD_ABANDONED) -> {
                        // The load is in the slot's process. The connection is dropped now, which
                        // lets the system end that process and so the call; the slot stays taken
                        // until the load thread has retired the load.
                        synchronized(lock) {
                            if (slotOwners[slotIndex] === owner) {
                                unloads[slotIndex] = SlotUnload(CompletableDeferred(), System.nanoTime() / 1_000_000L)
                            }
                        }
                        slotConn.unbind()
                    }
                    else -> {
                        // The load returned just before the cancel; release what it loaded here.
                        @Suppress("UNCHECKED_CAST")
                        (handoff.get() as Result<ISpotishitPlugin>).onSuccess { loaded ->
                            handleFor(loaded).let { handle -> unloadExecutor.execute { handle.unbind() } }
                        }.onFailure {
                            slotConn.unbind()
                            releaseSlot(slotIndex, extensionId, owner)
                        }
                    }
                }
                throw cancel
            }
            @Suppress("UNCHECKED_CAST")
            val rootBinder = (handoff.get() as Result<ISpotishitPlugin>).getOrThrow()
            ExtensionDebug.record(
                extensionId,
                ExtensionDebug.Kind.LIFECYCLE,
                ExtensionDebug.Level.INFO,
                "Loaded version ${bundle.manifest.version} in isolated slot $slotIndex (${bundle.dexFiles.size} dex)",
                System.currentTimeMillis() - loadStarted,
            )

            return handleFor(rootBinder)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            ExtensionDebug.record(
                extensionId,
                ExtensionDebug.Kind.LIFECYCLE,
                ExtensionDebug.Level.ERROR,
                "Loading in isolated slot $slotIndex failed: ${err.javaClass.simpleName}: ${err.message.orEmpty()}",
                System.currentTimeMillis() - loadStarted,
            )
            slotConn.unbind()
            releaseSlot(slotIndex, extensionId, owner)
            throw err
        }
    }

    /** Hands a slot's process the shared copies of the app's code if it holds copies of its own. The slot works the same without them. */
    private fun giveAppCode(slot: IBinder) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runCatching {
            if (!holdsAppCode(slot)) return
            appCode.forEachFile { code ->
                val data = Parcel.obtain()
                try {
                    data.writeInterfaceToken(slot.interfaceDescriptor.orEmpty())
                    data.writeFileDescriptor(code.fileDescriptor)
                    slot.transact(ExtensionSlotService.APP_CODE, data, null, IBinder.FLAG_ONEWAY)
                } finally {
                    data.recycle()
                }
            }
        }.onFailure { Log.i(TAG, "An extension process keeps its own copy of the app's code", it) }
    }

    private fun holdsAppCode(slot: IBinder): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(slot.interfaceDescriptor.orEmpty())
            return slot.transact(ExtensionSlotService.HOLDS_APP_CODE, data, reply, 0) && reply.readInt() != 0
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** The handle for an extension instance loaded into [slotIndex] by the bind [owner]. */
    private inner class SlotHandle(
        override val rootBinder: ISpotishitPlugin,
        private val slotConn: SlotConnection,
        private val slotIndex: Int,
        private val extensionId: String,
        private val owner: Any,
    ) : ServiceBindingHandle {
        /** Set by the first [unbind]; a handle is released once. */
        private val unbound = AtomicBoolean(false)

        override fun linkToDeath(recipient: IBinder.DeathRecipient) {
            try {
                slotConn.rawBinder.linkToDeath(recipient, 0)
            } catch (_: RemoteException) {
                recipient.binderDied()
            }
        }

        override fun unlinkToDeath(recipient: IBinder.DeathRecipient) {
            try {
                slotConn.rawBinder.unlinkToDeath(recipient, 0)
            } catch (_: RuntimeException) {
            }
        }

        override fun rest() {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(slotConn.rawBinder.interfaceDescriptor.orEmpty())
                slotConn.rawBinder.transact(ExtensionSlotService.REST, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: RemoteException) {
                // The process has ended, and its memory with it.
            } finally {
                data.recycle()
            }
        }

        override fun unbind() {
            if (!unbound.compareAndSet(false, true)) return
            val unload = SlotUnload(CompletableDeferred(), System.nanoTime() / 1_000_000L)
            synchronized(lock) {
                if (slotOwners[slotIndex] === owner) unloads[slotIndex] = unload
            }
            // The slot is given back once the unload call has returned and the binding has been
            // dropped, so an extension loaded into the slot after that starts in a new instance and
            // never sees the unload.
            val parts = AtomicInteger(2)
            val finishPart = {
                if (parts.decrementAndGet() == 0) finishSlot(slotIndex, extensionId, owner)
            }
            val returned = CountDownLatch(1)
            val started = try {
                unloadExecutor.execute {
                    try {
                        runCatching { slotConn.slotBinder.unloadExtension() }
                    } finally {
                        returned.countDown()
                        finishPart()
                    }
                }
                true
            } catch (_: Throwable) {
                false
            }
            try {
                // An unload that does not return in time is left running. Dropping the binding
                // below lets the system end the slot's process, which ends the call.
                if (started) returned.await(UNLOAD_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                runCatching { slotConn.unbind() }
                // An unload that could not be started has nothing left to wait for.
                if (!started) finishPart()
                finishPart()
            }
        }
    }

    /**
     * Gives [owner] a free slot for [extensionId]. A slot that is taken is never shared. While
     * slots of the extension are being retired, the bind waits until the first of them ends, but
     * only for what is left of [unloadWaitMs] since that retirement started; the unbind that
     * started it has usually waited most of that time already. The bind then fails at once when
     * the extension already holds [MAX_SLOTS_PER_EXTENSION] slots or no slot is free.
     * Internal for tests.
     */
    internal suspend fun allocateSlot(extensionId: String, owner: Any): Int {
        var waited = false
        while (true) {
            val (pending, waitMs) = synchronized(lock) {
                val slots = assignedSlots.filterValues { it == extensionId }.keys
                val retiring = slots.mapNotNull { unloads[it] }
                val now = System.nanoTime() / 1_000_000L
                val left = retiring.maxOfOrNull { unloadWaitMs - (now - it.startedAtMs) } ?: 0L
                if (retiring.isEmpty() || waited || left <= 0L) {
                    if (slots.size >= MAX_SLOTS_PER_EXTENSION) {
                        throw IllegalStateException("Earlier loads of $extensionId have not finished")
                    }
                    for (i in slotClassNames.indices) {
                        if (!assignedSlots.containsKey(i)) {
                            assignedSlots[i] = extensionId
                            slotOwners[i] = owner
                            return i
                        }
                    }
                    throw IllegalStateException("All ${slotClassNames.size} isolated extension slots are in use")
                }
                retiring.map { it.done } to left
            }
            waited = true
            withTimeoutOrNull(waitMs) {
                select<Unit> { pending.forEach { unload -> unload.onAwait { } } }
            }
        }
    }

    /**
     * Marks [slotIndex] as running [extensionId] and being retired since [startedAtMs], on the
     * millisecond clock of [System.nanoTime]. Completing the returned value ends the retirement
     * and frees the slot. Tests only.
     */
    internal fun beginUnloadForTest(slotIndex: Int, extensionId: String, startedAtMs: Long): CompletableDeferred<Unit> {
        val unload = SlotUnload(CompletableDeferred(), startedAtMs)
        val owner = Any()
        synchronized(lock) {
            assignedSlots[slotIndex] = extensionId
            slotOwners[slotIndex] = owner
            unloads[slotIndex] = unload
        }
        unload.done.invokeOnCompletion { finishSlot(slotIndex, extensionId, owner) }
        return unload.done
    }

    /** Gives [slotIndex] back after a retirement and wakes binds that wait for it. */
    private fun finishSlot(slotIndex: Int, extensionId: String, owner: Any) {
        val retired = synchronized(lock) {
            val entry = if (slotOwners[slotIndex] === owner) unloads.remove(slotIndex) else null
            releaseSlotLocked(slotIndex, extensionId, owner)
            entry
        }
        retired?.done?.complete(Unit)
    }

    private fun releaseSlot(slotIndex: Int, extensionId: String, owner: Any) = synchronized(lock) {
        releaseSlotLocked(slotIndex, extensionId, owner)
    }

    /** Gives up [slotIndex] if [owner] still holds it for [extensionId]. Called with [lock] held. */
    private fun releaseSlotLocked(slotIndex: Int, extensionId: String, owner: Any) {
        if (assignedSlots[slotIndex] == extensionId && slotOwners[slotIndex] === owner) {
            assignedSlots.remove(slotIndex)
            slotOwners.remove(slotIndex)
        }
    }

    /** A connection to one slot's service. */
    internal class SlotConnection(
        val slotBinder: IExtensionSlot,
        val rawBinder: IBinder,
        val unbind: () -> Unit,
    )

    private suspend fun bindSlotService(component: ComponentName): SlotConnection {
        val intent = Intent().setComponent(component)
        return suspendCancellableCoroutine { cont ->
            lateinit var release: ConnectionRelease

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) {
                        release.request()
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IOException("Null binder from $component")))
                        }
                        return
                    }
                    val slot = IExtensionSlot.Stub.asInterface(service)
                    if (slot == null) {
                        release.request()
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IOException("Binder is not IExtensionSlot: $component")))
                        }
                        return
                    }
                    if (cont.isActive) {
                        // A bind that is cancelled after this resume but before it continues never
                        // receives the connection, so the cancellation releases it.
                        cont.resume(SlotConnection(slot, service) { release.request() }) { _, _, _ ->
                            release.request(fromCancel = true)
                        }
                    } else {
                        release.request()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) = Unit

                override fun onBindingDied(name: ComponentName?) {
                    release.request()
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IOException("Slot binding died: $component")))
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    release.request()
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IOException("Slot returned null binding: $component")))
                    }
                }
            }

            release = ConnectionRelease { appContext.unbindService(conn) }
            cont.invokeOnCancellation { release.request(fromCancel = true) }

            val bound = try {
                appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            } catch (err: Throwable) {
                release.registered()
                release.request()
                if (cont.isActive) cont.resumeWith(Result.failure(err))
                return@suspendCancellableCoroutine
            }
            // A cancel that came while bindService ran is carried out here.
            release.registered()

            if (!bound) {
                release.request()
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(IOException("bindService returned false for $component")))
                }
            }
        }
    }

    companion object {
        private const val TAG = "ExtensionSlotManager"

        /**
         * Longest wait for a slot's unload, both for the unbind that started it and for a bind of
         * the same extension that waits for a retiring slot.
         */
        const val UNLOAD_WAIT_MS: Long = 3_000L

        /**
         * Slots one extension may hold at once, counting slots whose load or unload has not
         * finished; this bounds the loads of one extension that are outstanding.
         */
        const val MAX_SLOTS_PER_EXTENSION = 2

        /** States of a load before the bind or the load thread has taken its result. */
        private val LOAD_QUEUED = Any()
        private val LOAD_RUNNING = Any()
        private val LOAD_ABANDONED = Any()

        val DEFAULT_SLOT_CLASSES: List<String> = (0..7).map { idx ->
            "com.music.spotui.extensions.ExtensionSlot$idx"
        }
    }
}

/**
 * Routes [PluginServiceConnector.bind] to [ExtensionSlotManager] for installed sandboxed
 * bundles (`bundle:<id>`) and delegates APK plugins to [apkConnector].
 */
class CompositePluginServiceConnector(
    private val apkConnector: PluginServiceConnector,
    private val bundleRepository: BundleRepository,
    private val slotManager: ExtensionSlotManager,
) : PluginServiceConnector {

    override suspend fun bind(componentName: ComponentName): ServiceBindingHandle {
        val pkg = componentName.packageName
        if (pkg.startsWith(BundleRepository.BUNDLE_PACKAGE_PREFIX)) {
            val extensionId = pkg.removePrefix(BundleRepository.BUNDLE_PACKAGE_PREFIX)
            val bundle = bundleRepository.findInstalled(extensionId)
                ?: throw IOException("Sandboxed extension '$extensionId' is not installed")
            val storage = bundleRepository.storageBrokerFor(extensionId)
            return slotManager.bindBundle(bundle, storage)
        }
        return apkConnector.bind(componentName)
    }
}
