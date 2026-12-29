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

import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.file.FileCollection
import org.gradle.api.specs.Spec
import java.io.File
import java.security.MessageDigest

/**
 * Lets a KSP task skip runs in which no Hilt declaration can have changed.
 *
 * The app's only symbol processor is Hilt. KSP analyses the whole app module on every source
 * change, which costs about eight seconds even when the change touches no injected class. Hilt
 * generates code only from declarations annotated with Hilt, Dagger or javax.inject
 * annotations, and every file that declares one refers to the `dagger.` or `javax.inject.`
 * packages. This stamp hashes the path and content of those files, together with the build
 * files that choose the processor version, after each run of the task. While the hash is
 * unchanged and the files the last run produced still exist, the task is skipped and its
 * previous output, which is still correct, is used. A change to such a file, a new one or a removed one runs the task
 * again, and Gradle then reports every source change since the last run to KSP.
 *
 * The same instance is passed to `onlyIf` and `doLast`.
 */
class HiltInputStamp(
    private val sources: FileCollection,
    private val buildFiles: FileCollection,
    private val outputs: FileCollection,
    private val stampFile: File,
) : Spec<Task>, Action<Task> {
    /** The hash computed when the task was allowed to run; recorded once the run succeeds. */
    @Transient
    private var pending: String? = null

    /** Used with `onlyIf`: true when the task has to run. */
    override fun isSatisfiedBy(task: Task): Boolean {
        val now = current()
        pending = now
        if (!stampFile.isFile) return true
        val recorded = stampFile.readLines()
        // A run that produced files must still find them; a run that produced none (for example
        // KSP over unit tests, which declare no Hilt types) has nothing to look for.
        val outputsMissing = recorded.getOrNull(1) == OUTPUTS_PRESENT && !outputsPresent()
        return recorded.firstOrNull() != now || outputsMissing
    }

    /** Used with `doLast`: stores the hash of the inputs the run has just processed. */
    override fun execute(task: Task) {
        val value = pending ?: current()
        stampFile.parentFile.mkdirs()
        stampFile.writeText(value + "\n" + (if (outputsPresent()) OUTPUTS_PRESENT else "no-outputs") + "\n")
    }

    private fun outputsPresent(): Boolean =
        outputs.files.any { output -> output.isFile || (output.isDirectory && output.walk().any { it.isFile }) }

    private fun current(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val relevant = sources.files
            .filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }
            .mapNotNull { file ->
                val text = file.readText()
                if (MARKERS.any { text.contains(it) }) file.invariantSeparatorsPath to text else null
            }
            .sortedBy { it.first }
        for ((path, text) in relevant) {
            digest.update(path.toByteArray())
            digest.update(0)
            digest.update(text.toByteArray())
            digest.update(0)
        }
        for (file in buildFiles.files.sortedBy { it.invariantSeparatorsPath }) {
            if (file.isFile) digest.update(file.readBytes())
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val MARKERS = listOf("dagger.", "javax.inject.", "androidx.hilt.")
        const val OUTPUTS_PRESENT = "outputs"
    }
}
