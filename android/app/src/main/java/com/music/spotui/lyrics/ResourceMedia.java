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
import android.graphics.Rect;
import android.view.View;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.util.*;

/** Framework component for resource media. */
public final class ResourceMedia {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final Map<Object,Video> VIDEOS=new IdentityHashMap<Object,Video>();
    private static final Set<Video> PARKED=Collections.newSetFromMap(new IdentityHashMap<Video,Boolean>());
    public static void resume(){if(PARKED.isEmpty())return;List<Video> parked=new ArrayList<Video>(PARKED);PARKED.clear();for(Video video:parked){MAIN.removeCallbacks(video);if(VIDEOS.get(video.player)==video)MAIN.post(video);}}
    private static final Map<Class<?>,Map<String,Method>> METHODS=new HashMap<Class<?>,Map<String,Method>>();
    private static Object call(Object target,String method,Class<?>[] types,Object... args)throws Exception{Map<String,Method> methods=METHODS.get(target.getClass());if(methods==null){methods=new HashMap<String,Method>();METHODS.put(target.getClass(),methods);}Method selected=methods.get(method);if(selected==null){selected=target.getClass().getMethod(method,types);selected.setAccessible(true);methods.put(method,selected);}return selected.invoke(target,args);}
    private static Object call(Object target,String method)throws Exception{return call(target,method,new Class<?>[0]);}
    private static boolean isLowEnd(){try{android.content.Context ctx=com.music.spotui.MyApplication.getInstance();return ctx!=null&&com.music.spotui.cache.BackgroundBudget.lowEndDevice(ctx);}catch(Throwable ignored){return false;}}
    public static void buffers(Object builder,boolean video){try{
        Object policy=Class.forName("androidx.media3.exoplayer.DefaultLoadControl$Builder").getConstructor().newInstance();
        boolean lowEnd=isLowEnd();
        int targetBytes=video&&lowEnd?2097152:4194304;
        if(video){call(policy,"setBufferDurationsMs",new Class<?>[]{int.class,int.class,int.class,int.class},1000,5000,250,500);call(policy,"setTargetBufferBytes",new Class<?>[]{int.class},targetBytes);call(policy,"setPrioritizeTimeOverSizeThresholds",new Class<?>[]{boolean.class},false);}
        else{call(builder,"experimentalSetDynamicSchedulingEnabled",new Class<?>[]{boolean.class},true);call(policy,"setBufferDurationsMsForLocalPlayback",new Class<?>[]{int.class,int.class,int.class,int.class},1000,5000,250,500);call(policy,"setBufferDurationsMsForStreaming",new Class<?>[]{int.class,int.class,int.class,int.class},15000,50000,250,1500);call(policy,"setTargetBufferBytes",new Class<?>[]{int.class},targetBytes);}
        call(builder,"setLoadControl",new Class<?>[]{Class.forName("androidx.media3.exoplayer.LoadControl")},call(policy,"build"));
    }catch(Throwable error){Log.w("SpicyMemory","Media buffer policy unavailable",error);}}
    public static void bind(View view,Object player){try{com.music.spotui.stream.PlaybackVideo.bind(view,player);}catch(Throwable ignored){}Video previous=VIDEOS.remove(player);if(previous!=null)MAIN.removeCallbacks(previous);Video video=new Video(view,player);VIDEOS.put(player,video);MAIN.post(video);}
    public static boolean unbind(Object player) {
        try { com.music.spotui.stream.PlaybackVideo.unbind(player); } catch (Throwable ignored) { }
        Video video = VIDEOS.remove(player);
        if (video != null) {
            MAIN.removeCallbacks(video);
            PARKED.remove(video);
        }
        return video != null;
    }
    public static void dispose(Object player) {
        unbind(player);
        try { call(player, "release"); } catch (Throwable ignored) { }
    }
    private static final class Video implements Runnable {
        private static final long ATTACH_GRACE_MS = 1000L;
        final WeakReference<View> view;final Object player;final Rect rect=new Rect();final long boundAt=SystemClock.uptimeMillis();long hiddenAt,position;boolean active=true,stopped,seenVisible;
        Video(View view,Object player){this.view=new WeakReference<View>(view);this.player=player;}
        public void run(){View target=view.get();if(target==null){dispose(player);return;}boolean visible=target.isAttachedToWindow()&&target.getWindowVisibility()==View.VISIBLE&&target.isShown()&&SpicyPerformance.analyze()&&!SpicyLyrics.fullForeground()&&target.getGlobalVisibleRect(rect);if(!visible&&!seenVisible&&SystemClock.uptimeMillis()-boundAt<ATTACH_GRACE_MS){MAIN.postDelayed(this,80);return;}try{
            if(visible){seenVisible=true;hiddenAt=0;if(stopped){call(target,"setPlayer",new Class<?>[]{Class.forName("androidx.media3.common.Player")},player);call(player,"prepare");call(player,"seekTo",new Class<?>[]{long.class},position);stopped=false;}if(!active){call(player,"setPlayWhenReady",new Class<?>[]{boolean.class},true);active=true;}}
            else{if(active){call(player,"setPlayWhenReady",new Class<?>[]{boolean.class},false);active=false;}if(hiddenAt==0)hiddenAt=SystemClock.uptimeMillis();if(!stopped&&SystemClock.uptimeMillis()-hiddenAt>=2000){position=((Number)call(player,"getCurrentPosition")).longValue();call(target,"setPlayer",new Class<?>[]{Class.forName("androidx.media3.common.Player")},new Object[]{null});call(player,"stop");stopped=true;Log.i("SpicyMemory","Hidden Canvas decoder, surface and media buffer released");}}
        }catch(Throwable error){Log.w("SpicyMemory","Canvas lifecycle check unavailable: "+error.getClass().getSimpleName());}if(!visible&&stopped&&!SpicyPerformance.analyze()){PARKED.add(this);return;}MAIN.postDelayed(this,visible?500:1000);}
    }
}
