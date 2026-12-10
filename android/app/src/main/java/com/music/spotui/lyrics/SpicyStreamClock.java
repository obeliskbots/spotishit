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
import java.lang.reflect.Field;
import org.json.JSONObject;

/** Framework component for spicy stream clock. */
public final class SpicyStreamClock {
    private static Field activeSessionField;
    private static WeakReference<Object> session=new WeakReference<Object>(null);
    private static String track="";
    private static long anchor,anchorAt,lastRaw=-1,duration,lastLog;
    private static boolean running,valid;
    private static final SpicySlewClock direct=new SpicySlewClock();
    private static WeakReference<Object> directSession=new WeakReference<Object>(null);
    private static String directTrack="",page="";
    private static long directSequence=-1,directMedia=-1;
    private static long leaseAt;
    private static WeakReference<Object> leasePort=new WeakReference<Object>(null);
    private static java.lang.reflect.Method identityMethod;

    public static void requestSampling(){
        try{
            Object browser=web(),port=browser.getClass().getField("bridgePort").get(null);long now=SystemClock.elapsedRealtime();
            if(port==null||port==leasePort.get()&&now-leaseAt<2000)return;
            port.getClass().getMethod("postMessage",JSONObject.class).invoke(port,new JSONObject().put("type","lyric-clock-lease").put("leaseMs",5000));leaseAt=now;leasePort=new WeakReference<Object>(port);
        }catch(Throwable ignored){}
    }
    public static synchronized boolean consume(JSONObject message){
        String type=message.optString("type");boolean clockOnly=type.equals("lyric-clock");
        if(!clockOnly&&!type.equals("state"))return false;
        try{
            JSONObject value=message.optJSONObject("lyricClock");Object source=activeSession(),browser=web();String id=SpicyData.currentId(),generation=message.optString("generation");
            if(source==null||id.isEmpty()||!id.equals(message.optString("currentId"))||!message.optString("currentKind").equals("track")||!id.equals(SpicyData.string(browser,"getCurrentItemId"))||!Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"webPlaybackActive"))||!message.optBoolean("freshPlaybackClock")||message.optBoolean("adInterruption")||!message.optString("crossfadePhase").isEmpty()||generation.isEmpty())return clockOnly;
            if(identityMethod==null){identityMethod=browser.getClass().getDeclaredMethod("nativeMetadataMatchesExpected");identityMethod.setAccessible(true);}
            if(!Boolean.TRUE.equals(identityMethod.invoke(browser)))return clockOnly;
            if(!clockOnly){if(!generation.equals(page)||source!=directSession.get()||!id.equals(directTrack)){direct.reset();directSequence=-1;directMedia=-1;page=generation;directSession=new WeakReference<Object>(source);directTrack=id;}}
            else if(!generation.equals(page)||source!=directSession.get()||!id.equals(directTrack))return true;
            if(value==null||!value.optString("source").equals("media-element"))return clockOnly;
            long sequence=value.optLong("sequence",-1),media=value.optLong("mediaSerial",-1);
            if(sequence<=directSequence||media<0)return clockOnly;
            long length=Math.round(value.optDouble("durationMs")),expected=SpicyData.position("getDuration"),now=SystemClock.elapsedRealtime(),age=System.currentTimeMillis()-value.optLong("sampledAtEpochMs");
            double position=value.optDouble("positionMs",-1),speed=value.optDouble("rate",1);long seek=value.optLong("seekSerial",-1);
            if(age< -100||age>1500||expected<=0||Math.abs(length-expected)>1500||length<=0||!Double.isFinite(position)||position<0||position>length+1000||!Double.isFinite(speed)||speed<=0||speed>4||seek<0)return clockOnly;
            if(media!=directMedia){direct.reset();directMedia=media;}
            if(direct.offer(sequence,seek,position,length,now-Math.max(0,age),now,value.optBoolean("playing"),speed))directSequence=sequence;
        }catch(Throwable ignored){}
        return clockOnly;
    }
    private static boolean directReady(){return direct.valid()&&activeSession()==directSession.get()&&SpicyData.currentId().equals(directTrack);}
    public static synchronized float rate(){return directReady()?(float)direct.rate(SystemClock.elapsedRealtime()):1;}
    public static synchronized boolean clockPlaying(boolean playing){return com.music.spotui.stream.ProviderBridge.current().clockPlaying(playing)
            && (!directReady() || direct.rate(SystemClock.elapsedRealtime()) > 0);}

    private static Object web(){try{return Class.forName("com.music.spotui.di.SpotifyWebPlayer").getField("INSTANCE").get(null);}catch(Throwable ignored){return null;}}
    private static Object activeSession(){try{if(activeSessionField==null){activeSessionField=Class.forName("com.music.spotui.di.SpotifyWebPlayer").getDeclaredField("activeGeckoMediaSession");activeSessionField.setAccessible(true);}return activeSessionField.get(null);}catch(Throwable ignored){return null;}}

    public static void sample(Object source,long position,long length){
        try{
            Object player=SpicyData.player(),browser=web();String id=SpicyData.currentId();
            if(source==null||source!=activeSession()||length<=0||id.isEmpty()||!Boolean.TRUE.equals(SpicyData.call(player,"webPlaybackActive"))||!id.equals(SpicyData.string(browser,"getCurrentItemId")))return;
            boolean playing=Boolean.TRUE.equals(SpicyData.call(player,"isPlaying"));long now=SystemClock.elapsedRealtime();
            push(source,id,position,length,now,playing);
        }catch(Throwable ignored){}
    }
    public static synchronized void push(Object source,String id,long position,long length,long now,boolean playing){
        if(position<0||length<=0||id.isEmpty()||source==null)return;
        boolean same=valid&&source==session.get()&&id.equals(track);
        if(same&&position==lastRaw&&length==duration){read(source,id,now,playing);return;}
        session=new WeakReference<Object>(source);track=id;anchor=Math.min(position,length);lastRaw=position;duration=length;anchorAt=now;running=playing;valid=true;
    }
    public static synchronized long read(Object source,String id,long now,boolean playing){
        if(!valid||source==null||source!=session.get()||!id.equals(track))return -1;
        if(playing!=running){anchor=Math.min(duration,anchor+(running?Math.max(0,now-anchorAt):0));anchorAt=now;running=playing;}
        return Math.min(duration,anchor+(running?Math.max(0,now-anchorAt):0));
    }
    public static long position(){
        try{
            long now=SystemClock.elapsedRealtime();boolean precise;long result;
            synchronized(SpicyStreamClock.class){precise=directReady();result=precise?Math.round(direct.position(now)):read(activeSession(),SpicyData.currentId(),now,Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying")));}
            if(result>=0&&now-lastLog>=2000){lastLog=now;Log.i("SpicyTiming","stream-clock="+(precise?"audio-element-slew":"gecko-media-fallback")+" positionMs="+result+" rate="+rate()+" nativeSampleMs="+lastRaw+" publicMs="+SpicyData.position("getCurrentPosition"));}
            return result;
        }catch(Throwable ignored){return -1;}
    }
    public static synchronized void invalidate(){valid=false;track="";session.clear();lastRaw=-1;direct.reset();}
}
