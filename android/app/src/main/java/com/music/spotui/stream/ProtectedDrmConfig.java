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

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager;
import androidx.media3.exoplayer.drm.ExoMediaDrm;
import androidx.media3.exoplayer.drm.FrameworkMediaDrm;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.UUID;
import java.util.function.Consumer;

final class ProtectedDrmConfig {
    private static int leased;
    private static final Object POOL = new Object();
    private static final ArrayDeque<ExoMediaDrm> IDLE = new ArrayDeque<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable RETIRE = new Runnable() {
        @Override
        public final void run() {
            ProtectedDrmConfig.retire();
        }
    };

    static /* synthetic */ void lambda$builder$2(String str) {
    }

    private ProtectedDrmConfig() {
    }

    static void prewarm() {
        Thread thread = new Thread(new Runnable() {
            @Override
            public final void run() {
                ProtectedDrmConfig.lambda$prewarm$0();
            }
        }, "SpotishitDrmWarm");
        thread.setDaemon(true);
        thread.start();
    }

    static /* synthetic */ void lambda$prewarm$0() {
        try {
            synchronized (POOL) {
                if (IDLE.isEmpty() && leased <= 0) {
                    ExoMediaDrm exoMediaDrmAcquireExoMediaDrm = FrameworkMediaDrm.DEFAULT_PROVIDER.acquireExoMediaDrm(C.WIDEVINE_UUID);
                    try {
                        if (!"L3".equals(exoMediaDrmAcquireExoMediaDrm.getPropertyString("securityLevel"))) {
                            exoMediaDrmAcquireExoMediaDrm.setPropertyString("securityLevel", "L3");
                        }
                        if (!"L3".equals(exoMediaDrmAcquireExoMediaDrm.getPropertyString("securityLevel"))) {
                            throw new IllegalStateException("L3 unavailable");
                        }
                        exoMediaDrmAcquireExoMediaDrm.getPropertyString("vendor");
                        exoMediaDrmAcquireExoMediaDrm.closeSession(exoMediaDrmAcquireExoMediaDrm.openSession());
                        park(exoMediaDrmAcquireExoMediaDrm);
                    } catch (Throwable unused) {
                        exoMediaDrmAcquireExoMediaDrm.release();
                    }
                }
            }
        } catch (Throwable unused2) {
        }
    }

    private static void park(ExoMediaDrm exoMediaDrm) {
        boolean z;
        synchronized (POOL) {
            ArrayDeque<ExoMediaDrm> arrayDeque = IDLE;
            z = arrayDeque.size() < 2;
            if (z) {
                arrayDeque.addLast(exoMediaDrm);
            }
        }
        if (!z) {
            try {
                exoMediaDrm.release();
            } catch (Throwable unused) {
            }
        }
        Handler handler = MAIN;
        Runnable runnable = RETIRE;
        handler.removeCallbacks(runnable);
        handler.postDelayed(runnable, 600000L);
    }

    public static void retire() {
        synchronized (POOL) {
            if (leased > 0) {
                MAIN.postDelayed(RETIRE, 600000L);
                return;
            }
            ArrayDeque<ExoMediaDrm> arrayDeque = IDLE;
            ArrayList arrayList = new ArrayList(arrayDeque);
            arrayDeque.clear();
            Iterator it = arrayList.iterator();
            while (it.hasNext()) {
                ((ExoMediaDrm) it.next()).release();
            }
        }
    }

    private static ExoMediaDrm lease(ExoMediaDrm.Provider provider, UUID uuid, boolean[] zArr) {
        ExoMediaDrm leasedDrm;
        synchronized (POOL) {
            leasedDrm = IDLE.pollFirst();
            leased++;
        }
        zArr[0] = leasedDrm != null;
        if (leasedDrm == null) {
            try {
                leasedDrm = provider.acquireExoMediaDrm(uuid);
            } catch (RuntimeException error) {
                synchronized (POOL) {
                    leased--;
                }
                throw error;
            }
        }
        final ExoMediaDrm exoMediaDrm = leasedDrm;
        final int[] iArr = {1};
        final boolean[] zArr2 = {false};
        return (ExoMediaDrm) Proxy.newProxyInstance(ExoMediaDrm.class.getClassLoader(), new Class[]{ExoMediaDrm.class}, new InvocationHandler() {
            @Override
            public final Object invoke(Object obj, Method method, Object[] objArr) throws Throwable {
                return ProtectedDrmConfig.lambda$lease$1(iArr, zArr2, exoMediaDrm, obj, method, objArr);
            }
        });
    }

