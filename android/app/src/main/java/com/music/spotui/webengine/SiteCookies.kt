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

package com.music.spotui.webengine

import android.webkit.CookieManager

/** The cookies that sites keep in the app's web views. */
internal object SiteCookies {

    /**
     * Removes the cookies of [hosts] and of their parent domains, so that a sign-in page there can
     * be used with another account. Cookies of other sites stay.
     */
    fun forget(hosts: List<String>) {
        runCatching {
            val manager = CookieManager.getInstance()
            for (host in hosts) {
                val url = "https://$host/"
                expired(host, manager.getCookie(url)).forEach { manager.setCookie(url, it) }
            }
            manager.flush()
        }
    }

    /**
     * Expired replacements for each of [cookies] (`name=value; ...`) on [host]. A cookie is only
     * replaced by one of the same domain, which its value does not tell, so there is one for the
     * host alone, one for the host's domain and one for the parent domain. `Secure` is required by
     * names that start with `__Secure-` or `__Host-`.
     */
    internal fun expired(host: String, cookies: String?): List<String> = names(cookies).flatMap { name ->
        val cookie = "$name=; Max-Age=0; Path=/; Secure"
        listOf(cookie, "$cookie; Domain=$host", "$cookie; Domain=${host.substringAfter('.')}")
    }

    /** The names in the text of a site's cookies. */
    fun names(cookies: String?): List<String> =
        cookies.orEmpty().split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }
}
