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
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class ProtectedWarmup implements Application.ActivityLifecycleCallbacks {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static ProtectedWarmup installed;
    private final Context context;
    private boolean recentNeeded;
    private int resumed;
    private long retryAfter;
    private long sessionRetryAfter;
    private boolean sessionWarming;
    private final Runnable tick = new Runnable() {
        @Override
        public final void run() {
            warm();
        }
    };
    private boolean warming;

    @Override
    public void onActivityCreated(Activity activity, Bundle bundle) {
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle bundle) {
    }

    @Override
    public void onActivityStarted(Activity activity) {
    }

    @Override
    public void onActivityStopped(Activity activity) {
    }

    private ProtectedWarmup(Context context) {
        this.context = context;
    }

    public static void install(final Context context) {
        if (context == null) {
            return;
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public final void run() {
                    ProtectedWarmup.install(context);
                }
            });
            return;
        }
        if (installed != null) {
            return;
        }
        Context applicationContext = context.getApplicationContext();
        if (applicationContext instanceof Application) {
            installed = new ProtectedWarmup(applicationContext);
            PlaybackAccounts.install(applicationContext);
            PlaybackSync.start(applicationContext);
            ((Application) applicationContext).registerActivityLifecycleCallbacks(installed);
        }
    }

    static void selected(Context context) {
        install(context);
        ProtectedWarmup protectedWarmup = installed;
        if (protectedWarmup != null) {
            MAIN.post(protectedWarmup.tick);
        }
    }

    public boolean m51lambda$warm$5$commusicspotuistreamProtectedWarmup(String str) {
        return (this.resumed > 0 || ProtectedSpotify.owns()) && !str.isEmpty() && str.equals(PlaybackAccounts.bearer()) && ProtectedSpotify.preferences(this.context).getBoolean("enabled", true);
    }

    public void warm() {
        Handler handler = MAIN;
        handler.removeCallbacks(this.tick);
        if (PlaybackDownloadAuth.active()) {
            if (this.resumed > 0 || ProtectedSpotify.owns()) {
                handler.postDelayed(this.tick, 30000L);
                if (PlaybackOfflineNetwork.offline()) {
                    return;
                }
                try {
                    final String strBearer = PlaybackAccounts.bearer();
                    final long jElapsedRealtime = SystemClock.elapsedRealtime();
                    if (PlaybackAccounts.configured() && !PlaybackAccounts.fresh()) {
                        if (!this.warming && jElapsedRealtime >= this.retryAfter) {
                            this.warming = true;
                            PlaybackAccounts.ensure(this.context, new BooleanSupplier() {
                                @Override
                                public final boolean getAsBoolean() {
                                    return m47lambda$warm$1$commusicspotuistreamProtectedWarmup();
                                }
                            }, new Consumer() {
                                @Override
                                public final void accept(Object obj) {
                                    m48lambda$warm$2$commusicspotuistreamProtectedWarmup((Boolean) obj);
                                }
                            });
                            return;
                        }
                        return;
                    }
                    if (this.recentNeeded && m51lambda$warm$5$commusicspotuistreamProtectedWarmup(strBearer) && ProtectedWebAuth.current(strBearer) != null) {
                        this.recentNeeded = false;
                        ProtectedPreparation.warmRecent(this.context);
                    }
                    if (!PlaybackAccounts.configured() && strBearer.isEmpty() && !this.sessionWarming && jElapsedRealtime >= this.sessionRetryAfter && ProtectedSpotify.preferences(this.context).getBoolean("enabled", true) && !this.context.getSharedPreferences("spotify_session", 0).getString("sp_dc", "").isEmpty()) {
                        this.sessionWarming = true;
                        this.sessionRetryAfter = jElapsedRealtime + 30000;
                        ProtectedSessionBootstrap.prepare(this.context, new Consumer() {
                            @Override
                            public final void accept(Object obj) {
                                m50lambda$warm$4$commusicspotuistreamProtectedWarmup(jElapsedRealtime, (Boolean) obj);
                            }
                        });
                        return;
                    }
                    if (!this.warming && jElapsedRealtime >= this.retryAfter && m51lambda$warm$5$commusicspotuistreamProtectedWarmup(strBearer) && ProtectedWebAuth.refreshNeeded(strBearer, jElapsedRealtime)
                            && PluginRoutes.directExpected(this.context)) {
                        this.warming = true;
                        ProtectedAuthBootstrap.ensure(this.context, strBearer, new BooleanSupplier() {
                            @Override
                            public final boolean getAsBoolean() {
                                return m51lambda$warm$5$commusicspotuistreamProtectedWarmup(strBearer);
                            }
                        }, new Consumer() {
                            @Override
                            public final void accept(Object obj) {
                                m52lambda$warm$6$commusicspotuistreamProtectedWarmup((Boolean) obj);
                            }
                        }, new Consumer() {
                            @Override
                            public final void accept(Object obj) {
                                m53lambda$warm$7$commusicspotuistreamProtectedWarmup((String) obj);
                            }
                        }, true);
                    }
                } catch (Throwable unused) {
                    this.warming = false;
                    this.retryAfter = SystemClock.elapsedRealtime() + 30000;
                }
            }
        }
    }

    /* synthetic */ boolean m47lambda$warm$1$commusicspotuistreamProtectedWarmup() {
        return true;
    }

    /* synthetic */ void m48lambda$warm$2$commusicspotuistreamProtectedWarmup(Boolean bool) {
        this.warming = false;
        this.retryAfter = SystemClock.elapsedRealtime() + (bool.booleanValue() ? 0L : 30000L);
        if (bool.booleanValue() && (this.resumed > 0 || ProtectedSpotify.owns())) {
            this.recentNeeded = false;
            ProtectedPreparation.warmRecent(this.context);
        }
    }

    /* synthetic */ void m50lambda$warm$4$commusicspotuistreamProtectedWarmup(final long j, final Boolean bool) {
        MAIN.post(new Runnable() {
            @Override
            public final void run() {
                m49lambda$warm$3$commusicspotuistreamProtectedWarmup(bool, j);
            }
        });
    }

    /* synthetic */ void m49lambda$warm$3$commusicspotuistreamProtectedWarmup(Boolean bool, long j) {
        this.sessionWarming = false;
        ProtectedDiagnostics.record(this.context, "existing Spotify session warmup ready=" + bool + " elapsedMs=" + (SystemClock.elapsedRealtime() - j));
        if (bool.booleanValue()) {
            MAIN.post(this.tick);
        }
    }

    /* synthetic */ void m52lambda$warm$6$commusicspotuistreamProtectedWarmup(Boolean bool) {
        this.warming = false;
        this.retryAfter = SystemClock.elapsedRealtime() + (bool.booleanValue() ? 0L : 30000L);
        if (bool.booleanValue()) {
            this.recentNeeded = false;
            ProtectedPreparation.warmRecent(this.context);
        }
    }

    /* synthetic */ void m53lambda$warm$7$commusicspotuistreamProtectedWarmup(String str) {
        if (!str.startsWith("preparing ")) {
            this.warming = false;
            this.retryAfter = SystemClock.elapsedRealtime() + 30000;
        }
        ProtectedDiagnostics.record(this.context, "authentication warmup: " + str);
    }

    @Override
    public void onActivityResumed(Activity activity) {
        this.resumed++;
        PlaybackAccounts.foreground(activity);
        this.recentNeeded = true;
        Handler handler = MAIN;
        handler.removeCallbacks(this.tick);
        handler.postDelayed(this.tick, 200L);
    }

    @Override
    public void onActivityPaused(Activity activity) {
        this.resumed = Math.max(0, this.resumed - 1);
    }
}
