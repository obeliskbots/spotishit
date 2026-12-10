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

package com.music.spotui.dj;

import android.app.Application;
import android.content.Context;
import com.music.spotui.LookupLog;
import com.music.spotui.data.entity.SongsModel;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class DjReflect {
    private static final ConcurrentHashMap<String, Method> METHODS = new ConcurrentHashMap<String, Method>();

    private DjReflect() {
    }

    static final class Stop extends RuntimeException {
        Stop() {
            super("dj-stop", null, false, false);
        }
    }

    interface Body {
        Object invoke(Object continuation) throws Exception;
    }

    static Context app() {
        try {
            return (Application) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object owner(String type) {
        return staticField(type, "INSTANCE");
    }

    static Object staticField(String type, String name) {
        Class<?> owner;
        try {
            owner = Class.forName(type);
        } catch (Throwable error) {
            LookupLog.missingClass(type);
            return null;
        }
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable error) {
            LookupLog.missingField(owner, name);
            return null;
        }
    }

    private static boolean fits(Class<?>[] params, Object[] args) {
        if (params.length != args.length) {
            return false;
        }
        for (int i = 0; i < params.length; i++) {
            Object arg = args[i];
            Class<?> p = params[i];
            if (arg == null) {
                if (p.isPrimitive()) {
                    return false;
                }
                continue;
            }
            Class<?> boxed = p == int.class ? Integer.class : p == long.class ? Long.class : p == boolean.class ? Boolean.class
                    : p == float.class ? Float.class : p == double.class ? Double.class : p;
            if (!boxed.isInstance(arg)) {
                return false;
            }
        }
        return true;
    }

    static Method find(Class<?> type, String name, Object[] args) {
        StringBuilder key = new StringBuilder(type.getName()).append('#').append(name);
        for (Object arg : args) {
            key.append(',').append(arg == null ? "null" : arg.getClass().getName());
        }
        String k = key.toString();
        Method cached = METHODS.get(k);
        if (cached != null) {
            return cached;
        }
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && fits(m.getParameterTypes(), args)) {
                    m.setAccessible(true);
                    METHODS.put(k, m);
                    return m;
                }
            }
        }
        for (Method m : type.getMethods()) {
            if (m.getName().equals(name) && fits(m.getParameterTypes(), args)) {
                m.setAccessible(true);
                METHODS.put(k, m);
                return m;
            }
        }
        LookupLog.missingMethod(type, name, args.length);
        return null;
    }

    static Object call(Object target, String name, Object... args) throws Exception {
        if (target == null) {
            throw new IllegalStateException("null target " + name);
        }
        Method m = find(target.getClass(), name, args);
        if (m == null) {
            throw new NoSuchMethodException(target.getClass().getName() + "." + name + "/" + args.length);
        }
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw error;
        }
    }

    static Object quiet(Object target, String name, Object... args) {
        try {
            return call(target, name, args);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object stat(String type, String name, Object... args) throws Exception {
        Class<?> c;
        try {
            c = Class.forName(type);
        } catch (ClassNotFoundException error) {
            LookupLog.missingClass(type);
            throw error;
        }
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(name) && fits(m.getParameterTypes(), args)) {
                m.setAccessible(true);
                return m.invoke(null, args);
            }
        }
        throw new NoSuchMethodException(type + "." + name);
    }

    static Object value(Object state) {
        return state == null ? null : quiet(state, "getValue");
    }

    static String text(Object target, String getter) {
        Object v = quiet(target, getter);
        return v == null ? "" : String.valueOf(v);
    }

    static int number(Object target, String getter) {
        Object v = quiet(target, getter);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    static Object unit() {
        return owner("kotlin.Unit");
    }

    static Object suspended() {
        try {
            return Class.forName("kotlin.coroutines.intrinsics.IntrinsicsKt").getMethod("getCOROUTINE_SUSPENDED").invoke(null);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object await(Body body, long timeoutMs) throws Exception {
        Class<?> continuation = Class.forName("kotlin.coroutines.Continuation");
        final Object context = Class.forName("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null);
        final Object[] box = new Object[1];
        final CountDownLatch latch = new CountDownLatch(1);
        Object cont = Proxy.newProxyInstance(continuation.getClassLoader(), new Class<?>[] {continuation}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                String n = method.getName();
                if (n.equals("getContext")) {
                    return context;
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
                return "DjContinuation";
            }
        });
        Object result;
        try {
            result = body.invoke(cont);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Stop) {
                return null;
            }
            throw error;
        } catch (Stop stop) {
            return null;
        }
        if (result == suspended()) {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new java.util.concurrent.TimeoutException("suspend timeout");
            }
            result = box[0];
        }
        if (result != null && result.getClass().getName().equals("kotlin.Result$Failure")) {
            Object error = quiet(result, "getException");
            if (error == null) {
                Field f = result.getClass().getDeclaredField("exception");
                f.setAccessible(true);
                error = f.get(result);
            }
            if (error instanceof Stop) {
                return null;
            }
            if (error instanceof Exception) {
                throw (Exception) error;
            }
            throw new IllegalStateException(String.valueOf(error));
        }
        return result;
    }

    static Object suspend(final Object target, final String name, final Object[] args, long timeoutMs) throws Exception {
        return await(cont -> {
            Object[] full = new Object[args.length + 1];
            System.arraycopy(args, 0, full, 0, args.length);
            full[args.length] = cont;
            Method m = null;
            for (Class<?> c = target.getClass(); c != null && m == null; c = c.getSuperclass()) {
                for (Method candidate : c.getDeclaredMethods()) {
                    if (candidate.getName().equals(name) && candidate.getParameterTypes().length == full.length) {
                        m = candidate;
                        break;
                    }
                }
            }
            if (m == null) {
                throw new NoSuchMethodException(name);
            }
            m.setAccessible(true);
            return m.invoke(target, full);
        }, timeoutMs);
    }

    static List<Object> collect(final Object flow, long timeoutMs, final int stopAfter) throws Exception {
        final List<Object> last = new ArrayList<Object>();
        final String[] error = new String[1];
        final Class<?> collectorType = Class.forName("kotlinx.coroutines.flow.FlowCollector");
        final Object unit = unit();
        final Object collector = Proxy.newProxyInstance(collectorType.getClassLoader(), new Class<?>[] {collectorType}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                String n = method.getName();
                if (n.equals("emit")) {
                    Object response = args[0];
                    String type = response == null ? "" : response.getClass().getSimpleName();
                    if (type.equals("Success")) {
                        Object data = quiet(response, "getData");
                        if (data instanceof List) {
                            synchronized (last) {
                                last.clear();
                                last.addAll((List<?>) data);
                                if (stopAfter > 0 && last.size() >= stopAfter) {
                                    throw new Stop();
                                }
                            }
                        } else if (data != null) {
                            synchronized (last) {
                                last.clear();
                                last.add(data);
                            }
                        }
                    } else if (type.equals("Error")) {
                        error[0] = text(response, "getError");
                    }
                    return unit;
                }
                if (n.equals("hashCode")) {
                    return System.identityHashCode(proxy);
                }
                if (n.equals("equals")) {
                    return proxy == args[0];
                }
                return "DjCollector";
            }
        });
        await(cont -> {
            Method m = null;
            for (Method candidate : flow.getClass().getMethods()) {
                if (candidate.getName().equals("collect") && candidate.getParameterTypes().length == 2) {
                    m = candidate;
                    break;
                }
            }
            if (m == null) {
                throw new NoSuchMethodException("collect");
            }
            m.setAccessible(true);
            return m.invoke(flow, collector, cont);
        }, timeoutMs);
        synchronized (last) {
            if (last.isEmpty() && error[0] != null) {
                throw new IllegalStateException(error[0]);
            }
            return new ArrayList<Object>(last);
        }
    }

    static Object function(String arity, final java.util.function.Function<Object[], Object> body) throws Exception {
        Class<?> type = Class.forName("kotlin.jvm.functions." + arity);
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                String n = method.getName();
                if (n.equals("invoke")) {
                    return body.apply(args == null ? new Object[0] : args);
                }
                if (n.equals("hashCode")) {
                    return System.identityHashCode(proxy);
                }
                if (n.equals("equals")) {
                    return proxy == args[0];
                }
                return "DjFunction";
            }
        });
    }

    static SongsModel song(int id, String title, String album, String artist, String cover, String url, String spotifyTrackId, boolean explicit, int durationMs) {
        return new SongsModel(id, title, album, artist, cover, url, spotifyTrackId, explicit, durationMs);
    }
}
