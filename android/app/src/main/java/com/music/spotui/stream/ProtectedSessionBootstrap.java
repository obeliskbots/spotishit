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
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class ProtectedSessionBootstrap {
    private ProtectedSessionBootstrap() {
    }

    static void prepare(final Context context, final Consumer<Boolean> consumer) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public final void run() {
                ProtectedSessionBootstrap.lambda$prepare$2(consumer, context);
            }
        }, "SpotifyProtectedSessionWarmup");
        thread.setDaemon(true);
        thread.start();
    }

    static /* synthetic */ void lambda$prepare$2(final Consumer consumer, Context context) {
        final AtomicBoolean atomicBoolean = new AtomicBoolean();
        final Consumer consumer2 = new Consumer() {
            @Override
            public final void accept(Object obj) {
                ProtectedSessionBootstrap.lambda$prepare$0(atomicBoolean, consumer, (Boolean) obj);
            }
        };
        try {
            Class<?> cls = Class.forName("kotlin.coroutines.Continuation");
            final Object obj = Class.forName("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null);
            Object objNewProxyInstance = Proxy.newProxyInstance(cls.getClassLoader(), new Class[]{cls}, new InvocationHandler() {
                @Override
                public final Object invoke(Object obj2, Method method, Object[] objArr) throws Throwable {
                    return ProtectedSessionBootstrap.lambda$prepare$1(obj, consumer2, obj2, method, objArr);
                }
            });
            Class<?> cls2 = Class.forName("com.music.spotui.data.api.SpotifyTokenProvider");
            Object obj2 = cls2.getField("INSTANCE").get(null);
            Object objInvoke = Class.forName("kotlin.coroutines.intrinsics.IntrinsicsKt").getMethod("getCOROUTINE_SUSPENDED", null).invoke(null, null);
            Object objInvoke2 = cls2.getMethod("ensureToken", Context.class, cls).invoke(obj2, context, objNewProxyInstance);
            if (objInvoke2 != objInvoke) {
                consumer2.accept(Boolean.valueOf(Boolean.TRUE.equals(objInvoke2)));
            }
        } catch (Throwable unused) {
            consumer2.accept(false);
        }
    }

    static /* synthetic */ void lambda$prepare$0(AtomicBoolean atomicBoolean, Consumer consumer, Boolean bool) {
        if (atomicBoolean.compareAndSet(false, true)) {
            consumer.accept(bool);
        }
    }

    static /* synthetic */ Object lambda$prepare$1(Object obj, Consumer consumer, Object obj2, Method method, Object[] objArr) throws Throwable {
        if (method.getName().equals("getContext")) {
            return obj;
        }
        if (method.getName().equals("resumeWith")) {
            consumer.accept(Boolean.valueOf(Boolean.TRUE.equals(objArr[0])));
            return null;
        }
        if (method.getName().equals("hashCode")) {
            return Integer.valueOf(System.identityHashCode(obj2));
        }
        if (method.getName().equals("equals")) {
            return Boolean.valueOf(obj2 == objArr[0]);
        }
        if (method.getName().equals("toString")) {
            return "Spotishit session warmup";
        }
        return null;
    }
}
