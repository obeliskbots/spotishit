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

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.Choreographer;

final class SpicyCanvas extends View implements Choreographer.FrameCallback {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final RenderNode node=new RenderNode("SpicyBackdropCanvas");
    private final Paint paint=new Paint();
    private final Runnable failure;
    private RuntimeShader shader;
    private SpicyArt.Entry current,next;
    private boolean active,playing,failed,queued;
    private long nextFrame;
    private float target=.1f,speed=.1f;
    private long lastFrame,changedAt;
    private int renderWidth=1,renderHeight=1;
    boolean hasImage;
    float time;
    long frames;
    private final Runnable suspend=new Runnable(){public void run(){if(!active)discard();}};

    SpicyCanvas(Context context,Runnable failure){
        super(context);this.failure=failure;setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);setFocusable(false);setClickable(false);node.setUseCompositingLayer(true,null);if(Build.VERSION.SDK_INT>=33){shader=new RuntimeShader(SpicyCanvasShader.source());}else{failed=true;}main.postDelayed(suspend,3000);
    }
    void image(SpicyArt.Entry entry){next=entry;if(active&&!failed)invalidate();}
    void state(boolean visible,boolean playing,float target){
        boolean changed=active!=visible||this.playing!=playing;this.playing=playing;this.target=target;active=visible;
        if(changed&&!failed){Choreographer.getInstance().removeFrameCallback(this);queued=false;nextFrame=0;main.removeCallbacks(suspend);lastFrame=0;if(active)invalidate();else main.postDelayed(suspend,3000);}
    }
    private boolean animating(){return active&&!failed&&hasImage&&(playing||changedAt!=0&&SystemClock.uptimeMillis()-changedAt<700);}
    private void queue(){if(animating()&&!queued){queued=true;long delay=nextFrame==0?0:Math.max(0,(nextFrame-System.nanoTime())/1000000-2);Choreographer.getInstance().postFrameCallbackDelayed(this,delay);}}
    public void doFrame(long frameTime){queued=false;if(!animating())return;boolean highMotion=target>1.05f||(changedAt!=0&&SystemClock.uptimeMillis()-changedAt<700);long period=highMotion?33333333L:50000000L;if(nextFrame==0)nextFrame=frameTime;if(frameTime+500000>=nextFrame){long steps=Math.max(1,(frameTime-nextFrame)/period+1);nextFrame+=steps*period;invalidate();}queue();}
    private static BitmapShader bitmap(Bitmap image){BitmapShader result=new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);if(Build.VERSION.SDK_INT>=33){result.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);}return result;}
    private void inputs(SpicyArt.Entry previous,SpicyArt.Entry current){
        if(Build.VERSION.SDK_INT<33)return;
        shader.setInputBuffer("u_previous",bitmap(previous.blurred));shader.setInputBuffer("u_current",bitmap(current.blurred));shader.setFloatUniform("u_previousSize",previous.blurred.getWidth(),previous.blurred.getHeight());shader.setFloatUniform("u_currentSize",current.blurred.getWidth(),current.blurred.getHeight());
    }
    private void discard(){node.discardDisplayList();paint.setShader(null);shader=null;current=null;hasImage=false;}
    protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){super.onSizeChanged(width,height,oldWidth,oldHeight);float scale=320f/Math.max(1,Math.max(width,height));renderWidth=Math.max(1,Math.round(width*scale));renderHeight=Math.max(1,Math.round(height*scale));node.setPosition(0,0,renderWidth,renderHeight);invalidate();}
    protected void onDraw(Canvas canvas){
        super.onDraw(canvas);if(!active||failed||getWidth()<=0||getHeight()<=0)return;
        if(Build.VERSION.SDK_INT<33)return;
        try{
            long now=SystemClock.uptimeMillis();if(shader==null)shader=new RuntimeShader(SpicyCanvasShader.source());SpicyArt.Entry image=next;
            if(image!=null&&image!=current){inputs(current==null?image:current,image);changedAt=current==null?0:now;current=image;hasImage=true;}
            if(!hasImage)return;
            float dt=lastFrame==0?0:Math.min(.1f,(now-lastFrame)/1000f);lastFrame=now;speed+=(target-speed)*(1-(float)Math.exp(-dt*3));time+=dt*speed;
            shader.setFloatUniform("u_resolution",renderWidth,renderHeight);shader.setFloatUniform("u_time",time);shader.setFloatUniform("u_blend",changedAt==0?1:Math.min(1,(now-changedAt)/700f));paint.setShader(shader);
            RecordingCanvas recording=node.beginRecording();try{recording.drawPaint(paint);}finally{node.endRecording();}
            int saved=canvas.save();canvas.scale((float)getWidth()/renderWidth,(float)getHeight()/renderHeight);canvas.drawRenderNode(node);canvas.restoreToCount(saved);frames++;
            queue();
        }catch(Throwable error){failed=true;active=false;Choreographer.getInstance().removeFrameCallback(this);queued=false;nextFrame=0;main.removeCallbacks(suspend);discard();Log.w("SpicyRenderer","Canvas backdrop unavailable; restoring original renderer",error);main.post(failure);}
    }
    protected void onAttachedToWindow(){super.onAttachedToWindow();if(active&&!failed)invalidate();}
    protected void onDetachedFromWindow(){active=false;Choreographer.getInstance().removeFrameCallback(this);queued=false;nextFrame=0;main.removeCallbacks(suspend);lastFrame=0;time=0;speed=.1f;changedAt=0;discard();super.onDetachedFromWindow();}
    void release(){active=false;failed=true;Choreographer.getInstance().removeFrameCallback(this);queued=false;nextFrame=0;main.removeCallbacks(suspend);discard();}
}
