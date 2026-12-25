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
package com.music.spotui.stream

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.FontChoice
import com.music.spotui.vibes.Decor
import com.music.spotui.vibes.PageStyle
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Vibes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a settings backup holds and what restoring one changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BackupTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settings get() = context.getSharedPreferences("settings_prefs", 0)
    private val cache get() = context.getSharedPreferences("spotishit_cache", 0)

    @Before
    fun clear() {
        settings.edit().clear().commit()
        cache.edit().clear().commit()
    }

    @Test
    fun theSwitchesOfTheSettingsPagesComeBack() {
        settings.edit().putBoolean("autoplay_similar", true).putBoolean("skip_unavailable", false)
            .putString("stream_quality_cellular", "NORMAL").commit()
        cache.edit().putBoolean("smart_prefetch", false).commit()
        val saved = Backup.export(context)

        settings.edit().putBoolean("autoplay_similar", false).remove("skip_unavailable")
            .putString("stream_quality_cellular", "LOSSLESS")
            .putBoolean("auto_download_after_play_enabled", true).commit()
        cache.edit().putBoolean("smart_prefetch", true).commit()
        Backup.restore(context, saved)

        assertTrue(settings.getBoolean("autoplay_similar", false))
        assertFalse(settings.getBoolean("skip_unavailable", true))
        assertEquals("NORMAL", settings.getString("stream_quality_cellular", null))
        // Never touched when the backup was made, so it is back at its default.
        assertFalse(settings.contains("auto_download_after_play_enabled"))
        assertFalse(cache.getBoolean("smart_prefetch", true))
    }

    @Test
    fun aBackupOfAnOlderVersionLeavesTheSettingsItDoesNotHold() {
        settings.edit().putBoolean("preload_enabled", false).commit()
        val old = JSONObject(Backup.export(context)).put("format", 1)
        old.getJSONObject("files").remove("spotishit_cache")

        settings.edit().putBoolean("preload_enabled", true).putInt("crossfade_duration_ms", 5000)
            .putBoolean("autoplay_similar", true).putString("download_quality", "HIGH").commit()
        cache.edit().putBoolean("deep_cache_favorites", false).commit()
        Backup.restore(context, old.toString())

        assertFalse(settings.getBoolean("preload_enabled", true))
        assertFalse(settings.contains("crossfade_duration_ms"))
        assertTrue(settings.getBoolean("autoplay_similar", false))
        assertEquals("HIGH", settings.getString("download_quality", null))
        assertFalse(cache.getBoolean("deep_cache_favorites", true))
    }

    @Test
    fun theFontThePageStylesAndTheDecorationsAreShownAtOnce() {
        AppFonts.save(context, FontChoice("lora", "cinzel", 1.1f))
        PageStyles.save(context, PageStyle(columns = 4, titleCentred = true))
        Vibes.save(context, Vibes.saved.copy(decor = Decor.IVY))
        val saved = Backup.export(context)

        AppFonts.save(context, FontChoice())
        PageStyles.save(context, PageStyle())
        Vibes.save(context, Vibes.saved.copy(decor = Decor.NONE))
        Backup.restore(context, saved)

        assertEquals(FontChoice("lora", "cinzel", 1.1f), AppFonts.choice)
        assertEquals(PageStyle(columns = 4, titleCentred = true), PageStyles.current)
        assertEquals(Decor.IVY, Vibes.saved.decor)
    }

    @Test
    fun aBackupFromBeforeTheFontsBringsTheFontOfItsStyle() {
        Looks.save(context, Looks.preset(0).set(Looks.FONT, 3f))
        val old = JSONObject(Backup.export(context))
        old.getJSONObject("files").apply { remove("spotishit_fonts"); remove("spotishit_pages") }

        AppFonts.save(context, FontChoice("lora", "cinzel"))
        PageStyles.save(context, PageStyle(columns = 4))
        Backup.restore(context, old.toString())

        assertEquals("serif", AppFonts.choice.text)
        assertEquals("", AppFonts.choice.titles)
        assertEquals(PageStyle(columns = 4), PageStyles.current)
    }

    @Test
    fun aClosedBackupPageIsNotHeld() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = View(activity)
        var told = 0
        AutoBackup.listen(row) { told++ }
        activity.setContentView(row)
        AutoBackup.stop(context)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, told)

        activity.setContentView(View(activity))
        val held = AutoBackup::class.java.getDeclaredField("listener").apply { isAccessible = true }
        assertNull(held.get(null))
    }

    @Test
    fun theStorageLimitAndPersonalKeysStayOut() {
        settings.edit().putString("spicy_client_key", "personal").commit()
        cache.edit().putLong("limit_bytes", 9_000_000_000L).commit()
        val saved = Backup.export(context)
        assertFalse(saved.contains("spicy_client_key"))
        assertFalse(saved.contains("limit_bytes"))
        Backup.restore(context, saved)
        assertEquals("personal", settings.getString("spicy_client_key", null))
        assertEquals(9_000_000_000L, cache.getLong("limit_bytes", 0L))
    }

    @Test
    fun aBackupThatCannotBeReadChangesNothing() {
        settings.edit().putBoolean("autoplay_similar", true).commit()
        val sound = context.getSharedPreferences("spotishit_sound", 0)
        sound.edit().putInt("bass", 3).commit()
        val broken = JSONObject(Backup.export(context))
        broken.getJSONObject("files").getJSONObject("spotishit_sound").getJSONObject("bass").put("v", 9)
        broken.getJSONObject("files").getJSONObject("settings_prefs").put("autoplay_similar", "yes")

        assertThrows(Exception::class.java) { Backup.restore(context, broken.toString()) }

        assertEquals(3, sound.getInt("bass", 0))
        assertTrue(settings.getBoolean("autoplay_similar", false))
    }

    @Test
    fun aCutCodeIsRefusedAndAFileWithAByteOrderMarkIsRead() {
        val saved = Backup.export(context)
        val code = Backup.encode(saved)
        assertEquals(saved, Backup.decode(code))
        assertThrows(Exception::class.java) { Backup.decode(code.dropLast(12)) }
        assertEquals(saved, Backup.decode("\uFEFF$saved"))
        assertEquals(saved, Backup.decode(code.chunked(76).joinToString("\n")))
    }
}
