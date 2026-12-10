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

tasks.register("testLocal") {
    group = "verification"
    description = "Runs the mobile app and Spotify unit tests."
    dependsOn(":app:testMobileDebugUnitTest", ":spotify:test")
}

tasks.register("testLocalFull") {
    group = "verification"
    description = "Runs the mobile app, Spotify, and Android plugin-host unit tests."
    dependsOn("testLocal", ":plugin-host:testDebugUnitTest")
}
