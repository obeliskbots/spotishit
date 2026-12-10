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

package com.music.spotui.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for federated login WebView helpers (Google, Facebook, and Apple). */
class SocialLoginSupportTest {

    @Test
    fun mobileChromeUserAgentStripsWebViewMarkersAndKeepsChromeVersion() {
        val raw =
            "Mozilla/5.0 (Linux; Android 15; SM-S931U Build/AP3A; wv) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.49 Mobile Safari/537.36"
        val clean = SocialLoginWebViewSupport.buildMobileChromeUserAgent(raw)
        assertTrue(clean.contains("Chrome/133.0.6943.49"))
        assertFalse(clean.contains("; wv"))
        assertFalse(clean.contains("Version/4.0"))
    }

    @Test
    fun mobileChromeUserAgentFallsBackWhenDefaultUnavailable() {
        val clean = SocialLoginWebViewSupport.buildMobileChromeUserAgent(null as String?)
        assertTrue(clean.contains("Chrome/131.0.0.0"))
        assertFalse(clean.contains("; wv"))
    }

    @Test
    fun allowedAuthHostAcceptsSpotifyGoogleFacebookAndApple() {
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "accounts.spotify.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "open.spotify.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "accounts.google.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "accounts.youtube.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "m.facebook.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "www.facebook.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "accountscenter.meta.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "appleid.apple.com"))
        assertTrue(SocialLoginWebViewSupport.isAllowedAuthHost("https", "idmsa.apple.com"))
    }

    @Test
    fun allowedAuthHostRejectsHttpAndUntrustedDomains() {
        assertFalse(SocialLoginWebViewSupport.isAllowedAuthHost("http", "accounts.spotify.com"))
        assertFalse(SocialLoginWebViewSupport.isAllowedAuthHost("https", "evil-spotify.com"))
        assertFalse(SocialLoginWebViewSupport.isAllowedAuthHost("https", "example.com"))
        assertFalse(SocialLoginWebViewSupport.isAllowedAuthHost("javascript", "accounts.google.com"))
    }

    @Test
    fun extractFallbackFromRawIntentReturnsHttpsFallbackUrl() {
        val intentUri =
            "intent://facebook.com/dialog/oauth#Intent;package=com.facebook.katana;" +
                "S.browser_fallback_url=https%3A%2F%2Fm.facebook.com%2Fv18.0%2Fdialog%2Foauth%3Fclient_id%3D123;end"
        assertEquals(
            "https://m.facebook.com/v18.0/dialog/oauth?client_id=123",
            SocialLoginWebViewSupport.extractFallbackFromRawIntent(intentUri),
        )
    }

    @Test
    fun extractFallbackFromRawIntentReturnsNullWhenMissing() {
        assertNull(
            SocialLoginWebViewSupport.extractFallbackFromRawIntent(
                "intent://open#Intent;package=com.facebook.katana;end",
            ),
        )
    }

    @Test
    fun detectsGoogleNavigationWithoutBlockingSpotifyEmailOrOtherProviders() {
        assertTrue(SocialLoginWebViewSupport.isGoogleSignInUrl("accounts.google.com", "/v3/signin"))
        assertTrue(SocialLoginWebViewSupport.isGoogleSignInUrl("accounts.spotify.com", "/login/google/redirect"))
        assertTrue(SocialLoginWebViewSupport.isGoogleSignInUrl("accounts.spotify.com", "/en/signup/google"))
        assertFalse(SocialLoginWebViewSupport.isGoogleSignInUrl("accounts.spotify.com", "/en/login"))
        assertFalse(SocialLoginWebViewSupport.isGoogleSignInUrl("accounts.spotify.com", "/login/apple"))
        assertFalse(SocialLoginWebViewSupport.isGoogleSignInUrl("accounts.google.com.example.com", "/v3/signin"))
    }

    @Test
    fun displayOriginLabelIdentifiesActiveProvider() {
        assertEquals(
            "Continue with Google",
            SocialLoginWebViewSupport.displayOriginLabel("https://accounts.google.com/o/oauth2/v2/auth"),
        )
        assertEquals(
            "Continue with Facebook",
            SocialLoginWebViewSupport.displayOriginLabel("https://m.facebook.com/login.php"),
        )
        assertEquals(
            "Continue with Apple",
            SocialLoginWebViewSupport.displayOriginLabel("https://appleid.apple.com/auth/authorize"),
        )
        assertEquals(
            "Continue with Spotify",
            SocialLoginWebViewSupport.displayOriginLabel("https://accounts.spotify.com/en/login"),
        )
    }
}
