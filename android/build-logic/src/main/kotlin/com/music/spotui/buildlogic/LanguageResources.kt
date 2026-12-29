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
import groovy.json.JsonSlurper
import javax.xml.parsers.DocumentBuilderFactory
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
import org.w3c.dom.Element

/** The Android string files of a module whose translations are generated. */
interface LanguageResources {
    /** Files of `res/values` with English texts that Android itself shows, in the language of the system. */
    val english: ConfigurableFileCollection
}

/**
 * Translates Android string resources with the phone app's language tables (`app/src/main/assets/lang`).
 *
 * Android shows some texts itself, such as the names of the widgets, and the watch app has no
 * language setting of its own. Those texts are Android resources; the module names their files in
 * `languageResources { english.from(...) }`, and the build adds a translated copy for each language.
 * A text without an entry in a table stays English in that language.
 */
class LanguageResourcesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val settings = project.extensions.create("languageResources", LanguageResources::class.java)
        val task = project.tasks.register("languageResources", LanguageResourcesTask::class.java) {
            it.english.from(settings.english)
            it.tables.from(project.rootProject.fileTree("app/src/main/assets/lang") { files -> files.include("*.json") })
        }
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().all()) { variant ->
            variant.sources.res?.addGeneratedSourceDirectory(task, LanguageResourcesTask::resources)
        }
    }
}

/** Writes one `values-<language>` folder per language table. */
@CacheableTask
abstract class LanguageResourcesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val english: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val tables: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val resources: DirectoryProperty

    @TaskAction
    fun write() {
        val texts = english.files.sortedBy { it.name }.flatMap { file ->
            val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            List(strings.length) { strings.item(it) as Element }.map { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
        }
        val root = resources.get().asFile
        root.deleteRecursively()
        for (table in tables.files) {
            @Suppress("UNCHECKED_CAST")
            val translations = JsonSlurper().parse(table, "UTF-8") as Map<String, String>
            val lines = texts.mapNotNull { (name, text) ->
                translations[text]?.takeIf { it != text }?.let { "    <string name=\"$name\">${escaped(it)}</string>\n" }
            }
            val folder = root.resolve("values-" + qualifier(table.nameWithoutExtension))
            folder.mkdirs()
            folder.resolve("translated_strings.xml").writeText(lines.joinToString("", "<resources>\n", "</resources>\n"))
        }
    }

    /** Android's folder name for a language: region after "-r", and its older codes for Indonesian and Filipino. */
    private fun qualifier(language: String): String = when (language) {
        "id" -> "in"
        "fil" -> "tl"
        else -> language.replace("-", "-r")
    }

    /** [text] as the content of a string resource. */
    private fun escaped(text: String): String =
        text.replace("\\", "\\\\").replace("&", "&amp;").replace("<", "&lt;")
            .replace("'", "\\'").replace("\"", "\\\"").replace("\n", "\\n")
            .replace("@", "\\@").replace("?", "\\?")
}
