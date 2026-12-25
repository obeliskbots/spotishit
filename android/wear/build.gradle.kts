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

// Spotishit for Wear OS: a remote for the phone app, and a speaker for it.
//
// The Wear OS Data Layer connects only apps with the same application id and the same signing
// key, so the watch app uses the phone app's id. Release APKs are signed like the phone's (see
// tools/direct/inject.py, task signWearApk).
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    // Translates the watch app's texts with the phone app's language tables.
    id("spotishit.language-resources")
}

languageResources {
    english.from("src/main/res/values/strings.xml")
}

android {
    namespace = "com.music.spotui.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.music.spotishit"
        minSdk = 30
        targetSdk = 34
        versionCode = 15
        versionName = rootProject.file("app/src/main/assets/spotishit-release").readText().trim()
    }

    sourceSets.getByName("main").java.srcDir("shared")

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the update key afterwards (signWearApk); debug-signed in between.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.wear.compose:compose-material3:1.5.0")
    implementation("androidx.wear.compose:compose-foundation:1.5.0")
    implementation("androidx.wear.compose:compose-navigation:1.5.0")
    implementation("androidx.wear.tiles:tiles:1.5.0")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    implementation("androidx.wear.protolayout:protolayout:1.3.0")
    implementation("androidx.wear.protolayout:protolayout-material:1.3.0")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-session:1.10.1")
    testImplementation("junit:junit:4.13.2")
}

// Signs the release APK with the same key as the phone app, so the Data Layer pairs the two.
val workspace = rootProject.projectDir.parentFile
tasks.register("signWearApk", Exec::class) {
    dependsOn("assembleRelease")
    val apk = layout.buildDirectory.file("outputs/apk/release/wear-release.apk").get().asFile
    // The baseline profile in the format of Android 12 and later, which the plugin writes next to the APK.
    val profile = apk.resolveSibling("baselineProfiles/0/wear-release.dm")
    val signed = workspace.resolve("out-share/spotishit-wear.apk")
    workingDir = workspace
    commandLine(
        "python", "android/tools/direct/inject.py", apk.absolutePath,
        "--output", signed.absolutePath,
        "--build-tools", android.sdkDirectory.resolve("build-tools/${android.buildToolsVersion}").path,
        "--java", File(System.getProperty("java.home"), "bin/java").path,
        "--profile", profile.path,
    )
    if (workspace.resolve("tools/signing/spotishit-update.keystore").isFile) args("--release")
    inputs.files(apk, profile)
    inputs.file(rootProject.file("tools/direct/inject.py"))
    outputs.file(signed)
}
