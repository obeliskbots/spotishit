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

import android.annotation.SuppressLint;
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
import android.view.Surface;
import android.view.View;
import com.music.spotui.ui.components.BackdropSteps;
import com.music.spotui.ui.components.DecorFrame;
import com.music.spotui.ui.components.FramePace;

/** Made by {@link SpicyBackdrop} from Android 13 on, where a view can draw with a shader of its own. */
@SuppressLint("NewApi")
final class SpicyCanvas extends View implements BackdropSurface.Painter {
    /** How long this view still covers a new surface below the window, so that its first picture is certainly shown by then. */
    private static final long UNCOVER_MS=100;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final RenderNode node=new RenderNode("SpicyBackdropCanvas");
    private final Paint paint=new Paint();
    private final Runnable failure;
    /** Told whether the canvas currently covers the whole view with an opaque picture. */
    interface Coverage{void covered(boolean covered);}
    private final Coverage coverage;
    private boolean reported;
    private RuntimeShader shader;
    private SpicyArt.Entry current,next;
    private boolean active,playing,failed,queued;
    /** Places the frames on the steps that the other animations of the app follow too. */
    private final FramePace pace=new FramePace();
    private final DecorFrame frame=new DecorFrame(this::drawNext);
    /** The surface below the window that the pictures go to while there is one. */
    private Surface surface;
    /** Whether the pictures are seen on that surface. Until then this view, which lies over it, draws them as well. */
    private boolean below;
    private boolean uncovering;
    private final BackdropSurface.Step step=new BackdropSurface.Step(this::step);
    private final Runnable uncover=()->{below=true;invalidate();};
    private float target=.1f,speed=.1f;
    private long lastFrame,changedAt;
    private int renderWidth=1,renderHeight=1;
    boolean hasImage;
    float time;
    long frames;
    private final Runnable suspend=new Runnable(){public void run(){if(!active)discard();}};

