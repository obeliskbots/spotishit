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
import android.util.Log;
import android.webkit.WebView;
import android.webkit.WebViewRenderProcess;
import java.util.WeakHashMap;
import java.util.HashSet;
import java.util.Set;

/** Framework component for resource web. */
public final class ResourceWeb {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final Object LOCK=new Object();
    private static final WeakHashMap<WebView,Boolean> OWNED=new WeakHashMap<WebView,Boolean>();
    private static final WeakHashMap<WebView,Boolean> FOREIGN=new WeakHashMap<WebView,Boolean>();
    private static final Set<WebViewRenderProcess> RENDERERS=new HashSet<WebViewRenderProcess>();
    public static boolean unused(){synchronized(LOCK){return OWNED.isEmpty()&&FOREIGN.isEmpty();}}
    public static void created(WebView view){synchronized(LOCK){OWNED.put(view,Boolean.TRUE);}MAIN.removeCallbacks(RELEASE);}
    public static void foreign(WebView view){synchronized(LOCK){FOREIGN.put(view,Boolean.TRUE);}MAIN.removeCallbacks(RELEASE);}
    public static void ready(WebView view){
        try{
            WebViewRenderProcess process=view.getWebViewRenderProcess();
            if(process!=null){synchronized(LOCK){RENDERERS.add(process);}}
        }catch(Throwable ignored){}
    }
    public static void released(WebView view){ready(view);synchronized(LOCK){OWNED.remove(view);FOREIGN.remove(view);}schedule();}
    public static void visibility(boolean visible){if(!visible)schedule();}
    private static void schedule(){
        synchronized(LOCK){
            if(!OWNED.isEmpty()||!FOREIGN.isEmpty()||RENDERERS.isEmpty())return;
        }
        MAIN.removeCallbacks(RELEASE);
        MAIN.postDelayed(RELEASE,8000);
    }
    private static final Runnable RELEASE=new Runnable(){public void run(){
        Set<WebViewRenderProcess> processes;
        synchronized(LOCK){
            if(!OWNED.isEmpty()||!FOREIGN.isEmpty()||RENDERERS.isEmpty())return;
            processes=new HashSet<WebViewRenderProcess>(RENDERERS);
            RENDERERS.clear();
        }
        for(WebViewRenderProcess process:processes)try{if(process.terminate())Log.i("SpicyMemory","Unused Chromium renderer released; no live WebView remains");}catch(Throwable error){Log.w("SpicyMemory","Unused renderer release unavailable: "+error.getClass().getSimpleName());}
        // Only schedule background memory reclaim while the app is actually hidden or the screen is off.
        if(!processes.isEmpty()&&!SpicyPerformance.analyze())BackgroundMemory.schedule();
    }};
}
