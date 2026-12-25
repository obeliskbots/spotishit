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

// Root build: plugin versions shared by every module and the aggregate test tasks.
plugins {
    id("com.android.application") version "8.10.1" apply false
    id("com.android.library") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21" apply false
    id("com.google.devtools.ksp") version "2.3.4" apply false
    id("com.google.dagger.hilt.android") version "2.57.1" apply false
}

// Robolectric looks up its Android runtime jars in the local Maven repository each time a test JVM
// starts, guarded by a lock file in the home directory, and parallel test JVMs on Windows
// sometimes fail to create that lock ("Couldn't create lock file"). Once the jars that
// Robolectric 4.14.1 uses here have been downloaded (API 34 for the tests, API 26 and 28 for those of
// older versions, API 35 for reading the app package), they are linked into one folder and the tests read them directly in offline mode,
// which avoids both the lock and the lookup. Without the jars, Robolectric downloads them as
// before. The versions change with the Robolectric version in app/ and modules/plugin-host.
val robolectricRuntimeJars = listOf(
    "8.0.0_r4-robolectric-r1-i7",
    "9-robolectric-4913185-2-i7",
    "14-robolectric-10818077-i7",
    "15-robolectric-12650502-i7",
).map {
    File(
        System.getProperty("user.home"),
        ".m2/repository/org/robolectric/android-all-instrumented/$it/android-all-instrumented-$it.jar",
    )
}
if (robolectricRuntimeJars.all { it.isFile }) {
    val linkRobolectricJars = tasks.register<LinkFiles>("linkRobolectricJars") {
        files.from(robolectricRuntimeJars)
        directory.set(layout.buildDirectory.dir("robolectric-jars"))
    }
    val jarDirectory = layout.buildDirectory.dir("robolectric-jars").get().asFile.path
    subprojects {
        tasks.withType<Test>().configureEach {
            dependsOn(linkRobolectricJars)
            systemProperty("robolectric.offline", "true")
            systemProperty("robolectric.dependency.dir", jarDirectory)
        }
    }
}

/** Places hard links to the given files in one directory, or copies where a link is not possible. */
abstract class LinkFiles : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val files: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val directory: DirectoryProperty

    @TaskAction
    fun link() {
        val target = directory.get().asFile
        target.deleteRecursively()
        target.mkdirs()
        files.forEach { source ->
            val link = target.resolve(source.name)
            try {
                java.nio.file.Files.createLink(link.toPath(), source.toPath())
            } catch (e: Exception) {
                source.copyTo(link)
            }
        }
    }
}

// testChanged: the unit tests related to the sources changed since each test task last passed
// (see ChangedTests below). Every passing run of these tasks without --tests records the sources
// it passed with; with testChanged on the command line, the tasks first narrow their filter to the
// related test classes. The extra input keeps selective and full runs from sharing up-to-date
// state, so testLocal after testChanged runs the whole suite again.
val unitTestTasks = mapOf(
    ":app" to ("testMobileDebugUnitTest" to listOf("app/src/test", "app/src/testMobile")),
    ":http" to ("test" to listOf("http/src/test")),
    ":spotify" to ("test" to listOf("spotify/src/test")),
    ":plugin-host" to ("testDebugUnitTest" to listOf("../modules/plugin-host/src/test")),
)
val testChangedRequested = gradle.startParameter.taskNames.any { it == "testChanged" || it.endsWith(":testChanged") }
// A run of single classes says nothing about the others, so it records nothing.
val singleTestsRequested = gradle.startParameter.taskRequests.any { "--tests" in it.args }
val mainSourceRoots = listOf(
    "app/src/main", "app/src/mobile", "wear/shared",
    "http/src/main", "spotify/src/main", "innertube/src/main", "../modules/plugin-host/src/main",
)
unitTestTasks.forEach { (projectPath, task) ->
    val (taskName, testRoots) = task
    project(projectPath) {
        tasks.named { it == taskName }.configureEach {
            val changedTests = ChangedTests(
                mainSources = rootProject.files(mainSourceRoots).asFileTree,
                testSources = rootProject.files(testRoots).asFileTree,
                stampFile = layout.buildDirectory.file("changed-tests/$taskName.txt").get().asFile,
            )
            if (testChangedRequested) {
                inputs.property("spotishit.testSelection", "changed")
                doFirst(changedTests.selectAction())
            }
            if (!singleTestsRequested) doLast(changedTests.recordAction())
        }
    }
}

tasks.register("testChanged") {
    group = "verification"
    description = "Runs the app, Spotify and plugin-host unit tests related to sources changed since their last passing run."
    dependsOn(unitTestTasks.map { (projectPath, task) -> "$projectPath:${task.first}" })
}

tasks.register("testLocal") {
    group = "verification"
    description = "Runs the mobile app and Spotify unit tests."
    dependsOn(":app:testMobileDebugUnitTest", ":http:test", ":spotify:test")
}

tasks.register("testLocalFull") {
    group = "verification"
    description = "Runs the mobile app, Spotify, and Android plugin-host unit tests."
    dependsOn("testLocal", ":plugin-host:testDebugUnitTest")
}

