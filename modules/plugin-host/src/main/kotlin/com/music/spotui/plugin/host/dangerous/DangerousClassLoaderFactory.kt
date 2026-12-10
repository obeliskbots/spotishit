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
package com.music.spotui.plugin.host.dangerous

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import dalvik.system.PathClassLoader
import java.io.File

/**
 * Creates a [ClassLoader] for loading an approved Dangerous Mode plugin in-process with the app
 * classloader as its parent.
 */
interface DangerousClassLoaderFactory {
    fun createClassLoader(plugin: DiscoveredPlugin): ClassLoader
}

/**
 * Production [DangerousClassLoaderFactory] creating a [PathClassLoader] backed by the plugin APK.
 * Parent-first lookup resolves every host class from the app; classes absent from the app load
 * from the plugin APK.
 */
class AndroidDangerousClassLoaderFactory(
    context: Context,
    private val hostClassLoader: ClassLoader = AndroidDangerousClassLoaderFactory::class.java.classLoader
        ?: ClassLoader.getSystemClassLoader(),
) : DangerousClassLoaderFactory {

    private val appContext = context.applicationContext

    override fun createClassLoader(plugin: DiscoveredPlugin): ClassLoader {
        // The flags overload exists from API 33. Earlier releases use the int overload, which
        // takes the same zero flags.
        val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.getApplicationInfo(
                plugin.packageName,
                PackageManager.ApplicationInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getApplicationInfo(plugin.packageName, 0)
        }
        val apkPaths = buildList {
            appInfo.sourceDir?.let(::add)
            appInfo.splitSourceDirs?.forEach(::add)
        }.joinToString(File.pathSeparator)

        require(apkPaths.isNotEmpty()) {
            "No APK path found for dangerous plugin ${plugin.packageName}"
        }

        return createPathClassLoader(apkPaths, appInfo.nativeLibraryDir)
    }

    internal fun createPathClassLoader(apkPaths: String, nativeLibraryDir: String?): PathClassLoader =
        PathClassLoader(apkPaths, nativeLibraryDir, hostClassLoader)
}
