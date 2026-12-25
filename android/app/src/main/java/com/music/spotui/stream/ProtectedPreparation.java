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
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class ProtectedPreparation {
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap(8, 0.75f, true);
    private static final ThreadPoolExecutor WORKERS;

    static /* synthetic */ void lambda$warm$3(String str) {
    }

    static boolean reusable(long j, long j2, boolean z, boolean z2, long j3) {
        if (j3 < j) {
            return false;
        }
        if (z) {
            return z2 && j3 >= j2 && j3 - j2 < 60000;
        }
        return j3 - j < 20000;
    }

    static {
        ThreadPoolExecutor threadPoolExecutor = new ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue(2), new ThreadFactory() {
            @Override
            public final Thread newThread(Runnable runnable) {
                return ProtectedPreparation.lambda$static$0(runnable);
            }
        });
        WORKERS = threadPoolExecutor;
        threadPoolExecutor.allowCoreThreadTimeOut(true);
    }

    static /* synthetic */ Thread lambda$static$0(Runnable runnable) {
        Thread thread = new Thread(runnable, "SpotifyProtectedPreload");
        thread.setDaemon(true);
        return thread;
    }

    private ProtectedPreparation() {
    }

    static void clear() {
        Map<String, Entry> map = ENTRIES;
        synchronized (map) {
            Iterator<Entry> it = map.values().iterator();
            while (it.hasNext()) {
                it.next().result.cancel(true);
            }
            ENTRIES.clear();
        }
    }

    static void warmRecent(Context context) {
        try {
            SharedPreferences sharedPreferencesPreferences = ProtectedSpotify.preferences(context);
            long now = System.currentTimeMillis();
            ProtectedSpotify.pruneExpiredTrackKeys(sharedPreferencesPreferences, now);
            if (sharedPreferencesPreferences.getBoolean("enabled", true) && !NbStream.bearer().isEmpty()) {
                for (String str : recent(sharedPreferencesPreferences.getAll(), now)) {
                    warm(context, str, sharedPreferencesPreferences.getLong("fallback_duration_" + str, 0L));
                }
            }
        } catch (Throwable th) {
            ProtectedDiagnostics.record(context, "recent fallback preload unavailable=" + th.getClass().getSimpleName());
        }
    }

    static List<String> recent(final Map<String, ?> map, long j) {
        long j2;
        ArrayList arrayList = new ArrayList();
        for (String str : map.keySet()) {
            if (str.startsWith("fallback_at_")) {
                String strSubstring = str.substring(12);
                long jNumber = number(map.get("fallback_duration_" + strSubstring));
                if (!strSubstring.matches("[a-zA-Z0-9]{22}") || jNumber <= 0) {
                    j2 = j;
                } else {
                    j2 = j;
                    if (ProtectedContinuity.remembered(j2, number(map.get(str)), jNumber, jNumber)) {
                        arrayList.add(strSubstring);
                    }
                }
                j = j2;
            }
        }
        arrayList.sort(new Comparator() {
            @Override
            public final int compare(Object obj, Object obj2) {
                Map map2 = map;
                return Long.compare(ProtectedPreparation.number(map2.get("fallback_at_" + ((String) obj2))), ProtectedPreparation.number(map2.get("fallback_at_" + ((String) obj))));
            }
        });
        return new ArrayList(arrayList.subList(0, Math.min(2, arrayList.size())));
    }

    private static long number(Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).longValue();
        }
        return 0L;
    }

    static void warm(final Context context, final String str, long j) {
        try {
            String strBearer = NbStream.bearer();
            if (ProtectedSpotify.preferences(context).getBoolean("enabled", true) && !strBearer.isEmpty() && str.matches("[a-zA-Z0-9]{22}") && j > 0) {
                request(context.getApplicationContext(), str, j, strBearer, new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        ProtectedDiagnostics.record(context, "track=" + str + " fallback preload: " + ((String) obj));
                    }
                }, new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        ProtectedPreparation.lambda$warm$3((String) obj);
                    }
                }, true);
            }
        } catch (Throwable th) {
            ProtectedDiagnostics.record(context, "fallback preload unavailable=" + th.getClass().getSimpleName());
        }
    }

    static Entry request(final Context context, final String str, final long j, final String str2, final Consumer<String> consumer, final Consumer<String> consumer2, boolean z) {
        Entry runHere = null;
        Map<String, Entry> map = ENTRIES;
        synchronized (map) {
            long jElapsedRealtime = SystemClock.elapsedRealtime();
            Iterator<Entry> it = map.values().iterator();
            while (it.hasNext()) {
                Entry next = it.next();
                boolean sameBearer = next.baseline.equals(str2);
                // A preparation made with the same bearer that is still running, or that succeeded
                // within the last minute, stays available, so the request below can reuse it.
                if (sameBearer && reusable(next.begun, next.completed, next.result.isDone(), next.success, jElapsedRealtime)) {
                    continue;
                }
                it.remove();
                // A preparation made with another bearer is stopped; one with this bearer finishes.
                if (!sameBearer) {
                    next.result.cancel(true);
                }
            }
            long j3 = jElapsedRealtime;
            String str3 = str + "/" + j;
            Map<String, Entry> map2 = ENTRIES;
            Entry entry = map2.get(str3);
            if (entry != null) {
                entry.reused = true;
                return entry;
            }
            final Entry entry2 = new Entry(str2, j3);
            entry2.result = new FutureTask<>(new Callable() {
                @Override
                public final Object call() throws Exception {
                    return ProtectedPreparation.lambda$request$5(consumer, consumer2, str, j, str2, context, entry2);
                }
            });
            map2.put(str3, entry2);
            while (true) {
                Map<String, Entry> map3 = ENTRIES;
                if (map3.size() <= 8) {
                    try {
                        WORKERS.execute(entry2.result);
                        return entry2;
                    } catch (RejectedExecutionException unused) {
                        if (z) {
                            entry2.result.cancel(false);
                            Map<String, Entry> map4 = ENTRIES;
                            synchronized (map4) {
                                map4.values().remove(entry2);
                                consumer.accept("preload skipped: playback preparation already busy");
                            }
                            return entry2;
                        }
                        runHere = entry2;
                        break;
                    }
                }
                map3.remove(map3.keySet().iterator().next());
            }
        }
        // With both workers busy, a playback request loads its asset on the calling thread. The
        // load waits on the network, so it runs after the lock is released: other requests, some
        // made on the main thread, are not held up, and they can reuse this entry while it runs.
        runHere.result.run();
        return runHere;
    }

    static /* synthetic */ Result lambda$request$5(Consumer consumer, Consumer consumer2, String str, long j, final String str2, final Context context, Entry entry) throws Exception {
        Result resultLoad = new ProtectedAssetLoader(consumer, consumer2).load(str, j, str2, new BooleanSupplier() {
            @Override
            public final boolean getAsBoolean() {
                return ProtectedPreparation.lambda$request$4(str2, context);
            }
        });
        entry.completed = SystemClock.elapsedRealtime();
        entry.success = true;
        consumer.accept("exact encrypted asset prepared; elapsedMs=" + (entry.completed - entry.begun));
        return resultLoad;
    }

    static /* synthetic */ boolean lambda$request$4(String str, Context context) {
        return str.equals(NbStream.bearer()) && ProtectedSpotify.preferences(context).getBoolean("enabled", true);
    }

    static final class Result {
        final String assetId;
        final String cdn;

        Result(String str, String str2) {
            this.assetId = str;
            this.cdn = str2;
        }
    }

    static final class Entry {
        final String baseline;
        final long begun;
        volatile long completed;
        FutureTask<Result> result;
        volatile boolean reused;
        volatile boolean success;

        Entry(String str, long j) {
            this.baseline = str;
            this.begun = j;
        }

        long ageMs() {
            return Math.max(0L, SystemClock.elapsedRealtime() - (this.success ? this.completed : this.begun));
        }
    }
}
