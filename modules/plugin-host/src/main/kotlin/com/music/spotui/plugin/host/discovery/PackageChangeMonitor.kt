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
package com.music.spotui.plugin.host.discovery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.Closeable

/**
 * Package installation lifecycle change observed from Android system broadcasts.
 */
data class PackageChangeEvent(
    val action: String,
    val packageName: String,
    val replacing: Boolean,
)

/**
 * Listens for Android package install, update, change, and removal broadcasts without polling.
 */
class PackageChangeMonitor(
    context: Context,
) : Closeable {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var registered = false

    private val _events = MutableSharedFlow<PackageChangeEvent>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Stream of observed package lifecycle changes. */
    val events: SharedFlow<PackageChangeEvent> = _events.asSharedFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val pkg = intent.data?.schemeSpecificPart ?: return
            val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            _events.tryEmit(
                PackageChangeEvent(
                    action = action,
                    packageName = pkg,
                    replacing = replacing,
                ),
            )
        }
    }

    /** Registers the package change receiver if not already active. */
    fun start() {
        synchronized(lock) {
            if (registered) return
            registered = true
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    /** Unregisters the package change receiver. */
    override fun close() {
        synchronized(lock) {
            if (!registered) return
            registered = false
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
