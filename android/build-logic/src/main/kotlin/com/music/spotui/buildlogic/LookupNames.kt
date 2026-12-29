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

import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.Interpreter
import org.objectweb.asm.tree.analysis.Value

/** The string constants in the code of a class. */
internal fun ClassNode.constants(): List<String> = methods.flatMap { method ->
    method.instructions.mapNotNull { (it as? LdcInsnNode)?.cst as? String }
}

/**
 * Finds the member names that compiled app code looks up by reflection.
 *
 * App classes reach many members through helpers such as `PlaybackReflect.call(target, "name")`.
 * This class follows string constants through parameters, fields, arrays, return values and
 * captured lambda arguments into the name argument of `Class.getMethod`, `getField` and their
 * `Declared` forms, and into comparisons with `Method.getName()`. The constant part of a joined
 * string such as `kind + "Route"` is followed as a pattern. A name with no constant part cannot
 * be followed, and the method that uses it is listed in [unfollowed].
 */
internal class LookupNames(classes: Collection<ClassNode>) {
    /**
     * Names passed to a lookup. A `*` stands for the part of a joined string that is known only
     * at run time.
     */
    val names = sortedSetOf<String>()

    /** Methods that look up a name known only at run time, as `package.Class#method`. */
    val unfollowed = sortedSetOf<String>()

    private val appClasses = classes.mapTo(HashSet()) { it.name }

    private val bodies = classes.flatMap { owner -> owner.methods.map { owner to it } }
        .parallelStream()
        .filter { (_, method) -> method.instructions.size() > 0 }
        .map { (owner, method) -> Body(owner, method, trace(owner, method)) }
        .toList()

    /** Helper methods: the parameter slots that reach a lookup, by method, and by name for virtual calls. */
    private val nameSlots = HashMap<String, MutableSet<Int>>()
    private val nameSlotsOfOverrides = HashMap<String, MutableSet<Int>>()
    private val nameFields = HashSet<String>()
    private val nameResults = HashSet<String>()

    /** Helper methods that some app code calls. */
    private val called = HashSet<String>()
    private var changed = true

    init {
        // A helper is recognised only once the methods it calls are, so the pass repeats until
        // nothing new is found (about ten passes).
        while (changed) {
            changed = false
            bodies.forEach(::read)
        }
        // The names given to a helper are not known when it is itself called by name, or when no
        // app code calls it. A private helper is called only from its own class.
        bodies.filter { it.key in nameSlots && it.method.access and Opcodes.ACC_PRIVATE == 0 }
            .filter { it.method.name in names || it.key !in called && it.name !in called }
            .forEach(::isUnknown)
    }

    private class Body(val owner: ClassNode, val method: MethodNode, val frames: Array<Frame<Traced>?>) {
        /** The method without its class, which is what a virtual call and an override have in common. */
        val name = method.name + method.desc
        val key = "${owner.name}.$name"
    }

    private fun trace(owner: ClassNode, method: MethodNode): Array<Frame<Traced>?> {
        val tracer = Tracer { it in appClasses }
        val first = Analyzer(tracer).analyze(owner.name, method)
        // Array contents are complete only after one pass over the whole method.
        return if (tracer.arrays.isEmpty()) first else Analyzer(tracer).analyze(owner.name, method)
    }

    private fun read(body: Body) {
        for ((index, frame) in body.frames.withIndex()) {
            if (frame == null) continue
            val top = frame.stackSize
            when (val insn = body.method.instructions[index]) {
                is MethodInsnNode -> readCall(body, insn, frame)
                is FieldInsnNode -> if (insn.opcode == Opcodes.PUTFIELD || insn.opcode == Opcodes.PUTSTATIC) {
                    if ("${insn.owner}.${insn.name}" in nameFields) isName(body, frame.getStack(top - 1))
                }
                is InvokeDynamicInsnNode -> {
                    val target = insn.bsmArgs.getOrNull(1) as? Handle ?: continue
                    val captured = Type.getArgumentTypes(insn.desc).size
                    val arguments = (top - captured until top).map(frame::getStack)
                    val key = "${target.owner}.${target.name}${target.desc}"
                    val slots = nameSlots[key].orEmpty()
                    called += key
                    passNames(body, slots, arguments)
                    // The remaining parameters come from the caller of the lambda, which is not known.
                    if (slots.any { it >= arguments.sumOf(Traced::getSize) }) isUnknown(body)
                }
                else -> if (insn.opcode == Opcodes.ARETURN && body.key in nameResults) {
                    isName(body, frame.getStack(top - 1))
                }
            }
        }
    }

