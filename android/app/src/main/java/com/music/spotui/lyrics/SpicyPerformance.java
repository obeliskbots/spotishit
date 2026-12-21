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
    // The Home filter rows (HomeFacets) are left in memory here: they are a few kilobytes of text, and
    // keeping them lets a filter chip open at once on return. They are dropped on memory pressure below.
    private static final Runnable TRIM=new Runnable(){public void run(){if(analyze())return;artwork(true);SpicyArt.trim();SpicyData.trim();com.music.spotui.stream.LookUi.trimMemory();if(!releaseArtworkMemory()){android.util.Log.i("SpicyMemory","Unused lyric caches released; decoded artwork kept for a quick return");return;}try{Glide.get(application).clearMemory();android.util.Log.i("SpicyMemory","Background artwork pools and unused lyric caches released");}catch(Throwable ignored){}}};
    /**
     * Runs one renderer pass a while after the app is hidden. By then the hidden screen has
     * released its video, lyric and artwork surfaces, and the pass lets the graphics renderer
     * return the GPU memory they used. On a Pixel 7a playing in the background, such a pass about
     * 50 s after hiding released about 18 MB of GPU memory.
     */
    private static final long LATE_TRIM_MS=15000L;
    private static final Runnable LATE_TRIM=new Runnable(){public void run(){if(analyze())return;android.util.Log.i("SpicyMemory","Hidden screen renderer caches released "+RendererTrim.release());}};
    /**
     * True when the shared artwork memory cache is emptied while the app is in the background.
     * Every phone does this. Covers on the screen that was left open stay with that screen and
     * are not affected; covers of other screens are read back from the image disk cache when they
     * are shown again, and screens remember which covers they showed before (ArtworkSeen), so they
     * appear without a loading placeholder. Keeping the cache filled in the background held up to
     * about 15 MB of decoded images that the listener could not see.
     */
    static boolean releaseArtworkMemory(){return true;}
    public static synchronized void attach(Context context){
        Context screen=context;while(screen instanceof ContextWrapper&&!(screen instanceof Activity))screen=((ContextWrapper)screen).getBaseContext();if(screen instanceof Activity)activity=new WeakReference<Activity>((Activity)screen);
        Context app=context.getApplicationContext();
        application=app;
        BackgroundMemory.attach(app);
        SpicyArt.attach(app);
        SpicyIdle.attach();
        if(registered)return;
        registered=true;
        // Other screens of the app in front keep it counted as in use (see StartedScreens).
        if(app instanceof android.app.Application)com.music.spotui.ui.StartedScreens.register((android.app.Application)app);
        power=(PowerManager)app.getSystemService(Context.POWER_SERVICE);
        interactive=power==null||power.isInteractive();
        BroadcastReceiver screenEvents=new BroadcastReceiver(){public void onReceive(Context context,Intent intent){interactive=Intent.ACTION_SCREEN_ON.equals(intent.getAction());MiniPlayerDelay.changed();ResourceWeb.visibility(analyze());com.music.spotui.di.SongPlayer.refreshAudioOffload();SpicyLyrics.onScreenStateChanged();SpicyBackdrop.onScreenStateChanged();MAIN.removeCallbacks(TRIM);MAIN.removeCallbacks(LATE_TRIM);if(!interactive){MAIN.postDelayed(TRIM,3000);MAIN.postDelayed(LATE_TRIM,LATE_TRIM_MS);BackgroundMemory.schedule();}else{BackgroundMemory.screenOn();com.music.spotui.stream.CrossfadeStart.watch();if(analyze()){BackgroundMemory.cancel();restoreArtwork();}}}};
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_SCREEN_ON);filter.addAction(Intent.ACTION_SCREEN_OFF);
        if(Build.VERSION.SDK_INT>=33)app.registerReceiver(screenEvents,filter,Context.RECEIVER_NOT_EXPORTED);else app.registerReceiver(screenEvents,filter);
        try{Glide.get(app).setMemoryCategory(MemoryCategory.LOW);android.util.Log.i("SpicyMemory","Native artwork memory cache and bitmap pool use half their default budget");}catch(Throwable error){android.util.Log.w("SpicyMemory","Artwork cache adjustment unavailable",error);}
        app.registerComponentCallbacks(new SpicyPerformance());
    }
    public static void foreground(boolean value){if(!value&&com.music.spotui.ui.StartedScreens.deferHide())return;if(value)com.music.spotui.ui.StartedScreens.shownAgain();if(value)interactive=power==null||power.isInteractive();visible=value;MiniPlayerDelay.changed();SpicyIdle.foreground(value);ResourceWeb.visibility(value);BackgroundMemory.visible(value);com.music.spotui.di.SongPlayer.refreshAudioOffload();SpicyLyrics.onScreenStateChanged();SpicyBackdrop.onScreenStateChanged();MAIN.removeCallbacks(TRIM);MAIN.removeCallbacks(LATE_TRIM);if(!value){MAIN.postDelayed(TRIM,3000);MAIN.postDelayed(LATE_TRIM,LATE_TRIM_MS);BackgroundMemory.schedule();}else{BackgroundMemory.cancel();restoreArtwork();ResourceMedia.resume();com.music.spotui.stream.CrossfadeStart.watch();}}
    public static void artwork(boolean paused){
        if(!paused){resumeArtwork();return;}
        if(analyze())return;Activity host=activity.get();if(host==null||host.isDestroyed()||host.isFinishing())return;
        try{RequestManager manager=Glide.with(host);/* Glide gives an activity that is not a FragmentActivity the application request manager, which also loads the lock screen and notification cover and the widget artwork. Pausing it would hold those loads until the app is opened again, so only a manager owned by the activity is paused. */if(manager==Glide.with(host.getApplicationContext())){android.util.Log.i("SpicyMemory","Artwork requests kept running: the activity uses the application request manager");return;}manager.pauseAllRequestsRecursive();pausedManager=new WeakReference<Object>(manager);android.util.Log.i("SpicyMemory","Hidden activity artwork requests released: "+manager);}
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
    /** Whether the app was last reported in front, whatever the screen state. */
    public static boolean inFront(){return visible;}
    public static boolean screenInteractive(){return interactive;}
    /**
     * Releases caches when the system reports memory pressure. Every level from RUNNING_LOW up
     * includes UI_HIDDEN (20), which arrives each time the app goes to the background, so the Home
     * filter rows are dropped only on real pressure: RUNNING_LOW and RUNNING_CRITICAL while in
     * front, and MODERATE or higher while in the background.
     */
    public void onTrimMemory(int level){if(level>=TRIM_MEMORY_RUNNING_LOW){SpicyArt.trim();SpicyData.trim();if(level<TRIM_MEMORY_UI_HIDDEN||level>=TRIM_MEMORY_MODERATE)com.music.spotui.ui.screens.HomeFacets.trim();com.music.spotui.stream.LookUi.trimMemory();}}
    public void onLowMemory(){SpicyArt.trim();SpicyData.trim();com.music.spotui.ui.screens.HomeFacets.trim();com.music.spotui.stream.LookUi.trimMemory();}
    public void onConfigurationChanged(Configuration configuration){}
}
