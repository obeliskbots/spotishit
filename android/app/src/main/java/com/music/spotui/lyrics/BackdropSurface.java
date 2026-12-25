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
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.annotation.RequiresApi;

/**
 * Holds the pictures of the backdrop below the window. The system's composer lays them behind the
 * page, so a new one does not make the window draw the cover, the texts and the buttons again, as a
 * picture drawn by a view does. The pictures are small; the composer enlarges them to the view.
 */
@SuppressLint("ViewConstructor")
final class BackdropSurface extends SurfaceView implements SurfaceHolder.Callback {
    /** Draws the pictures. Both methods are called on the main thread. */
    interface Painter {
        /** Pictures of this size go to {@code surface} from now on. The first ones are still covered by the view above. */
        void surfaceReady(Surface surface,int width,int height);
        /** The surface is taken away, for example because the app is hidden. */
        void surfaceGone();
    }

    /**
     * A step of the pictures that the display shows together with the window's next frame. What the
     * window draws is shown at a time that is known when the frame begins. A picture of a surface is
     * shown as soon as it is there, mostly one frame of the display earlier, and the display would show
     * two new pictures instead of one. The step is therefore taken only when no earlier one is left.
     */
    @RequiresApi(33)
    static final class Step {
        /** Time for the system to take the picture before, in milliseconds. */
        private static final long TAKEN_MS=2;
        private static final long LONGEST_WAIT_MS=50;
        private final Handler main=new Handler(Looper.getMainLooper());
        private final Runnable draw;
        private final Choreographer.VsyncCallback frame=this::begin;

        Step(Runnable draw){this.draw=draw;}

        void ask(){Choreographer.getInstance().postVsyncCallback(frame);}

        void cancel(){
            Choreographer.getInstance().removeVsyncCallback(frame);
            main.removeCallbacks(draw);
        }

        private void begin(Choreographer.FrameData data){
            Choreographer.FrameTimeline[] next=data.getFrameTimelines();
            long period=next.length<2?0:next[1].getDeadlineNanos()-next[0].getDeadlineNanos();
            long wait=waitMs(data.getPreferredFrameTimeline().getDeadlineNanos(),period,System.nanoTime());
            if(wait>0)main.postDelayed(draw,wait);else draw.run();
        }

        /** The wait from {@code now} until the system has taken what it shows before the frame that is due at {@code deadline}. */
        static long waitMs(long deadline,long period,long now){
            long wait=(deadline-period-now)/1_000_000+TAKEN_MS;
            return wait>LONGEST_WAIT_MS?0:Math.max(0,wait);
        }
    }

    private final Painter painter;
    private int pictureWidth;
    private int pictureHeight;
    /** The size of the surface, or 0 while there is none. */
    private int surfaceWidth;
    private int surfaceHeight;

    BackdropSurface(Context context,Painter painter){
        super(context);
        this.painter=painter;
        getHolder().setFormat(PixelFormat.RGBX_8888);
        getHolder().addCallback(this);
    }

    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
        super.onSizeChanged(width,height,oldWidth,oldHeight);
        int[] size=SpicyBackdrop.size(width,height);
        pictureWidth=size[0];
        pictureHeight=size[1];
        // The new size of the pictures asks for a layout, which this one is still part of.
        post(()->{
            if(surfaceWidth==pictureWidth&&surfaceHeight==pictureHeight)painter.surfaceReady(getHolder().getSurface(),pictureWidth,pictureHeight);
            else getHolder().setFixedSize(pictureWidth,pictureHeight);
        });
    }

    @Override public void surfaceCreated(SurfaceHolder holder){}

    @Override public void surfaceChanged(SurfaceHolder holder,int format,int width,int height){
        surfaceWidth=width;
        surfaceHeight=height;
        if(width==pictureWidth&&height==pictureHeight)painter.surfaceReady(holder.getSurface(),width,height);
        else painter.surfaceGone();
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder){
        surfaceWidth=0;
        surfaceHeight=0;
        painter.surfaceGone();
    }
}
