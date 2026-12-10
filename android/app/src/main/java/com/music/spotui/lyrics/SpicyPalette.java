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

import android.graphics.Bitmap;
import android.animation.ValueAnimator;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Framework component for spicy palette. */
public final class SpicyPalette {
    private static final WeakHashMap<Object,Transition> COLORS=new WeakHashMap<Object,Transition>();
    private static java.lang.reflect.Method makeColor,boxColor;
    private static volatile int artworkColor=0xFF17151D;
    public static int seed(){int value=artworkColor;return 0xFF000000|((int)(((value>>>16)&255)*.65)<<16)|((int)(((value>>>8)&255)*.65)<<8)|(int)((value&255)*.65);}
    private static final class Transition {int current,target;ValueAnimator animator;}
    public static void animate(final Object callback,int target){
        Transition old=COLORS.get(callback);
        if(old==null){old=new Transition();old.current=target;old.target=target;COLORS.put(callback,old);emit(callback,target);return;}
        if(old.target==target)return;
        final Transition state=old;final int from=state.current;state.target=target;if(state.animator!=null)state.animator.cancel();
        final int to=target;final WeakReference<Object> receiver=new WeakReference<Object>(callback);state.animator=ValueAnimator.ofFloat(0,1);state.animator.setDuration(700);
        state.animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener(){public void onAnimationUpdate(ValueAnimator animator){float t=(Float)animator.getAnimatedValue();int r=Math.round(((from>>>16)&255)*(1-t)+((to>>>16)&255)*t),g=Math.round(((from>>>8)&255)*(1-t)+((to>>>8)&255)*t),b=Math.round((from&255)*(1-t)+(to&255)*t);state.current=0xFF000000|(r<<16)|(g<<8)|b;Object value=receiver.get();if(value!=null)emit(value,state.current);else animator.cancel();}});state.animator.start();
    }
    private static void emit(Object callback,int argb){try{if(makeColor==null){makeColor=Class.forName("androidx.compose.ui.graphics.ColorKt").getMethod("Color",int.class);boxColor=Class.forName("androidx.compose.ui.graphics.Color").getMethod("box-impl",long.class);}Object color=boxColor.invoke(null,makeColor.invoke(null,argb));java.lang.reflect.Method invoke=callback.getClass().getMethod("invoke",Object.class);invoke.setAccessible(true);invoke.invoke(callback,color);}catch(Throwable ignored){}}
    public static int color(int argb){
        int r=(argb>>>16)&255,g=(argb>>>8)&255,b=argb&255;
        double gray=.299*r+.587*g+.114*b;
        return (argb&0xFF000000)|(clamp(gray+(r-gray)*1.5)<<16)|(clamp(gray+(g-gray)*1.5)<<8)|clamp(gray+(b-gray)*1.5);
    }
    public static int fromBitmap(Bitmap bitmap){
        double r=0,g=0,b=0,weight=0;
        for(int y=0;y<12;y++)for(int x=0;x<12;x++){int pixel=bitmap.getPixel(Math.min(bitmap.getWidth()-1,(2*x+1)*bitmap.getWidth()/24),Math.min(bitmap.getHeight()-1,(2*y+1)*bitmap.getHeight()/24));double alpha=(pixel>>>24)/255.0;r+=((pixel>>>16)&255)*alpha;g+=((pixel>>>8)&255)*alpha;b+=(pixel&255)*alpha;weight+=alpha;}
        if(weight==0)return 0xFF17151D;
        artworkColor=color(0xFF000000|(clamp(r/weight)<<16)|(clamp(g/weight)<<8)|clamp(b/weight));return artworkColor;
    }
    private static int clamp(double value){return Math.max(0,Math.min(255,(int)Math.round(value)));}
}
