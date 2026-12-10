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
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * Adds the framework hooks that the shipped build carries inside four library classes.
 *
 * Each insertion reproduces one call site of the shipped application, using the same hook
 * and the same position in the method:
 *
 * - `androidx.compose.material3.TextKt`: the style passed to `BasicText` in the two full
 *   `Text` overloads (string and annotated string) goes through `LookUi.textStyle`, which
 *   applies the selected Look font to every Material3 text.
 * - `androidx.compose.foundation.text.BasicTextKt`: the string received by the main
 *   `BasicText` overload goes through `Lang.t`, which translates every Compose string.
 * - `com.bumptech.glide.integration.compose.GlideImageKt`: the model given to `GlideImage`
 *   goes through `PlaybackArtwork.model`, and the request builder returned by
 *   `rememberRequestBuilderWithDefaults` goes through `PlaybackArtwork.configure`.
 * - `androidx.media3.ui.WebViewSubtitleOutput$1`: the constructor reports its WebView to
 *   `ResourceWeb.foreign` so the subtitle surface is not treated as an owned WebView.
 *
 * The transformer only ever visits these four exact class names. The frozen Direct classes
 * and the injected Direct dex are never part of this set, so they cannot be transformed.
 * Every expected insertion point is verified: if a library update moves or removes one, the
 * build fails instead of silently producing an APK without the hook.
 */
// Abstract because the Android Gradle plugin supplies the factory's `parameters` and
// `instrumentationContext` properties when it instantiates the class.
abstract class LibraryHooksClassVisitorFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {

    override fun isInstrumentable(classData: ClassData): Boolean =
        classData.className.replace('.', '/') in TARGET_CLASSES

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassNode(ASM_API) {
            override fun visitEnd() {
                LibraryHooks.apply(this)
                accept(nextClassVisitor)
            }
        }
}

/** Internal names of the four classes that carry hooks, in JVM form. */
private val TARGET_CLASSES = setOf(
    "androidx/compose/material3/TextKt",
    "androidx/compose/foundation/text/BasicTextKt",
    "com/bumptech/glide/integration/compose/GlideImageKt",
    "androidx/media3/ui/WebViewSubtitleOutput\$1",
)

private const val ASM_API = Opcodes.ASM9

private const val LOOK_UI = "com/music/spotui/stream/LookUi"
private const val LANG = "com/music/spotui/stream/Lang"
private const val PLAYBACK_ARTWORK = "com/music/spotui/stream/PlaybackArtwork"
private const val RESOURCE_WEB = "com/music/spotui/lyrics/ResourceWeb"

private const val TEXT_STYLE = "androidx/compose/ui/text/TextStyle"
private const val BASIC_TEXT_KT = "androidx/compose/foundation/text/BasicTextKt"
private const val TEXT_AUTO_SIZE = "Landroidx/compose/foundation/text/TextAutoSize;"
private const val REQUEST_BUILDER = "com/bumptech/glide/RequestBuilder"

/** The bytecode edits, one function per patched class. */
private object LibraryHooks {

    fun apply(node: ClassNode) {
        when (node.name) {
            "androidx/compose/material3/TextKt" -> {
                val added = node.methods.sumOf(::hookMaterialText)
                require(added == 2) { "TextKt: expected 2 style hooks, inserted $added" }
            }

            "androidx/compose/foundation/text/BasicTextKt" -> {
                val added = node.methods.sumOf(::hookBasicText)
                require(added == 1) { "BasicTextKt: expected 1 translation hook, inserted $added" }
            }

            "com/bumptech/glide/integration/compose/GlideImageKt" -> {
                var model = 0
                var configure = 0
                for (method in node.methods) {
                    model += hookGlideImageModel(method)
                    configure += hookGlideBuilder(method)
                }
                require(model == 1) { "GlideImageKt: expected 1 model hook, inserted $model" }
                require(configure == 1) { "GlideImageKt: expected 1 builder hook, inserted $configure" }
            }

            "androidx/media3/ui/WebViewSubtitleOutput\$1" -> {
                val added = node.methods.sumOf(::hookSubtitleWebView)
                require(added == 1) { "WebViewSubtitleOutput\$1: expected 1 foreign hook, inserted $added" }
            }
        }
    }

