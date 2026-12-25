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

package com.music.spotui.accounts

import android.app.Application
import android.content.Context
import java.security.ProviderException
import javax.crypto.KeyGenerator
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Saved Spotify accounts while the Android Keystore does not answer: none of them is lost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedAccountsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val prefs = app.getSharedPreferences(constant("PREFS"), Context.MODE_PRIVATE)
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val realKeys = AccountVault.keySource
    private var refusals = 0

    @Before
    fun setUp() {
        forget()
        AccountVault.keySource = { if (refusals-- > 0) throw ProviderException("busy") else key }
    }

    @After
    fun tearDown() {
        AccountVault.keySource = realKeys
        forget()
    }

    @Test
    fun aShortRefusalIsWaitedFor() {
        val sealed = AccountVault.encrypt("cookie", "a:sp_dc")
        refusals = 2
        assertEquals("cookie", AccountVault.decrypt(sealed, "a:sp_dc"))
        refusals = 2
        assertEquals("cookie", AccountVault.open(AccountVault.encrypt("cookie", "a:sp_dc"), "a:sp_dc"))
        refusals = 100
        assertNull(AccountVault.open(sealed, "a:sp_dc"))
    }

    @Test
    fun accountsThatCannotBeOpenedStaySaved() {
        store("a", "b")
        refusals = Int.MAX_VALUE
        SpotifyAccountPool.install(app)
        assertEquals(0, SpotifyAccountPool.addedCount())
        save()
        assertEquals(listOf("a", "b"), savedIds())

        // The next start opens them again.
        refusals = 0
        forget()
        SpotifyAccountPool.install(app)
        assertEquals(2, SpotifyAccountPool.addedCount())
    }

    @Test
    fun accountsThatCannotBeSealedKeepTheirSavedEntry() {
        store("a", "b")
        SpotifyAccountPool.install(app)
        assertEquals(2, SpotifyAccountPool.addedCount())
        val before = prefs.getString(constant("KEY_ACCOUNTS"), "")
        refusals = Int.MAX_VALUE
        save()
        assertEquals(before, prefs.getString(constant("KEY_ACCOUNTS"), ""))
    }

    /** The user of the main account decides whether an added account is a copy of it. */
    @Test
    fun theUserOfAnEarlierMainAccountIsForgotten() {
        val session = app.getSharedPreferences("spotify_session", Context.MODE_PRIVATE)
        val read = SpotifyAccountPool::class.java.getDeclaredMethod("resolveMainUserId", Context::class.java).apply { isAccessible = true }
        session.edit().putString("sp_dc", "first").commit()
        read.invoke(SpotifyAccountPool, app)
        field("mainUserId").set(SpotifyAccountPool, "user-of-first")
        read.invoke(SpotifyAccountPool, app)
        assertEquals("user-of-first", field("mainUserId").get(SpotifyAccountPool))
        session.edit().putString("sp_dc", "second").commit()
        read.invoke(SpotifyAccountPool, app)
        assertEquals("", field("mainUserId").get(SpotifyAccountPool))
    }

    private fun store(vararg ids: String) {
        val array = JSONArray()
        for (id in ids) {
            array.put(
                JSONObject().put("id", id).put("label", "Account").put("user_id", id).put("image", "").put("added_at", 1L)
                    .put("health", "READY")
                    .put("sp_dc", AccountVault.encrypt("dc-$id", "$id:sp_dc"))
                    .put("sp_key", AccountVault.encrypt("key-$id", "$id:sp_key")),
            )
        }
        prefs.edit().putString(constant("KEY_ACCOUNTS"), array.toString()).commit()
    }

    private fun savedIds(): List<String> {
        val array = JSONArray(prefs.getString(constant("KEY_ACCOUNTS"), "[]"))
        return (0 until array.length()).map { array.getJSONObject(it).getString("id") }
    }

    private fun save() {
        SpotifyAccountPool::class.java.getDeclaredMethod("save", Context::class.java)
            .apply { isAccessible = true }.invoke(SpotifyAccountPool, app)
    }

    /** Puts the accounts back to the state of a process that has just started. */
    private fun forget() {
        (field("accounts").get(SpotifyAccountPool) as MutableList<*>).clear()
        (field("unopened").get(SpotifyAccountPool) as MutableSet<*>).clear()
        field("appContext").set(SpotifyAccountPool, null)
        field("mainUserId").set(SpotifyAccountPool, "")
    }

    private fun constant(name: String) = field(name).get(null) as String

    private fun field(name: String) = SpotifyAccountPool::class.java.getDeclaredField(name).apply { isAccessible = true }
}
