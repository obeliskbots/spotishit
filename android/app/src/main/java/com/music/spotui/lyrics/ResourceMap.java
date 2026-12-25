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

package com.music.spotui.lyrics;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A map for several threads that keeps a limited number of entries. When it is full, the entry that
 * was read or written longest ago makes room. Neither keys nor values may be null.
 */
public final class ResourceMap<K, V> extends ConcurrentHashMap<K, V> {
    private final int limit;

    /** The keys, those used longest ago first. Guarded by itself. */
    private final LinkedHashMap<K, Boolean> order = new LinkedHashMap<>(16, .75f, true);

    public ResourceMap(int limit) {
        this.limit = limit;
    }

    public static ConcurrentHashMap<Object, Object> create(int limit) {
        return new ResourceMap<>(limit);
    }

    @Override
    public V get(Object key) {
        V value = super.get(key);
        if (value != null) {
            synchronized (order) {
                // Reading a key makes it the one used last.
                order.get(key);
            }
        }
        return value;
    }

    @Override
    public V put(K key, V value) {
        synchronized (order) {
            V previous = super.put(key, value);
            order.put(key, Boolean.TRUE);
            trim();
            return previous;
        }
    }

    @Override
    public V putIfAbsent(K key, V value) {
        synchronized (order) {
            V previous = super.putIfAbsent(key, value);
            order.put(key, Boolean.TRUE);
            trim();
            return previous;
        }
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> values) {
        for (Map.Entry<? extends K, ? extends V> entry : values.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public V remove(Object key) {
        synchronized (order) {
            order.remove(key);
            return super.remove(key);
        }
    }

    @Override
    public boolean remove(Object key, Object value) {
        synchronized (order) {
            boolean removed = super.remove(key, value);
            if (removed) order.remove(key);
            return removed;
        }
    }

    @Override
    public void clear() {
        synchronized (order) {
            super.clear();
            order.clear();
        }
    }

    private void trim() {
        Iterator<K> oldest = order.keySet().iterator();
        while (order.size() > limit) {
            K key = oldest.next();
            oldest.remove();
            super.remove(key);
        }
    }
}
