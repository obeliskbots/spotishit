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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Handle to an established service connection that can be cleanly unbound and
 * monitored for remote process death.
 */
interface ServiceBindingHandle {
    val rootBinder: ISpotishitPlugin
    fun linkToDeath(recipient: IBinder.DeathRecipient)
    fun unlinkToDeath(recipient: IBinder.DeathRecipient)
    fun unbind()
}

/**
 * Abstracts Android `bindService` / `unbindService` for [PluginBindingManager].
 */
interface PluginServiceConnector {
    suspend fun bind(componentName: ComponentName): ServiceBindingHandle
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
            var connectionRef: ServiceConnection? = null
            var unbindInvoked = false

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
                            cont.resumeWith(Result.failure(IllegalStateException("Null IBinder from $componentName")))
                        }
                        return
                    }
                    val root = ISpotishitPlugin.Stub.asInterface(service)
                    if (root == null) {
                        safeUnbind(this)
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IllegalStateException("Binder does not implement ISpotishitPlugin")))
                        }
                        return
                    }
                    val outerConn = this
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
                            safeUnbind(outerConn)
                        }
                    }
                    if (cont.isActive) {
                        cont.resume(handle)
                    } else {
                        safeUnbind(this)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    // Binder death notifications are handled via IBinder.DeathRecipient.
                }

                override fun onBindingDied(name: ComponentName?) {
                    safeUnbind(this)
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IllegalStateException("Binding died for $componentName")))
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    safeUnbind(this)
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(IllegalStateException("Plugin returned null binding for $componentName")))
                    }
                }
            }

            connectionRef = conn
            cont.invokeOnCancellation {
                connectionRef?.let(::safeUnbind)
            }

            val bound = try {
                appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            } catch (error: Throwable) {
                safeUnbind(conn)
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(error))
                }
                return@suspendCancellableCoroutine
            }

            if (!bound) {
                safeUnbind(conn)
                if (cont.isActive) {
                    cont.resumeWith(Result.failure(IllegalStateException("bindService returned false for $componentName")))
                }
            }
        }
    }
}
