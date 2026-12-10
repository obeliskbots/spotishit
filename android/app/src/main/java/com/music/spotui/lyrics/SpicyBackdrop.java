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
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.music.spotui.audio.PlaybackVisualizer;
import com.music.spotui.audio.PlaybackVisualizerFrame;
import java.lang.ref.WeakReference;

/** Framework component for spicy backdrop. */
public final class SpicyBackdrop extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final java.util.Set<SpicyBackdrop> ATTACHED=java.util.Collections.newSetFromMap(new java.util.WeakHashMap<SpicyBackdrop,Boolean>());
    private final Handler main=new Handler(Looper.getMainLooper());
    private final TextureView texture;
    private final ImageView preview;
    private final Rect visibleRect=new Rect();
    private final boolean full;
    private SpicyGpu gpu;
    private SpicyCanvas canvas;
    private SpicyArt.Entry current;
    private String address="";
    private boolean attached,playing;
    private long identityAt;
    private static final String[] BANDS={"getBass","getLowMid","getMid","getHighMid","getTreble"};
    public SpicyBackdrop(Context context){this(context,true,false);}
    public SpicyBackdrop(Context context,boolean shaded){this(context,shaded,false);}
    public SpicyBackdrop(Context context,boolean shaded,boolean full){
        super(context);this.full=full;setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);setFocusable(false);setClickable(false);setBackgroundColor(SpicyPalette.seed());
        preview=new ImageView(context);preview.setScaleType(ImageView.ScaleType.CENTER_CROP);ColorMatrix color=new ColorMatrix();color.setSaturation(1.5f);color.postConcat(new ColorMatrix(new float[]{.65f,0,0,0,0,0,.65f,0,0,0,0,0,.65f,0,0,0,0,0,1,0}));preview.setColorFilter(new ColorMatrixColorFilter(color));addView(preview,new LayoutParams(-1,-1));
        texture=new TextureView(context);texture.setOpaque(true);texture.setAlpha(0);texture.setSurfaceTextureListener(this);if(com.music.spotui.desk.Desk.isActive()){}else if(Build.VERSION.SDK_INT>=33){try{canvas=new SpicyCanvas(context,this::fallback);addView(canvas,new LayoutParams(-1,-1));}catch(Throwable error){android.util.Log.w("SpicyRenderer","Canvas backdrop initialization unavailable",error);canvas=null;addView(texture,new LayoutParams(-1,-1));}}else addView(texture,new LayoutParams(-1,-1));
        if(shaded){View shade=new View(context);GradientDrawable gradient=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x30000000,0x00000000,0x20080610,0xB0080610});gradient.setColors(new int[]{0x30000000,0x00000000,0x20080610,0xB0080610},new float[]{0,.34f,.62f,1});shade.setBackground(gradient);addView(shade,new LayoutParams(-1,-1));}
        refresh();
    }
    /**
     * Whether the backdrop moves. It is a slow ambient effect, so it keeps moving when the system
     * animation scale is set to zero (often done only to make a slow phone feel faster), and it
     * stays still while Battery Saver is on.
     */
    static boolean motion(Context context){
        try{android.os.PowerManager power=(android.os.PowerManager)context.getSystemService(Context.POWER_SERVICE);return power==null||!power.isPowerSaveMode();}catch(Throwable ignored){return true;}
    }
    private void fallback(){if(canvas==null)return;canvas.release();removeView(canvas);canvas=null;addView(texture,1,new LayoutParams(-1,-1));}
    private void refresh(){
        final String next=SpicyArt.address();if(next.equals(address))return;address=next;SpicyArt.Entry cached=SpicyArt.cached(next);if(cached!=null){apply(cached);return;}
        final WeakReference<SpicyBackdrop> receiver=new WeakReference<SpicyBackdrop>(this);
        SpicyArt.request(getContext(),next,new SpicyArt.Callback(){public void ready(SpicyArt.Entry entry){SpicyBackdrop view=receiver.get();if(view!=null&&next.equals(view.address)){if(entry!=null)view.apply(entry);else view.address="";}}});
    }
    private void apply(SpicyArt.Entry entry){if(current==entry)return;current=entry;preview.setImageBitmap(entry.blurred);if(gpu!=null)gpu.image(entry);if(canvas!=null)canvas.image(entry);}
    private boolean visible(){return attached&&SpicyPerformance.screenInteractive()&&getWindowVisibility()==VISIBLE&&isShown()&&(full||!SpicyLyrics.fullForeground())&&getGlobalVisibleRect(visibleRect);}
    private final Runnable ticker=new Runnable(){public void run(){if(!attached)return;boolean visible=visible();float target=.1f;if(visible){long now=SystemClock.uptimeMillis();if(now-identityAt>=750){identityAt=now;refresh();}playing=Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"));target=playing?.65f:.1f;
        if(playing)try{PlaybackVisualizerFrame frame=PlaybackVisualizer.INSTANCE.getFrames().getValue();float mean=frame.getBass()+frame.getLowMid()+frame.getMid()+frame.getHighMid()+frame.getTreble();float loudness=20*(float)Math.log10(Math.max(.01f,mean/5));float beat=frame.getBeat();target=Math.max(.65f,Math.min(3,.5f+Math.max(0,(loudness+40)/40)*.7f+(beat>.15?beat*1.5f:0)));}catch(Throwable ignored){}
        }boolean animated=motion(getContext());if(!animated)target=.1f;if(gpu!=null)gpu.state(visible,playing&&animated,target);if(canvas!=null)canvas.state(visible,playing&&animated,target);if(getWindowVisibility()==VISIBLE&&getVisibility()==VISIBLE&&SpicyPerformance.screenInteractive())main.postDelayed(this,com.music.spotui.desk.Desk.backdropInterval(visible?200:650));
    }};
    /**
     * Highest drift speed with lighter effects: the backdrop keeps a slow movement but no longer
     * follows the beat, which keeps the redraw cost close to that of a still picture.
     */

    static void onScreenStateChanged(){
        for(SpicyBackdrop view:new java.util.ArrayList<SpicyBackdrop>(ATTACHED)){
            if(view==null||!view.attached)continue;
            view.main.removeCallbacks(view.ticker);
            view.main.post(view.ticker);
        }
    }
    public void onSurfaceTextureAvailable(SurfaceTexture surface,int width,int height){int[] size=size(width,height);SpicyGpu.FRAME_MS=com.music.spotui.cache.BackgroundBudget.lowEndDevice(getContext())?50:33;gpu=new SpicyGpu(surface,size[0],size[1]);if(current!=null)gpu.image(current);main.removeCallbacks(ticker);main.post(ticker);}
    private static int[] size(int width,int height){float scale=320f/Math.max(1,Math.max(width,height));return new int[]{Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale))};}
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface,int width,int height){int[] size=size(width,height);surface.setDefaultBufferSize(size[0],size[1]);}
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface){if(gpu!=null){gpu.release();gpu=null;}texture.setAlpha(0);covered(false);return true;}
    public void onSurfaceTextureUpdated(SurfaceTexture surface){if(gpu!=null&&gpu.hasImage&&texture.getAlpha()==0){texture.setAlpha(1);covered(true);}}
    /**
     * The rendered backdrop is opaque and fills the view, so while it shows, the still preview and
     * the background colour beneath it are hidden instead of being drawn and then painted over.
     */
    private void covered(boolean covered){preview.setVisibility(covered?INVISIBLE:VISIBLE);if(covered)setBackground(null);else setBackgroundColor(SpicyPalette.seed());}
    protected void onLayout(boolean changed,int left,int top,int right,int bottom){super.onLayout(changed,left,top,right,bottom);if(canvas!=null&&attached){main.removeCallbacks(ticker);main.post(ticker);}}
    protected void onAttachedToWindow(){super.onAttachedToWindow();attached=true;ATTACHED.add(this);main.removeCallbacks(ticker);main.post(ticker);}
    protected void onDetachedFromWindow(){attached=false;ATTACHED.remove(this);main.removeCallbacks(ticker);if(gpu!=null)gpu.state(false,false,.1f);if(canvas!=null)canvas.state(false,false,.1f);super.onDetachedFromWindow();}
    protected void onWindowVisibilityChanged(int visibility){super.onWindowVisibilityChanged(visibility);if(main==null)return;main.removeCallbacks(ticker);if(visibility==VISIBLE&&attached)main.post(ticker);else{if(gpu!=null)gpu.state(false,false,.1f);if(canvas!=null)canvas.state(false,false,.1f);}}
    protected void onVisibilityChanged(View view,int visibility){super.onVisibilityChanged(view,visibility);if(main==null)return;main.removeCallbacks(ticker);if(visibility==VISIBLE&&attached)main.post(ticker);else{if(gpu!=null)gpu.state(false,false,.1f);if(canvas!=null)canvas.state(false,false,.1f);}}
}
