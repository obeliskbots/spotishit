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

import android.content.Context;
import android.util.Log;
import java.util.function.Consumer;

public final class ProtectedStartup {
    private static boolean installed;

    private ProtectedStartup() {
    }

    public static synchronized void install(final Context context) {
        PlaybackOfflineNetwork.install(context);
        PlaybackArtwork.install(context);
        if (installed || context == null) {
            return;
        }
        try {
            Thread.UncaughtExceptionHandler defaultUncaughtExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
            if (defaultUncaughtExceptionHandler == null) {
                return;
            }
            Context applicationContext = context.getApplicationContext();
            final Context startupContext = applicationContext != null ? applicationContext : context;
            Thread.setDefaultUncaughtExceptionHandler(new ProtectedCrashHandler(defaultUncaughtExceptionHandler, new Consumer() {
                @Override
                public final void accept(Object obj) {
                    ProtectedStartup.lambda$install$0(startupContext, (Throwable) obj);
                }
            }));
            installed = true;
        } catch (Throwable th) {
            Log.w("SpotishitStartup", "crash capture unavailable=" + th.getClass().getSimpleName());
        }
    }

    static /* synthetic */ void lambda$install$0(Context context, Throwable th) {
        ProtectedDiagnostics.failure(context, "uncaught app failure; build=1.8.410", th);
        ProtectedSpotify.preferences(context).edit().putString("last_crash_build", "1.8.410").putString("last_crash", ProtectedLogText.failure(th)).commit();
    }
}
