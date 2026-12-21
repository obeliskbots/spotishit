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

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;
import com.music.spotui.LookupLog;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import kotlin.jvm.functions.Function0;

/** Framework component for playback playlist top. */
public final class PlaybackPlaylistTop {
    static final String SEARCH = "playlist-search";
    static final String HEADER = "playlist-header";
    static final int KEEP = -1;
    static final int RELEASE = -2;
    /**
     * Holds by list state. A hold's derived state reads the list's layout, which refers back to
     * the list state, so an entry is removed by {@link #release} when its screen leaves the
     * composition rather than by the weak key.
     */
    private static final Map<Object, Hold> HOLDS = new WeakHashMap<>();
    /** List states whose hold was released by scrolling; this survives {@link #release}. */
    private static final Map<Object, Boolean> RELEASED = new WeakHashMap<>();
    /**
     * List states by view model store owner (a back-stack entry). A list state refers, through
     * its last layout and item compositions, to the composition locals that name its owner, so
     * the weak key alone never cleared an entry and every visited playlist, album and Liked Songs
     * screen stayed in memory. Entries are removed when the owner's lifecycle is destroyed.
     */
    private static final Map<Object, Map<String, Object>> ENTRIES = new WeakHashMap<>();
    private static final LifecycleEventObserver FORGET_OWNER = (source, event) -> {
        if (event != Lifecycle.Event.ON_DESTROY) return;
        synchronized (ENTRIES) { ENTRIES.remove(source); }
        source.getLifecycle().removeObserver(PlaybackPlaylistTop.FORGET_OWNER);
    };
    private static java.lang.reflect.Field ownerLocal;
    private static Method consume;
    private static Method derived;
    private static Method value;
    private static Method scrolling;
    private static Method layoutInfo;
    private static Method visibleItems;
    private static Method totalItems;
    private static Method itemKey;
    private static Method itemSize;
    private static Method request;

    private PlaybackPlaylistTop() {
    }

    static final class Hold {
        boolean released;
        Object needed;
    }

    static int decide(boolean scrolling, Object firstKey, Object secondKey, int secondSize, int total) {
        if (scrolling) {
            return RELEASE;
        }
        if (!SEARCH.equals(firstKey) || !HEADER.equals(secondKey)) {
            return KEEP;
        }
        if (secondSize <= 0) {
            return RELEASE;
        }
        return total > 2 ? total : KEEP;
    }

