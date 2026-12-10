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

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Framework component for resource map. */
public final class ResourceMap<K,V> extends ConcurrentHashMap<K,V> {
    private final int limit;
    private final LinkedHashMap<K,Boolean> order=new LinkedHashMap<K,Boolean>(16,.75f,true);
    public ResourceMap(int limit){this.limit=limit;}
    public static ConcurrentHashMap<Object,Object> create(int limit){return new ResourceMap<Object,Object>(limit);}
    public V get(Object key){V value=super.get(key);if(value!=null)synchronized(order){if(order.containsKey(key))order.get(key);}return value;}
    public V put(K key,V value){synchronized(order){V previous=super.put(key,value);order.put(key,Boolean.TRUE);trim();return previous;}}
    public V putIfAbsent(K key,V value){synchronized(order){V previous=super.putIfAbsent(key,value);order.put(key,Boolean.TRUE);trim();return previous;}}
    public void putAll(Map<? extends K,? extends V> values){for(Map.Entry<? extends K,? extends V> entry:values.entrySet())put(entry.getKey(),entry.getValue());}
    public V remove(Object key){synchronized(order){order.remove(key);return super.remove(key);}}
    public boolean remove(Object key,Object value){synchronized(order){boolean removed=super.remove(key,value);if(removed)order.remove(key);return removed;}}
    public void clear(){synchronized(order){super.clear();order.clear();}}
    private void trim(){while(order.size()>limit){Iterator<K> iterator=order.keySet().iterator();K key=iterator.next();iterator.remove();super.remove(key);}}
}
