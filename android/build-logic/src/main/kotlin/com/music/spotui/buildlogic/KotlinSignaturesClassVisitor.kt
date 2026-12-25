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

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * Leaves out the generic signatures of the Kotlin library's top-level functions.
 *
 * The app keeps the whole Kotlin library, because extensions call it, and with it a signature such
 * as `<T:Ljava/lang/Object;>(Ljava/lang/Iterable<+TT;>;)TT;` for each of about 3,100 functions like
 * `first` and `map`. Only a compiler and generic reflection read signatures. Extensions are
 * compiled against the library itself and not against the app, and the types that a JSON library
 * examines are classes and their fields. Classes, fields and members of classes therefore keep
 * their signatures; only the functions in files (`CollectionsKt` and its like) lose them.
 */
// Abstract because the Android Gradle plugin supplies the factory's `parameters` and
// `instrumentationContext` properties when it instantiates the class.
abstract class KotlinSignaturesClassVisitorFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {

    override fun isInstrumentable(classData: ClassData): Boolean =
        FILE_OF_FUNCTIONS.matches(classData.className)

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                exceptions: Array<out String>?,
            ): MethodVisitor? = super.visitMethod(access, name, descriptor, null, exceptions)
        }

    private companion object {
        /** `kotlin.collections.CollectionsKt` and its parts, such as `CollectionsKt__IterablesKt`. */
        val FILE_OF_FUNCTIONS = Regex("""kotlin\.(\w+\.)*\w+Kt(__\w+)?""")
    }
}