    private static Method find(String type, String name, int count) throws ClassNotFoundException, NoSuchMethodException {
        Class<?> owner = Class.forName(type);
        for (Method method : owner.getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == count) {
                return method;
            }
        }
        LookupLog.missingMethod(owner, name, count);
        throw new NoSuchMethodException(type + "." + name);
    }

    private static void prepare() throws Exception {
        if (request != null) {
            return;
        }
        derived = find("androidx.compose.runtime.SnapshotStateKt", "derivedStateOf", 1);
        value = find("androidx.compose.runtime.State", "getValue", 0);
        scrolling = find("androidx.compose.foundation.lazy.LazyListState", "isScrollInProgress", 0);
        layoutInfo = find("androidx.compose.foundation.lazy.LazyListState", "getLayoutInfo", 0);
        visibleItems = find("androidx.compose.foundation.lazy.LazyListLayoutInfo", "getVisibleItemsInfo", 0);
        totalItems = find("androidx.compose.foundation.lazy.LazyListLayoutInfo", "getTotalItemsCount", 0);
        itemKey = find("androidx.compose.foundation.lazy.LazyListItemInfo", "getKey", 0);
        itemSize = find("androidx.compose.foundation.lazy.LazyListItemInfo", "getSize", 0);
        request = find("androidx.compose.foundation.lazy.LazyListState", "requestScrollToItem", 2);
    }

    private static int measure(Hold hold, Object state) {
        try {
            boolean moving = Boolean.TRUE.equals(scrolling.invoke(state));
            Object info = layoutInfo.invoke(state);
            List<?> items = (List<?>) visibleItems.invoke(info);
            Object first = items.size() > 0 ? itemKey.invoke(items.get(0)) : null;
            Object second = items.size() > 1 ? itemKey.invoke(items.get(1)) : null;
            int size = items.size() > 1 ? (Integer) itemSize.invoke(items.get(1)) : 0;
            int result = decide(moving, first, second, size, (Integer) totalItems.invoke(info));
            if (result == RELEASE) {
                hold.released = true;
                synchronized (HOLDS) { RELEASED.put(state, Boolean.TRUE); }
            }
            return result;
        } catch (Throwable ignored) {
            return KEEP;
        }
    }

    static Object cached(Map<Object, Map<String, Object>> entries, Object owner, String key, Object created) {
        if (owner == null || key == null || created == null) return created;
        synchronized (entries) {
            Map<String, Object> states = entries.get(owner);
            if (states == null) { states = new java.util.HashMap<>(); entries.put(owner, states); }
            Object existing = states.get(key);
            if (existing != null) return existing;
            states.put(key, created);
            return created;
        }
    }

    public static Object state(Object created, Object composer, String key) {
        try {
            if (ownerLocal == null) {
                Class<?> owner = Class.forName("androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner");
                try { ownerLocal = owner.getDeclaredField("LocalViewModelStoreOwner"); }
                catch (NoSuchFieldException error) { LookupLog.missingField(owner, "LocalViewModelStoreOwner"); throw error; }
                ownerLocal.setAccessible(true);
                Class<?> composerType = Class.forName("androidx.compose.runtime.Composer");
                try {
                    consume = composerType.getMethod("consume", Class.forName("androidx.compose.runtime.CompositionLocal"));
                } catch (NoSuchMethodException error) {
                    LookupLog.missingMethod(composerType, "consume", 1);
                    throw error;
                }
            }
            return keep(consume.invoke(composer, ownerLocal.get(null)), key, created);
        } catch (Throwable ignored) {
            return created;
        }
    }

    /** Returns the list state kept for [owner] and [key], keeping [created] when there is none. */
    static Object keep(Object owner, String key, Object created) {
        if (owner instanceof LifecycleOwner && !watch((LifecycleOwner) owner)) return created;
        return cached(ENTRIES, owner, key, created);
    }

    /** Number of owners with kept list states, for tests. */
    static int keptOwners() { synchronized (ENTRIES) { return ENTRIES.size(); } }

    /**
     * Registers the removal of [owner]'s list states when its lifecycle is destroyed, the first
     * time a state is kept for it. Returns false for an owner that is already destroyed, whose
     * states are then not kept. Runs on the main thread, as composition does.
     */
    private static boolean watch(LifecycleOwner owner) {
        Lifecycle lifecycle = owner.getLifecycle();
        if (lifecycle.getCurrentState() == Lifecycle.State.DESTROYED) return false;
        boolean known;
        synchronized (ENTRIES) { known = ENTRIES.containsKey(owner); }
        if (!known) lifecycle.addObserver(FORGET_OWNER);
        return true;
    }

    /** Forgets the hold of [state] when its screen leaves the composition. */
    public static void release(Object state) {
        if (state == null) return;
        synchronized (HOLDS) { HOLDS.remove(state); }
    }

    public static void hold(final Object state) {
        if (state == null) {
            return;
        }
        try {
            prepare();
            final Hold hold;
            synchronized (HOLDS) {
                Hold existing = HOLDS.get(state);
                if (existing == null) {
                    existing = new Hold();
                    existing.released = RELEASED.containsKey(state);
                    HOLDS.put(state, existing);
                }
                hold = existing;
            }
            if (hold.released) {
                return;
            }
            if (hold.needed == null) {
                Function0<Integer> compute = new Function0<Integer>() {
                    @Override
                    public Integer invoke() {
                        return measure(hold, state);
                    }
                };
                hold.needed = derived.invoke(null, compute);
            }
            Object needed = value.invoke(hold.needed);
            if (!hold.released && needed instanceof Integer && (Integer) needed > 0) {
                request.invoke(state, 1, 0);
            }
        } catch (Throwable ignored) {
        }
    }
}
