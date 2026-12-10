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
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.json)
    implementation(libs.ktor.client.encoding)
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
