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

import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import java.nio.*;

final class SpicyGpu {
    private final HandlerThread thread=new HandlerThread("SpicyGpu");
    private final Handler work;
    private final Surface surface;
    private EGLDisplay display=EGL14.EGL_NO_DISPLAY;
    private EGLContext context=EGL14.EGL_NO_CONTEXT;
    private EGLSurface window=EGL14.EGL_NO_SURFACE;
    private final FloatBuffer vertices=ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final int[] textures=new int[2];
    private final int[] width=new int[1],height=new int[1];
    private int program,position,oldTexture,newTexture,clock,blend,resolution;
    private SpicyArt.Entry current;
    private volatile SpicyArt.Entry next;
    private volatile boolean active,closed,playing;
    private volatile float target=.1f;
    volatile boolean hasImage;
    private long lastFrame,changedAt;
    private float time,speed=.1f;
    SpicyGpu(SurfaceTexture texture,int width,int height){
        texture.setDefaultBufferSize(width,height);surface=new Surface(texture);vertices.put(new float[]{-1,-1,1,-1,-1,1,-1,1,1,-1,1,1}).position(0);thread.start();work=new Handler(thread.getLooper());
        work.post(new Runnable(){public void run(){try{init();draw();work.postDelayed(suspend,3000);}catch(Throwable error){Log.e("SpicyRenderer","GPU initialization failed",error);release();}}});
    }
    void image(SpicyArt.Entry entry){next=entry;if(!closed)work.post(new Runnable(){public void run(){draw();}});}
    void state(boolean visible,boolean playing,float target){boolean changed=active!=visible||this.playing!=playing;this.playing=playing;this.target=target;active=visible;if(changed&&!closed)work.post(new Runnable(){public void run(){work.removeCallbacks(frame);work.removeCallbacks(suspend);lastFrame=0;if(active){if(program==0)init();draw();}else work.postDelayed(suspend,3000);}});}
    /** Frame interval: about 30 frames per second, or 20 on phones with little memory or few cores. */
    static long FRAME_MS=33;
    private final Runnable frame=new Runnable(){public void run(){draw();}};
    private final Runnable suspend=new Runnable(){public void run(){if(!active&&!closed)destroyGl();}};
    private void destroyGl(){if(display==EGL14.EGL_NO_DISPLAY)return;GLES20.glDeleteTextures(2,textures,0);if(program!=0)GLES20.glDeleteProgram(program);EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);if(window!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,window);if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,context);EGL14.eglTerminate(display);EGL14.eglReleaseThread();display=EGL14.EGL_NO_DISPLAY;context=EGL14.EGL_NO_CONTEXT;window=EGL14.EGL_NO_SURFACE;program=0;current=null;hasImage=false;}
    private void init(){
        display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);int[] version=new int[2];if(!EGL14.eglInitialize(display,version,0,version,1))throw new IllegalStateException("EGL initialize");
        int[] attrs={EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,EGL14.EGL_NONE};EGLConfig[] configs=new EGLConfig[1];int[] count=new int[1];EGL14.eglChooseConfig(display,attrs,0,configs,0,1,count,0);if(count[0]==0)throw new IllegalStateException("EGL config");
        context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);window=EGL14.eglCreateWindowSurface(display,configs[0],surface,new int[]{EGL14.EGL_NONE},0);if(!EGL14.eglMakeCurrent(display,window,window,context))throw new IllegalStateException("EGL surface");
        program=GLES20.glCreateProgram();int vertex=shader(GLES20.GL_VERTEX_SHADER,SpicyShaders.VERTEX),fragment=shader(GLES20.GL_FRAGMENT_SHADER,SpicyShaders.FRAGMENT);GLES20.glAttachShader(program,vertex);GLES20.glAttachShader(program,fragment);GLES20.glLinkProgram(program);int[] linked=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,linked,0);if(linked[0]==0)throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));GLES20.glDeleteShader(vertex);GLES20.glDeleteShader(fragment);
        position=GLES20.glGetAttribLocation(program,"a_position");oldTexture=GLES20.glGetUniformLocation(program,"u_previous");newTexture=GLES20.glGetUniformLocation(program,"u_current");clock=GLES20.glGetUniformLocation(program,"u_time");blend=GLES20.glGetUniformLocation(program,"u_blend");resolution=GLES20.glGetUniformLocation(program,"u_resolution");GLES20.glGenTextures(2,textures,0);
        for(int texture:textures){GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);}
    }
    private static int shader(int kind,String source){int shader=GLES20.glCreateShader(kind);GLES20.glShaderSource(shader,source);GLES20.glCompileShader(shader);int[] status=new int[1];GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,status,0);if(status[0]==0)throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));return shader;}
    private void upload(int texture,SpicyArt.Entry image){GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture);GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,image.blurred,0);}
    private void draw(){
        if(closed||program==0)return;work.removeCallbacks(frame);
        try{long now=SystemClock.uptimeMillis();SpicyArt.Entry image=next;if(image!=null&&image!=current){int swap=textures[0];textures[0]=textures[1];textures[1]=swap;upload(textures[1],image);if(current==null){upload(textures[0],image);changedAt=0;}else changedAt=now;current=image;hasImage=true;}
            if(!hasImage)return;
            float dt=lastFrame==0?0:Math.min(.1f,(now-lastFrame)/1000f);lastFrame=now;speed+=(target-speed)*(1-(float)Math.exp(-dt*3));time+=dt*speed;
            EGL14.eglQuerySurface(display,window,EGL14.EGL_WIDTH,width,0);EGL14.eglQuerySurface(display,window,EGL14.EGL_HEIGHT,height,0);GLES20.glViewport(0,0,width[0],height[0]);GLES20.glUseProgram(program);vertices.position(0);GLES20.glVertexAttribPointer(position,2,GLES20.GL_FLOAT,false,0,vertices);GLES20.glEnableVertexAttribArray(position);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textures[0]);GLES20.glUniform1i(oldTexture,0);GLES20.glActiveTexture(GLES20.GL_TEXTURE1);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textures[1]);GLES20.glUniform1i(newTexture,1);GLES20.glUniform1f(clock,time);GLES20.glUniform1f(blend,changedAt==0?1:Math.min(1,(now-changedAt)/700f));GLES20.glUniform2f(resolution,width[0],height[0]);GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,6);EGL14.eglSwapBuffers(display,window);
            if(active&&!closed&&(playing||changedAt!=0&&now-changedAt<700)){boolean highMotion=target>1.05f||(changedAt!=0&&now-changedAt<700);work.postDelayed(frame,highMotion?FRAME_MS:Math.max(FRAME_MS,50L));}
        }catch(Throwable error){if(!closed)Log.e("SpicyRenderer","GPU frame failed",error);release();}
    }
    void release(){if(closed)return;closed=true;active=false;work.removeCallbacksAndMessages(null);work.post(new Runnable(){public void run(){destroyGl();surface.release();current=null;next=null;thread.quitSafely();}});}
}
