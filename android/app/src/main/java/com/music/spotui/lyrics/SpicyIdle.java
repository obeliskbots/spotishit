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

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.di.SpotifyWebPlayer;
import java.lang.ref.WeakReference;
import java.util.*;
import org.json.JSONObject;

/** Framework component for spicy idle. */
public final class SpicyIdle {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> host=new WeakReference<Activity>(null);
    private static boolean started,waking;
    private static boolean closed=true;
    private static final java.util.concurrent.atomic.AtomicInteger requests=new java.util.concurrent.atomic.AtomicInteger();
    private static final ArrayDeque<JSONObject> queue=new ArrayDeque<JSONObject>();
    private static long queueDeadline;
    private static long idleSince,wakeAt,availabilityAt;
    private static String availabilityKey="";
    private static boolean nextOnline;
    private static SpotifyWebPlayer player(){return SpotifyWebPlayer.INSTANCE;}
    public static void attach(){if(started)return;started=true;MAIN.postDelayed(TICK,2500);}
    public static void foreground(boolean visible){MAIN.removeCallbacks(TICK);if(started)MAIN.postDelayed(TICK,visible?1000:500);}
    public static boolean canWake(){Activity activity=host.get();return closed&&activity!=null&&!activity.isDestroyed();}
    public static boolean deferAttach(Activity activity){if((!closed&&!ResourceBrowser.deferSurface())||waking)return false;host=new WeakReference<Activity>(activity);player().setHostActivity(activity);return true;}
    public static void beginRequest(){requests.incrementAndGet();wake();}
    public static void endRequest(){requests.updateAndGet(new java.util.function.IntUnaryOperator(){public int applyAsInt(int value){return Math.max(0,value-1);}});}
    public static boolean queue(JSONObject command){if(Looper.myLooper()!=Looper.getMainLooper()||(!canWake()&&closed)||queue.size()>=64)return false;queue.add(command);beginRequest();queueDeadline=SystemClock.uptimeMillis()+20000;MAIN.removeCallbacks(QUEUE);MAIN.post(QUEUE);return true;}
    private static final Runnable QUEUE=new Runnable(){public void run(){try{Object port=SpotifyWebPlayer.bridgePort;if(port!=null&&player().getPageReady()){while(!queue.isEmpty()){JSONObject command=queue.remove();try{port.getClass().getMethod("postMessage",JSONObject.class).invoke(port,command);}finally{endRequest();}}return;}}catch(Throwable error){Log.w("SpicyMemory","Queued browser action failed: "+error.getClass().getSimpleName());}if(SystemClock.uptimeMillis()>=queueDeadline){while(!queue.isEmpty()){queue.remove();endRequest();}Log.w("SpicyMemory","Queued browser action timed out");return;}MAIN.postDelayed(this,250);}};
    public static void wakeForCommand(Object command){if(!(command instanceof JSONObject))return;String type=((JSONObject)command).optString("type");if(type.isEmpty()||type.equals("pause")||type.equals("mute")||type.equals("release")||type.equals("setCrossfadeDuration"))return;wake();}
    public static void wake(){if(Looper.myLooper()!=Looper.getMainLooper()){MAIN.post(new Runnable(){public void run(){wake();}});return;}idleSince=0;wakeAt=SystemClock.uptimeMillis();if(!closed||waking)return;Activity activity=host.get();if(activity==null||activity.isDestroyed())return;waking=true;closed=false;try{player().clearBrowserParked();player().attach(activity);Log.i("SpicyMemory","Firefox content recreated before online playback or browser demand");}catch(Throwable error){closed=true;Log.w("SpicyMemory","Firefox content reopen failed",error);}finally{waking=false;}}
    private static boolean idleCommand()throws Exception{Object command=player().getPendingRouteCommand();if(command==null)return true;if(!(command instanceof JSONObject))return false;String type=((JSONObject)command).optString("type");return type.equals("release")||type.equals("pause")||type.equals("mute")||type.equals("setCrossfadeDuration");}
    private static boolean nativeTrack(){String source=SpicyData.currentSource();return "Downloaded".equals(source)||"Direct".equals(source)||"Spotify".equals(source);}
    private static boolean eligible()throws Exception{return requests.get()==0&&nativeTrack()&&!player().getBrowserVisible()&&!SpotifyWebPlayer.browserShownForLogin&&!player().getOwnsPlayback()&&!player().getPlaybackRequested()&&!player().getBrowserReportedPlaying()&&!player().getResumeSeekPending()&&!player().getShuffleTransitionPending()&&idleCommand();}
    private static String nextId()throws Exception{
        Object prepared=player().getPreparedTransitionKey();String selected=SpicyData.id(prepared==null?"":String.valueOf(prepared).replaceFirst("^track:",""));if(!selected.isEmpty())return selected;
        Object queue=SpicyData.call(SpicyData.call(SpicyData.state(),"getQueue"),"getValue"),index=SpicyData.call(SpicyData.call(SpicyData.state(),"getSongIndex"),"getValue");
        if(!(queue instanceof List)||!(index instanceof Number)||((List<?>)queue).isEmpty())return "";
        List<?> songs=(List<?>)queue;int position=((Number)index).intValue()+1;if(position>=songs.size())position=0;return position>=0?SpicyData.songId(songs.get(position)):"";
    }
    private static boolean streamHolds(String id){return com.music.spotui.stream.ProviderBridge.current().streamHolds(id);}
    private static boolean prepareSoon()throws Exception{
        if(!Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying")))return false;long duration=SpicyData.position("getDuration"),position=SpicyData.position("getCurrentPosition");if(duration<=0||duration-position>45000)return false;
        Context playbackContext=host.get();if(playbackContext==null)playbackContext=player().getHostActivity();
        if(playbackContext!=null&&playbackContext.getSharedPreferences("spotify_protected",0).getBoolean("enabled",true))return false;
        String next=nextId();boolean shuffle=Boolean.TRUE.equals(SpicyData.call(SpicyData.call(SpicyData.state(),"getShuffleMutableState"),"getValue"));
        if(next.isEmpty())return shuffle;
        String key=SpicyData.currentId()+":"+next;long now=SystemClock.uptimeMillis();
        if(!key.equals(availabilityKey)||now-availabilityAt>5000){availabilityKey=key;availabilityAt=now;Context context=host.get();if(context==null){Activity activity=player().getHostActivity();if(activity!=null){host=new WeakReference<Activity>(activity);context=activity;}}Object song=null;Object queue=SpicyData.call(SpicyData.call(SpicyData.state(),"getQueue"),"getValue");if(queue instanceof List)for(Object item:(List<?>)queue)if(next.equals(SpicyData.songId(item))){song=item;break;}String local=song==null?next:SpicyData.string(song,"getId");boolean saved=context!=null&&((song instanceof com.music.spotui.data.entity.SongsModel&&DownloadCacheKt.isDownloaded(context,(com.music.spotui.data.entity.SongsModel)song))||DownloadCacheKt.isDownloaded(context,local));nextOnline=context==null||(!saved&&!DownloadCacheKt.hasSpotifyCachedTrack(context,local)&&!streamHolds(local));}
        return nextOnline;
    }
    private static void sleep()throws Exception{
        Object session=SpotifyWebPlayer.geckoSession;Activity activity=player().getHostActivity();if(session==null||activity==null)return;host=new WeakReference<Activity>(activity);
        player().parkDocument("Downloaded playback releases Firefox content");
        Object port=SpotifyWebPlayer.bridgePort;player().releaseBridgeStateForIdle(idleCommand());player().setHostActivity(activity);SpotifyWebPlayer.geckoSession=null;closed=true;
        if(port!=null)try{port.getClass().getMethod("disconnect").invoke(port);}catch(Throwable ignored){}
        session.getClass().getMethod("close").invoke(session);
        Log.i("SpicyMemory","Native playback closed unused browser page and surface; browser demand can reopen it");
    }
    private static final Runnable TICK=new Runnable(){public void run(){try{com.music.spotui.stream.PlaybackDownloadAuth.active();BackgroundMemory.track(SpicyData.currentId());ResourceBrowser.tick();if(!nativeTrack()){idleSince=0;if(closed&&(player().getPlaybackRequested()||player().getBrowserVisible()||SpotifyWebPlayer.browserShownForLogin))wake();}else if("Downloaded".equals(SpicyData.currentSource())&&prepareSoon()){if(closed){String next=nextId();wake();if(!next.isEmpty())player().prepareNext("track",next,false);}idleSince=0;}else if(!eligible()){idleSince=0;}else if(!closed){long now=SystemClock.uptimeMillis();if(idleSince==0)idleSince=now;if(now-idleSince>=6000&&now-wakeAt>=12000)sleep();}}catch(Throwable error){idleSince=0;Log.w("SpicyMemory","Firefox idle check unavailable: "+error.getClass().getSimpleName());}MAIN.postDelayed(this,2000);}};
}
