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

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode

/**
 * Divides the code of an R8 build into two dex files of about the same size: the classes of this
 * repository and those of the libraries.
 *
 * On its own R8 fills the first file up to the limit of 65,536 methods. Android 10 and 11 check
 * the dex files of the app again in every extension process, and that check walks through the
 * class list of a file once for each of its classes. Two halves take much less time than one
 * large and one small file. R8 has no setting for the number of classes, but it puts the classes
 * of a start-up profile into a file of their own, so [DexSplitTask] writes such a profile.
 * `gradle.properties` switches off the second effect of a start-up profile, a new order of the
 * code within the files, because it makes the package larger.
 */
class DexSplitPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().all()) { variant ->
            if (!variant.isMinifyEnabled) return@onVariants
            val name = variant.name.replaceFirstChar(Char::uppercaseChar)
            val task = project.tasks.register("generate${name}DexSplit", DexSplitTask::class.java)
            variant.artifacts.forScope(ScopedArtifacts.Scope.ALL)
                .use(task)
                .toGet(ScopedArtifact.CLASSES, DexSplitTask::jars, DexSplitTask::folders)
            variant.sources.baselineProfiles?.addGeneratedSourceDirectory(task, DexSplitTask::profiles)
        }
    }
}

/** Writes the start-up profile that names every class and method of this repository. */
@CacheableTask
abstract class DexSplitTask : DefaultTask() {
    @get:Classpath
    @get:InputFiles
    abstract val jars: ListProperty<RegularFile>

    @get:Classpath
    @get:InputFiles
    abstract val folders: ListProperty<Directory>

    @get:OutputDirectory
    abstract val profiles: DirectoryProperty

    @TaskAction
    fun generate() {
        val inputs = jars.get().map(RegularFile::getAsFile) + folders.get().map(Directory::getAsFile)
        val rules = inputs.parallelStream().flatMap { input ->
            classFiles(input) { it.isAppClass }.map(::rules).stream()
        }.toList()
        // The methods are named as well: R8 puts the classes it makes from their lambdas next to them.
        profiles.file("startup-prof.txt").get().asFile.writeText(rules.sorted().joinToString(""))
    }

    private fun rules(bytes: ByteArray): String {
        val type = ClassNode().also {
            ClassReader(bytes).accept(it, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        return buildString {
            append("L${type.name};\n")
            type.methods.forEach { append("SL${type.name};->${it.name}${it.desc}\n") }
        }
    }
}
