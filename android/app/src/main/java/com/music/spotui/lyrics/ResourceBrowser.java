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

package com.music.spotui.lyrics;

import android.app.Activity;
import android.os.SystemClock;
import android.util.Log;
import com.music.spotui.di.SpotifyWebPlayer;
import com.music.spotui.stream.ProviderBridge;
import java.lang.ref.WeakReference;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoSession;

/**
 * Rests the web player's page while it only plays: after 2.5 s without need for its picture the
 * page is inactive and loses its surface, while its media, document and connection to the app go
 * on.
 */
public final class ResourceBrowser {
    private static final String LOG_TAG = "SpicyMemory";

    /** How long nothing has to need the page's picture before the page rests. */
    private static final long REST_AFTER_MS = 2500;

    /** Priority of the page's process while its page is needed, and while it only plays. */
    private static final int PRIORITY_HIGH = 1;

    private static final int PRIORITY_DEFAULT = 0;

    /** The page that the fields below describe. */
    private static WeakReference<GeckoSession> current = new WeakReference<>(null);

    /** Whether the page was last set active, or null when this class has not set it yet. */
    private static Boolean applied;

    /** Whether the page rests. */
    private static boolean inactive;

    private static boolean restoring;

    /** Since when nothing needs the page's picture, or 0 while something does. */
    private static long hiddenSince;

    private static SpotifyWebPlayer player() {
        return SpotifyWebPlayer.INSTANCE;
    }

    /** Whether the page rests, so that an activity need not give it a surface. */
    public static boolean deferSurface() {
        try {
            return !restoring
                    && inactive
                    && !player().getBrowserVisible()
                    && !SpotifyWebPlayer.browserShownForLogin
                    && SpotifyWebPlayer.geckoSession != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Gives a resting page its surface back before it is shown. */
    public static void restoreSurface() {
        try {
            if (SpotifyWebPlayer.geckoView != null) return;
            Activity activity = player().getHostActivity();
            if (activity == null || activity.isDestroyed()) return;
            restoring = true;
            inactive = false;
            hiddenSince = 0;
            player().attach(activity);
            Log.i(LOG_TAG, "Firefox surface restored from retained session without navigating");
        } catch (Throwable error) {
            warn("Browser surface restore unavailable", error);
        } finally {
            restoring = false;
        }
    }

    /**
     * Whether the page may rest: it is not shown, has loaded and has nothing left to do but play.
     */
    private static boolean eligible() {
        if (player().getBrowserVisible()
                || SpotifyWebPlayer.browserShownForLogin
                || !player().getPageReady()
                || !player().getControlBridgeConnected()
                || player().getResumeSeekPending()
                || player().getShuffleTransitionPending()) {
            return false;
        }
        if (player().getPlaybackRequested() && !player().getBrowserReportedPlaying()) return false;
        Object pending = player().getPendingRouteCommand();
        return !(pending instanceof JSONObject)
                || SpicyIdle.needsNoPage(((JSONObject) pending).optString("type"));
    }

    private static void select(GeckoSession session) {
        if (current.get() == session) return;
        current = new WeakReference<>(session);
        applied = null;
        inactive = false;
        hiddenSince = 0;
    }

    private static void apply(GeckoSession session, boolean active) {
        if (Boolean.valueOf(active).equals(applied)) return;
        session.setActive(active);
        applied = active;
    }

    /**
     * Sets {@code session} active as {@code requested}, except that a resting page stays inactive.
     */
    public static void setActive(GeckoSession session, boolean requested) {
        if (session == null) return;
        try {
            select(session);
            if (inactive && !eligible()) {
                inactive = false;
                hiddenSince = 0;
            }
            apply(session, requested && !inactive);
        } catch (Throwable error) {
            try {
                session.setActive(requested);
            } catch (Throwable ignored) {
            }
            warn("Browser visibility request unavailable", error);
        }
    }

    /**
     * Lets the page rest, or wakes it, as its state asks for. {@link SpicyIdle} calls this every 2
     * s.
     */
    public static void tick() {
        if (ProviderBridge.current().browserActive()) return;
        try {
            GeckoSession session = SpotifyWebPlayer.geckoSession;
            if (session == null) {
                forgetPage();
                return;
            }
            select(session);
            long now = SystemClock.uptimeMillis();
            if (!eligible()) {
                hiddenSince = 0;
                if (inactive) wake(session);
                return;
            }
            if (hiddenSince == 0) hiddenSince = now;
            if (!inactive && now - hiddenSince >= REST_AFTER_MS) rest(session);
        } catch (Throwable error) {
            warn("Browser visibility check unavailable", error);
        }
    }

    private static void forgetPage() {
        current.clear();
        inactive = false;
        applied = null;
        hiddenSince = 0;
    }

    private static void wake(GeckoSession session) {
        inactive = false;
        apply(session, true);
        session.setPriorityHint(PRIORITY_HIGH);
        Log.i(LOG_TAG, "Firefox rendering restored for visible page or pending transport");
    }

    private static void rest(GeckoSession session) {
        session.getSettings().setSuspendMediaWhenInactive(false);
        session.setFocused(false);
        session.setPriorityHint(PRIORITY_DEFAULT);
        inactive = true;
        apply(session, false);
        Activity activity = player().getHostActivity();
        if (SpotifyWebPlayer.geckoView != null) {
            player().detachSurfaceForIdle();
            player().setHostActivity(activity);
        }
        Log.i(
                LOG_TAG,
                "Hidden Firefox rendering inactive; media, document and control bridge retained");
    }

    private static void warn(String message, Throwable error) {
        Log.w(LOG_TAG, message + ": " + error.getClass().getSimpleName());
    }
}