    static /* synthetic */ Object lambda$lease$1(int[] iArr, boolean[] zArr, ExoMediaDrm exoMediaDrm, Object obj, Method method, Object[] objArr) throws Throwable {
        boolean z;
        String name = method.getName();
        if (method.getDeclaringClass() == Object.class) {
            if (name.equals("equals")) {
                return Boolean.valueOf(obj == objArr[0]);
            }
            return name.equals("hashCode") ? Integer.valueOf(System.identityHashCode(obj)) : "ProtectedDrmLease";
        }
        if (name.equals("acquire")) {
            synchronized (iArr) {
                iArr[0] = iArr[0] + 1;
            }
            return null;
        }
        if (name.equals("release")) {
            synchronized (iArr) {
                int i = iArr[0];
                if (i > 0) {
                    int i2 = i - 1;
                    iArr[0] = i2;
                    if (i2 == 0) {
                        z = true;
                    } else {
                        z = false;
                    }
                } else {
                    z = false;
                }
            }
            if (z) {
                synchronized (POOL) {
                    leased--;
                }
                try {
                    if (zArr[0]) {
                        exoMediaDrm.release();
                    } else {
                        try {
                            exoMediaDrm.setOnEventListener((ExoMediaDrm.OnEventListener) null);
                            exoMediaDrm.setOnKeyStatusChangeListener((ExoMediaDrm.OnKeyStatusChangeListener) null);
                            exoMediaDrm.setOnExpirationUpdateListener((ExoMediaDrm.OnExpirationUpdateListener) null);
                            park(exoMediaDrm);
                        } catch (Throwable unused) {
                            exoMediaDrm.release();
                        }
                    }
                } catch (Throwable unused2) {
                }
            }
            return null;
        }
        try {
            return method.invoke(exoMediaDrm, objArr);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if ((cause instanceof IllegalStateException) || name.equals("openSession") || name.equals("createCryptoConfig") || name.equals("setPropertyString") || name.equals("closeSession")) {
                zArr[0] = true;
            }
            throw cause;
        }
    }

    static DefaultDrmSessionManager.Builder builder() {
        return builder(new Consumer() {
            @Override
            public final void accept(Object obj) {
                ProtectedDrmConfig.lambda$builder$2((String) obj);
            }
        });
    }

    static DefaultDrmSessionManager.Builder builder(Consumer<String> consumer) {
        return builder(consumer, null);
    }

    static DefaultDrmSessionManager.Builder builder(Consumer<String> consumer, ProtectedCryptoAudit protectedCryptoAudit) {
        return new DefaultDrmSessionManager.Builder().setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, audioProvider(FrameworkMediaDrm.DEFAULT_PROVIDER, consumer, protectedCryptoAudit)).setPlayClearSamplesWithoutKeys(false).setSessionKeepaliveMs(-9223372036854775807L).setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(0));
    }

    static ExoMediaDrm.Provider audioProvider(ExoMediaDrm.Provider provider, Consumer<String> consumer) {
        return audioProvider(provider, consumer, null);
    }

    static ExoMediaDrm.Provider audioProvider(final ExoMediaDrm.Provider provider, final Consumer<String> consumer, final ProtectedCryptoAudit protectedCryptoAudit) {
        return new ExoMediaDrm.Provider() {
            public final ExoMediaDrm acquireExoMediaDrm(UUID uuid) {
                return ProtectedDrmConfig.lambda$audioProvider$3(provider, consumer, protectedCryptoAudit, uuid);
            }
        };
    }

    static /* synthetic */ ExoMediaDrm lambda$audioProvider$3(ExoMediaDrm.Provider provider, Consumer consumer, ProtectedCryptoAudit protectedCryptoAudit, UUID uuid) {
        if (!C.WIDEVINE_UUID.equals(uuid)) {
            throw new IllegalArgumentException("unsupported audio DRM scheme");
        }
        boolean[] zArr = {false};
        long jElapsedRealtime = SystemClock.elapsedRealtime();
        ExoMediaDrm exoMediaDrmLease = provider == FrameworkMediaDrm.DEFAULT_PROVIDER ? lease(provider, uuid, zArr) : provider.acquireExoMediaDrm(uuid);
        try {
            String propertyString = exoMediaDrmLease.getPropertyString("securityLevel");
            if (!"L3".equals(propertyString)) {
                exoMediaDrmLease.setPropertyString("securityLevel", "L3");
            }
            if (!"L3".equals(exoMediaDrmLease.getPropertyString("securityLevel"))) {
                throw new IllegalStateException("software Widevine audio unavailable");
            }
            try {
                consumer.accept("Widevine audio profile; previous=" + label(propertyString) + " requested=L3 selected=L3 warm=" + zArr[0] + " acquireMs=" + (SystemClock.elapsedRealtime() - jElapsedRealtime));
            } catch (Throwable unused) {
            }
            if (protectedCryptoAudit != null) {
                try {
                    consumer.accept("Widevine implementation; vendor=" + ProtectedCodecDetails.safe(exoMediaDrmLease.getPropertyString("vendor")) + " version=" + ProtectedCodecDetails.safe(exoMediaDrmLease.getPropertyString("version")));
                } catch (Throwable unused2) {
                }
            }
            return protectedCryptoAudit == null ? exoMediaDrmLease : ProtectedDrmObserver.wrap(exoMediaDrmLease, protectedCryptoAudit);
        } catch (Error | RuntimeException e) {
            try {
                exoMediaDrmLease.release();
            } catch (Throwable unused3) {
            }
            throw e;
        }
    }

    private static String label(String str) {
        return ("L1".equals(str) || "L2".equals(str) || "L3".equals(str)) ? str : "unrecognized";
    }
}
