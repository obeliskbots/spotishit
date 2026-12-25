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
import com.music.spotui.text.LanguageFile
import com.music.spotui.text.TextCoder
import groovy.json.JsonSlurper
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

/**
 * Packages the string tables of `assets/lang` with their English keys stored once.
 *
 * Each source table maps the English text to its translation, so the same keys stand in every
 * file. The app receives `strings/keys` with the keys of all tables and one `strings/<language>` with
 * the translations in the same order, both as [TextCoder] and [LanguageFile] write them. These classes
 * lie in `build-logic/shared`, because the app reads the files with them (`BundledTexts`). The source
 * folder itself is left out of the APK by `ignoreAssetsPatterns` in app/build.gradle.kts.
 */
class LanguageTablesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val task = project.tasks.register("languageTables", LanguageTablesTask::class.java) {
            it.tables.from(project.fileTree("src/main/assets/lang") { files -> files.include("*.json") })
        }
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().all()) { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(task, LanguageTablesTask::assets)
        }
    }
}

/** Writes the shared keys and one list of translations per language. */
@CacheableTask
abstract class LanguageTablesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val tables: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun write() {
        val languages = tables.files.sortedBy { it.name }.associate { file ->
            @Suppress("UNCHECKED_CAST")
            file.nameWithoutExtension to JsonSlurper().parse(file, "UTF-8") as Map<String, String>
        }
        val keys = languages.values.flatMapTo(LinkedHashSet()) { it.keys }
        // An empty text stands for a key that a language does not translate.
        val lists = languages.mapValues { (_, table) -> inOneList(keys.map { table[it].orEmpty() }) }
        val english = inOneList(keys)
        val folder = assets.get().asFile.resolve("strings")
        folder.deleteRecursively()
        folder.mkdirs()
        folder.resolve(LanguageFile.ENGLISH).writeBytes(TextCoder.pack(english, null, null))
        lists.entries.toList().parallelStream().forEach { (language, list) ->
            val related = RELATED[language].takeIf { it in lists }
            folder.resolve(language).writeBytes(LanguageFile.pack(english, list, related, lists[related]))
        }
    }

    private fun inOneList(texts: Collection<String>): String = texts.joinToString(TextCoder.BETWEEN.toString())
}

/**
 * The language whose translations make those of another one easier to predict, for each language that
 * has such a relative. The app unpacks both, so a relative that saves little is not worth its time.
 */
private val RELATED = mapOf(
    "pt-BR" to "es",
    "it" to "es",
    "fr" to "es",
    "de" to "nl",
    "sv" to "nl",
    "ru" to "uk",
    "pl" to "uk",
    "zh-TW" to "zh-CN",
)
