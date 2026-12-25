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
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import java.io.File
import java.util.zip.ZipFile

/**
 * Generates the R8 keep rules for everything the app looks up by name.
 *
 * R8 renames, inlines and removes members, and it does not see a use in
 * `PlaybackReflect.call(target, "name")`. Before each R8 build, [LookupRulesTask] reads the
 * compiled classes and writes one rule for every class and member that is named in such a
 * lookup, so a new lookup needs no hand-written rule. `docs/r8-reflection-audit.md` describes
 * the cases that still do.
 */
class LookupRulesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().all()) { variant ->
            if (!variant.isMinifyEnabled) return@onVariants
            val name = variant.name.replaceFirstChar(Char::uppercaseChar)
            val task = project.tasks.register("generate${name}LookupRules", LookupRulesTask::class.java) {
                it.rules.set(project.layout.buildDirectory.file("generated/lookup-rules/${variant.name}.pro"))
            }
            variant.artifacts.forScope(ScopedArtifacts.Scope.ALL)
                .use(task)
                .toGet(ScopedArtifact.CLASSES, LookupRulesTask::jars, LookupRulesTask::folders)
            variant.proguardFiles.add(task.flatMap(LookupRulesTask::rules))
        }
    }
}

/** Writes the keep rules for the names that the compiled app classes look up. */
@CacheableTask
abstract class LookupRulesTask : DefaultTask() {
    @get:Classpath
    @get:InputFiles
    abstract val jars: ListProperty<RegularFile>

    @get:Classpath
    @get:InputFiles
    abstract val folders: ListProperty<Directory>

    @get:OutputFile
    abstract val rules: RegularFileProperty

    @TaskAction
    fun generate() {
        val program = Program(jars.get().map(RegularFile::getAsFile) + folders.get().map(Directory::getAsFile))
        rules.get().asFile.writeText(program.rules())
    }
}

/** Packages whose code is compiled from this repository. */
private val APP_PACKAGES = listOf("com/music/spotui/", "com/metrolist/", "org/mozilla/geckoview/")

/** True for the internal name of a class that is compiled from this repository. */
internal val String.isAppClass get() = APP_PACKAGES.any(::startsWith)

/** The class files in [input], a jar or a class folder, whose internal name is [wanted]. */
internal fun classFiles(input: File, wanted: (String) -> Boolean = { true }): List<ByteArray> = if (input.isDirectory) {
    input.walk().filter { it.extension == "class" && wanted(it.relativeTo(input).invariantSeparatorsPath) }
        .map(File::readBytes).toList()
} else {
    ZipFile(input).use { zip ->
        zip.entries().asSequence()
            .filter { it.name.endsWith(".class") && !it.name.startsWith("META-INF/") && wanted(it.name) }
            .map { entry -> zip.getInputStream(entry).use { it.readBytes() } }.toList()
    }
}

/** Every class that goes into the APK, read from the jars and class folders in [inputs]. */
internal class Program(inputs: List<File>) {
    private val classes = inputs.parallelStream().flatMap { input -> classFiles(input).map(::parse).stream() }.toList()
    private val app = classes.filter { it.name.isAppClass }

    private fun parse(bytes: ByteArray): ClassNode {
        val reader = ClassReader(bytes)
        val skipped = if (reader.className.isAppClass) ClassReader.SKIP_FRAMES else ClassReader.SKIP_CODE
        return ClassNode().also { reader.accept(it, skipped or ClassReader.SKIP_DEBUG) }
    }

    fun rules(): String {
        val lookups = LookupNames(app)
        val classNames = classes.mapTo(HashSet()) { it.name.replace('/', '.') }
        val memberNames = classes.flatMapTo(HashSet()) { type -> type.methods.map { it.name } + type.fields.map { it.name } }
        val namedClasses = app.filterNot { it.name.endsWith("\$\$serializer") }
            .flatMapTo(sortedSetOf()) { it.constants() }.filter(classNames::contains)
        val (patterns, names) = (lookups.names - FIXED_NAMES).partition { '*' in it }
        val pattern = patterns.joinToString("|") { it.split('*').joinToString(".*", transform = Regex::escape) }.toRegex()
        // Kotlin adds a hash to the name of a function with value class parameters, as in
        // getSize-NH-jbRc. Helpers look such a function up by the part before the hash.
        val mangled = names.mapTo(HashSet()) { "$it-" }
        val namedMembers = memberNames.filter { name ->
            name in names || name.substringBefore('-') + "-" in mangled || pattern.matches(name)
        }.sorted()
        return buildString {
            appendLine("# Generated by ${LookupRulesTask::class.java.simpleName}: the classes and members that app code looks up by name.")
            appendLine("\n# Classes named in a string constant, with their constructors and Kotlin singletons.")
            namedClasses.forEach { appendLine("-keep class $it {\n    <init>(...);\n    *** INSTANCE;\n    *** Companion;\n}") }
            appendLine("\n# Members looked up on classes and objects that are known only at run time.")
            appendLine("-keepclassmembers class ** {")
            namedMembers.forEach { appendLine("    *** $it(...);\n    *** $it;") }
            appendLine("}")
            appendLine("\n# Methods that look up a name known only at run time. They need a rule in proguard-rules.pro:")
            lookups.unfollowed.forEach { appendLine("#   $it") }
        }
    }

    private companion object {
        /**
         * Names that need no rule: R8 never renames an override of a java.lang.Object method,
         * function objects implement kotlin.Function types, which are kept whole, and the two
         * singleton fields are part of the rule for named classes.
         */
        val FIXED_NAMES = setOf(
            "getClass", "hashCode", "equals", "toString", "notify", "notifyAll", "wait", "finalize",
            "invoke", "INSTANCE", "Companion",
        )
    }
}
