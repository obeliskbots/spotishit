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
package com.music.spotui.plugin.host.bundle

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unit tests for [ExtensionSetup]: the manifest and catalog `setup` declaration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtensionSetupTest {

    @Test
    fun manifestSetupIsReadAndWrittenBack() {
        val manifest = BundleManifest.parse(
            """
            {"id":"com.example.keyed","name":"Keyed","version":"1.0.0","apiVersion":7,
             "entryClass":"com.example.Keyed","features":["play"],"sites":["example.com"],
             "setup":{"kind":"apiKey","summary":"Needs an API key",
                      "steps":["Open the bot","Send /newkey"," ","Paste the key"],
                      "url":"https://t.me/example_bot","urlLabel":"Open the bot","readyKey":"api_key"}}
            """.trimIndent(),
        )
        val setup = manifest.setup!!
        assertEquals(ExtensionSetup.Kind.API_KEY, setup.kind)
        assertEquals(listOf("Open the bot", "Send /newkey", "Paste the key"), setup.steps)
        assertEquals("https://t.me/example_bot", setup.url)
        assertEquals("api_key", setup.readyKey)
        assertEquals(setup, BundleManifest.parse(manifest.toJson().toString()).setup)
    }

    @Test
    fun unsafeOrIncompleteDeclarationsAreRefused() {
        assertNull(ExtensionSetup.parse(null))
        assertNull(ExtensionSetup.parse(JSONObject("""{"kind":"account"}""")))
        assertNull(ExtensionSetup.parse(JSONObject("""{"kind":"payment","summary":"x"}""")))
        val plainLink = ExtensionSetup.parse(
            JSONObject("""{"kind":"account","summary":"Needs an account","url":"http://example.com","urlLabel":"Open"}"""),
        )!!
        assertNull(plainLink.url)
        assertNull(plainLink.urlLabel)
        assertEquals(ExtensionSetup.Kind.ACCOUNT, plainLink.kind)
    }
}
