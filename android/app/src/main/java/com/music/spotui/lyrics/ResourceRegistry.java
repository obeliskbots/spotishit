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

import android.os.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.lang.ref.WeakReference;

/** Framework component for resource registry. */
public final class ResourceRegistry<K,V> extends ConcurrentHashMap<K,V> {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final List<WeakReference<ResourceRegistry<?,?>>> REGISTRIES=new ArrayList<WeakReference<ResourceRegistry<?,?>>>();
    private static boolean scheduled;
    private final LinkedHashMap<K,Boolean> order=new LinkedHashMap<K,Boolean>(16,.75f,true);
    private final int limit;
    private ResourceRegistry(int limit){this.limit=limit;synchronized(REGISTRIES){REGISTRIES.add(new WeakReference<ResourceRegistry<?,?>>(this));}}
    public static ConcurrentHashMap<Object,Object> create(int limit){return new ResourceRegistry<Object,Object>(limit);}
    public V get(Object key){V value=super.get(key);if(value!=null)synchronized(order){if(order.containsKey(key))order.get(key);}return value;}
    public V put(K key,V value){synchronized(order){V previous=super.put(key,value);order.put(key,Boolean.TRUE);if(order.size()>limit)schedule();return previous;}}
    public V putIfAbsent(K key,V value){synchronized(order){V previous=super.putIfAbsent(key,value);order.put(key,Boolean.TRUE);if(order.size()>limit)schedule();return previous;}}
    public void putAll(Map<? extends K,? extends V> values){for(Map.Entry<? extends K,? extends V> item:values.entrySet())put(item.getKey(),item.getValue());}
    public V remove(Object key){synchronized(order){order.remove(key);return super.remove(key);}}
    public boolean remove(Object key,Object value){synchronized(order){boolean removed=super.remove(key,value);if(removed)order.remove(key);return removed;}}
    public void clear(){synchronized(order){super.clear();order.clear();}}
    private static void schedule(){synchronized(REGISTRIES){if(scheduled)return;scheduled=true;MAIN.postDelayed(new Runnable(){public void run(){reclaim();}},2000);}}
    private static String normalized(Object value){return value==null?"":String.valueOf(value).trim().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);}
    private static void pin(Set<String> keys,Object value){String text=normalized(value);if(!text.isEmpty())keys.add(text);}
    public static void reclaim(){Set<String> keys=new HashSet<String>();Object queue=SpicyData.call(SpicyData.call(SpicyData.state(),"getQueue"),"getValue");if(queue instanceof List)for(Object song:(List<?>)queue){pin(keys,SpicyData.songId(song));pin(keys,SpicyData.string(song,"getId"));pin(keys,SpicyData.string(song,"getUrl"));pin(keys,SpicyData.string(song,"getQuery"));pin(keys,SpicyData.string(song,"getTitle")+" "+SpicyData.string(song,"getSinger"));}pin(keys,SpicyData.currentId());pin(keys,SpicyData.stateValue("getTitle")+" "+SpicyData.stateValue("getSinger"));try{java.lang.reflect.Field field=SpicyData.player().getClass().getDeclaredField("currentRequest");field.setAccessible(true);String request=String.valueOf(field.get(null));int split=request.indexOf('|');pin(keys,split>=0?request.substring(split+1):request);}catch(Throwable ignored){}
        List<ResourceRegistry<?,?>> registries=new ArrayList<ResourceRegistry<?,?>>();synchronized(REGISTRIES){scheduled=false;Iterator<WeakReference<ResourceRegistry<?,?>>> iterator=REGISTRIES.iterator();while(iterator.hasNext()){ResourceRegistry<?,?> registry=iterator.next().get();if(registry==null)iterator.remove();else registries.add(registry);}}for(ResourceRegistry<?,?> registry:registries)registry.trim(keys);
    }
    private void trim(Set<String> pinned){synchronized(order){Iterator<K> iterator=order.keySet().iterator();while(order.size()>limit&&iterator.hasNext()){K key=iterator.next();V value=super.get(key);boolean keep=pinned.contains(normalized(key))||(value instanceof String&&pinned.contains(normalized(value)));if(!keep&&value!=null&&value.getClass().getName().endsWith(".SongsModel"))keep=pinned.contains(normalized(SpicyData.songId(value)))||pinned.contains(normalized(SpicyData.string(value,"getId")));if(!keep){iterator.remove();super.remove(key);}}}}
}
