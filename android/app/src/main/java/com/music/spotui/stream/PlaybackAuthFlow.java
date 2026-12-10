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

package com.music.spotui.stream;

/**
 * Phase tracking for one playback sign-in attempt.
 *
 * <p>Each attempt gets a generation ticket. A stale ticket can no longer move the flow, so a
 * callback from a replaced page or a closed view is ignored.
 */
final class PlaybackAuthFlow {
    enum Phase { INTRO, SIGN_IN, PREPARING, CAPTURING, REVIEW, ERROR, CLOSED }
    private int generation;
    private Phase phase = Phase.INTRO;
    synchronized int begin() { generation++; phase = Phase.SIGN_IN; return generation; }
    synchronized int generation() { return generation; }
    synchronized Phase phase() { return phase; }
    synchronized boolean current(int ticket) { return ticket == generation && phase != Phase.CLOSED; }
    synchronized boolean preparing(int ticket) {
        if (!current(ticket) || phase != Phase.SIGN_IN) { return false; }
        phase = Phase.PREPARING; return true;
    }
    synchronized boolean capturing(int ticket) {
        if (!current(ticket) || phase != Phase.PREPARING) { return false; }
        phase = Phase.CAPTURING; return true;
    }
    synchronized boolean review(int ticket) {
        if (!current(ticket) || phase != Phase.CAPTURING) { return false; }
        phase = Phase.REVIEW; return true;
    }
    synchronized boolean error(int ticket) {
        if (!current(ticket) || phase == Phase.INTRO || phase == Phase.ERROR || phase == Phase.REVIEW) { return false; }
        phase = Phase.ERROR; return true;
    }
    synchronized void close() { generation++; phase = Phase.CLOSED; }
    static boolean player(String scheme, String host) { return "https".equals(scheme) && "open.spotify.com".equals(host); }
    static boolean allowed(String scheme, String host) {
        return com.music.spotui.auth.SocialLoginWebViewSupport.isAllowedAuthHost(scheme, host);
    }
}