    private fun readCall(body: Body, call: MethodInsnNode, frame: Frame<Traced>) {
        val count = Type.getArgumentTypes(call.desc).size + if (call.opcode == Opcodes.INVOKESTATIC) 0 else 1
        val arguments = (frame.stackSize - count until frame.stackSize).map(frame::getStack)
        val target = "${call.owner}.${call.name}"
        when {
            target in LOOKUPS -> isName(body, arguments[1])
            target in COMPARISONS -> {
                if (MemberName in arguments[0].origins) isName(body, arguments[1])
                if (MemberName in arguments[1].origins) isName(body, arguments[0])
            }
            call.owner in appClasses -> {
                val name = call.name + call.desc
                val exact = nameSlots[target + call.desc]
                val virtual = call.opcode == Opcodes.INVOKEVIRTUAL || call.opcode == Opcodes.INVOKEINTERFACE
                called += if (exact == null && virtual) name else target + call.desc
                passNames(body, exact ?: nameSlotsOfOverrides[name].takeIf { virtual }.orEmpty(), arguments)
            }
        }
    }

    /** Marks the arguments that a called helper uses as names. */
    private fun passNames(body: Body, slots: Set<Int>, arguments: List<Traced>) {
        var slot = 0
        for (argument in arguments) {
            if (slot in slots) isName(body, argument)
            slot += argument.size
        }
    }

    /** Records that [value], seen in [body], is used as a member name. */
    private fun isName(body: Body, value: Traced) {
        for (origin in value.origins) when (origin) {
            is Text -> if (origin.value.count { it != '*' } >= SHORTEST_PATTERN || '*' !in origin.value) {
                names += origin.value
            } else {
                isUnknown(body)
            }
            is Content -> isName(body, Traced(1, origin.items.toSet()))
            is Parameter -> {
                if (nameSlots.getOrPut(body.key, ::HashSet).add(origin.slot)) changed = true
                nameSlotsOfOverrides.getOrPut(body.name, ::HashSet).add(origin.slot)
            }
            is FieldValue -> if (nameFields.add(origin.key)) changed = true
            is Result -> if (nameResults.add(origin.key)) changed = true
            MemberName -> Unit
            is Joining, Unknown -> isUnknown(body)
        }
    }

    private fun isUnknown(body: Body) {
        unfollowed += "${body.owner.name.replace('/', '.')}#${body.method.name}"
    }

    /** Where a value on the stack or in a local variable comes from. */
    private sealed interface Origin

    /** A string constant, or a joined string whose unknown parts are written as `*`. */
    private data class Text(val value: String) : Origin

    /** A `StringBuilder` that the compiler made for a `+` expression, with the parts added so far. */
    private data class Joining(val parts: String) : Origin
    private data class Parameter(val slot: Int) : Origin
    private data class FieldValue(val key: String) : Origin
    private data class Result(val key: String) : Origin

    /** An array, whose stored values are collected while the method is read. */
    private class Content : Origin {
        val items = HashSet<Origin>()
    }

    /** The result of `Method.getName()` or `Field.getName()`. */
    private data object MemberName : Origin
    private data object Unknown : Origin

    private data class Traced(private val slots: Int, val origins: Set<Origin>) : Value {
        override fun getSize() = slots
    }

    /** Computes the [Traced] origins of every value in a method body. */
    private class Tracer(private val isApp: (String) -> Boolean) : Interpreter<Traced>(Opcodes.ASM9) {
        val arrays = HashMap<AbstractInsnNode, Content>()

        private fun unknown(size: Int) = Traced(size, setOf(Unknown))

        /** A value with a declared type. An app object or a primitive value is never a name. */
        private fun declared(type: Type, origin: Origin): Traced {
            val item = if (type.sort == Type.ARRAY) type.elementType else type
            val canBeName = item.sort == Type.OBJECT && !isApp(item.internalName)
            return Traced(type.size, if (canBeName) setOf(origin) else emptySet())
        }

        private fun field(insn: FieldInsnNode) =
            declared(Type.getType(insn.desc), FieldValue("${insn.owner}.${insn.name}"))

        override fun newValue(type: Type?): Traced? = if (type == Type.VOID_TYPE) null else unknown(type?.size ?: 1)

        override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type) =
            declared(type, Parameter(local))

        override fun newOperation(insn: AbstractInsnNode): Traced = when {
            insn is LdcInsnNode && insn.cst is String -> Traced(1, setOf(Text(insn.cst as String)))
            insn is LdcInsnNode -> unknown(if (insn.cst is Long || insn.cst is Double) 2 else 1)
            insn is FieldInsnNode -> field(insn)
            insn is TypeInsnNode && insn.desc == BUILDER -> Traced(1, setOf(Joining("")))
            else -> unknown(if (insn.opcode in WIDE_CONSTANTS) 2 else 1)
        }

        /** A builder in a local variable is changed by later calls, which this class does not follow. */
        override fun copyOperation(insn: AbstractInsnNode, value: Traced) =
            if (insn.opcode == Opcodes.ASTORE && value.origins.any { it is Joining }) unknown(1) else value

