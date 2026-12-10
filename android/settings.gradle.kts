pluginManagement {
    buildscript {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            // The bundled dexer predates the Kotlin metadata emitted by Kotlin 2.3.
            classpath("com.android.tools:r8:8.13.19")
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
        // Google storage mirror of Maven Central. The ffmpeg-kit 6.0-2.LTS artifact is
        // checked against its published SHA-1 and SHA-256.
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
include(":spotify")
include(":innertube")
// Plugin discovery, trust, ordering and dispatch for the Phase 5 Plugins area.
include(":plugin-host")
project(":plugin-host").projectDir = file("../modules/plugin-host")
 
