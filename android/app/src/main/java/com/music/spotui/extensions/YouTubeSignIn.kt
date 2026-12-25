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

import com.music.spotui.webengine.SiteCookies
import org.json.JSONObject

/**
 * The parts of the sign-in window that are particular to YouTube Music (`signInCapture` value
 * `youtube`).
 *
 * The window opens Google's sign-in page and ends on YouTube Music, where a person with several
 * channels can still change to another one. Nothing is stored until they press Done; the cookies
 * are then stored together with what the page says about the account and channel it shows.
 */
internal object YouTubeSignIn {
    /** Storage key of the page's identity, a JSON object with the fields of [PAGE_STATE_JS]. */
    const val KEY_IDENTITY = "spotishit.auth.identity"

    private const val CAPTURE = "youtube"

    /** Fields passed on to the extension; one that the page does not give is left out. */
    private val IDENTITY_FIELDS = listOf("pageId", "dataSyncId", "authUser", "visitorData", "clientVersion")

    /** Cookies that only an account's session has, in the first-party and the third-party form. */
    private val ACCOUNT_COOKIES = setOf("SAPISID", "__Secure-3PAPISID")

    /** Hosts whose cookies are forgotten; those of their parent domains are listed with them. */
    private val HOSTS = listOf(
        "accounts.google.com",
        "www.google.com",
        "accounts.youtube.com",
        "music.youtube.com",
        "www.youtube.com",
    )

    /**
     * Reads the account and channel the page shows from its own configuration. The result is null
     * on a page without one, such as an error page. `pageId` is only set for a brand channel, and
     * `dataSyncId` keeps the page's form (`id`, `id||` or `channel||id`).
     */
    const val PAGE_STATE_JS = """
(function () {
  try {
    var config = window.ytcfg;
    if (!config || typeof config.get !== 'function') return null;
    return {
      loggedIn: config.get('LOGGED_IN') === true,
      pageId: config.get('DELEGATED_SESSION_ID'),
      dataSyncId: config.get('DATASYNC_ID'),
      authUser: config.get('SESSION_INDEX'),
      visitorData: config.get('VISITOR_DATA'),
      clientVersion: config.get('INNERTUBE_CLIENT_VERSION')
    };
  } catch (e) { return null; }
})()
"""

    /** True when a manifest's `signInCapture` value asks for this flow. */
    fun applies(capture: String?): Boolean = capture?.trim().equals(CAPTURE, ignoreCase = true)

    /**
     * The identity to store, as JSON text, or null when this page is not signed in. [cookies] are
     * those of the page (`name=value; ...`) and [pageState] is the answer of [PAGE_STATE_JS].
     */
    fun identity(cookies: String?, pageState: String?): String? {
        if (SiteCookies.names(cookies).none { it in ACCOUNT_COOKIES }) return null
        val page = runCatching { JSONObject(pageState.orEmpty()) }.getOrNull() ?: return null
        if (!page.optBoolean("loggedIn")) return null
        val identity = JSONObject()
        for (field in IDENTITY_FIELDS) {
            val value = if (page.isNull(field)) "" else page.optString(field).trim()
            if (value.isNotEmpty()) identity.put(field, value)
        }
        return identity.toString()
    }

    /**
     * Removes the Google and YouTube cookies of the app's web views, so that the sign-in page can
     * be used with another account. Cookies of other sites stay, no account is signed out at
     * Google, and an extension keeps the session it has stored.
     */
    fun forgetCookies() = SiteCookies.forget(HOSTS)
}
