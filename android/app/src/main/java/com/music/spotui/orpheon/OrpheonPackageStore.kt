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
package com.music.spotui.orpheon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Installs and lists Orpheon extension packages.
 *
 * A package is the same folder Orpheon installs: `manifest.json`, the script named by the
 * manifest's `main` field, and optional assets. Spotishit keeps each package under
 * `files/orpheon/<id>/` and leaves user settings and extension storage outside that folder, so
 * reinstalling or updating a package never clears them.
 *
 * Packages can arrive from a `.zip` file, a GitHub repository archive, or the inbox folders
 * `files/orpheon-inbox` and `Android/data/<package>/files/orpheon-packages`, which makes
 * sideloading with `adb push` possible without opening the app.
 */
class OrpheonPackageStore(context: Context) {

    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "orpheon")
    private val dataRoot = File(appContext.filesDir, "orpheon-data")
    private val stagingRoot = File(appContext.filesDir, "orpheon-staging")

    /** Installed packages, sorted by display name. */
    fun packages(): List<OrpheonPackage> {
        val folders = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return folders.mapNotNull { folder -> read(folder) }.sortedBy { it.manifest.name.lowercase() }
    }

    /** The installed package with [id], or null. */
    fun packageFor(id: String): OrpheonPackage? = root.resolve(id).takeIf { it.isDirectory }?.let(::read)

    /**
     * Installs the `.zip` at [zip]. The archive may hold the package at its root or inside one
     * top-level folder, which is how GitHub's branch archives are laid out.
     */
    fun installZip(zip: File, source: String = zip.name): Result<OrpheonPackage> = runCatching {
        val entries = readEntries(zip)
        installEntries(entries, source)
    }

    /** Removes the package and its private storage. Settings are kept for a later reinstall. */
    fun remove(id: String) {
        root.resolve(id).deleteRecursively()
        dataRoot.resolve(id).deleteRecursively()
    }

    /** The icon bundled with [pkg], or null when it has none or it is not a readable image. */
    fun icon(pkg: OrpheonPackage): Bitmap? {
        val name = pkg.manifest.icon ?: "icon.png"
        val file = File(pkg.directory, name)
        if (!file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    /**
     * Installs every `.zip` found in the inbox folders and deletes the archive after a successful
     * install. Returns the ids that were installed. A package that is already installed at the
     * same version is installed again, which keeps a pushed update simple.
     */
    fun importInbox(): List<String> {
        val folders = listOfNotNull(
            appContext.getExternalFilesDir(null)?.let { File(it, "orpheon-packages") },
            File(appContext.filesDir, "orpheon-inbox"),
        )
        val installed = mutableListOf<String>()
        for (folder in folders) {
            val zips = folder.listFiles { file -> file.isFile && file.name.endsWith(".zip", true) } ?: continue
            for (zip in zips) {
                val result = installZip(zip, "inbox:${zip.name}")
                if (result.isSuccess) {
                    installed += result.getOrThrow().manifest.id
                    zip.delete()
                    Log.i(TAG, "installed ${result.getOrThrow().manifest.name} from ${zip.name}")
                } else {
                    Log.w(TAG, "could not install ${zip.name}: ${result.exceptionOrNull()?.message}")
                }
            }
        }
        return installed
    }

    private fun read(folder: File): OrpheonPackage? {
        val manifestFile = File(folder, "manifest.json")
        if (!manifestFile.isFile) return null
        val manifest = OrpheonManifest.parse(runCatching { manifestFile.readBytes().decodeToString() }.getOrNull() ?: return null)
            ?: return null
        if (!File(folder, manifest.main).isFile) return null
        return OrpheonPackage(manifest, folder)
    }

    private fun installEntries(entries: Map<String, ByteArray>, source: String): OrpheonPackage {
        require(entries.isNotEmpty()) { "The archive is empty" }
        val manifestPath = entries.keys
            .filter { it == "manifest.json" || it.endsWith("/manifest.json") }
            .minByOrNull { it.count { character -> character == '/' } }
            ?: error("The archive has no manifest.json")
        val prefix = manifestPath.removeSuffix("manifest.json")
        val manifest = OrpheonManifest.parse(entries.getValue(manifestPath).toString(Charsets.UTF_8))
            ?: error("manifest.json is not a valid Orpheon manifest")
        val mainPath = prefix + manifest.main
        require(entries.containsKey(mainPath)) { "The package has no ${manifest.main}" }
        // The files are written to a folder of their own, which takes the place of the earlier
        // version once it is complete, so an install that fails or is cut off keeps that version.
        val staging = stagingRoot.resolve(manifest.id)
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            for ((path, bytes) in entries) {
                if (!path.startsWith(prefix)) continue
                val relative = path.removePrefix(prefix)
                if (relative.isBlank() || relative.endsWith("/")) continue
                val destination = File(staging, relative)
                destination.parentFile?.mkdirs()
                destination.writeBytes(bytes)
            }
            File(staging, "source.txt").writeText(source)
            val target = root.resolve(manifest.id)
            val old = File(root, manifest.id + ".old")
            root.mkdirs()
            old.deleteRecursively()
            if (target.exists() && !target.renameTo(old)) {
                error("The package could not be moved into place")
            }
            if (!staging.renameTo(target)) {
                if (old.exists()) old.renameTo(target)
                error("The package could not be moved into place")
            }
            old.deleteRecursively()
            return read(target) ?: error("The package could not be read after installing")
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun readEntries(zip: File): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                if (entry.isDirectory) continue
                if (name.startsWith("/") || name.split('/').any { it == ".." }) {
                    error("The archive contains an unsafe path: $name")
                }
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    require(total <= MAX_PACKAGE_BYTES) { "The package is larger than 20 MB" }
                    out.write(buffer, 0, read)
                }
                entries[name] = out.toByteArray()
            }
        }
        return entries
    }

    private companion object {
        const val TAG = "Orpheon"
        const val MAX_PACKAGE_BYTES = 20L * 1024 * 1024
    }
}
