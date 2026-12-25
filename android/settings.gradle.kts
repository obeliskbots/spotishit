pluginManagement {
    buildscript {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            // The bundled dexer predates the Kotlin metadata emitted by Kotlin 2.3.
            classpath("com.android.tools:r8:9.6.3")
        }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Google storage mirror of Maven Central, kept for artifacts that are no longer served
        // by Maven Central itself. The FFmpegKit AAR is in libs/maven (see tools/ffmpeg/).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        maven("https://jitpack.io")
        // Published plugin API, consumed by modules/plugin-host and the Extensions screens.
        // A plugin API checkout next to this project takes precedence; the copy in
        // libs/maven lets a fresh clone of this repository build on its own.
        maven("../plugins/spotishit-plugin-api/repo")
        maven("libs/maven")
    }
}

// Build-time bytecode hooks for the library classes that the shipped build patches.
includeBuild("build-logic")

rootProject.name = "spotishit"
include(":app")
// Spotishit for Wear OS (watch app); it shares wear/shared with the phone app.
include(":wear")
// The HTTP client of :spotify and :innertube, a thin layer over OkHttp.
include(":http")
include(":spotify")
include(":innertube")
// Plugin discovery, trust, ordering and dispatch for the Phase 5 Plugins area.
include(":plugin-host")
project(":plugin-host").projectDir = file("../modules/plugin-host")
 
