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
package com.music.spotui.di

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

/** Verifies the public reflection targets used by the frozen Direct smali. */
class SpotifyWebPlayerDirectReflectionTest {
    @Test
    fun directFacadeFieldsAndBridgeMethodsKeepTheirNamesAndTypes() {
        val facade = SpotifyWebPlayer::class.java
        assertEquals(GeckoSession::class.java, facade.getField("geckoSession").type)
        assertEquals(GeckoView::class.java, facade.getField("geckoView").type)
        assertEquals(WebExtension.Port::class.java, facade.getField("bridgePort").type)
        listOf(
            "browserVisible",
            "browserShownForLogin",
            "returnToAppControl",
            "mobileLoginViewport",
        ).forEach { assertNotNull(facade.getDeclaredField(it)) }
        assertNotNull(facade.getDeclaredMethod("handleBridgeJson", JSONObject::class.java))
        assertNotNull(WebExtension.Port::class.java.getMethod("postMessage", JSONObject::class.java))
        assertNotNull(GeckoSession::class.java.getMethod("setActive", Boolean::class.javaPrimitiveType))
        assertNotNull(GeckoSession::class.java.getMethod("setFocused", Boolean::class.javaPrimitiveType))
        assertEquals(GeckoSessionSettings::class.java, GeckoSession::class.java.getMethod("getSettings").returnType)
        assertNotNull(GeckoSessionSettings::class.java.getMethod("setUserAgentMode", Int::class.javaPrimitiveType))
        assertNotNull(GeckoSessionSettings::class.java.getMethod("setViewportMode", Int::class.javaPrimitiveType))
    }
}
