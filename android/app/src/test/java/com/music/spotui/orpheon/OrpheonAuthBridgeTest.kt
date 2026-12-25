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
package com.music.spotui.orpheon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.javascript.Context as RhinoContext

/** Checks which origins get the sign-in page's callback bridge. */
class OrpheonAuthBridgeTest {
    @Test
    fun bridgeIsOfferedToThePageSiteOnly() {
        assertEquals(
            setOf("https://api.example.org", "https://example.org", "https://*.example.org"),
            orpheonBridgeOrigins("https://api.example.org/v2/challenge?id=1"),
        )
        assertEquals(
            setOf("https://example.org", "https://*.example.org"),
            orpheonBridgeOrigins("https://example.org/challenge"),
        )
    }

    @Test
    fun addressesWithoutASiteGetNoRules() {
        assertTrue(orpheonBridgeOrigins("http://example.org/").isEmpty())
        assertTrue(orpheonBridgeOrigins("not a url").isEmpty())
        assertEquals(setOf("https://10.0.0.2"), orpheonBridgeOrigins("https://10.0.0.2/check"))
    }

    @Test
    fun onlyAWaitingWidgetIsReported() {
        val widget = "https://challenges.cloudflare.com"
        val waits = "{ source: 'cloudflare-challenge', event: 'interactiveBegin' }"
        assertEquals("spotishit:interactive", reportFor(widget, waits))
        assertEquals("", reportFor(widget, "{ source: 'cloudflare-challenge', event: 'complete' }"))
        assertEquals("", reportFor(widget, "null"))
        assertEquals("", reportFor("https://example.org", waits))
    }

    /** What the bridge receives when a frame of [origin] sends [data] to the page. */
    private fun reportFor(origin: String, data: String): String {
        val context = RhinoContext.enter()
        try {
            context.optimizationLevel = -1
            val scope = context.initStandardObjects()
            val page = "var sent = '', listener; var window = {" +
                "addEventListener: function (type, call) { if (type === 'message') listener = call; }," +
                "SpotiflacGrant: { postMessage: function (text) { sent += text; } } };"
            context.evaluateString(scope, page, "page", 1, null)
            context.evaluateString(scope, OrpheonAuthHost.WIDGET_WAITS_JS, "script", 1, null)
            context.evaluateString(scope, "listener({ origin: '$origin', data: $data });", "event", 1, null)
            return RhinoContext.toString(scope.get("sent", scope))
        } finally {
            RhinoContext.exit()
        }
    }
}
