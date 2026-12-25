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
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * Adds the framework hooks that the shipped build carries inside eight library classes.
 *
 * Each insertion reproduces one call site of the shipped application, using the same hook
 * and the same position in the method:
 *
 * - `androidx.compose.foundation.text.BasicTextKt`: the string received by the main
 *   `BasicText` overload goes through `Lang.t`, which translates every Compose string.
 * - `androidx.compose.ui.semantics.SemanticsPropertiesKt`: the descriptions and action labels
 *   that screen readers speak go through `Lang.t` as well.
 * - `com.bumptech.glide.integration.compose.GlideImageKt`: the model given to `GlideImage`
 *   goes through `PlaybackArtwork.model`, and the request builder returned by
 *   `rememberRequestBuilderWithDefaults` goes through `PlaybackArtwork.configure`.
 * - `org.mozilla.javascript.Context`: the position of a script error never comes from the Java
 *   call stack, see [LibraryHooks.hookScriptPosition].
 * - `androidx.media3.common.MediaMetadata.Builder`: the picture of a song is shared instead of
 *   copied, see [LibraryHooks.hookArtworkCopies].
 * - `androidx.media3.exoplayer.ExoPlayerImplInternal`: the time until the next look at a paused
 *   player comes from `PausedPlayer.untilNextLook`, see [LibraryHooks.hookPausedLook].
 * - `androidx.media3.session.MediaSessionLegacyStub`: the state and the queue of the media session
 *   reach Android through `SessionAnnouncements`, which leaves out what was announced already.
 * - `androidx.compose.ui.hapticfeedback.PlatformHapticFeedback`: the vibrations of Compose are
 *   played by `Haptics.play`, which follows the listener's switch.
 *
 * The transformer only ever visits these exact class names. The frozen Direct classes
 * and the injected Direct dex are never part of this set, so they cannot be transformed.
 * Every expected insertion point is verified: if a library update moves or removes one, the
 * build fails instead of silently producing an APK without the hook. The app methods that the
 * hooks call are named here only as text: `LibraryHookTargetsTest` fails when one of them changes.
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

/** Internal names of the classes that carry hooks, in JVM form. */
private val TARGET_CLASSES = setOf(
    "androidx/compose/foundation/text/BasicTextKt",
    "androidx/compose/ui/semantics/SemanticsPropertiesKt",
    "com/bumptech/glide/integration/compose/GlideImageKt",
    "org/mozilla/javascript/Context",
    "androidx/media3/common/MediaMetadata\$Builder",
    PLAYER,
    SESSION_STUB,
    SESSION_EVENTS,
    HAPTIC_FEEDBACK,
)

private const val ASM_API = Opcodes.ASM9

private const val PLAYER = "androidx/media3/exoplayer/ExoPlayerImplInternal"

/** The part of the media library that passes the session on to Android, and its class for the events. */
private const val SESSION_STUB = "androidx/media3/session/MediaSessionLegacyStub"
private const val SESSION_EVENTS = "$SESSION_STUB\$ControllerLegacyCbForBroadcast"
private const val HAPTIC_FEEDBACK = "androidx/compose/ui/hapticfeedback/PlatformHapticFeedback"

/** The kinds of vibration that Compose knows, each played by a call of its own. */
private const val HAPTIC_KINDS = 13

private const val LANG = "com/music/spotui/stream/Lang"
private const val PLAYBACK_ARTWORK = "com/music/spotui/stream/PlaybackArtwork"

private const val SESSION = "androidx/media3/session/legacy/MediaSessionCompat"
private const val ANNOUNCEMENTS = "com/music/spotui/ui/notification/SessionAnnouncements"

private const val PAUSED_PLAYER = "com/music/spotui/audio/PausedPlayer"
private const val HAPTICS = "com/music/spotui/ui/components/Haptics"

private const val TEXT_AUTO_SIZE = "Landroidx/compose/foundation/text/TextAutoSize;"
private const val REQUEST_BUILDER = "com/bumptech/glide/RequestBuilder"

/** The setters of the texts that a screen reader speaks. */
private val SPOKEN = setOf("setContentDescription", "setStateDescription", "onClick", "onLongClick")

