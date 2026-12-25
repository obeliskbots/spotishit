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
package com.music.spotui.extensions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.javascript.Context

/** Checks when the YouTube sign-in window accepts a page and what it stores about the account. */
class YouTubeSignInTest {
    private val account = "YSC=a; SID=b; SAPISID=c; __Secure-ROLLOUT_TOKEN=d"
    private val visitor = "YSC=a; VISITOR_INFO1_LIVE=b; __Secure-ROLLOUT_TOKEN=d"

    @Test
    fun onlyItsOwnCaptureValueUsesTheFlow() {
        assertTrue(YouTubeSignIn.applies("youtube"))
        assertTrue(YouTubeSignIn.applies(" YouTube "))
        assertFalse(YouTubeSignIn.applies("turnstile"))
        assertFalse(YouTubeSignIn.applies(""))
        assertFalse(YouTubeSignIn.applies(null))
        assertFalse(ExtensionSignInActivity.isAutomaticCheck("youtube"))
        assertNull(ExtensionSignInActivity.captureScript("youtube", "https://music.youtube.com"))
    }

    @Test
    fun aSignedInPageGivesItsIdentity() {
        val page = pageState(
            """{ LOGGED_IN: true, DELEGATED_SESSION_ID: '123', DATASYNC_ID: '123||456', SESSION_INDEX: 1,
                VISITOR_DATA: 'Cg%3D%3D', INNERTUBE_CLIENT_VERSION: '1.2' }""",
        )
        val identity = JSONObject(YouTubeSignIn.identity(account, page)!!)
        assertEquals(setOf("pageId", "dataSyncId", "authUser", "visitorData", "clientVersion"), identity.keys().asSequence().toSet())
        assertEquals("123", identity.getString("pageId"))
        assertEquals("123||456", identity.getString("dataSyncId"))
        assertEquals("1", identity.get("authUser"))
        assertEquals("Cg%3D%3D", identity.getString("visitorData"))
        assertEquals("1.2", identity.getString("clientVersion"))
    }

    @Test
    fun missingFieldsAreLeftOut() {
        val page = pageState("{ LOGGED_IN: true, DATASYNC_ID: '456||', SESSION_INDEX: '0', VISITOR_DATA: '', DELEGATED_SESSION_ID: null }")
        assertEquals(
            setOf("dataSyncId", "authUser"),
            JSONObject(YouTubeSignIn.identity("__Secure-3PAPISID=x", page)!!).keys().asSequence().toSet(),
        )
        assertEquals("{}", YouTubeSignIn.identity(account, pageState("{ LOGGED_IN: true }")))
    }

    @Test
    fun aSignedOutPageIsRefused() {
        val signedIn = pageState("{ LOGGED_IN: true, SESSION_INDEX: 0 }")
        assertNull(YouTubeSignIn.identity(visitor, signedIn))
        assertNull(YouTubeSignIn.identity(null, signedIn))
        assertNull(YouTubeSignIn.identity(account, pageState("{ LOGGED_IN: false, SESSION_INDEX: 0 }")))
        assertNull(YouTubeSignIn.identity(account, pageState("{}")))
        assertNull(YouTubeSignIn.identity(account, pageState(null)))
        assertNull(YouTubeSignIn.identity(account, null))
        assertNull(YouTubeSignIn.identity(account, "not json"))
    }

    /** Runs the page script against a page with [config], or without one, as a web view would. */
    private fun pageState(config: String?): String {
        val context = Context.enter()
        try {
            context.optimizationLevel = -1
            val scope = context.initStandardObjects()
            val ytcfg = config?.let { "{ values: $it, get: function (key) { return this.values[key]; } }" } ?: "undefined"
            context.evaluateString(scope, "var window = { ytcfg: $ytcfg };", "page", 1, null)
            context.evaluateString(scope, "var state = ${YouTubeSignIn.PAGE_STATE_JS.trim()};", "script", 1, null)
            return context.evaluateString(scope, "JSON.stringify(state)", "result", 1, null).toString()
        } finally {
            Context.exit()
        }
    }
}
