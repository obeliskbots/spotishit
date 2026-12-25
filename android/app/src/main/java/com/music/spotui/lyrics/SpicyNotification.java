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

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Keeps the media notification while one player hands over to the next. Between the two the library
 * would find nothing that plays, take the notification away and post a new one a moment later.
 */
public final class SpicyNotification {
    private static final String LOG_TAG = "SpicyNotification";

    /** The longest time a change of player may take. */
    private static final long TRANSITION_MS = 8000L;

    /** Added to a delay, so that the time has surely passed when it ends. */
    private static final long MARGIN_MS = 20L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable EXPIRE = SpicyNotification::expire;

    // Guarded by the class.
    private static WeakReference<MediaSessionService> attached = new WeakReference<>(null);

    /** When the change of player ends at the latest, on the clock of elapsedRealtime; 0 while there is none. */
    private static long until;

    /** Whether the notification was kept during this change, so that it needs a look afterwards. */
    private static boolean held;

    private SpicyNotification() {}

    public static synchronized void attach(MediaSessionService service) {
        attached = new WeakReference<>(service);
        finish();
    }

    /** A change of player begins. */
    public static synchronized void begin() {
        if (attached.get() == null) return;
        until = SystemClock.elapsedRealtime() + TRANSITION_MS;
        MAIN.removeCallbacks(EXPIRE);
        MAIN.postDelayed(EXPIRE, TRANSITION_MS + MARGIN_MS);
    }

    public static synchronized void detach(MediaSessionService service) {
        if (attached.get() != service) return;
        finish();
        attached.clear();
    }

    private static void finish() {
        until = 0L;
        held = false;
        MAIN.removeCallbacks(EXPIRE);
    }

    private static void expire() {
        MediaSessionService service;
        synchronized (SpicyNotification.class) {
            long remaining = until - SystemClock.elapsedRealtime();
            if (until != 0L && remaining > 0L) {
                MAIN.postDelayed(EXPIRE, remaining + MARGIN_MS);
                return;
            }
            service = held ? attached.get() : null;
            until = 0L;
            held = false;
        }
        if (service == null) return;
        try {
            Log.i(LOG_TAG, "Transition window ended; reevaluating existing media notification");
            service.triggerNotificationUpdate();
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Notification reevaluation unavailable: " + error.getClass().getSimpleName());
        }
    }

    /**
     * Whether the notification stays as it is while the player is replaced. The library keeps its
     * notification manager private, so its fields and shouldShowNotification are read by name.
     */
    public static boolean deferUpdate(MediaSessionService service, MediaSession session) {
        synchronized (SpicyNotification.class) {
            if (!changing(service)) return false;
        }
        try {
            if (!service.getSessions().contains(session)) return false;
            Object manager = field(service, "mediaNotificationManager");
            if (manager == null) return false;
            Object notification = field(manager, "mediaNotification");
            if (notification == null) return false;
            Object controllers = field(manager, "controllerMap");
            if (controllers instanceof Map) {
                Object info = ((Map<?, ?>) controllers).get(session);
                if (info != null && Boolean.TRUE.equals(field(info, "wasNotificationDismissed"))) return false;
            }
            // The library shows it by itself, or the player has failed: nothing needs keeping.
            if (Boolean.TRUE.equals(call(manager, "shouldShowNotification", session))) return false;
            if (session.getPlayer().getPlayerError() != null) return false;
            synchronized (SpicyNotification.class) {
                if (!changing(service)) return false;
                if (!held) {
                    held = true;
                    Log.i(LOG_TAG, "Retaining existing media notification id="
                            + field(notification, "notificationId")
                            + " session=" + System.identityHashCode(session)
                            + " during player transition");
                }
            }
            return true;
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Transition guard unavailable: " + error.getClass().getSimpleName());
            return false;
        }
    }

    /** Whether a player of {@code service} is being replaced. Call with the lock held. */
    private static boolean changing(MediaSessionService service) {
        return attached.get() == service && until > SystemClock.elapsedRealtime();
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // The class above may declare it.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object call(Object target, String name, Object... arguments) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && takes(method.getParameterTypes(), arguments)) {
                    method.setAccessible(true);
                    return method.invoke(target, arguments);
                }
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static boolean takes(Class<?>[] parameters, Object[] arguments) {
        if (parameters.length != arguments.length) return false;
        for (int i = 0; i < arguments.length; i++) {
            if (arguments[i] != null && !parameters[i].isInstance(arguments[i])) return false;
        }
        return true;
    }
}
