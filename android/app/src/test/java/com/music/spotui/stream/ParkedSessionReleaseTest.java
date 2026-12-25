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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;
import android.os.SystemClock;
import androidx.media3.exoplayer.ExoPlayer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** Checks that a parked player is released once its session has expired, without a further park. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class ParkedSessionReleaseTest {
    private static final String KEY = "spotify:track:parked-release-test";

    @After
    public void forgetTheSession() throws Exception {
        parkedSessions().remove(KEY);
    }

    @Test
    public void anExpiredSessionReleasesItsPlayer() throws Exception {
        AtomicBoolean released = new AtomicBoolean();
        park(player(released));

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(29));
        assertFalse(released.get());
        assertTrue(parkedSessions().containsKey(KEY));

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        assertTrue(released.get());
        assertFalse(parkedSessions().containsKey(KEY));
    }

    private static void park(ExoPlayer player) throws Exception {
        Class<?> type = Class.forName(PlaybackStart.class.getName() + "$ParkedDirectSession");
        Constructor<?> constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object session = constructor.newInstance(
                KEY, "track", "asset", "", player, null, null, null, SystemClock.elapsedRealtime());
        parkedSessions().put(KEY, session);
        Method trim = PlaybackStart.class.getDeclaredMethod("trimParkedSessionsLocked");
        trim.setAccessible(true);
        trim.invoke(null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parkedSessions() throws Exception {
        Field field = PlaybackStart.class.getDeclaredField("PARKED_SESSIONS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }

    private static ExoPlayer player(AtomicBoolean released) {
        return (ExoPlayer) Proxy.newProxyInstance(
                ExoPlayer.class.getClassLoader(),
                new Class<?>[] {ExoPlayer.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("release")) released.set(true);
                    Class<?> type = method.getReturnType();
                    if (method.getName().equals("equals")) return proxy == args[0];
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    if (type == float.class) return 0f;
                    return null;
                });
    }
}
