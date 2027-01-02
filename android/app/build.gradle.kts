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

import java.io.StringReader
import java.util.Properties
import java.util.zip.GZIPOutputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
    // Adds the framework hooks that the shipped build carries inside three library classes.
    id("spotishit.library-hooks")
    // Generates the R8 keep rules for the members that app code looks up by name.
    id("spotishit.lookup-rules")
    // Divides the code into two dex files of about the same size.
    id("spotishit.dex-split")
    // Keeps Kotlin code from being compiled again after a change inside a Java method (quick build).
    id("spotishit.java-outlines")
    // Dexes only the classes that changed, also when a class was added or removed (quick build).
    id("spotishit.class-changes")
    // Packs the app's classes for the unit tests with several threads.
    id("spotishit.class-jars")
    // Adds the baseline profile to the quick APKs and signs them.
    id("spotishit.quick-apks")
    // Packages the string tables of assets/lang with their shared keys stored once.
    id("spotishit.language-tables")
    // Packages the fonts to choose from and the bundled extensions as XZ.
    id("spotishit.packed-assets")
    // Translates the texts that Android shows itself, such as the names of the widgets.
    id("spotishit.language-resources")
    // Gives the memory of the daemons back after a build.
    id("spotishit.light-builds")
    // Runs only the unit tests that a change can affect, in a few small processes.
    id("spotishit.test-runs")
}

testRuns {
    variants.put("MobileQuick", listOf("src/test", "src/testMobile"))
    variants.put("TvQuick", listOf("src/test"))
    like.put("TvQuick", "MobileQuick")
}

languageResources {
    english.from(
        "src/main/res/values/label_strings.xml",
        "src/main/res/values/library_strings.xml",
        "src/main/res/values/lock_glow_strings.xml",
        "src/main/res/values/widget_strings.xml",
        "src/main/res/values/recognize_strings.xml",
    )
}

// Stores the dex files compressed, which makes the APK about 10 MB smaller. The extension processes
// cannot read the copy that the system keeps for the app and share one that the app unpacks for them
// (AppCodeCopy in plugin-host).
val compressDex = providers.gradleProperty("spotishit.compressDex").orNull.toBoolean()

val spicyLyricsClientKey = providers.environmentVariable("SPOTISHIT_SPICY_LYRICS_CLIENT_KEY")
    .orElse("").get().trim()
require(spicyLyricsClientKey.isEmpty() || spicyLyricsClientKey.matches(Regex("sl_pk_[A-Za-z0-9_-]{8,480}"))) {
    "SPOTISHIT_SPICY_LYRICS_CLIENT_KEY must be a publishable key issued for Spotishit."
}

// Last.fm application credentials for scrobbling and the Replay genre chart. They are read from
// the Gradle property spotishit.lastfmApiKey / spotishit.lastfmSecret (for example in
// ~/.gradle/gradle.properties) or from lastfm.apiKey / lastfm.secret in android/local.properties,
// which is not committed. Both stay empty when neither is set, and the app then hides Last.fm.
val localProperties = Properties().apply {
    val text = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties"))
        .asText.orElse("").get()
    load(StringReader(text))
}
fun lastfmSetting(gradleName: String, localName: String): String =
    (providers.gradleProperty(gradleName).orNull ?: localProperties.getProperty(localName).orEmpty())
        .trim().also {
            require(it.matches(Regex("[0-9a-fA-F]{0,64}"))) { "$gradleName must be a Last.fm hexadecimal key." }
        }
val lastfmApiKey = lastfmSetting("spotishit.lastfmApiKey", "lastfm.apiKey")
val lastfmSecret = lastfmSetting("spotishit.lastfmSecret", "lastfm.secret")

