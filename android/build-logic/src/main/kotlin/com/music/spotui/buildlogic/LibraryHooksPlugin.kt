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

package com.music.spotui.buildlogic

import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationScope
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Applies the framework hooks that the shipped build carries inside AndroidX and Glide
 * classes.
 *
 * The shipped application ships its own copies of library classes in which calls to
 * framework helpers were added. This build compiles against the unmodified libraries from
 * Maven, so the same calls are added to the compiled bytecode here. [LibraryHooksClassVisitor]
 * lists the affected classes, methods and call sites. [KotlinSignaturesClassVisitorFactory]
 * leaves data that nobody reads out of the Kotlin library. Nothing else is transformed, which
 * keeps the frozen Direct classes and every other dependency untouched.
 */
class LibraryHooksPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().all()) { variant ->
            variant.instrumentation.transformClassesWith(
                LibraryHooksClassVisitorFactory::class.java,
                // Dependencies are transformed as well: the classes come from AndroidX, Glide and Rhino.
                InstrumentationScope.ALL,
            ) { }
            variant.instrumentation.transformClassesWith(
                KotlinSignaturesClassVisitorFactory::class.java,
                InstrumentationScope.ALL,
            ) { }

            // The hooks insert straight-line code only (no new branches or handlers), so the
            // stack map frames of the original classes stay valid and are copied unchanged.
            variant.instrumentation.setAsmFramesComputationMode(FramesComputationMode.COPY_FRAMES)
        }
    }
}