    SpicyCanvas(Context context,Runnable failure,Coverage coverage){
        super(context);this.failure=failure;this.coverage=coverage;setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);setFocusable(false);setClickable(false);node.setUseCompositingLayer(true,null);if(Build.VERSION.SDK_INT>=33){shader=new RuntimeShader(SpicyCanvasShader.source());}else{failed=true;}main.postDelayed(suspend,3000);
    }
    void image(SpicyArt.Entry entry){next=entry;if(active&&!failed)refresh();}
    void state(boolean visible,boolean playing,float target){
        boolean changed=active!=visible||this.playing!=playing;this.playing=playing;this.target=target;active=visible;
        if(changed&&!failed){stop();lastFrame=0;if(active)refresh();else main.postDelayed(suspend,3000);}
    }
    /** Shows the picture of this moment. */
    private void refresh(){if(surface==null)invalidate();else step();}
    private boolean animating(){return active&&!failed&&hasImage&&(playing||changedAt!=0&&SystemClock.uptimeMillis()-changedAt<700);}
    /** Takes back whatever was asked for: the next frame and the release of a hidden canvas. */
    private void stop(){frame.cancel();step.cancel();queued=false;pace.restart();main.removeCallbacks(suspend);}
    /** Asks for the next frame: about 30 a second while a beat moves the picture or the cover changes, 20 otherwise. */
    private void queue(){
        if(!animating()||queued)return;
        queued=true;
        long now=SystemClock.uptimeMillis();
        boolean highMotion=target>1.05f||(changedAt!=0&&now-changedAt<700);
        long wait=pace.untilNext(now,highMotion?33:50);
        BackdropSteps.next(now+wait);
        frame.ask(wait);
    }
    private void drawNext(){queued=false;if(!animating())return;if(surface==null)invalidate();else step.ask();}
    /** Moves the picture on and puts it on the surface below the window. */
    private void step(){
        if(!active||failed||surface==null)return;
        try{
            if(!advance())return;
            paintSurface();
            if(!below){
                invalidate();
                if(!uncovering){
                    // A surface takes a new size with the first picture, which is still cut to the size before.
                    paintSurface();
                    uncovering=true;
                    main.postDelayed(uncover,UNCOVER_MS);
                }
            }
            queue();
        }catch(Throwable error){fail(error);}
    }
    private void paintSurface(){
        Canvas canvas=surface.lockHardwareCanvas();
        try{canvas.drawPaint(paint);}finally{surface.unlockCanvasAndPost(canvas);}
    }
    @Override public void surfaceReady(Surface surface,int width,int height){surfaceGone();this.surface=surface;if(active)refresh();}
    /**
     * The view draws the pictures itself again, starting with the one that the surface showed last. When that one was
     * released meanwhile, the views beneath are shown until there is a new one.
     */
    @Override public void surfaceGone(){
        if(surface==null)return;
        surface=null;below=false;uncovering=false;main.removeCallbacks(uncover);step.cancel();queued=false;
        if(hasImage)record();else report(false);
        invalidate();
    }
    private static BitmapShader bitmap(Bitmap image){BitmapShader result=new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);if(Build.VERSION.SDK_INT>=33){result.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);}return result;}
    private void inputs(SpicyArt.Entry previous,SpicyArt.Entry current){
        if(Build.VERSION.SDK_INT<33)return;
        shader.setInputBuffer("u_previous",bitmap(previous.blurred));shader.setInputBuffer("u_current",bitmap(current.blurred));shader.setFloatUniform("u_previousSize",previous.blurred.getWidth(),previous.blurred.getHeight());shader.setFloatUniform("u_currentSize",current.blurred.getWidth(),current.blurred.getHeight());
    }
    private void discard(){node.discardDisplayList();paint.setShader(null);shader=null;current=null;hasImage=false;if(!below)report(false);}
    /**
     * Passes a change of coverage on after the current frame, so views beneath are not changed
     * while this one draws.
     */
    private void report(boolean covered){if(reported==covered)return;reported=covered;main.post(()->{if(reported==covered)coverage.covered(covered);});}
    protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){super.onSizeChanged(width,height,oldWidth,oldHeight);float scale=320f/Math.max(1,Math.max(width,height));renderWidth=Math.max(1,Math.round(width*scale));renderHeight=Math.max(1,Math.round(height*scale));node.setPosition(0,0,renderWidth,renderHeight);surfaceGone();invalidate();}
    protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(below)return;
        if(!active||failed||getWidth()<=0||getHeight()<=0){
            // While paused, the last picture stays on screen until it is discarded, so the views
            // beneath, which are hidden while it covers them, are never seen missing. The system
            // drops the recorded picture of a view that is hidden for a while.
            if(!failed&&hasImage&&getWidth()>0&&getHeight()>0){if(!node.hasDisplayList())record();show(canvas);}
            else report(false);
            return;
        }
        try{
            if(surface==null?!advance():!hasImage)return;
            record();show(canvas);frames++;
            report(true);
            if(surface==null)queue();
        }catch(Throwable error){fail(error);}
    }
    /** Moves the picture on to this moment and returns whether there is one. */
    private boolean advance(){
        if(Build.VERSION.SDK_INT<33)return false;
        long now=SystemClock.uptimeMillis();if(shader==null)shader=new RuntimeShader(SpicyCanvasShader.source());SpicyArt.Entry image=next;
        if(image!=null&&image!=current){inputs(current==null?image:current,image);changedAt=current==null?0:now;current=image;hasImage=true;}
        if(!hasImage)return false;
        float dt=lastFrame==0?0:Math.min(.1f,(now-lastFrame)/1000f);lastFrame=now;speed+=(target-speed)*(1-(float)Math.exp(-dt*3));time+=dt*speed;
        shader.setFloatUniform("u_resolution",renderWidth,renderHeight);shader.setFloatUniform("u_time",time);shader.setFloatUniform("u_blend",changedAt==0?1:Math.min(1,(now-changedAt)/700f));paint.setShader(shader);
        return true;
    }
    private void record(){RecordingCanvas recording=node.beginRecording();try{recording.drawPaint(paint);}finally{node.endRecording();}}
    /** Draws the recorded picture, enlarged to the view. */
    private void show(Canvas canvas){int saved=canvas.save();canvas.scale((float)getWidth()/renderWidth,(float)getHeight()/renderHeight);canvas.drawRenderNode(node);canvas.restoreToCount(saved);}
    private void fail(Throwable error){failed=true;active=false;stop();discard();Log.w("SpicyRenderer","Canvas backdrop unavailable; restoring original renderer",error);main.post(failure);}
    protected void onAttachedToWindow(){super.onAttachedToWindow();if(active&&!failed)refresh();}
    protected void onDetachedFromWindow(){active=false;surfaceGone();stop();lastFrame=0;time=0;speed=.1f;changedAt=0;discard();super.onDetachedFromWindow();}
    void release(){active=false;failed=true;stop();discard();}
}
