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

import com.music.spotui.LookupLog;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.InvocationHandler;
import java.util.concurrent.ConcurrentHashMap;

final class PlaybackReflect {
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Method>> GETTERS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Field>> FIELDS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Method>> MATCHES = new ConcurrentHashMap<>();
    private PlaybackReflect() { }
    /** Finds a method by name and parameter count; every answer is kept per class. */
    static Method method(Class<?> type, String name, int count) throws Exception {
        ConcurrentHashMap<String, Method> getters = GETTERS.get(type);
        if (getters == null) getters = GETTERS.computeIfAbsent(type, key -> new ConcurrentHashMap<>());
        String key = count == 0 ? name : name + '#' + count;
        Method cached = getters.get(key);
        if (cached != null) return cached;
        Method found = null;
        for (Class<?> current = type; current != null && found == null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == count) { found = method; break; }
            }
        }
        if (found == null) {
            for (Method method : type.getMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == count) { found = method; break; }
            }
        }
        if (found == null) {
            LookupLog.missingMethod(type, name, count);
            throw new NoSuchMethodException(name);
        }
        found.setAccessible(true);
        getters.putIfAbsent(key, found);
        return found;
    }
    private static boolean accepts(Class<?> type, Object value) {
        if (value == null) { return !type.isPrimitive(); }
        if (!type.isPrimitive()) { return type.isInstance(value); }
        return type == boolean.class && value instanceof Boolean || type == int.class && value instanceof Integer
                || type == float.class && value instanceof Float || type == long.class && value instanceof Long
                || type == double.class && value instanceof Double || type == byte.class && value instanceof Byte
                || type == short.class && value instanceof Short || type == char.class && value instanceof Character;
    }
    private static Method matching(Class<?> type, String name, Object[] args) throws Exception {
        if (args.length == 0) return method(type, name, 0);
        StringBuilder signature = new StringBuilder(name);
        for (Object arg : args) signature.append('|').append(arg == null ? "null" : arg.getClass().getName());
        String key = signature.toString();
        ConcurrentHashMap<String, Method> matches = MATCHES.get(type);
        if (matches == null) matches = MATCHES.computeIfAbsent(type, ignored -> new ConcurrentHashMap<>());
        Method cached = matches.get(key);
        if (cached != null) return cached;
        Method found = search(type, name, args);
        if (matches.size() < 256) matches.putIfAbsent(key, found);
        return found;
    }
    private static Method search(Class<?> type, String name, Object[] args) throws Exception {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != args.length) { continue; }
                Class<?>[] parameters = method.getParameterTypes(); boolean compatible = true;
                for (int i = 0; i < args.length; i++) { if (!accepts(parameters[i], args[i])) { compatible = false; break; } }
                if (compatible) { method.setAccessible(true); return method; }
            }
        }
        for (Method method : type.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) { continue; }
            Class<?>[] parameters = method.getParameterTypes(); boolean compatible = true;
            for (int i = 0; i < args.length; i++) { if (!accepts(parameters[i], args[i])) { compatible = false; break; } }
            if (compatible) { method.setAccessible(true); return method; }
        }
        LookupLog.missingMethod(type, name, args.length);
        throw new NoSuchMethodException(name);
    }
    static Object call(Object target, String name, Object... args) throws Exception {
        if (com.music.spotui.audio.PlayerVolume.intercept(target, name, args)) return null;
        return matching(target.getClass(), name, args).invoke(target, args);
    }
    static Object stat(String type, String name, Object... args) throws Exception { return matching(load(type), name, args).invoke(null, args); }
    private static Class<?> load(String name) throws ClassNotFoundException {
        try { return Class.forName(name); }
        catch (ClassNotFoundException error) { LookupLog.missingClass(name); throw error; }
    }
    static Object field(Object target, String name) throws Exception {
        Class<?> type = target instanceof Class ? (Class<?>) target : target.getClass();
        ConcurrentHashMap<String, Field> fields = FIELDS.get(type);
        if (fields == null) fields = FIELDS.computeIfAbsent(type, key -> new ConcurrentHashMap<>());
        Field cached = fields.get(name);
        if (cached != null) return cached.get(target instanceof Class ? null : target);
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { Field field = current.getDeclaredField(name); field.setAccessible(true); fields.putIfAbsent(name, field); return field.get(target instanceof Class ? null : target); }
            catch (NoSuchFieldException ignored) { }
        }
        LookupLog.missingField(type, name);
        throw new NoSuchFieldException(name);
    }
    static Object owner(String type) throws Exception { return field(load(type), "INSTANCE"); }
    static Object value(Object state) throws Exception { return call(state, "getValue"); }
    static Object unit() throws Exception { return owner("kotlin.Unit"); }
    static Object function(String name, InvocationHandler handler) throws Exception {
        Class<?> type = load("kotlin.jvm.functions." + name);
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getName().equals("equals")) { return proxy == args[0]; }
            if (method.getName().equals("hashCode")) { return System.identityHashCode(proxy); }
            if (method.getName().equals("toString")) { return "Spotishit " + name; }
            return handler.invoke(proxy, method, args);
        });
    }
}
