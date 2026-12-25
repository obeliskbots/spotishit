plugins {
    alias(libs.plugins.kotlin.serialization)
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    api(project(":http"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

val mapperBenchmarkClass = "**/SpotifyMapperPerformanceTest.class"

tasks.test {
    exclude(mapperBenchmarkClass)
}

tasks.register<Test>("benchmarkSpotifyMapper") {
    group = "verification"
    description = "Runs the Spotify track mapper timing benchmarks."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include(mapperBenchmarkClass)
    outputs.upToDateWhen { false }
}
