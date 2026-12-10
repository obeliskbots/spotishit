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

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Build;
import android.os.PowerManager;
import android.app.Activity;
import android.content.ContextWrapper;
import com.bumptech.glide.Glide;
import com.bumptech.glide.MemoryCategory;
import com.bumptech.glide.RequestManager;
import java.lang.ref.WeakReference;

/** Framework component for spicy performance. */
public final class SpicyPerformance implements ComponentCallbacks2, Runnable {
    private static volatile boolean visible;
    private static PowerManager power;
    private static boolean registered;
    private static volatile boolean interactive=true;
    private static final android.os.Handler MAIN=new android.os.Handler(android.os.Looper.getMainLooper());
    private static Context application;
    private static WeakReference<Activity> activity=new WeakReference<Activity>(null);
    private static WeakReference<Object> pausedManager=new WeakReference<Object>(null);
    private static final SpicyPerformance RETRY=new SpicyPerformance();
    private static final Runnable TRIM=new Runnable(){public void run(){if(analyze())return;artwork(true);SpicyArt.trim();SpicyData.trim();ResourceThumb.trim();if(!releaseArtworkMemory()){android.util.Log.i("SpicyMemory","Unused lyric caches released; decoded artwork kept for a quick return");return;}try{Glide.get(application).clearMemory();android.util.Log.i("SpicyMemory","Background artwork pools and unused lyric caches released");}catch(Throwable ignored){}}};
    /**
     * True when the shared artwork memory cache is emptied while the app is in the background.
     * Only low-end phones do this. Other phones keep decoded covers, so a screen the listener
     * returns to shows them at once instead of reading each one back from disk; the system still
     * asks the image loader to trim under real memory pressure.
     */
    static boolean releaseArtworkMemory(){Context app=application;return app==null||com.music.spotui.cache.BackgroundBudget.INSTANCE.lowEndDevice(app);}
    public static synchronized void attach(Context context){
        Context screen=context;while(screen instanceof ContextWrapper&&!(screen instanceof Activity))screen=((ContextWrapper)screen).getBaseContext();if(screen instanceof Activity)activity=new WeakReference<Activity>((Activity)screen);
        Context app=context.getApplicationContext();
        application=app;
        BackgroundMemory.attach(app);
        SpicyArt.attach(app);
        SpicyIdle.attach();
        if(registered)return;
        registered=true;
        power=(PowerManager)app.getSystemService(Context.POWER_SERVICE);
        interactive=power==null||power.isInteractive();
        BroadcastReceiver screenEvents=new BroadcastReceiver(){public void onReceive(Context context,Intent intent){interactive=Intent.ACTION_SCREEN_ON.equals(intent.getAction());MiniPlayerDelay.changed();ResourceWeb.visibility(analyze());com.music.spotui.di.SongPlayer.refreshAudioOffload();SpicyLyrics.onScreenStateChanged();SpicyBackdrop.onScreenStateChanged();MAIN.removeCallbacks(TRIM);if(!interactive){MAIN.postDelayed(TRIM,3000);BackgroundMemory.schedule();}else{BackgroundMemory.screenOn();com.music.spotui.stream.CrossfadeStart.watch();if(analyze()){BackgroundMemory.cancel();restoreArtwork();}}}};
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_SCREEN_ON);filter.addAction(Intent.ACTION_SCREEN_OFF);
        if(Build.VERSION.SDK_INT>=33)app.registerReceiver(screenEvents,filter,Context.RECEIVER_NOT_EXPORTED);else app.registerReceiver(screenEvents,filter);
        try{Glide.get(app).setMemoryCategory(MemoryCategory.LOW);android.util.Log.i("SpicyMemory","Native artwork memory cache and bitmap pool use half their default budget");}catch(Throwable error){android.util.Log.w("SpicyMemory","Artwork cache adjustment unavailable",error);}
        app.registerComponentCallbacks(new SpicyPerformance());
    }
    public static void foreground(boolean value){if(value)interactive=power==null||power.isInteractive();visible=value;MiniPlayerDelay.changed();SpicyIdle.foreground(value);ResourceWeb.visibility(value);BackgroundMemory.visible(value);com.music.spotui.di.SongPlayer.refreshAudioOffload();SpicyLyrics.onScreenStateChanged();SpicyBackdrop.onScreenStateChanged();MAIN.removeCallbacks(TRIM);if(!value){MAIN.postDelayed(TRIM,3000);BackgroundMemory.schedule();}else{BackgroundMemory.cancel();restoreArtwork();ResourceMedia.resume();com.music.spotui.stream.CrossfadeStart.watch();}}
    public static void artwork(boolean paused){
        if(!paused){resumeArtwork();return;}
        if(analyze())return;Activity host=activity.get();if(host==null||host.isDestroyed()||host.isFinishing())return;
        try{RequestManager manager=Glide.with(host);manager.pauseAllRequestsRecursive();pausedManager=new WeakReference<Object>(manager);android.util.Log.i("SpicyMemory","Hidden activity artwork requests released: "+manager);}
        catch(Throwable error){android.util.Log.w("SpicyMemory","Activity artwork lifecycle unavailable",error);}
    }
    private static void resumeArtwork(){
        Object manager=pausedManager.get();pausedManager=new WeakReference<Object>(null);
        if(manager!=null)resumeManager(manager);
        Activity host=activity.get();if(host==null||host.isDestroyed()||host.isFinishing())return;
        try{resumeManager(Glide.with(host));}
        catch(Throwable error){android.util.Log.w("SpicyMemory","Activity artwork lifecycle unavailable",error);}
    }
    private static void resumeManager(Object manager){
        try{((RequestManager) manager).resumeRequestsRecursive();}
        catch(Throwable error){android.util.Log.w("SpicyMemory","Activity artwork resume unavailable",error);}
    }
    private static void restoreArtwork(){
        MAIN.removeCallbacks(RETRY);artwork(false);MAIN.postDelayed(RETRY,400);
    }
    public void run(){if(analyze())artwork(false);}
    public static boolean analyze(){return visible&&interactive;}
    public static boolean screenInteractive(){return interactive;}
    public void onTrimMemory(int level){if(level>=TRIM_MEMORY_RUNNING_LOW){SpicyArt.trim();SpicyData.trim();ResourceThumb.trim();}}
    public void onLowMemory(){SpicyArt.trim();SpicyData.trim();ResourceThumb.trim();}
    public void onConfigurationChanged(Configuration configuration){}
}