        override fun unaryOperation(insn: AbstractInsnNode, value: Traced): Traced = when (insn.opcode) {
            Opcodes.CHECKCAST -> value
            Opcodes.GETFIELD -> field(insn as FieldInsnNode)
            Opcodes.ANEWARRAY -> Traced(1, setOf(arrays.getOrPut(insn, ::Content)))
            in WIDE_CONVERSIONS -> unknown(2)
            else -> unknown(1)
        }

        override fun binaryOperation(insn: AbstractInsnNode, first: Traced, second: Traced): Traced {
            if (insn.opcode != Opcodes.AALOAD) return unknown(if (insn.opcode in WIDE_ARITHMETIC) 2 else 1)
            val items = first.origins.flatMap {
                when (it) {
                    is Content -> it.items
                    is FieldValue, is Parameter, is Result -> setOf(it)
                    else -> setOf(Unknown)
                }
            }
            return Traced(1, items.toSet().ifEmpty { setOf(Unknown) })
        }

        override fun ternaryOperation(insn: AbstractInsnNode, first: Traced, second: Traced, third: Traced): Traced? {
            if (insn.opcode == Opcodes.AASTORE) {
                first.origins.filterIsInstance<Content>().forEach { array -> array.items += third.origins - array }
            }
            return null
        }

        override fun naryOperation(insn: AbstractInsnNode, values: List<Traced>): Traced? {
            if (insn is InvokeDynamicInsnNode && insn.name == "makeConcatWithConstants") {
                var next = 0
                var constant = 1
                val recipe = insn.bsmArgs[0] as String
                val parts = recipe.map {
                    when (it) {
                        '\u0001' -> values[next++].text()
                        '\u0002' -> (insn.bsmArgs.getOrNull(constant++) as? String) ?: "*"
                        else -> it.toString()
                    }
                }
                return Traced(1, setOf(Text(parts.joinToString(""))))
            }
            if (insn !is MethodInsnNode) return unknown(1)
            val type = Type.getReturnType(insn.desc)
            return when {
                type == Type.VOID_TYPE -> null
                insn.owner == BUILDER && insn.name == "append" -> joined(values[0]) { Joining(it.parts + values[1].text()) }
                insn.owner == BUILDER && insn.name == "toString" -> joined(values[0]) { Text(it.parts) }
                "${insn.owner}.${insn.name}" in MEMBER_NAMES -> Traced(1, setOf(MemberName))
                isApp(insn.owner) -> declared(type, Result("${insn.owner}.${insn.name}${insn.desc}"))
                else -> unknown(type.size)
            }
        }

        private fun joined(builder: Traced, change: (Joining) -> Origin) =
            Traced(1, builder.origins.mapTo(HashSet()) { if (it is Joining) change(it) else Unknown })

        /** The value as a part of a joined string. */
        private fun Traced.text() = (origins.singleOrNull() as? Text)?.value ?: "*"

        override fun returnOperation(insn: AbstractInsnNode, value: Traced, expected: Traced) = Unit

        override fun merge(first: Traced, second: Traced): Traced =
            if (first.size <= second.size && first.origins.containsAll(second.origins)) first
            else Traced(minOf(first.size, second.size), first.origins + second.origins)
    }

    private companion object {
        const val BUILDER = "java/lang/StringBuilder"

        /** A pattern with fewer known characters, such as `get*`, matches too many names to be useful. */
        const val SHORTEST_PATTERN = 4
        val LOOKUPS = setOf("getMethod", "getDeclaredMethod", "getField", "getDeclaredField")
            .mapTo(HashSet()) { "java/lang/Class.$it" }
        val MEMBER_NAMES = setOf("java/lang/reflect/Method.getName", "java/lang/reflect/Field.getName")
        val COMPARISONS = setOf(
            "java/lang/String.equals", "java/lang/String.startsWith", "java/lang/Object.equals",
            "kotlin/jvm/internal/Intrinsics.areEqual",
        )
        val WIDE_CONSTANTS = setOf(Opcodes.LCONST_0, Opcodes.LCONST_1, Opcodes.DCONST_0, Opcodes.DCONST_1)
        val WIDE_CONVERSIONS = setOf(
            Opcodes.LNEG, Opcodes.DNEG, Opcodes.I2L, Opcodes.I2D, Opcodes.F2L, Opcodes.F2D, Opcodes.L2D, Opcodes.D2L,
        )
        val WIDE_ARITHMETIC = setOf(
            Opcodes.LALOAD, Opcodes.DALOAD, Opcodes.LADD, Opcodes.DADD, Opcodes.LSUB, Opcodes.DSUB, Opcodes.LMUL,
            Opcodes.DMUL, Opcodes.LDIV, Opcodes.DDIV, Opcodes.LREM, Opcodes.DREM, Opcodes.LSHL, Opcodes.LSHR,
            Opcodes.LUSHR, Opcodes.LAND, Opcodes.LOR, Opcodes.LXOR,
        )
    }
}