/** The bytecode edits, one function per patched class. */
private object LibraryHooks {

    fun apply(node: ClassNode) {
        when (node.name) {
            "androidx/compose/foundation/text/BasicTextKt" -> {
                val added = node.methods.sumOf(::hookBasicText)
                require(added == 1) { "BasicTextKt: expected 1 translation hook, inserted $added" }
            }

            "androidx/compose/ui/semantics/SemanticsPropertiesKt" -> {
                val added = node.methods.sumOf(::hookSpokenText)
                require(added == SPOKEN.size) { "SemanticsPropertiesKt: expected ${SPOKEN.size} translation hooks, inserted $added" }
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

            "org/mozilla/javascript/Context" -> {
                val replaced = node.methods.sumOf(::hookScriptPosition)
                require(replaced == 1) { "Context: expected 1 script position hook, inserted $replaced" }
            }

            "androidx/media3/common/MediaMetadata\$Builder" -> {
                val removed = node.methods.sumOf(::hookArtworkCopies)
                require(removed == 2) { "MediaMetadata.Builder: expected 2 picture copies, removed $removed" }
            }

            PLAYER -> {
                val planned = node.methods.sumOf(::hookPausedLook)
                require(planned == 1) { "ExoPlayerImplInternal: expected 1 planned look, found $planned" }
            }

            SESSION_STUB -> {
                val led = node.methods.sumOf(::hookAnnouncements)
                require(led == 3) { "MediaSessionLegacyStub: expected 3 announcements, found $led" }
            }

            SESSION_EVENTS -> {
                val led = node.methods.sumOf(::hookAnnouncements)
                require(led == 2) { "ControllerLegacyCbForBroadcast: expected 2 announcements, found $led" }
            }

            HAPTIC_FEEDBACK -> {
                val led = node.methods.sumOf(::hookVibrations)
                require(led == HAPTIC_KINDS) { "PlatformHapticFeedback: expected $HAPTIC_KINDS vibrations, found $led" }
            }
        }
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
        translate(method, 0)
        return 1
    }

    /** Translates the text of one [SPOKEN] setter: the first argument after the receiver. */
    private fun hookSpokenText(method: MethodNode): Int {
        if (method.name !in SPOKEN) return 0
        if (Type.getArgumentTypes(method.desc).getOrNull(1)?.descriptor != "Ljava/lang/String;") return 0
        translate(method, 1)
        return 1
    }

    /** Passes the string in the local variable [variable] through `Lang.t` when [method] starts. */
    private fun translate(method: MethodNode, variable: Int) {
        val sequence = InsnList()
        sequence.add(VarInsnNode(Opcodes.ALOAD, variable))
        sequence.add(
            MethodInsnNode(Opcodes.INVOKESTATIC, LANG, "t", "(Ljava/lang/String;)Ljava/lang/String;", false)
        )
        sequence.add(VarInsnNode(Opcodes.ASTORE, variable))
        method.instructions.insert(sequence)
    }

    /**
     * Replaces the model that `GlideImage` loads with the artwork model chosen by
     * `PlaybackArtwork.model` (a cached local artwork file when one exists), before the
     * composition group starts.
     */
    private fun hookGlideImageModel(method: MethodNode): Int {
        if (method.name != "GlideImage") return 0
        val arguments = Type.getArgumentTypes(method.desc)
        if (arguments.firstOrNull()?.descriptor != "Ljava/lang/Object;") return 0
        if (arguments.none { it.descriptor == "Landroidx/compose/runtime/Composer;" }) return 0
        val sequence = InsnList()
        sequence.add(VarInsnNode(Opcodes.ALOAD, 0))
        sequence.add(
            MethodInsnNode(
                Opcodes.INVOKESTATIC,
                PLAYBACK_ARTWORK,
                "model",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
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
            method.instructions.insertBefore(
                instruction,
                MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    PLAYBACK_ARTWORK,
                    "configure",
                    "(L$REQUEST_BUILDER;)L$REQUEST_BUILDER;",
                    false,
                ),
            )
            added++
        }
        return added
    }

    /**
     * Lets Rhino's search for a script in the Java call stack answer "none".
     *
     * The search is meant for scripts that were compiled to Java classes. The app only interprets
     * scripts, and the interpreter knows the position of an error itself. The search takes any
     * frame whose file name does not end in ".java", which is every frame of a release build
     * (see the rules for line numbers in `proguard-rules.pro`), and would name a place in the app
     * as the place of the script error.
     */
    private fun hookScriptPosition(method: MethodNode): Int {
        if (method.name != "getSourcePositionFromJavaStack") return 0
        if (method.desc != "([I)Ljava/lang/String;") return 0
        method.instructions.clear()
        method.tryCatchBlocks.clear()
        method.localVariables = null
        method.instructions.add(InsnNode(Opcodes.ACONST_NULL))
        method.instructions.add(InsnNode(Opcodes.ARETURN))
        return 1
    }

    /**
     * Lets the details of a song hold the bytes of its picture that they were given.
     *
     * The builder copies them. The media session sends the details of the current song to every
     * controller each three seconds, and the controller of the notification is in the app itself
     * and builds them anew, so a copy of the cover was made every three seconds. Nothing in the
     * app or in Media3 changes the bytes of a picture after they were read.
     */
    private fun hookArtworkCopies(method: MethodNode): Int {
        val copies = method.instructions.toArray()
            .filter { it is MethodInsnNode && it.name == "clone" && it.owner == "[B" }
        copies.forEach(method.instructions::remove)
        return copies.size
    }

    /**
     * Passes the time until the player's next look through `PausedPlayer.untilNextLook`, together
     * with what the player knows about its state. Both ways in which Media3 works out that time
     * lead to the one store in this method.
     */
    private fun hookPausedLook(method: MethodNode): Int {
        if (method.name != "scheduleNextWork") return 0
        val stores = method.instructions.toArray().filter { it.opcode == Opcodes.LSTORE }
        for (store in stores) {
            val state = "androidx/media3/exoplayer/PlaybackInfo"
            fun InsnList.addState() {
                add(VarInsnNode(Opcodes.ALOAD, 0))
                add(FieldInsnNode(Opcodes.GETFIELD, PLAYER, "playbackInfo", "L$state;"))
            }
            val call = InsnList().apply {
                addState()
                addState()
                add(FieldInsnNode(Opcodes.GETFIELD, state, "playbackState", "I"))
                addState()
                add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, state, "isPlaying", "()Z", false))
                addState()
                add(FieldInsnNode(Opcodes.GETFIELD, state, "isLoading", "Z"))
                add(MethodInsnNode(Opcodes.INVOKESTATIC, PAUSED_PLAYER, "untilNextLook", "(JLjava/lang/Object;IZZ)J", false))
            }
            method.instructions.insertBefore(store, call)
        }
        return stores.size
    }

    /** Hands the state and the queue that the method gives to Android to `SessionAnnouncements`. */
    private fun hookAnnouncements(method: MethodNode): Int {
        val targets = mapOf("setPlaybackState" to "state", "setQueue" to "queue")
        val calls = method.instructions.toArray()
            .filterIsInstance<MethodInsnNode>()
            .filter { it.opcode == Opcodes.INVOKEVIRTUAL && it.owner == SESSION && it.name in targets }
        for (call in calls) {
            val descriptor = call.desc.replaceFirst("(", "(L$SESSION;")
            method.instructions.set(call, MethodInsnNode(Opcodes.INVOKESTATIC, ANNOUNCEMENTS, targets.getValue(call.name), descriptor, false))
        }
        return calls.size
    }

    /** Lets `Haptics.play` play the vibrations that the method plays on its view. */
    private fun hookVibrations(method: MethodNode): Int {
        val vibrations = method.instructions.toArray()
            .filter { it is MethodInsnNode && it.owner == "android/view/View" && it.name == "performHapticFeedback" && it.desc == "(I)Z" }
        for (vibration in vibrations) {
            method.instructions.set(vibration, MethodInsnNode(Opcodes.INVOKESTATIC, HAPTICS, "play", "(Landroid/view/View;I)Z", false))
        }
        return vibrations.size
    }
}
