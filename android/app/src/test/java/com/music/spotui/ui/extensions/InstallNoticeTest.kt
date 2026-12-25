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
package com.music.spotui.ui.extensions

import android.app.Application
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy

/** Checks that the store posts no message for an installation, which the extension's card shows by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InstallNoticeTest {
    // Without an activity on screen the messages stay in the waiting list, where they can be read.
    private val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")

    @After
    fun tearDown() = waiting.clear()

    @Test
    fun aFailedInstallIsNotAnnouncedAsAdded() = assertEquals(emptyList<String>(), noticesAfterInstall(installed = false))

    @Test
    fun aFinishedInstallNeedsNoMessage() = assertEquals(emptyList<String>(), noticesAfterInstall(installed = true))

    private fun noticesAfterInstall(installed: Boolean): List<String> {
        waiting.clear()
        val store = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExtensionStore::class.java)) { _, method, _ ->
            check(method.name == "install") { method.name }
            installed
        } as ExtensionStore
        runBlocking { installWithOffer(RuntimeEnvironment.getApplication(), store, listing()) }
        ShadowLooper.idleMainLooper()
        return waiting.map { it.text }
    }

    private fun listing() = ExtensionListing(
        id = "radio",
        name = "Radio",
        tagline = "",
        description = "",
        author = "",
        iconUrl = null,
        brandColor = null,
        version = null,
        latestVersion = "1.0.0",
        sizeBytes = null,
        features = emptySet(),
        sites = emptyList(),
        kind = ExtensionKind.Sandboxed,
        phase = ExtensionPhase.NotInstalled(available = true),
        enabled = false,
        account = ExtensionAccount.NotNeeded,
        statusText = null,
        hasSettings = false,
    )
}
