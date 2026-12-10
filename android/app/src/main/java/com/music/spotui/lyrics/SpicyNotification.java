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

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/** Framework component for spicy notification. */
public final class SpicyNotification {
    private static final String TAG="SpicyNotification";
    private static final long TRANSITION_MS=8000L;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static WeakReference<Object> attached=new WeakReference<Object>(null);
    private static long until;
    private static boolean held;
    private static final Runnable EXPIRE=new Runnable(){public void run(){
        Object service;
        synchronized(SpicyNotification.class){
            long remaining=until-SystemClock.elapsedRealtime();
            if(until!=0L&&remaining>0L){MAIN.postDelayed(this,remaining+20L);return;}
            boolean wasHeld=held;
            until=0L;held=false;service=wasHeld?attached.get():null;
        }
        if(service!=null)try{
            Log.i(TAG,"Transition window ended; reevaluating existing media notification");
            call(service,"triggerNotificationUpdate");
        }catch(Throwable error){Log.w(TAG,"Notification reevaluation unavailable: "+error.getClass().getSimpleName());}
    }};

    private SpicyNotification(){}

    public static synchronized void attach(Object service){
        MAIN.removeCallbacks(EXPIRE);
        attached=new WeakReference<Object>(service);
        until=0L;held=false;
    }

    public static synchronized void begin(){
        if(attached.get()==null)return;
        until=SystemClock.elapsedRealtime()+TRANSITION_MS;
        MAIN.removeCallbacks(EXPIRE);
        MAIN.postDelayed(EXPIRE,TRANSITION_MS+20L);
    }

    public static synchronized void finish(){
        until=0L;held=false;
        MAIN.removeCallbacks(EXPIRE);
    }

    public static synchronized void detach(Object service){
        if(attached.get()!=service)return;
        finish();
        attached.clear();
    }

    public static boolean deferUpdate(Object service,Object session){
        synchronized(SpicyNotification.class){
            if(attached.get()!=service||until<=SystemClock.elapsedRealtime())return false;
        }
        try{
            Object sessions=call(service,"getSessions");
            if(!(sessions instanceof List)||!((List<?>)sessions).contains(session))return false;
            Object manager=field(service,"mediaNotificationManager");
            if(manager==null)return false;
            Object notification=field(manager,"mediaNotification");
            if(notification==null)return false;
            Object controllers=field(manager,"controllerMap");
            if(controllers instanceof Map){
                Object info=((Map<?,?>)controllers).get(session);
                if(info!=null&&Boolean.TRUE.equals(field(info,"wasNotificationDismissed")))return false;
            }
            if(Boolean.TRUE.equals(call(manager,"shouldShowNotification",session)))return false;
            Object player=call(session,"getPlayer");
            if(player!=null&&call(player,"getPlayerError")!=null)return false;
            synchronized(SpicyNotification.class){
                if(attached.get()!=service||until<=SystemClock.elapsedRealtime())return false;
                if(!held){
                    held=true;
                    Log.i(TAG,"Retaining existing media notification id="+field(notification,"notificationId")+" session="+System.identityHashCode(session)+" during player transition");
                }
            }
            return true;
        }catch(Throwable error){
            Log.w(TAG,"Transition guard unavailable: "+error.getClass().getSimpleName());
            return false;
        }
    }

    private static Object field(Object target,String name)throws Exception{
        Class<?> type=target.getClass();
        while(type!=null){
            try{Field field=type.getDeclaredField(name);field.setAccessible(true);return field.get(target);}
            catch(NoSuchFieldException missing){type=type.getSuperclass();}
        }
        throw new NoSuchFieldException(name);
    }

    private static Object call(Object target,String name,Object... arguments)throws Exception{
        Class<?> type=target.getClass();
        while(type!=null){
            for(Method method:type.getDeclaredMethods()){
                if(!method.getName().equals(name)||method.getParameterTypes().length!=arguments.length)continue;
                boolean matches=true;Class<?>[] parameters=method.getParameterTypes();
                for(int index=0;index<arguments.length;index++)if(arguments[index]!=null&&!parameters[index].isInstance(arguments[index])){matches=false;break;}
                if(matches){method.setAccessible(true);return method.invoke(target,arguments);}
            }
            type=type.getSuperclass();
        }
        throw new NoSuchMethodException(name);
    }
}
