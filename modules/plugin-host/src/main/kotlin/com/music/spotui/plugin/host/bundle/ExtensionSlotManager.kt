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
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.music.spotui.plugin.api.v1.IExtensionSlot
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.host.binding.PluginServiceConnector
import com.music.spotui.plugin.host.binding.ServiceBindingHandle
import com.music.spotui.plugin.host.debug.ExtensionDebug
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume

/**
 * Manages the pool of eight isolated process service slots (`ExtensionSlot0`..`ExtensionSlot7`),
 * assigning one slot per running sandboxed extension bundle.
 */
class ExtensionSlotManager(
    context: Context,
    private val slotClassNames: List<String> = DEFAULT_SLOT_CLASSES,
    private val onSiteDenied: ((extensionId: String, url: String, reason: String) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val assignedSlots = mutableMapOf<Int, String>()

    /** Returns the slot index currently occupied by [extensionId], or `null` if not running. */
    fun slotFor(extensionId: String): Int? = synchronized(lock) {
        assignedSlots.entries.firstOrNull { it.value == extensionId }?.key
    }

    /** Allocates a free slot, binds the isolated process, loads the bundle's dex files, and returns a handle. */
    suspend fun bindBundle(
        bundle: InstalledBundle,
        storageBroker: ExtensionStorageBroker,
    ): ServiceBindingHandle {
        val slotIndex = allocateSlot(bundle.manifest.id)
        val slotClass = slotClassNames[slotIndex]
        val loadStarted = System.currentTimeMillis()
        ExtensionDebug.noteSlot(slotIndex, bundle.manifest.id)
        ExtensionDebug.registerExtensionLog(bundle.manifest.id, storageBroker.hostFile(ExtensionDebug.EXTENSION_LOG_FILE))
        val component = ComponentName(appContext.packageName, slotClass)

        val slotConn = try {
            bindSlotService(component)
        } catch (err: Throwable) {
            releaseSlot(slotIndex, bundle.manifest.id)
            throw err
        }

        val dexFds = mutableListOf<ParcelFileDescriptor>()
        try {
            val rootBinder = withContext(Dispatchers.IO) {
                for (dexFile in bundle.dexFiles) {
                    dexFds += ParcelFileDescriptor.open(dexFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                val netBroker = if (onSiteDenied != null) {
                    ExtensionNetBroker(bundle.manifest.id, bundle.manifest.sites, onSiteDenied = onSiteDenied)
                } else {
                    ExtensionNetBroker(bundle.manifest.id, bundle.manifest.sites)
                }
                slotConn.slotBinder.loadExtension(
                    bundle.manifest.id,
                    bundle.manifest.entryClass,
                    dexFds,
                    netBroker,
                    storageBroker,
                ) ?: throw IllegalStateException("Slot returned null ISpotishitPlugin for ${bundle.manifest.id}")
            }
            dexFds.forEach { runCatching { it.close() } }
            ExtensionDebug.record(
                bundle.manifest.id,
                ExtensionDebug.Kind.LIFECYCLE,
                ExtensionDebug.Level.INFO,
                "Loaded version ${bundle.manifest.version} in isolated slot $slotIndex (${bundle.dexFiles.size} dex)",
                System.currentTimeMillis() - loadStarted,
            )

            return object : ServiceBindingHandle {
                override val rootBinder: ISpotishitPlugin = rootBinder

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

                override fun unbind() {
                    runCatching { slotConn.slotBinder.unloadExtension() }
                    slotConn.unbind()
                    releaseSlot(slotIndex, bundle.manifest.id)
                }
            }
        } catch (err: Throwable) {
            ExtensionDebug.record(
                bundle.manifest.id,
                ExtensionDebug.Kind.LIFECYCLE,
                ExtensionDebug.Level.ERROR,
                "Loading in isolated slot $slotIndex failed: ${err.javaClass.simpleName}: ${err.message.orEmpty()}",
                System.currentTimeMillis() - loadStarted,
            )
            dexFds.forEach { runCatching { it.close() } }
            slotConn.unbind()
            releaseSlot(slotIndex, bundle.manifest.id)
            throw err
        }
    }

    private fun allocateSlot(extensionId: String): Int = synchronized(lock) {
        val existing = assignedSlots.entries.firstOrNull { it.value == extensionId }?.key
        if (existing != null) return existing
        for (i in slotClassNames.indices) {
            if (!assignedSlots.containsKey(i)) {
                assignedSlots[i] = extensionId
                return i
            }
        }
        throw IllegalStateException("All ${slotClassNames.size} isolated extension slots are in use")
    }

    private fun releaseSlot(slotIndex: Int, extensionId: String) = synchronized(lock) {
        if (assignedSlots[slotIndex] == extensionId) {
            assignedSlots.remove(slotIndex)
        }
    }

    private data class SlotConnection(
        val slotBinder: IExtensionSlot,
        val rawBinder: IBinder,
        val unbind: () -> Unit,
    )

    private suspend fun bindSlotService(component: ComponentName): SlotConnection {
        val intent = Intent().setComponent(component)
        return suspendCancellableCoroutine { cont ->
            var unbindInvoked = false
            var connRef: ServiceConnection? = null

            fun safeUnbind(conn: ServiceConnection) {
                if (!unbindInvoked) {
                    unbindInvoked = true
                    try {
                        appContext.unbindService(conn)
                    } catch (_: IllegalArgumentException) {
                    }
                }
            }

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) {
                        safeUnbind(this)
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IOException("Null binder from $component")))
                        }
                        return
                    }
                    val slot = IExtensionSlot.Stub.asInterface(service)
                    if (slot == null) {
                        safeUnbind(this)
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IOException("Binder is not IExtensionSlot: $component")))
                        }
                        return
                    }
                    val outer = this
                    if (cont.isActive) {
                        cont.resume(SlotConnection(slot, service) { safeUnbind(outer) })
                    } else {
                        safeUnbind(this)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) = Unit

                override fun onBindingDied(name: ComponentName?) {
                    safeUnbind(this)
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IOException("Slot binding died: $component")))
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    safeUnbind(this)
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IOException("Slot returned null binding: $component")))
                    }
                }
            }

            connRef = conn
            cont.invokeOnCancellation { connRef?.let(::safeUnbind) }

            val bound = try {
                appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            } catch (err: Throwable) {
                safeUnbind(conn)
                if (cont.isActive) cont.resumeWith(Result.failure(err))
                return@suspendCancellableCoroutine
            }

            if (!bound) {
                safeUnbind(conn)
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(IOException("bindService returned false for $component")))
                }
            }
        }
    }

    companion object {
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