// ChangedTests lives in this script rather than in build-logic on purpose. A plugin on the root
// classpath shares a class loader with the Android Gradle plugin, so every edit to it would make
// Gradle treat all Android tasks as changed and rebuild every module. Here an edit reruns only
// the test tasks that use it.
/**
 * Records the Kotlin and Java sources a unit test task last passed with, and selects the tests
 * that relate to the sources changed since then.
 *
 * Every passing run of a whole unit test task stores a hash of each source file ([recordAction],
 * used with `doLast`). When the task runs for `testChanged` ([selectAction], used with
 * `doFirst`), it compares the sources with that record and runs only:
 *
 * - test classes whose own file is new or changed, and
 * - test classes whose file names a class, object, interface or top-level function declared in
 *   a changed main source file (matched as a whole word).
 *
 * The selection is a quick check for the edit loop, not a replacement for the full suite: a
 * test that reaches a changed class only through other classes is not selected. Without a
 * record (first run, cleaned build directory) every test runs.
 */
class ChangedTests(
    private val mainSources: FileCollection,
    private val testSources: FileCollection,
    private val stampFile: File,
) {
    /** `doFirst` action for `testChanged`: narrows the task's filter to the selected classes. */
    fun selectAction(): Action<Task> = SelectAction(this)

    /** `doLast` action for every run: stores the hashes of the sources the tests passed with. */
    fun recordAction(): Action<Task> = RecordAction(this)

    private class SelectAction(private val tests: ChangedTests) : Action<Task> {
        override fun execute(task: Task) = tests.narrow(task as Test)
    }

    private class RecordAction(private val tests: ChangedTests) : Action<Task> {
        override fun execute(task: Task) = tests.store()
    }

    private fun narrow(task: Test) {
        val previous = readStamp()
        if (previous == null) {
            task.logger.lifecycle("testChanged: no earlier passing run is recorded for ${task.path}; running every test.")
            return
        }
        val main = hashes(mainSources)
        val tests = hashes(testSources)
        val changedMain = main.filter { (path, hash) -> previous[path] != hash }.keys
        val changedTests = tests.filter { (path, hash) -> previous[path] != hash }.keys

        val names = changedMain.flatMap { declaredNames(File(it).readText()) }.toSet()
        val wordMatch = if (names.isEmpty()) null else Regex("\\b(" + names.joinToString("|") { Regex.escape(it) } + ")\\b")
        val selectedFiles = tests.keys.filter { path ->
            path in changedTests || (wordMatch != null && wordMatch.containsMatchIn(File(path).readText()))
        }
        val classes = selectedFiles.flatMap { testClassNames(File(it)) }.sorted()

        if (classes.isEmpty()) {
            task.logger.lifecycle(
                "testChanged: ${changedMain.size + changedTests.size} changed source file(s), no related tests in ${task.path}.",
            )
            // A pattern that matches no class: the task then runs no test JVM at all.
            task.filter.includeTestsMatching(NO_TEST)
            task.filter.isFailOnNoMatchingTests = false
            return
        }
        task.logger.lifecycle(
            "testChanged: ${classes.size} test class(es) in ${task.path} for " +
                "${changedMain.size + changedTests.size} changed source file(s): " +
                classes.take(LISTED).joinToString { it.substringAfterLast('.') } +
                if (classes.size > LISTED) ", ..." else "",
        )
        classes.forEach { task.filter.includeTestsMatching(it) }
        task.filter.isFailOnNoMatchingTests = false
    }

    private fun store() {
        val all = hashes(mainSources) + hashes(testSources)
        stampFile.parentFile.mkdirs()
        stampFile.writeText(all.entries.sortedBy { it.key }.joinToString("") { "${it.value}\t${it.key}\n" })
    }

    private fun readStamp(): Map<String, String>? {
        if (!stampFile.isFile) return null
        return stampFile.readLines()
            .mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 } }
            .associate { (hash, path) -> path to hash }
    }

    private fun hashes(files: FileCollection): Map<String, String> =
        files.files
            .filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }
            .associate { it.absoluteFile.invariantSeparatorsPath to sha256(it.readBytes()) }

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val NO_TEST = "spotishit.no.changed.Tests"
        const val LISTED = 12

        /** Types and top-level functions a test can name; short function names match too widely. */
        val TYPE = Regex("""(?m)^\s*(?:[a-z]+\s+)*(?:class|object|interface|enum|record|@interface)\s+([A-Z]\w*)""")
        val TOP_LEVEL_FUNCTION = Regex("""(?m)^(?:(?:internal|public|inline|suspend)\s+)*fun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w{8,})\s*\(""")
        val PACKAGE = Regex("""(?m)^\s*package\s+([\w.]+)""")
        val TEST_CLASS = Regex("""(?m)^\s*(?:[a-z]+\s+)*class\s+([A-Z]\w*)""")

        fun declaredNames(text: String): List<String> =
            TYPE.findAll(text).map { it.groupValues[1] }.toList() +
                TOP_LEVEL_FUNCTION.findAll(text).map { it.groupValues[1] }.toList()

        /** Fully qualified names of the top-level classes in a test file, for the test filter. */
        fun testClassNames(file: File): List<String> {
            val text = file.readText()
            val pkg = PACKAGE.find(text)?.groupValues?.get(1)?.let { "$it." } ?: ""
            val declared = TEST_CLASS.findAll(text).map { it.groupValues[1] }.toSet()
            val fileClass = file.nameWithoutExtension
            return (declared + fileClass).map { pkg + it }.distinct()
        }
    }
}
