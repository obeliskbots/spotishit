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
        val appInfo = appContext.packageManager.getApplicationInfo(plugin.packageName, 0)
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
        PathClassLoader(apkPaths, nativeLibraryDir, HostParentClassLoader(hostClassLoader))
}

/**
 * Parent of a Dangerous Mode plugin's class loader: every class resolves through the host's class
 * loader, except kotlinx.coroutines. The host's copy of that library is reduced by R8 to what the
 * host itself calls, so a plugin that bundles the library loads its own complete copy instead.
 * No plugin API type uses kotlinx.coroutines, so host and plugin still share every contract type.
 */
internal class HostParentClassLoader(private val host: ClassLoader) : ClassLoader(host) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (name.startsWith(PLUGIN_OWN_PREFIX)) throw ClassNotFoundException(name)
        return host.loadClass(name)
    }

    private companion object {
        const val PLUGIN_OWN_PREFIX = "kotlinx.coroutines."
    }
}
