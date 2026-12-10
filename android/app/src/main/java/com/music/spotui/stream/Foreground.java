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

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Map;

final class Foreground {
    private static volatile WeakReference<Activity> resumed = new WeakReference<Activity>(null);
    private static volatile WeakReference<Activity> seen = new WeakReference<Activity>(null);
    private static boolean watching;

    private Foreground() {
    }

    static void watch(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        if (!(app instanceof Application)) {
            return;
        }
        synchronized (Foreground.class) {
            if (watching) {
                return;
            }
            watching = true;
        }
        ((Application) app).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity activity, Bundle state) {
            }

            public void onActivityStarted(Activity activity) {
            }

            public void onActivityResumed(Activity activity) {
                resumed = new WeakReference<Activity>(activity);
                seen = new WeakReference<Activity>(activity);
            }

            public void onActivityPaused(Activity activity) {
                if (resumed.get() == activity) {
                    resumed = new WeakReference<Activity>(null);
                }
            }

            public void onActivityStopped(Activity activity) {
            }

            public void onActivitySaveInstanceState(Activity activity, Bundle state) {
            }

            public void onActivityDestroyed(Activity activity) {
                if (seen.get() == activity) {
                    seen = new WeakReference<Activity>(null);
                }
            }
        });
    }

    static void note(Object context) {
        Object current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                seen = new WeakReference<Activity>((Activity) current);
                return;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
    }

    static Activity current() {
        Activity activity = resumed.get();
        if (usable(activity)) {
            return activity;
        }
        activity = threadResumed();
        if (usable(activity)) {
            return activity;
        }
        activity = seen.get();
        return usable(activity) && activity.hasWindowFocus() ? activity : null;
    }

    private static boolean usable(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static Activity threadResumed() {
        try {
            Class<?> type = Class.forName("android.app.ActivityThread");
            Object thread = type.getMethod("currentActivityThread").invoke(null);
            Field field = type.getDeclaredField("mActivities");
            field.setAccessible(true);
            for (Object record : ((Map<?, ?>) field.get(thread)).values()) {
                Field paused = record.getClass().getDeclaredField("paused");
                paused.setAccessible(true);
                if (!paused.getBoolean(record)) {
                    Field holder = record.getClass().getDeclaredField("activity");
                    holder.setAccessible(true);
                    return (Activity) holder.get(record);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
