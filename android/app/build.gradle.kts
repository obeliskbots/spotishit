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

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
    // Adds the framework hooks that the shipped build carries inside four library classes.
    id("spotishit.library-hooks")
}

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
        minSdk = 29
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
            "en", "en-rAU", "en-rCA", "en-rGB", "en-rIN",
            "es", "es-rUS", "pt", "pt-rBR", "fr", "fr-rCA", "de", "it", "nl", "pl", "sv", "tr",
            "ru", "uk", "ar", "hi", "in", "tl", "vi", "th", "ja", "ko",
            "zh-rCN", "zh-rTW", "zh-rHK",
        )
        // Fonts are stored uncompressed, so the system maps them from the APK instead of
        // decompressing each one into the app's native heap (about 0.4 MB per font file).
        noCompress += "ttf"
    }

    flavorDimensions += "form"
    productFlavors {
        create("mobile") {
            dimension = "form"
            buildConfigField("boolean", "IS_TV", "false")
        }
        create("tv") {
            dimension = "form"
            buildConfigField("boolean", "IS_TV", "true")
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
            // APK Signature Scheme v3, as in the phone test build.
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
        // a phone build after a small change takes seconds instead of the minute R8 needs. Used by
        // :app:phone for device tests; :app:phoneTest builds with R8 and is the one that finds
        // shrinker problems such as members looked up by name.
        //
        // The Android Gradle plugin merges every dex file of the app again on each change (about
        // 20 s here) and shrinks the desugared library again (about 7 s) for variants that are
        // not debuggable. The quick variant is therefore marked debuggable for the plugin, which
        // makes both steps incremental, and the two visible effects of that flag are reverted
        // below (see "Quick build: release behaviour"): BuildConfig.DEBUG stays false and the
        // installed app is not debuggable. The remaining differences are internal to the build:
        // D8 keeps local variable names, and no baseline profile is packaged.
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
    lint {
        checkReleaseBuilds = false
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
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "DebugProbesKt.bin"
            excludes += "kotlin-tooling-metadata.json"
            excludes += "google/protobuf/*.proto"
            excludes += "core/*.proto.bin"
            excludes += "play-services-*.properties"
            excludes += "META-INF/services/javax.script.ScriptEngineFactory"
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

// The quick build type exists for the phone only: no TV variant and no unit tests of its own.
androidComponents {
    beforeVariants(selector().withBuildType("quick")) { variant ->
        if (variant.productFlavors.any { it.second == "tv" }) variant.enable = false
        variant.enableUnitTest = false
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
tasks.named { it == "generateMobileQuickBuildConfig" }.configureEach {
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
// previous output, which a new run would reproduce, is used.
tasks.named { it.startsWith("ksp") && it.endsWith("Kotlin") }.configureEach {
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

// Unit tests run in several JVMs at once. Each fork starts its own Robolectric runtime, so the
// count stays well below the number of cores.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 6)
    maxHeapSize = "2g"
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

// The messages the phone and the watch app exchange are defined once, in the watch project.
android.sourceSets.getByName("mobile").java.srcDir(rootProject.file("wear/shared"))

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
    implementation(libs.ktor.client.core) // Ktor client core shared with :spotify for the Spotify HTTP layer.
    implementation(project(":innertube"))
    // Plugin host and published plugin API used by the standalone Plugins screens.
    implementation(project(":plugin-host"))
    implementation("com.music.spotui:spotishit-plugin-api:1.6.0")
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
    implementation("com.music.spotui:ffmpeg-kit-audio-min:6.0-2.LTS-min.1")

    //exoplayer
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.10.1")
    compileOnly("org.checkerframework:checker-qual:3.43.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.10.1")
    // PlayerView for the Spotify Canvas looping video on the now-playing screen.
    implementation("androidx.media3:media3-ui:1.10.1")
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

// Signs an assembled release APK with the update key. The Direct component now compiles from the
// app's own sources, so this only aligns and signs the APK that Gradle produced.
val directAbis = listOf("arm64-v8a", "armeabi-v7a")
val directFlavors = listOf("mobile", "tv")
val workspace = rootProject.projectDir.parentFile
val updateKeystore = workspace.resolve("tools/signing/spotishit-update.keystore")

fun registerSignedRelease(
    name: String,
    packageTask: String,
    apk: File,
    signedApk: File,
    phoneTest: Boolean = false,
): TaskProvider<Exec> {
    val sign = tasks.register("signReleaseApk-$name", Exec::class) {
        dependsOn(packageTask)
        workingDir = workspace
        commandLine(
            "python", "android/tools/direct/inject.py", apk.absolutePath,
            "--output", signedApk.absolutePath,
        )
        // The update key exists only on the maintainer's machine (tools/ is not published). With
        // it, every signed APK installs over the official release; without it, a fork's APKs are
        // signed with the local debug key.
        if (phoneTest || updateKeystore.isFile) {
            args("--release")
        }
        if (phoneTest) {
            inputs.file(workspace.resolve("tools/signing/spotishit-update.keystore"))
        }
        inputs.file(apk)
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

val phoneVerification = registerSignedRelease(
    "phone-test", "packageMobileRelease",
    layout.buildDirectory.file("outputs/apk/mobile/release/app-mobile-arm64-v8a-release.apk").get().asFile,
    workspace.resolve("out-share/spotishit-phone-test-arm64.apk"),
    phoneTest = true,
)

// Writes the dex metadata file (.dm) next to the phone test APK. Installing both together with
// `python scripts/dex_metadata.py <apk> --install <serial>` gives the system the baseline profile
// directly, so ROMs that refuse app-written profiles still compile the startup and playback code.
val phoneTestDexMetadata = tasks.register("phoneTestDexMetadata", Exec::class) {
    dependsOn(phoneVerification)
    workingDir = workspace
    val apk = workspace.resolve("out-share/spotishit-phone-test-arm64.apk")
    commandLine("python", "scripts/dex_metadata.py", apk.absolutePath)
    inputs.file(apk)
    inputs.file(workspace.resolve("scripts/dex_metadata.py"))
    outputs.file(workspace.resolve("out-share/spotishit-phone-test-arm64.dm"))
}

tasks.register("phoneTest") {
    dependsOn(phoneVerification, phoneTestDexMetadata)
    description = "Builds the R8 release ARM64 phone APK, signed with the update key, and its .dm. Unit tests run separately (testLocal)."
    group = "verification"
}

// The quick phone build: the release code without R8 (the `quick` build type), for trying a change
// on a device within seconds. The Android Gradle plugin signs it while packaging (with the update
// key where that key exists, otherwise with the local debug key), so this task only copies it.
// Install it with `adb install -r out-share/spotishit-phone-arm64.apk`.
val phoneQuick = tasks.register<CopyApk>("copyQuickPhoneApk") {
    dependsOn("packageMobileQuick")
    apk.set(layout.buildDirectory.file("outputs/apk/mobile/quick/app-mobile-arm64-v8a-quick.apk"))
    target.set(workspace.resolve("out-share/spotishit-phone-arm64.apk"))
}

/** Copies one APK to a fixed location outside the build directory. */
abstract class CopyApk : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: RegularFileProperty

    @get:OutputFile
    abstract val target: RegularFileProperty

    @TaskAction
    fun copy() {
        apk.get().asFile.copyTo(target.get().asFile, overwrite = true)
    }
}

tasks.register("phone") {
    dependsOn(phoneQuick)
    description = "Builds the quick ARM64 phone APK (release code without R8) into out-share/spotishit-phone-arm64.apk."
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
tasks.register<Copy>("publicRelease") {
    dependsOn("testMobileReleaseUnitTest", "testTvReleaseUnitTest")
    dependsOn(assembleMobileWithDirect, assembleTvWithDirect)
    val release = file("src/main/assets/spotishit-release").readText().trim()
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
