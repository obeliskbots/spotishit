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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks which cookies end the extension sign-in window. */
class SignInCookiesTest {
    @Test
    fun aVisitorOfYouTubeIsNotSignedIn() {
        assertFalse(
            ExtensionSignInActivity.holdsSession(
                "YSC=a; VISITOR_INFO1_LIVE=b; VISITOR_PRIVACY_METADATA=c; __Secure-ROLLOUT_TOKEN=d; __Secure-YNID=e",
            ),
        )
        assertFalse(ExtensionSignInActivity.holdsSession("theme=token-session"))
        assertFalse(ExtensionSignInActivity.holdsSession(""))
    }

    @Test
    fun sessionCookiesEndTheWindow() {
        assertTrue(ExtensionSignInActivity.holdsSession("YSC=a; __Secure-ROLLOUT_TOKEN=d; SAPISID=x"))
        assertTrue(ExtensionSignInActivity.holdsSession("SID=x"))
        assertTrue(ExtensionSignInActivity.holdsSession("lang=en; user_session=x"))
        assertTrue(ExtensionSignInActivity.holdsSession("access_token=x"))
    }
}
