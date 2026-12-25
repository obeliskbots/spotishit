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
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

group = "com.music.spotui"
version = "1.1.0"

android {
    namespace = "com.music.spotui.plugin.host"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
                it.systemProperty("robolectric.lazyApplication", "ON")
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// The tests run in several JVMs at once; each starts its own Robolectric runtime, so the count
// stays well below the number of cores.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 4)
    maxHeapSize = "2g"
}

dependencies {
    api("com.music.spotui:spotishit-plugin-api:1.6.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    api("androidx.media3:media3-common:1.10.1")
    api("androidx.media3:media3-datasource:1.10.1")

    implementation("androidx.annotation:annotation:1.8.2")
    implementation("androidx.core:core-ktx:1.18.0")
    // WebDAV listing (PROPFIND) for library extensions; HttpURLConnection refuses that method.
    implementation("com.squareup.okhttp3:okhttp:5.3.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
