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
        versionName = "1.3.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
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

val bundleDjVoice = providers.gradleProperty("spotishit.bundleDjVoice")
    .map { it.toBoolean() }
    .getOrElse(false)

if (bundleDjVoice) {
    val syncDjVoiceAssets by tasks.registering(Sync::class) {
        from(rootProject.file("../app/assets/dj-voice"))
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

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.compose.runtime:runtime-livedata")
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
    implementation("com.music.spotui:spotishit-plugin-api:1.4.2")
    testImplementation("junit:junit:4.13.2")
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

    // FFmpeg for Direct M4A saves (the same FFmpegKit build the shipped app bundles).
    // Resolved through the Google storage mirror of Maven Central; see settings.gradle.kts.
    implementation("com.arthenica:ffmpeg-kit-audio:6.0-2.LTS")

    //exoplayer
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.10.1")
    compileOnly("org.checkerframework:checker-qual:3.43.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.10.1")
    // PlayerView for the Spotify Canvas looping video on the now-playing screen.
    implementation("androidx.media3:media3-ui:1.10.1")
    // media session + system media notification (lock screen / notification center)
    implementation("androidx.media3:media3-session:1.10.1")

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
            dependsOn("testMobileReleaseUnitTest", ":spotify:test")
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
    description = "Runs mobile release unit tests and produces an update-signed, verified ARM64 phone APK and its .dm."
    group = "verification"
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
