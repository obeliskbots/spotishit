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

package com.music.spotui.buildlogic

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZ
import org.tukaani.xz.XZOutputStream

/**
 * Packages files that only the app itself reads as XZ, which is denser than the compression of an
 * APK.
 *
 * - The fonts of the app (`src/main/packed/fonts`) become `fonts/<name>.ttf.xz`; `AppFonts` unpacks one when it
 *   is needed.
 * - The extension bundles (`assets/extensions`) become one archive, `bundled/extensions.zip.xz`,
 *   because they have much of their code in common. `bundled/extensions.txt` names each bundle and its SHA-256.
 *   `BundledExtensions` reads both. The source folder itself is left out of the APK by
 *   `ignoreAssetsPatterns` in app/build.gradle.kts.
 */
class PackedAssetsPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val task = project.tasks.register("packedAssets", PackedAssetsTask::class.java) {
            it.fonts.from(project.fileTree("src/main/packed/fonts") { files -> files.include("*.ttf") })
            it.bundles.from(project.fileTree("src/main/assets/extensions") { files -> files.include("*.sxt") })
        }
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().all()) { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(task, PackedAssetsTask::assets)
        }
    }
}

/** Writes the packed fonts and the archive of the extension bundles. */
@CacheableTask
abstract class PackedAssetsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val fonts: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val bundles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun write() {
        val folder = assets.get().asFile
        folder.deleteRecursively()
        fonts.files.parallelStream().forEach { font ->
            folder.resolve("fonts/${font.name}.xz").write(smallestXz(font.readBytes()))
        }
        val files = bundles.files.sortedBy { it.name }
        if (files.isNotEmpty()) {
            folder.resolve("bundled/extensions.zip.xz").write(smallestXz(archive(files)))
            folder.resolve("bundled/extensions.txt").write(files.joinToString("\n") { "${it.name} ${sha256(it)}" }.toByteArray())
        }
    }

    /**
     * A ZIP file with the files of all [bundles], each under the name of its bundle. Files of one kind
     * follow each other and are not compressed one by one, so that what they have in common is
     * stored once when the whole archive is compressed.
     */
    private fun archive(bundles: List<File>): ByteArray {
        val files = bundles.flatMap { bundle ->
            ZipFile(bundle).use { zip -> zip.entries().toList().map { "${bundle.name}/${it.name}" to zip.getInputStream(it).readBytes() } }
        }.sortedBy { (name, _) -> name.substringAfter('/') }
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            for ((name, content) in files) {
                // A fixed date keeps the output the same from build to build.
                zip.putNextEntry(ZipEntry(name).apply { timeLocal = LocalDateTime.of(1980, 1, 1, 0, 0) })
                zip.write(content)
            }
        }
        return bytes.toByteArray()
    }

    /** [data] as XZ. Which model compresses best depends on the kind of data, so several are tried. */
    private fun smallestXz(data: ByteArray): ByteArray = MODELS.map { (literalContext, position) ->
        val options = LZMA2Options(LZMA2Options.PRESET_MAX).apply {
            setLcLp(literalContext, position)
            pb = position
            niceLen = LZMA2Options.NICE_LEN_MAX
            depthLimit = 512
            dictSize = maxOf(LZMA2Options.DICT_SIZE_MIN, data.size)
        }
        ByteArrayOutputStream().also { out -> XZOutputStream(out, options, XZ.CHECK_CRC32).use { it.write(data) } }.toByteArray()
    }.minBy { it.size }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun File.write(content: ByteArray) {
        parentFile.mkdirs()
        writeBytes(content)
    }

    private companion object {
        /** Literal context bits, and position bits: 0 for plain bytes, 1 for tables of 16-bit values. */
        val MODELS = listOf(3 to 0, 3 to 1, 2 to 1, 1 to 1, 0 to 1)
    }
}