android {
    namespace = "com.music.spotui"
    compileSdk = 36

    defaultConfig {
        // Shipped identity: the release installs over com.music.spotishit and keeps its data.
        // The code namespace above stays com.music.spotui.
        applicationId = "com.music.spotishit"
        minSdk = 26
        targetSdk = 34
        versionCode = 15
        // The release number, as shown in Settings and in the names of the published APKs.
        versionName = file("src/main/assets/spotishit-release").readText().trim()
        buildConfigField("String", "SPICY_LYRICS_CLIENT_KEY", "\"$spicyLyricsClientKey\"")
        buildConfigField("String", "LASTFM_API_KEY", "\"$lastfmApiKey\"")
        buildConfigField("String", "LASTFM_SECRET", "\"$lastfmSecret\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // The app's own strings come from assets/lang (stream/Lang.java) in English and 21 languages.
    // Library resources (AndroidX, Media3, Material) are kept for those languages and their
    // regional variants only; other locales would show the library strings in a language the
    // app itself does not offer. "in" and "tl" are Android's resource names for Indonesian and
    // Filipino.
    androidResources {
        localeFilters += listOf(
            "en",
            "es", "es-rUS", "pt", "pt-rBR", "fr", "fr-rCA", "de", "it", "nl", "pl", "sv", "tr",
            "ru", "uk", "ar", "hi", "in", "tl", "vi", "th", "ja", "ko",
            "zh-rCN", "zh-rTW", "zh-rHK",
        )
        // The app reads these folders in the form that the language-tables and packed-assets plugins
        // generate.
        ignoreAssetsPatterns += listOf("<dir>lang", "<dir>extensions")
    }

    // The interface of Android Automotive OS, which only a car has (see CarDriving).
    useLibrary("android.car")

    flavorDimensions += "form"
    productFlavors {
        create("mobile") {
            dimension = "form"
            buildConfigField("boolean", "IS_TV", "false")
            buildConfigField("boolean", "IS_CAR", "false")
        }
        create("tv") {
            dimension = "form"
            buildConfigField("boolean", "IS_TV", "true")
            buildConfigField("boolean", "IS_CAR", "false")
        }
        // Android Automotive OS: the car's own media screen shows the library and the player.
        create("car") {
            dimension = "form"
            buildConfigField("boolean", "IS_TV", "false")
            buildConfigField("boolean", "IS_CAR", "true")
        }
    }

    // The update key exists only on the maintainer's machine (tools/ is not published). When it is
    // present, the quick build is signed with it directly, so the APK installs over the official
    // release without a separate signing pass; otherwise the quick build uses the debug key.
    val updateKeystoreFile = rootProject.file("../tools/signing/spotishit-update.keystore")
    if (updateKeystoreFile.isFile) {
        signingConfigs.create("update") {
            storeFile = updateKeystoreFile
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            // APK Signature Scheme v3 beside v2, which Android 8 reads, as in the phone test build.
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // The intermediate APK is debug-signed so it can be installed for checks.
            // Release signing with tools/signing/spotishit-update.keystore is applied by
            // tools/direct/inject.py --release after the APK is assembled.
            signingConfig = signingConfigs.getByName("debug")
        }
        // A release build without R8: the same code paths as release, but dexed incrementally, so
        // a build after a small change takes seconds instead of the minute R8 needs. Used by
        // :app:deploy and :app:phone for device tests; :app:phoneTest builds with R8 and is the one
        // that finds shrinker problems such as members looked up by name.
        //
        // The Android Gradle plugin merges every dex file of the app again on each change (about
        // 20 s here) and shrinks the desugared library again (about 7 s) for variants that are
        // not debuggable. The quick variant is therefore marked debuggable for the plugin, which
        // makes both steps incremental, and the two visible effects of that flag are reverted
        // below (see "Quick build: release behaviour"): BuildConfig.DEBUG stays false and the
        // installed app is not debuggable. The plugin also leaves the baseline profile out of a
        // debuggable variant; spotishit.quick-apks adds it. The remaining difference is that D8
        // keeps local variable names.
        create("quick") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = true
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.findByName("update") ?: signingConfigs.getByName("debug")
        }
    }
    // Lint's release check (lintVital) adds more than a minute to every release build; the full
    // lint report is run on demand with :app:lintMobileRelease.
    // What it leaves out and why is in lint.xml; there is no baseline file.
    lint {
        checkReleaseBuilds = false
        lintConfig = file("lint.xml")
        // For the tests lint finds no source folder of their own and reads the whole module folder
        // instead, build outputs included, which takes more than twenty minutes.
        ignoreTestSources = true
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Lang.java and the other Java sources contain UTF-8 literals such as the "·" separator.
    // javac otherwise falls back to the platform encoding and writes mojibake into the APK.
    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // One APK per ABI: arm64-v8a for 64-bit ARM devices and armeabi-v7a for 32-bit ARM
    // devices such as some car head units. Both splits keep the same applicationId, versionCode
    // (inherited from defaultConfig) and signing key, so each one updates the same app data.
    // Dependencies that bundle x86 or x86_64 libraries are left out of both splits.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }
    packaging {
        // Native libraries are extracted at install time, as in the shipped build
        // (android:extractNativeLibs="true").
        jniLibs {
            useLegacyPackaging = true
            // Part of the FFmpeg library package, but no native library uses a symbol of it
            // (tools/ffmpeg/README.md).
            excludes += "**/libc++_shared.so"
        }
        dex {
            useLegacyPackaging = compressDex
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "DebugProbesKt.bin"
            // Descriptions of the Kotlin built-in types, which only kotlin-reflect reads.
            excludes += "/kotlin/**/*.kotlin_builtins"
            excludes += "/kotlin/*.kotlin_builtins"
            // Script errors are reported in English, as in every other JavaScript engine.
            excludes += "/org/mozilla/javascript/resources/Messages_*.properties"
            excludes += "kotlin-tooling-metadata.json"
            excludes += "google/protobuf/*.proto"
            excludes += "core/*.proto.bin"
            excludes += "play-services-*.properties"
            excludes += "/META-INF/services/javax.script.ScriptEngineFactory"
            // Read by GraalVM, by Java 9 and later, and by Android Studio, but not on a device.
            excludes += "/META-INF/{native-image,versions}/**"
            excludes += "/META-INF/*.version"
            // The same Apache licence text stands in META-INF/androidx/annotation.
            excludes += "/META-INF/androidx/{collection,lifecycle}/**/LICENSE.txt"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

composeCompiler {
    // The Compose mapping file only helps read obfuscated Compose stack traces, and producing it
    // costs several seconds on every release build.
    includeComposeMappingFile = false
}

// The unit tests run with the classes of the quick build type (testChanged and testLocal in the root
// script), so a change is compiled once for the APK and its tests.
androidComponents {
    beforeVariants(selector().withBuildType("quick")) { variant ->
        variant.enableAndroidTest = false
    }
    // Quick build: release behaviour. The merged manifest loses the android:debuggable="true"
    // attribute that the debuggable flag adds, so the installed app runs like a release build.
    onVariants(selector().withBuildType("quick")) { variant ->
        val task = tasks.register<ReleaseManifestFlag>("releaseManifestFlag${variant.name.replaceFirstChar { it.uppercaseChar() }}")
        variant.artifacts.use(task)
            .wiredWithFiles(ReleaseManifestFlag::mergedManifest, ReleaseManifestFlag::updatedManifest)
            .toTransform(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
    }
}

/** Removes the android:debuggable attribute from a merged manifest (quick build only). */
abstract class ReleaseManifestFlag : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:OutputFile
    abstract val updatedManifest: RegularFileProperty

    @TaskAction
    fun removeFlag() {
        val text = mergedManifest.get().asFile.readText()
        val attribute = Regex("""\s+android:debuggable="true"""")
        check(attribute.containsMatchIn(text)) {
            "The merged manifest has no android:debuggable attribute; check the quick build type."
        }
        updatedManifest.get().asFile.writeText(text.replace(attribute, ""))
    }
}

// Quick build: release behaviour. BuildConfig.DEBUG is written as false, as in a release build,
// so code that checks it (for example the development extension key) behaves as released.
tasks.named { it == "generateMobileQuickBuildConfig" || it == "generateTvQuickBuildConfig" || it == "generateCarQuickBuildConfig" }.configureEach {
    val generated = outputs.files
    doLast {
        val source = generated.asFileTree.matching { include("**/BuildConfig.java") }.singleFile
        val text = source.readText()
        val debugLine = Regex("""boolean DEBUG = [^;]+;""")
        check(debugLine.containsMatchIn(text)) { "BuildConfig.DEBUG not found in $source" }
        source.writeText(text.replace(debugLine, "boolean DEBUG = false;"))
    }
}

// KSP (Hilt) runs only when a file with Hilt, Dagger or javax.inject declarations, or a build file,
// changed since its last run (see HiltInputStamp in build-logic); otherwise it is skipped and its
// previous output, which a new run would reproduce, is used. The same holds for the task that reads
// the classes that KSP generated from them: it searches all classes of the app, which takes a second.
tasks.named { it.startsWith("ksp") && it.endsWith("Kotlin") || it.startsWith("hiltAggregateDeps") }.configureEach {
    val stamp = com.music.spotui.buildlogic.HiltInputStamp(
        sources = project.fileTree("src") { include("**/*.kt", "**/*.java") } +
            project.fileTree(rootProject.file("wear/shared")) { include("**/*.kt", "**/*.java") },
        buildFiles = project.files(
            "build.gradle.kts",
            rootProject.file("build.gradle.kts"),
            rootProject.file("gradle/libs.versions.toml"),
        ),
        outputs = outputs.files,
        stampFile = project.layout.buildDirectory.file("hilt-input-stamps/$name.txt").get().asFile,
    )
    onlyIf("Hilt declarations changed since the last run", stamp)
    doLast(stamp)
}

// For the test tasks of the Android Gradle plugin, which run every test (--tests names single ones). The
// usual runs go through spotishit.test-runs.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 4)
    maxHeapSize = "1g"
    filter {
        // Waits forever in the plain JVM runner (the store's coroutine gate never opens there);
        // it is left out until the test is rewritten.
        excludeTestsMatching("*BundleExtensionStoreTest.refreshCatalog*")
        isFailOnNoMatchingTests = false
    }
}

val bundleDjVoice = providers.gradleProperty("spotishit.bundleDjVoice")
    .map { it.toBoolean() }
    .getOrElse(false)

// The build writes the language tables with the classes that read them in the app.
android.sourceSets.getByName("main").java.srcDir(rootProject.file("build-logic/shared"))

// The messages the phone and the watch app exchange are defined once, in the watch project.
android.sourceSets.getByName("mobile").java.srcDir(rootProject.file("wear/shared"))

// A car has no watch link and no Google sign-in sheet either, so it takes what the TV has in their place.
android.sourceSets.getByName("car").java.srcDir("src/tv/java")

if (bundleDjVoice) {
    val syncDjVoiceAssets by tasks.registering(Sync::class) {
        // Local model files (not committed): android/app/dj-voice/.
        from(layout.projectDirectory.dir("dj-voice"))
        into(layout.buildDirectory.dir("generated/dj-voice/assets/dj-voice"))
    }
    android.sourceSets.getByName("mobile").assets.srcDir(layout.buildDirectory.dir("generated/dj-voice/assets"))
    tasks.named("preBuild").configure { dependsOn(syncDjVoiceAssets) }
} else {
    // Without the bundled voice, the mobile flavor still ships the ONNX Runtime Java classes,
    // but its native libraries come from the downloadable DJ voice pack (DjVoicePack), so they
    // are left out of the APK.
    android.packaging.jniLibs.excludes += setOf("**/libonnxruntime.so", "**/libonnxruntime4j_jni.so")
}

dependencies {
    // Pinned: DjVoicePack initialises this exact binding version for downloaded voice packs.
    compileOnly("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    add("mobileImplementation", "com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    // Spotishit for Wear OS: the Data Layer link to the watch app (phone build only).
    add("mobileImplementation", "com.google.android.gms:play-services-wearable:19.0.0")
    // Google's sign-in sheet for the Drive connection (phone build only, see drive/GoogleGrant).
    add("mobileImplementation", "com.google.android.gms:play-services-auth:22.0.0")

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // Spotify metadata + YouTube streaming, ported from Meld (replaces Firebase data layer)
    implementation(project(":spotify"))
    implementation(project(":innertube"))
    // Plugin host and published plugin API used by the standalone Plugins screens.
    implementation(project(":plugin-host"))
    implementation("com.music.spotui:spotishit-plugin-api:1.6.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    // View tests that need the Android framework run under Robolectric (the version :plugin-host uses).
    testImplementation("org.robolectric:robolectric:4.14.1")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    implementation("androidx.navigation:navigation-compose:2.7.7")

    //hilt
    implementation("com.google.dagger:hilt-android:2.57.1")
    ksp("com.google.dagger:hilt-android-compiler:2.57.1")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    //coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    //glide
    implementation("com.github.bumptech.glide:compose:1.0.0-beta01")

    //splashScreen
    implementation("androidx.core:core-splashscreen:1.0.1")

    //palette
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("androidx.webkit:webkit:1.12.1")

    // FFmpeg for download tagging, conversions and Direct M4A saves, and the native decoders
    // behind Media3's libffmpegJNI.so. FFmpegKit 6.0 LTS Java classes with an audio-only
    // FFmpeg 6.0 build for arm64-v8a and armeabi-v7a, kept in libs/maven so a fresh clone
    // builds offline. Build scripts, component list and licence notes: tools/ffmpeg/.
    implementation("com.music.spotui:ffmpeg-kit-audio-min:6.0-2.LTS-min.3")

    //exoplayer
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.10.1")
    compileOnly("org.checkerframework:checker-qual:3.43.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.10.1")
    // media session + system media notification (lock screen / notification center)
    implementation("androidx.media3:media3-session:1.10.1")
    // Car App Library: the Android Auto screens (tabs, player, queue and lyrics) drawn with
    // its templates. The media library service above stays the fallback for hosts without
    // templated media support. 1.9 adds the player accent colour and section styles, which
    // are used only where the host supports them.
    implementation("androidx.car.app:app:1.9.0-alpha03")
    implementation("androidx.car.app:app-projected:1.9.0-alpha03")
    // MediaSessionCompat.Token, the form of the playback session's token the car host takes.
    implementation("androidx.media:media:1.7.0")

    // Rhino 1.8.1 runs Orpheon JavaScript extensions in the same engine the API documents.
    implementation("org.mozilla:rhino:1.8.1")
    // Unpacks the fonts to choose from and the bundled extensions (PackedAssets.kt in build-logic).
    implementation("org.tukaani:xz:1.13")

    // Pure-Java QR code encoder/decoder for Spotishit TV pairing and mobile companion scanning.
    implementation("com.google.zxing:core:3.5.3")

    //okhttp + timber (used by the ported YouTube streaming flow)
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    //core library desugaring (required by :innertube)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
}

configurations.all {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-metadata-jvm:2.3.21")
    }
}

// Signs an assembled release APK with the update key and aligns it. For a published APK the script also
// compresses the entries more tightly than the Android Gradle plugin does. That takes about 20 seconds
// after a change in the code, so the test APKs leave it out: they are about 3 % larger, with the same content.
val directAbis = listOf("arm64-v8a", "armeabi-v7a")
val directFlavors = listOf("mobile", "tv")
val workspace = rootProject.projectDir.parentFile
val updateKeystore = workspace.resolve("tools/signing/spotishit-update.keystore")

fun registerSignedRelease(
    name: String,
    packageTask: String,
    apk: File,
    signedApk: File,
    test: Boolean = false,
): TaskProvider<Exec> {
    // The Android Gradle plugin writes the baseline profile next to the APK as well, once for each
    // format: folder 0 is for Android 12 and later.
    val profile = apk.resolveSibling("baselineProfiles/0/${apk.nameWithoutExtension}.dm")
    val sign = tasks.register("signReleaseApk-$name", Exec::class) {
        dependsOn(packageTask)
        workingDir = workspace
        commandLine(
            "python", "android/tools/direct/inject.py", apk.absolutePath,
            "--output", signedApk.absolutePath,
            "--build-tools", android.sdkDirectory.resolve("build-tools/${android.buildToolsVersion}").path,
            "--java", File(System.getProperty("java.home"), "bin/java").path,
            "--profile", profile.path,
        )
        // The update key exists only on the maintainer's machine (tools/ is not published). With
        // it, every signed APK installs over the official release; without it, a fork's APKs are
        // signed with the local debug key.
        if (test || updateKeystore.isFile) {
            args("--release")
        }
        if (test) {
            args("--fast")
            inputs.file(updateKeystore)
        }
        inputs.files(apk, profile)
        inputs.file(rootProject.file("tools/direct/inject.py"))
        outputs.file(signedApk)
    }
    return sign
}

val verifyDirectApksByFlavor = directFlavors.associateWith { flavor ->
    val flavorCap = flavor.replaceFirstChar { it.uppercaseChar() }
    directAbis.map { abi ->
        val directory = layout.buildDirectory.dir("outputs/apk/$flavor/release").get().asFile
        registerSignedRelease(
            "$flavor-$abi", "assemble${flavorCap}Release",
            directory.resolve("app-$flavor-$abi-release.apk"),
            directory.resolve("app-$flavor-$abi-release-direct.apk"),
        )
    }
}

/** Stores the mapping file of one R8 build, compressed, next to the APKs of that build. */
abstract class StoreMapping : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mapping: RegularFileProperty

    @get:OutputFile
    abstract val target: RegularFileProperty

    @TaskAction
    fun store() {
        mapping.get().asFile.inputStream().use { input ->
            GZIPOutputStream(target.get().asFile.outputStream()).use(input::copyTo)
        }
    }
}

// A stack trace of a release build is readable only with the mapping file of the same build
// (docs/r8-reflection-audit.md), so the file is kept with the APK under a matching name.
fun registerMapping(name: String, flavor: String, file: File): TaskProvider<StoreMapping> =
    tasks.register<StoreMapping>("storeMapping-$name") {
        dependsOn("minify${flavor.replaceFirstChar { it.uppercaseChar() }}ReleaseWithR8")
        mapping.set(layout.buildDirectory.file("outputs/mapping/${flavor}Release/mapping.txt"))
        target.set(file)
    }

// The release-identical test builds: phoneTest and tvTest, for a check of what R8 does to the app.
for ((form, flavor) in listOf("phone" to "mobile", "tv" to "tv")) {
    val flavorCap = flavor.replaceFirstChar { it.uppercaseChar() }
    val apk = workspace.resolve("out-share/spotishit-$form-test-arm64.apk")
    val signed = registerSignedRelease(
        "$form-test", "package${flavorCap}Release",
        layout.buildDirectory.file("outputs/apk/$flavor/release/app-$flavor-arm64-v8a-release.apk").get().asFile,
        apk,
        test = true,
    )

    // Writes the dex metadata file (.dm) next to the APK. Installing both together with
    // `python scripts/dex_metadata.py <apk> --install <serial>` gives the system the baseline profile
    // directly, so ROMs that refuse app-written profiles still compile the startup and playback code.
    val dexMetadata = tasks.register("${form}TestDexMetadata", Exec::class) {
        dependsOn(signed)
        workingDir = workspace
        commandLine("python", "scripts/dex_metadata.py", apk.absolutePath)
        inputs.file(apk)
        inputs.file(workspace.resolve("scripts/dex_metadata.py"))
        outputs.file(apk.resolveSibling("${apk.nameWithoutExtension}.dm"))
    }

    val storedMapping = registerMapping("$form-test", flavor, apk.resolveSibling("${apk.nameWithoutExtension}-mapping.txt.gz"))

    tasks.register("${form}Test") {
        dependsOn(signed, dexMetadata, storedMapping)
        description = "Builds the R8 release ARM64 $form APK, signed with the update key, its .dm and its mapping file. Unit tests run separately (testLocal)."
        group = "verification"
    }
}

// The quick builds: the release code without R8 (the `quick` build type), for trying a change on a
// device within seconds. They carry the same baseline profile as a release build and are signed with
// the update key where that key exists, otherwise with the local debug key. Together
// with testChanged the related unit tests run at the same time.
quickApks {
    folder.set(workspace.resolve("out-share"))
    keystore.set(updateKeystore.takeIf { it.isFile } ?: File(System.getProperty("user.home"), ".android/debug.keystore"))
    names.set(
        mapOf(
            "mobile-arm64-v8a" to "spotishit-phone-arm64",
            "tv-arm64-v8a" to "spotishit-tv-arm64",
            "tv-armeabi-v7a" to "spotishit-tv-armv7",
            "car-arm64-v8a" to "spotishit-car-arm64",
        ),
    )
}

tasks.register("phone") {
    dependsOn("finishMobileQuickApks")
    description = "Builds the quick ARM64 phone APK (release code without R8) and its .dm into out-share/spotishit-phone-arm64.apk."
    group = "build"
}

tasks.register("car") {
    dependsOn("finishCarQuickApks")
    description = "Builds the quick ARM64 APK for Android Automotive OS into out-share/spotishit-car-arm64.apk."
    group = "build"
}

tasks.register("deploy") {
    dependsOn("finishMobileQuickApks", "finishTvQuickApks")
    description = "Builds the quick phone and TV APKs (release code without R8) and their .dm files into out-share."
    group = "build"
}

val assembleMobileWithDirect = tasks.register("assembleMobileWithDirect") {
    dependsOn(verifyDirectApksByFlavor.getValue("mobile"))
    description = "Builds and signs the mobile release APKs."
    group = "build"
}

val assembleTvWithDirect = tasks.register("assembleTvWithDirect") {
    dependsOn(verifyDirectApksByFlavor.getValue("tv"))
    description = "Builds and signs the TV release APKs."
    group = "build"
}

tasks.register("assembleWithDirect") {
    dependsOn(assembleMobileWithDirect, assembleTvWithDirect)
    description = "Builds and signs the mobile and TV release APKs."
    group = "build"
}

// Collects the four signed release APKs (phone and TV, 64-bit and 32-bit ARM) under
// out-share/public with the names used on the download page:
// spotishit-<release>-<phone|tv>-<arm64|armv7>.apk, where <release> is assets/spotishit-release.
// The mapping file of the phone APKs and the one of the TV APKs are stored with them.
val publicMappings = listOf("phone" to "mobile", "tv" to "tv").map { (form, flavor) ->
    val release = file("src/main/assets/spotishit-release").readText().trim()
    registerMapping(form, flavor, workspace.resolve("out-share/public/spotishit-$release-$form-mapping.txt.gz"))
}
tasks.register<Copy>("publicRelease") {
    dependsOn("testMobileReleaseUnitTest", "testTvReleaseUnitTest")
    dependsOn(assembleMobileWithDirect, assembleTvWithDirect)
    val release = file("src/main/assets/spotishit-release").readText().trim()
    dependsOn(publicMappings)
    val apkDirectory = layout.buildDirectory.dir("outputs/apk").get().asFile
    from(apkDirectory) {
        include("mobile/release/*-release-direct.apk", "tv/release/*-release-direct.apk")
        eachFile {
            val form = if (relativePath.segments.first() == "tv") "tv" else "phone"
            val abi = if (name.contains("arm64-v8a")) "arm64" else "armv7"
            relativePath = RelativePath(true, "spotishit-$release-$form-$abi.apk")
        }
        includeEmptyDirs = false
    }
    into(workspace.resolve("out-share/public"))
    description = "Builds, signs and collects the phone and TV release APKs for both ARM ABIs."
    group = "build"
}