    /**
     * Passes the style argument of the two full `Text` overloads through `LookUi.textStyle`
     * immediately before they call `BasicText`.
     *
     * The style is the third argument of the `BasicText` call, so the arguments pushed after
     * it are moved to temporary locals, the hook replaces the style on the stack, and the
     * remaining arguments are pushed again. Temporary locals are appended after the method's
     * existing locals so no original local is reused.
     */
    private fun hookMaterialText(method: MethodNode): Int {
        if (method.name != "Text--4IGK_g" && method.name != "Text-IbK3jfQ") return 0
        var added = 0
        for (call in method.instructions.callsTo(BASIC_TEXT_KT, "BasicText-")) {
            val arguments = Type.getArgumentTypes(call.desc)
            if (arguments.size <= 2 || arguments[2].descriptor != "L$TEXT_STYLE;") continue
            val sequence = InsnList()
            var slot = method.maxLocals
            val saved = ArrayList<Pair<Type, Int>>()
            // Store the arguments above the style, last argument first, then reload them in order.
            for (index in arguments.indices.reversed()) {
                if (index <= 2) break
                val type = arguments[index]
                saved += type to slot
                sequence.add(VarInsnNode(type.getOpcode(Opcodes.ISTORE), slot))
                slot += type.size
            }
            sequence.add(
                MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    LOOK_UI,
                    "textStyle",
                    "(Ljava/lang/Object;)Ljava/lang/Object;",
                    false,
                )
            )
            sequence.add(TypeInsnNode(Opcodes.CHECKCAST, TEXT_STYLE))
            for ((type, savedSlot) in saved.asReversed()) {
                sequence.add(VarInsnNode(type.getOpcode(Opcodes.ILOAD), savedSlot))
            }
            method.instructions.insertBefore(call, sequence)
            method.maxLocals = maxOf(method.maxLocals, slot)
            added++
        }
        return added
    }

    /**
     * Translates the string received by the main `BasicText` overload before composition
     * starts. The deprecated overloads without `TextAutoSize` delegate to this one, so every
     * `BasicText` string call is covered, exactly as in the shipped build.
     */
    private fun hookBasicText(method: MethodNode): Int {
        if (!method.name.startsWith("BasicText-")) return 0
        val arguments = Type.getArgumentTypes(method.desc)
        if (arguments.size < 3 || arguments[0].descriptor != "Ljava/lang/String;") return 0
        if (arguments.none { it.descriptor == TEXT_AUTO_SIZE }) return 0
        val sequence = InsnList()
        sequence.add(VarInsnNode(Opcodes.ALOAD, 0))
        sequence.add(
            MethodInsnNode(Opcodes.INVOKESTATIC, LANG, "t", "(Ljava/lang/String;)Ljava/lang/String;", false)
        )
        sequence.add(VarInsnNode(Opcodes.ASTORE, 0))
        method.instructions.insert(sequence)
        return 1
    }

    /**
     * Replaces the model that `GlideImage` loads with the artwork model chosen by
     * `PlaybackArtwork.model` (a cached local artwork file when one exists), before the
     * composition group starts.
     */
    private fun hookGlideImageModel(method: MethodNode): Int {
        if (method.name != "GlideImage") return 0
        val arguments = Type.getArgumentTypes(method.desc)
        if (arguments.size < 2 || arguments[0].descriptor != "Ljava/lang/Object;") return 0
        val composer = arguments.indexOfFirst { it.descriptor == "Landroidx/compose/runtime/Composer;" }
        if (composer < 0) return 0
        // Local slot of the composer argument in this static method.
        var composerSlot = 0
        for (index in 0 until composer) composerSlot += arguments[index].size
        val sequence = InsnList()
        sequence.add(VarInsnNode(Opcodes.ALOAD, 0))
        sequence.add(VarInsnNode(Opcodes.ALOAD, composerSlot))
        sequence.add(
            MethodInsnNode(
                Opcodes.INVOKESTATIC,
                PLAYBACK_ARTWORK,
                "model",
                "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                false,
            )
        )
        sequence.add(VarInsnNode(Opcodes.ASTORE, 0))
        method.instructions.insert(sequence)
        return 1
    }

    /**
     * Passes the request builder returned by `rememberRequestBuilderWithDefaults` through
     * `PlaybackArtwork.configure`, which applies the artwork disk cache strategy, offline
     * cache-only loading and the placeholder for missing artwork.
     */
    private fun hookGlideBuilder(method: MethodNode): Int {
        if (method.name != "rememberRequestBuilderWithDefaults") return 0
        if (!method.desc.endsWith(")L$REQUEST_BUILDER;")) return 0
        var added = 0
        for (instruction in method.instructions.toArray()) {
            if (instruction.opcode != Opcodes.ARETURN) continue
            val sequence = InsnList()
            sequence.add(
                MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    PLAYBACK_ARTWORK,
                    "configure",
                    "(Ljava/lang/Object;)Ljava/lang/Object;",
                    false,
                )
            )
            sequence.add(TypeInsnNode(Opcodes.CHECKCAST, REQUEST_BUILDER))
            method.instructions.insertBefore(instruction, sequence)
            added++
        }
        return added
    }

    /**
     * Reports the WebView created by the subtitle output as foreign, immediately after the
     * superclass constructor has run.
     */
    private fun hookSubtitleWebView(method: MethodNode): Int {
        if (method.name != "<init>") return 0
        val superCall = method.instructions.callsTo("android/webkit/WebView", "<init>").firstOrNull() ?: return 0
        val sequence = InsnList()
        sequence.add(VarInsnNode(Opcodes.ALOAD, 0))
        sequence.add(
            MethodInsnNode(
                Opcodes.INVOKESTATIC,
                RESOURCE_WEB,
                "foreign",
                "(Landroid/webkit/WebView;)V",
                false,
            )
        )
        method.instructions.insert(superCall, sequence)
        return 1
    }
}

/** Static calls in this method's body whose owner and name start as given. */
private fun InsnList.callsTo(owner: String, namePrefix: String): List<MethodInsnNode> {
    val found = ArrayList<MethodInsnNode>()
    for (instruction: AbstractInsnNode in toArray()) {
        if (instruction !is MethodInsnNode) continue
        if (instruction.opcode != Opcodes.INVOKESTATIC && instruction.opcode != Opcodes.INVOKESPECIAL) continue
        if (instruction.owner == owner && instruction.name.startsWith(namePrefix)) found += instruction
    }
    return found
}
