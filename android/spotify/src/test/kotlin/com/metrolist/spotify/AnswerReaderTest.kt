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

package com.metrolist.spotify

import java.io.File
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerReaderTest {
    private fun read(json: String) = AnswerReader.read(json.toByteArray())

    private fun assertSameTree(json: String) = assertEquals(Json.parseToJsonElement(json), read(json))

    @Test
    fun theTreeIsTheOneOfTheJsonLibrary() {
        assertSameTree("""{"a":{"b":[1,-2.5e+3,true,false,null,""],"c":{}},"d":[],"e":[[{"a":"x"},{"a":"y"}]]}""")
        assertSameTree(" {\r\n\t\"a\" : [ 1 , \"b\" ] ,\n \"c\" : null } \n")
        assertSameTree("\"text\"")
        assertSameTree("12")
    }

    @Test
    fun textsKeepEverySign() {
        assertSameTree("""{"title":"Björk 宇多田ヒカル 🎧","quoted":"say \"hi\" \\ \/ \b\f\n\r\t","coded":"\u00e9\uD83C\uDFA7 end","na\"me":"é\u0041é"}""")
    }

    @Test
    fun aNameReadBeforeIsUsedAgain() {
        val rows = (0 until 500).joinToString(",", "[", "]") { """{"name":"n$it","uri":"u$it","key$it":$it}""" }
        assertSameTree(rows)
    }

    @Test
    fun unusedFieldsAreLeftOutWhateverTheyHold() {
        for (value in listOf("""{"a":["}]\"",{"b":"\\"}],"c":1}""", "[]", "\"x\\\\\"", "null", "-1.5", "{ }")) {
            assertEquals(Json.parseToJsonElement("""{"uid":"u","last":[2]}"""), read("""{"uid":"u","itemV3":$value,"last":[2]}"""))
            assertEquals(Json.parseToJsonElement("""{"uid":"u"}"""), read("""{"uid":"u","itemV3":$value}"""))
        }
    }

    @Test
    fun aDamagedAnswerIsAnError() {
        val answer = """{"data":{"items":[{"name":"a\u0041"},12.5]},"itemV3":{"a":"b"}}"""
        for (length in answer.indices) assertThrows(SerializationException::class.java) { read(answer.take(length)) }
        for (json in listOf("$answer}", "<html></html>", """{"a" 1}""", """{"a":1 "b":2}""", """{a:1}""", "[1 2]", """["\x"]""", """["\u00zz"]""")) {
            assertThrows(json, SerializationException::class.java) { read(json) }
        }
    }

    /** A field in the list would be missing without a word where code reads it. */
    @Test
    fun noCodeReadsAnUnusedField() {
        val modules = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val sources = listOf("app", "spotify", "innertube").flatMap { File(modules, "$it/src/main").walk().filter { file -> file.extension in setOf("kt", "java") } }
        assertTrue("sources found: ${sources.size}", sources.size > 500)
        val used = sources.filterNot { it.name == "AnswerReader.kt" }.flatMap { file ->
            val text = file.readText()
            AnswerReader.UNUSED.filter { "\"$it\"" in text }.map { "$it in ${file.name}" }
        }
        assertEquals(emptyList<String>(), used)
    }
}
