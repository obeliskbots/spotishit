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

import android.os.SystemClock;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import org.json.JSONObject;
import android.app.Activity;

/** Framework component for resource browser. */
public final class ResourceBrowser {
    private static WeakReference<Object> current=new WeakReference<Object>(null);
    private static Method active,focused,priority,settings;
    private static Boolean applied;
    private static boolean inactive;
    private static boolean restoring;
    private static long hiddenSince;
    private static com.music.spotui.di.SpotifyWebPlayer player(){return com.music.spotui.di.SpotifyWebPlayer.INSTANCE;}
    public static boolean deferSurface(){try{return !restoring&&inactive&&!player().getBrowserVisible()&&!com.music.spotui.di.SpotifyWebPlayer.browserShownForLogin&&com.music.spotui.di.SpotifyWebPlayer.geckoSession!=null;}catch(Throwable ignored){return false;}}
    public static void restoreSurface(){
        try{if(com.music.spotui.di.SpotifyWebPlayer.geckoView!=null)return;Activity activity=player().getHostActivity();if(activity==null||activity.isDestroyed())return;restoring=true;inactive=false;hiddenSince=0;player().attach(activity);Log.i("SpicyMemory","Firefox surface restored from retained session without navigating");}
        catch(Throwable error){Log.w("SpicyMemory","Browser surface restore unavailable: "+error.getClass().getSimpleName());}
        finally{restoring=false;}
    }
    private static boolean eligible()throws Exception{
        if(player().getBrowserVisible()||com.music.spotui.di.SpotifyWebPlayer.browserShownForLogin||!player().getPageReady()||!player().getControlBridgeConnected()||player().getResumeSeekPending()||player().getShuffleTransitionPending())return false;
        if(player().getPlaybackRequested()&&!player().getBrowserReportedPlaying())return false;
        Object pending=player().getPendingRouteCommand();
        if(pending instanceof JSONObject){String type=((JSONObject)pending).optString("type");if(!type.equals("pause")&&!type.equals("mute")&&!type.equals("release")&&!type.equals("setCrossfadeDuration"))return false;}
        return true;
    }
    private static void select(Object session)throws Exception{
        if(current.get()==session)return;
        current=new WeakReference<Object>(session);applied=null;inactive=false;hiddenSince=0;
        Class<?> type=session.getClass();
        active=type.getMethod("setActive",boolean.class);
        focused=type.getMethod("setFocused",boolean.class);
        priority=type.getMethod("setPriorityHint",int.class);
        settings=type.getMethod("getSettings");
    }
    private static void apply(Object session,boolean enabled)throws Exception{
        if(Boolean.valueOf(enabled).equals(applied))return;
        active.invoke(session,enabled);applied=enabled;
    }
    public static void setActive(Object session,boolean requested){
        if(session==null)return;
        try{select(session);if(inactive&&!eligible()){inactive=false;hiddenSince=0;}apply(session,requested&&!inactive);}
        catch(Throwable error){try{session.getClass().getMethod("setActive",boolean.class).invoke(session,requested);}catch(Throwable ignored){}Log.w("SpicyMemory","Browser visibility request unavailable: "+error.getClass().getSimpleName());}
    }
    public static void tick(){
        if(com.music.spotui.stream.ProviderBridge.current().browserActive())return;
        try{
            Object session=com.music.spotui.di.SpotifyWebPlayer.geckoSession;
            if(session==null){current.clear();inactive=false;applied=null;hiddenSince=0;return;}
            select(session);long now=SystemClock.uptimeMillis();
            if(!eligible()){
                hiddenSince=0;
                if(inactive){inactive=false;apply(session,true);priority.invoke(session,1);Log.i("SpicyMemory","Firefox rendering restored for visible page or pending transport");}
                return;
            }
            if(hiddenSince==0)hiddenSince=now;
            if(!inactive&&now-hiddenSince>=2500){
                Object config=settings.invoke(session);
                config.getClass().getMethod("setSuspendMediaWhenInactive",boolean.class).invoke(config,false);
                focused.invoke(session,false);priority.invoke(session,0);inactive=true;apply(session,false);
                Activity activity=player().getHostActivity();
                if(com.music.spotui.di.SpotifyWebPlayer.geckoView!=null){player().detachSurfaceForIdle();player().setHostActivity(activity);}
                Log.i("SpicyMemory","Hidden Firefox rendering inactive; media, document and control bridge retained");
            }
        }catch(Throwable error){Log.w("SpicyMemory","Browser visibility check unavailable: "+error.getClass().getSimpleName());}
    }
}
