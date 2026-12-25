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

package com.music.spotui.lyrics.studio

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests the Studio lyrics options: how they are read, the Quick looks and the sweep modes. */
class StudioPrefsTest {
    @Test
    fun missingSettingsGiveTheDefaultLook() {
        assertEquals(StudioConfig(), studioConfigFrom(JSONObject()))
    }

    @Test
    fun valuesOutsideTheirRangeAreClamped() {
        val config = studioConfigFrom(
            JSONObject().put("size", 500).put("highlight", 99).put("darken", -5).put("position", 7).put("resume", 12),
        )
        assertEquals(200, config.sizePercent)
        assertEquals(StudioPrefs.HIGHLIGHT_NAMES.lastIndex, config.highlight)
        assertEquals(0, config.darken)
        assertEquals(StudioPrefs.POSITION_CENTRE, config.position)
        assertEquals(10, config.resumeSeconds)
    }

    @Test
    fun everyOptionTheRendererReadsUsesItsStoredKey() {
        // Each option set to a value other than its default must change the config read back.
        val defaults = StudioConfig()
        for (option in StudioPrefs.LOOK_OPTIONS + StudioPrefs.BEHAVIOUR_OPTIONS) {
            val json = JSONObject()
            when (val default = option.default) {
                is Boolean -> json.put(option.key, !default)
                is Int -> json.put(option.key, if (default == option.range!!.first) option.range!!.last else option.range!!.first)
            }
            assertTrue("${option.key} is not read by the renderer", studioConfigFrom(json) != defaults)
        }
    }

    @Test
    fun quickLooksOnlySetKnownOptionsWithinTheirRanges() {
        val options = StudioPrefs.LOOK_OPTIONS.associateBy { it.key }
        assertEquals(StudioPrefs.LOOKS.size, StudioPrefs.LOOKS.map { it.name }.toSet().size)
        for (look in StudioPrefs.LOOKS) {
            for ((key, value) in look.values) {
                val option = options[key]
                assertNotNull("${look.name} sets unknown option $key", option)
                assertEquals("${look.name}: $key", option!!.default::class, value::class)
                if (value is Int) assertTrue("${look.name}: $key=$value", value in option.range!!)
            }
        }
    }

    @Test
    fun sweepModesLightTheExpectedPart() {
        val line = StudioLine(
            1000, "Hello world",
            listOf(StudioWord(1000, 1500, "Hello "), StudioWord(1600, 2000, "world")),
        )
        assertEquals(0f, line.litChars(900, StudioPrefs.SWEEP_WORD), 0f)
        assertEquals(6f, line.litChars(1200, StudioPrefs.SWEEP_WORD), 0f)
        assertEquals(11f, line.litChars(1700, StudioPrefs.SWEEP_WORD), 0f)
        assertEquals(0f, line.litChars(999, StudioPrefs.SWEEP_LINE), 0f)
        assertEquals(11f, line.litChars(1000, StudioPrefs.SWEEP_LINE), 0f)
        assertTrue(line.litChars(1250, StudioPrefs.SWEEP_SMOOTH) in 0.5f..6f)
    }

    @Test
    fun letterCaseKeepsTimingAndLength() {
        val line = StudioLine(
            1000, "Hello World",
            listOf(StudioWord(1000, 1500, "Hello "), StudioWord(1600, 2000, "World")),
        )
        assertSame(line, line.withCase(StudioPrefs.CASE_AS_WRITTEN))
        val upper = line.withCase(StudioPrefs.CASE_UPPER)
        assertEquals("HELLO WORLD", upper.text)
        assertEquals(line.wordSpans, upper.wordSpans)
        assertEquals(listOf(1000L, 1600L), upper.words.map { it.startMs })
        assertEquals("hello world", line.withCase(StudioPrefs.CASE_LOWER).text)
    }

    @Test
    fun oldSizesKeepTheirLookOnTheLargerScale() {
        assertEquals(100, StudioPrefs.scaledSize(130))
        assertEquals(75, StudioPrefs.scaledSize(100))
        assertEquals(85, StudioPrefs.scaledSize(110))
        assertEquals(155, StudioPrefs.scaledSize(200))
        assertEquals(StudioPrefs.SIZE_RANGE.first, StudioPrefs.scaledSize(60))
    }

    @Test
    fun savedSizeMovesOnceAndClassicKeepsItsOwn() {
        val prefs = MemoryPrefs()
        prefs.edit().putInt("spicy_lyrics_size", 130).apply()
        StudioPrefs.migrateSize(prefs)
        assertEquals(100, StudioPrefs.getInt(prefs, "size"))
        assertEquals(130, StudioPrefs.getInt(prefs, "classic_size"))
        // A second run, or a size chosen after the move, is left alone.
        StudioPrefs.putInt(prefs, "size", 120)
        StudioPrefs.migrateSize(prefs)
        assertEquals(120, StudioPrefs.getInt(prefs, "size"))
        assertEquals(130, StudioPrefs.getInt(prefs, "classic_size"))
    }

    @Test
    fun listenersWithoutASavedSizeGetTheNewDefault() {
        val prefs = MemoryPrefs()
        StudioPrefs.migrateSize(prefs)
        assertFalse(prefs.contains("spicy_lyrics_size"))
        assertEquals(100, StudioPrefs.getInt(prefs, "size"))
        assertEquals(100, StudioPrefs.getInt(prefs, "classic_size"))
    }

    @Test
    fun keepScreenOnSwitchBecomesTheThreeWayChoice() {
        // A switch left off stays off; on (the old default) keeps its meaning, While playing.
        val off = MemoryPrefs()
        off.edit().putBoolean("spicy_lyrics_awake", false).apply()
        assertEquals(StudioPrefs.AWAKE_OFF, StudioPrefs.awakeMode(off))
        assertFalse(off.contains("spicy_lyrics_awake"))
        val on = MemoryPrefs()
        on.edit().putBoolean("spicy_lyrics_awake", true).apply()
        StudioPrefs.migrateSize(on)
        assertEquals(StudioPrefs.AWAKE_PLAYING, StudioPrefs.awakeMode(on))
        // Nothing saved gives the default; a choice made later is kept.
        val fresh = MemoryPrefs()
        assertEquals(StudioPrefs.AWAKE_PLAYING, StudioPrefs.awakeMode(fresh))
        StudioPrefs.putInt(fresh, "awake_mode", StudioPrefs.AWAKE_ALWAYS)
        assertEquals(StudioPrefs.AWAKE_ALWAYS, StudioPrefs.awakeMode(fresh))
        assertEquals(StudioPrefs.AWAKE_ALWAYS, studioConfigFrom(JSONObject().put("awake_mode", 2)).awake)
    }

    /** Shared preferences kept in memory, enough for the size migration. */
    private class MemoryPrefs : SharedPreferences {
        val values = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = HashMap<String, Any?>()
            val removed = HashSet<String>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { removed += values.keys }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                removed.forEach { values.remove(it) }
                values.putAll(pending)
            }
        }
    }
}
