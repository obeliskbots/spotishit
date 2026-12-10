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

import android.os.Looper
import com.music.spotui.plugin.host.PluginHostError

/**
 * Abstraction for checking whether execution is currently on the Android main thread.
 */
fun interface MainThreadChecker {
    fun isMainThread(): Boolean
}

/**
 * Enforces the architecture invariant that Binder IPC transactions never run on the
 * Android main/UI thread.
 */
class MainThreadGuard(
    private val checker: MainThreadChecker = defaultChecker,
) {
    /**
     * Throws [MainThreadException] if the current thread is the main thread.
     */
    fun requireBackgroundThread(operation: String) {
        if (checker.isMainThread()) {
            throw MainThreadException(PluginHostError.MainThreadForbidden(operation))
        }
    }

    companion object {
        val defaultChecker: MainThreadChecker = MainThreadChecker {
            val mainLooper = try {
                Looper.getMainLooper()
            } catch (_: Throwable) {
                null
            }
            mainLooper != null && Looper.myLooper() === mainLooper
        }
    }
}

/**
 * Runtime exception raised when a Binder IPC call is attempted on the Android main thread.
 */
class MainThreadException(val hostError: PluginHostError.MainThreadForbidden) :
    IllegalStateException(hostError.message)
