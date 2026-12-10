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

package com.music.spotui.play;

import android.app.Application;
import android.content.Context;
import com.music.spotui.LookupLog;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

final class Refl {
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Method>> GETTERS = new ConcurrentHashMap<>();
    private Refl() {
    }

    static Context app() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Application application = (Application) thread.getMethod("currentApplication").invoke(null);
            return application;
        } catch (Throwable error) {
            LookupLog.missingClass("android.app.ActivityThread");
            return null;
        }
    }

    static Method find(Class<?> type, String name, int count) {
        ConcurrentHashMap<String, Method> getters = count == 0 ? GETTERS.computeIfAbsent(type, key -> new ConcurrentHashMap<>()) : null;
        Method cached = getters == null ? null : getters.get(name);
        if (cached != null) return cached;
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == count) {
                    method.setAccessible(true);
                    if (getters != null) getters.putIfAbsent(name, method);
                    return method;
                }
            }
        }
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == count) {
                method.setAccessible(true);
                if (getters != null) getters.putIfAbsent(name, method);
                return method;
            }
        }
        LookupLog.missingMethod(type, name, count);
        return null;
    }

    static Object call(Object target, String name, Object... args) {
        try {
            Method method = find(target.getClass(), name, args.length);
            return method == null ? null : method.invoke(target, args);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object staticField(String className, String name) {
        Class<?> type;
        try {
            type = Class.forName(className);
        } catch (Throwable error) {
            LookupLog.missingClass(className);
            return null;
        }
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable error) {
            LookupLog.missingField(type, name);
            return null;
        }
    }

    static Object field(Object target, String name) {
        try {
            for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field field = c.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException missing) {
                }
            }
        } catch (Throwable error) {
        }
        LookupLog.missingField(target.getClass(), name);
        return null;
    }

    static Object stateValue(Object state) {
        return state == null ? null : ((androidx.compose.runtime.MutableState<?>) state).getValue();
    }

    @SuppressWarnings("unchecked")
    static void setState(Object state, Object value) {
        if (state == null) {
            return;
        }
        try {
            ((androidx.compose.runtime.MutableState<Object>) state).setValue(value);
        } catch (Throwable error) {
        }
    }

    static Object suspend(Object target, String name, Object first, long timeoutMs) {
        return suspendN(target, name, new Object[] {first}, timeoutMs);
    }

    static Object suspendN(Object target, String name, Object[] args, long timeoutMs) {
        try {
            Class<?> continuation = Class.forName("kotlin.coroutines.Continuation");
            Object context = Class.forName("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null);
            final Object[] box = new Object[1];
            final CountDownLatch latch = new CountDownLatch(1);
            final Object contextRef = context;
            Object cont = Proxy.newProxyInstance(continuation.getClassLoader(), new Class<?>[] {continuation}, new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String n = method.getName();
                    if (n.equals("getContext")) {
                        return contextRef;
                    }
                    if (n.equals("resumeWith")) {
                        box[0] = args[0];
                        latch.countDown();
                        return null;
                    }
                    if (n.equals("hashCode")) {
                        return System.identityHashCode(proxy);
                    }
                    if (n.equals("equals")) {
                        return proxy == args[0];
                    }
                    return "NbPlayContinuation";
                }
            });
            Method method = find(target.getClass(), name, args.length + 1);
            if (method == null) {
                return null;
            }
            Object[] full = new Object[args.length + 1];
            System.arraycopy(args, 0, full, 0, args.length);
            full[args.length] = cont;
            Object result = method.invoke(target, full);
            Object suspended = Class.forName("kotlin.coroutines.intrinsics.IntrinsicsKt").getMethod("getCOROUTINE_SUSPENDED").invoke(null);
            if (result == suspended) {
                if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    return null;
                }
                result = box[0];
            }
            if (result != null && result.getClass().getName().equals("kotlin.Result")) {
                result = find(result.getClass(), "unbox-impl", 0).invoke(result);
            }
            if (result != null && result.getClass().getName().startsWith("kotlin.Result$")) {
                return null;
            }
            return result;
        } catch (Throwable error) {
            return null;
        }
    }
}
