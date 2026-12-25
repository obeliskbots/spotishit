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
package com.music.spotui.plugin.host.binding

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.host.singleWorker
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.RejectedExecutionException

/**
 * Handle to an established service connection that can be cleanly unbound and
 * monitored for remote process death.
 */
interface ServiceBindingHandle {
    val rootBinder: ISpotishitPlugin
    fun linkToDeath(recipient: IBinder.DeathRecipient)
    fun unlinkToDeath(recipient: IBinder.DeathRecipient)
    fun unbind()

    /**
     * Tells the process behind the connection that it had no call for a while, so that it can give
     * back memory it holds without using. The connection and everything in the process stay ready.
     */
    fun rest() = Unit
}

/**
 * Abstracts Android `bindService` / `unbindService` for [PluginBindingManager].
 */
interface PluginServiceConnector {
    suspend fun bind(componentName: ComponentName): ServiceBindingHandle
}

/**
 * Releases one service connection exactly once.
 *
 * A release can be asked for before the connection is registered with the system, when a bind is
 * cancelled while `bindService` is still running. Unbinding then would find no connection, so the
 * release is carried out right after the registration instead. A release that a cancellation asks
 * for runs on a thread of its own, because a bind can be cancelled while the canceller holds a
 * lock, and unbinding is a call into the system.
 */
internal class ConnectionRelease(private val unbind: () -> Unit) {
    private var registered = false
    private var requested = false
    private var released = false

    /** Asks for the release. With [fromCancel], the unbind runs on a separate thread. */
    fun request(fromCancel: Boolean = false) {
        val now = synchronized(this) {
            requested = true
            if (registered && !released) {
                released = true
                true
            } else {
                false
            }
        }
        if (now) perform(fromCancel)
    }

    /**
     * Records that `bindService` has returned, whether or not it bound, and carries out a release
     * asked for before that.
     */
    fun registered() {
        val now = synchronized(this) {
            registered = true
            if (requested && !released) {
                released = true
                true
            } else {
                false
            }
        }
        if (now) perform(separateThread = false)
    }

    private fun perform(separateThread: Boolean) {
        val task = Runnable {
            try {
                unbind()
            } catch (_: IllegalArgumentException) {
                // The system no longer knows the connection.
            } catch (_: RuntimeException) {
            }
        }
        if (!separateThread) {
            task.run()
            return
        }
        try {
            unbinder.execute(task)
        } catch (_: RejectedExecutionException) {
            task.run()
        }
    }

    private companion object {
        /** One thread for releases that cancellations ask for; it ends when idle. */
        val unbinder = singleWorker("ServiceUnbind")
    }
}

/**
 * Production [PluginServiceConnector] using [Context.bindService] with [Context.BIND_AUTO_CREATE].
 */
class AndroidPluginServiceConnector(
    context: Context,
) : PluginServiceConnector {

    private val appContext = context.applicationContext

    override suspend fun bind(componentName: ComponentName): ServiceBindingHandle {
        val intent = Intent(PluginContract.ACTION_PLUGIN).setComponent(componentName)
        return suspendCancellableCoroutine { cont ->
            lateinit var release: ConnectionRelease

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) {
                        release.request()
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IllegalStateException("Null IBinder from $componentName")))
                        }
                        return
                    }
                    val root = ISpotishitPlugin.Stub.asInterface(service)
                    if (root == null) {
                        release.request()
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IllegalStateException("Binder does not implement ISpotishitPlugin")))
                        }
                        return
                    }
                    val handle = object : ServiceBindingHandle {
                        override val rootBinder: ISpotishitPlugin = root

                        override fun linkToDeath(recipient: IBinder.DeathRecipient) {
                            try {
                                service.linkToDeath(recipient, 0)
                            } catch (_: RemoteException) {
                                recipient.binderDied()
                            }
                        }

                        override fun unlinkToDeath(recipient: IBinder.DeathRecipient) {
                            try {
                                service.unlinkToDeath(recipient, 0)
                            } catch (_: RuntimeException) {
                            }
                        }

                        override fun unbind() {
                            release.request()
                        }
                    }
                    if (cont.isActive) {
                        // A bind that is cancelled after this resume but before it continues never
                        // receives the handle, so the cancellation releases the connection.
                        cont.resume(handle) { _, _, _ -> release.request(fromCancel = true) }
                    } else {
                        release.request()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    // Binder death notifications are handled via IBinder.DeathRecipient.
                }

                override fun onBindingDied(name: ComponentName?) {
                    release.request()
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IllegalStateException("Binding died for $componentName")))
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    release.request()
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IllegalStateException("Plugin returned null binding for $componentName")))
                    }
                }
            }

            release = ConnectionRelease { appContext.unbindService(conn) }
            cont.invokeOnCancellation { release.request(fromCancel = true) }

            val bound = try {
                appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            } catch (error: Throwable) {
                release.registered()
                release.request()
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(error))
                }
                return@suspendCancellableCoroutine
            }
            // A cancel that came while bindService ran is carried out here.
            release.registered()

            if (!bound) {
                release.request()
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(IllegalStateException("bindService returned false for $componentName")))
                }
            }
        }
    }
}
