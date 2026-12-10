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
import android.content.ContextWrapper;
import android.os.*;
import android.util.*;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import com.music.spotui.audio.PlaybackVisualizer;
import com.music.spotui.audio.PlaybackVisualizerFrame;
import com.music.spotui.di.SongPlayer;
import org.json.*;
import java.io.*;
import java.net.*;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;

/** Framework component for spicy lyrics. */
public final class SpicyLyrics extends FrameLayout {
    
    private static WeakReference<Object> service=new WeakReference<Object>(null);
    private static WeakReference<SpicyLyrics> fullOwner=new WeakReference<SpicyLyrics>(null);
    private static WeakReference<SpicyLyrics> inlineOwner=new WeakReference<SpicyLyrics>(null);
    public static boolean fullForeground(){SpicyLyrics view=fullOwner.get();return view!=null&&view.attached&&view.getWindowVisibility()==VISIBLE&&view.isShown();}
    private final boolean inline,backdrop;
    private final boolean deferInlineRenderer;
    private boolean useNative;
    private final Handler main=new Handler(Looper.getMainLooper());
    private WebView web;
    private LyricsRemote.Frame frame;
    private SpicyNativeLyricsView nativeView;
    private final Bridge bridge=new Bridge();
    private SpicyBackdrop startup;
    private SpicyArt.Entry currentArt;
    private String lastSnapshot="";
    private boolean running;
    private Runnable action;
    private boolean attached,ready,immersive;
    private int generation,savedSystemUi;
    private String title="",artist="",album="",track="",cover="";
    private JSONObject loaded;
    private String lastStatus="Finding your lyrics…";
    private boolean lyricsPending=true,waitingMetadata,deferredLoad;
    private long lastIdentity,lastSkip;
    private long lastLyricRefresh;
    private String scrollTrack="";
    private double scrollTop;
    private boolean manualScroll;
    private static volatile int settingsRevision=1;
    private int appliedSettingsRevision;
    public static void attachService(Object target){service=new WeakReference<Object>(target);if(target instanceof Context)SpicyPerformance.attach((Context)target);}
    public static boolean allowGuard(String id){
        try{java.lang.reflect.Field field=SpicyData.player().getClass().getDeclaredField("currentSource");field.setAccessible(true);if("Downloaded".equals(field.get(null)))return false;}catch(Throwable ignored){}
        boolean allow=id.equals(SpicyData.currentId());if(!allow)Log.i("SpicyPlayback","Discarded stale web retry for "+id);return allow;
    }
    public static View build(Context context,boolean inline,Runnable action,String title,String artist,String album){SpicyLyrics view=new SpicyLyrics(context,inline,false);view.bind(title,artist,album,action);return view;}
    public static View background(Context context){SpicyPerformance.attach(context);return new SpicyBackdrop(context);}
    public static void bind(View view,String title,String artist,String album,Runnable action){if(view instanceof SpicyLyrics)((SpicyLyrics)view).bind(title,artist,album,action);}
    private SpicyLyrics(Context context,boolean small,boolean background){
        super(context);inline=small;backdrop=background;setBackgroundColor(inline?0x00000000:SpicyPalette.seed());
        if(inline)setPadding(dp(16),dp(8),dp(16),dp(24));
        deferInlineRenderer = inline && !com.music.spotui.desk.Desk.isActive()
                && com.music.spotui.cache.BackgroundBudget.lowEndDevice(context);
        useNative = !backdrop && !com.music.spotui.BuildConfig.IS_TV
                && !com.music.spotui.desk.Desk.isActive()
                && com.music.spotui.cache.BackgroundBudget.lowEndDevice(context);
        SpicyPerformance.attach(context);
        if (!deferInlineRenderer) {
            if (useNative) createNative();
            else createWeb();
        }
    }
    private void createNative(){
        try{
            Context context=getContext();ready=false;cover="";lastSnapshot="";
            if(startup==null){startup=new SpicyBackdrop(context,true,!inline);addView(startup,new LayoutParams(-1,-1));}
            startup.setVisibility(VISIBLE);
            nativeView=new SpicyNativeLyricsView(context,inline,bridge);
            if(inline){
                ViewOutlineProvider outline=new ViewOutlineProvider(){public void getOutline(View view,android.graphics.Outline outline){outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),dp(25));}};
                startup.setOutlineProvider(outline);startup.setClipToOutline(true);
            }
            addView(nativeView,new LayoutParams(-1,-1));
            ready=true;
            publishSettings();
            publishLyrics();
            loadCover();
            snapshot();
            if(manualScroll&&track.equals(scrollTrack))nativeView.restoreScroll(scrollTop);
            nativeView.setActive(running);
            Log.i("SpicyMemory","Native low-RAM lyrics view active inline="+inline);
        }catch(Throwable error){
            Log.w("SpicyMemory","Native lyrics unavailable, falling back to web renderer",error);
            if(nativeView!=null){removeView(nativeView);nativeView=null;}
            if(startup!=null){removeView(startup);startup=null;}
            useNative=false;
            createWeb();
        }
    }
    private void createWeb(){
        if(LyricsRemote.available()&&!backdrop){createRemote();return;}
        createLocal();
    }
    private void createRemote(){
        Context context=getContext();ready=false;cover="";lastSnapshot="";
        if(startup==null){startup=new SpicyBackdrop(context,false,!inline);addView(startup,new LayoutParams(-1,-1));}startup.setVisibility(VISIBLE);
        frame=LyricsRemote.open(context,inline,new LyricsRemote.Client(){
            public void ready(){if(frame!=null)pageReady();}
            public void bridge(String method,String text,double number,boolean flag){remoteBridge(method,text,number,flag);}
            public void gone(){remoteGone();}
            public void failed(){LyricsRemote.Frame lost=frame;frame=null;ready=false;if(lost!=null){removeView(lost);lost.close();}if(attached){createLocal();web.onResume();}}
            public WebResourceResponse respond(String url){return resource(url);}
        });
        addView(frame,new LayoutParams(-1,-1));
    }
    private void pageReady(){ready=true;script("window.init("+inline+")");publishSettings();if(backdrop)script("window.backgroundMode()");else publishLyrics();loadCover();snapshot();if(manualScroll&&track.equals(scrollTrack))script("window.restoreScroll("+scrollTop+")");script("window.active("+running+")");firstFrame();}
    private WebResourceResponse resource(String url){if(currentArt!=null&&url.equals(currentArt.url))return new WebResourceResponse("image/jpeg","UTF-8",new ByteArrayInputStream(currentArt.jpeg));WebResourceResponse artwork=SpicyArt.response(url);if(artwork!=null)return artwork;if(SpicyAvatars.allowed(url))return new WebResourceResponse("image/png",null,SpicyAvatars.load(getContext(),url));return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));}
    private void remoteGone(){ready=false;running=false;if(frame!=null){removeView(frame);frame.close();frame=null;}currentArt=null;cover="";lastSnapshot="";main.removeCallbacks(release);main.removeCallbacks(ticker);if(attached)main.postDelayed(ticker,200);Log.i("SpicyMemory","Separate lyric process exit handled without interrupting audio");}
    private void remoteBridge(String method,String text,double number,boolean flag){
        if("setCatalogKey".equals(method))bridge.setCatalogKey(text);
        else if("openCatalogDashboard".equals(method))bridge.openCatalogDashboard();
        else if("saveLyricsSettings".equals(method))bridge.saveLyricsSettings(text);
        else if("rememberScroll".equals(method))bridge.rememberScroll(text,number,flag);
        else if("openProfile".equals(method))bridge.openProfile(text);
        else if("action".equals(method))bridge.action(text,number);
        else if("firstFrame".equals(method)&&ready&&startup!=null)startup.setVisibility(VISIBLE);
    }
    private void createLocal(){
        Context context=getContext();ready=false;cover="";lastSnapshot="";
        if(startup==null){startup=new SpicyBackdrop(context,false,!inline);addView(startup,new LayoutParams(-1,-1));}startup.setVisibility(VISIBLE);
        web=new WebView(context);ResourceWeb.created(web);web.setBackgroundColor(0x00000000);web.setOverScrollMode(OVER_SCROLL_NEVER);web.setVerticalScrollBarEnabled(false);web.setHorizontalScrollBarEnabled(false);
        if(inline){ViewOutlineProvider outline=new ViewOutlineProvider(){public void getOutline(View view,android.graphics.Outline outline){outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),dp(25));}};web.setOutlineProvider(outline);web.setClipToOutline(true);startup.setOutlineProvider(outline);startup.setClipToOutline(true);}
        WebSettings settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(false);settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setBlockNetworkLoads(true);settings.setTextZoom(100);settings.setSupportZoom(false);
        if(backdrop){web.setEnabled(false);web.setFocusable(false);web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);}else web.addJavascriptInterface(new Bridge(),"Spotishit");
        web.setWebViewClient(new WebViewClient(){public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return true;}public void onPageFinished(WebView view,String url){ResourceWeb.ready(view);ready=true;script("window.init("+inline+")");publishSettings();if(backdrop)script("window.backgroundMode()");else publishLyrics();loadCover();snapshot();if(manualScroll&&track.equals(scrollTrack))script("window.restoreScroll("+scrollTop+")");script("window.active("+running+")");firstFrame();}
            public boolean onRenderProcessGone(WebView view,android.webkit.RenderProcessGoneDetail detail){ResourceWeb.released(view);if(view==web){ready=false;running=false;removeView(view);web=null;currentArt=null;cover="";lastSnapshot="";main.removeCallbacks(release);main.removeCallbacks(ticker);if(attached)main.postDelayed(ticker,200);}try{view.destroy();}catch(Throwable ignored){}Log.i("SpicyMemory","Lyric renderer exit handled without interrupting audio");return true;}
            public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){String url=request.getUrl().toString();if(currentArt!=null&&url.equals(currentArt.url))return new WebResourceResponse("image/jpeg","UTF-8",new ByteArrayInputStream(currentArt.jpeg));WebResourceResponse artwork=SpicyArt.response(url);if(artwork!=null)return artwork;if(SpicyAvatars.allowed(url))return new WebResourceResponse("image/png",null,SpicyAvatars.load(getContext(),url));if(url.startsWith("file:///android_asset/spicy/")||url.startsWith("data:"))return null;return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));}
        });
        web.setWebChromeClient(new WebChromeClient(){public boolean onConsoleMessage(ConsoleMessage message){if(message.messageLevel()==ConsoleMessage.MessageLevel.ERROR)Log.w("SpicyRenderer",message.message());return true;}});
        addView(web,new LayoutParams(-1,-1));web.loadUrl("file:///android_asset/spicy/index.html");
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    protected void onMeasure(int w,int h){if(inline)h=MeasureSpec.makeMeasureSpec(dp(360),MeasureSpec.EXACTLY);super.onMeasure(w,h);}
    private void script(String code){code=com.music.spotui.desk.Desk.lyricsScript(this,code);if(ready&&web!=null)web.evaluateJavascript(code,null);else if(ready&&frame!=null)frame.eval(code);}
    private void firstFrame(){script("requestAnimationFrame(function(){requestAnimationFrame(function(){Spotishit.firstFrame()})})");}
    private void bind(String t,String a,String al,Runnable callback){
        action=callback;t=t==null?"":t;a=a==null?"":a;al=al==null?"":al;boolean coherent=SpicyData.displayedReady(t,a);String id=SpicyData.displayedId(t,a);
        if(!title.equals(t)||!artist.equals(a)||!album.equals(al)||!track.equals(id)||waitingMetadata != !coherent){title=t;artist=a;album=al;track=id;waitingMetadata=!coherent;if(!SpicyPerformance.screenInteractive()){generation++;loaded=null;lyricsPending=coherent;deferredLoad=coherent;lastStatus="Finding your lyrics…";return;}if(backdrop)loadCover();else if(coherent)load();else{generation++;loaded=null;lyricsPending=true;lastStatus="Finding your lyrics…";publishLyrics();loadCover();}}
    }
    private void load(){load(false);}
    private void load(boolean retain){if(!SpicyPerformance.screenInteractive()){deferredLoad=true;return;}deferredLoad=false;lastLyricRefresh=SystemClock.uptimeMillis();if(!SpicyData.displayedReady(title,artist)){generation++;loaded=null;waitingMetadata=true;lyricsPending=true;lastStatus="Finding your lyrics…";publishLyrics();return;}final int request=++generation;final String requestedTrack=track;if(!retain)loaded=null;lyricsPending=true;lastStatus="Finding your lyrics…";publishLyrics();
        final WeakReference<SpicyLyrics> receiver=new WeakReference<SpicyLyrics>(this);
        SpicyData.request(getContext(),track,title,artist,album,SpicyData.displayedDuration(title,artist),new SpicyData.Callback(){public void done(JSONObject data,String status,boolean cached){SpicyLyrics view=receiver.get();if(view==null||request!=view.generation)return;if(!SpicyData.displayedReady(view.title,view.artist)||!requestedTrack.equals(SpicyData.displayedId(view.title,view.artist))){view.waitingMetadata=true;return;}view.loaded=data;view.lyricsPending=false;view.lastStatus=status;view.publishLyrics();if(data!=null&&!cached&&data.optBoolean("catalogRemote")){if(view.nativeView!=null)view.nativeView.setCatalogConnectionState("Spicy database connected",true);else view.script("window.catalogConnectionState('Spicy database connected',true)");}else if(status.startsWith("Spicy Lyrics")||status.startsWith("Connect Spicy Lyrics")){if(view.nativeView!=null)view.nativeView.setCatalogConnectionState(status,false);else view.script("window.catalogConnectionState("+JSONObject.quote(status)+",false)");}}});loadCover();
    }
    private void publishLyrics(){
        if(nativeView!=null){nativeView.setLyrics(title,artist,track,loaded,lyricsPending||waitingMetadata,lastStatus);return;}
        try{JSONObject message=new JSONObject().put("title",title).put("artist",artist).put("id",track).put("data",loaded==null?JSONObject.NULL:loaded).put("loading",lyricsPending||waitingMetadata).put("status",lastStatus);script("window.lyrics("+message.toString()+")");}catch(Throwable ignored){}
    }
    private void publishSettings(){try{android.content.SharedPreferences prefs=getContext().getSharedPreferences("settings_prefs",0);JSONObject config=new JSONObject().put("offset",prefs.getInt("spicy_lyrics_offset",0)).put("scrollLead",prefs.getInt("spicy_lyrics_scroll_lead",0)).put("smooth",prefs.getBoolean("spicy_lyrics_smooth_scroll",true)).put("horizontal",prefs.getBoolean("spicy_lyrics_horizontal",false)).put("romanized",prefs.getBoolean("spicy_lyrics_romanized",false)).put("seekCompensation",prefs.getBoolean("spicy_lyrics_seek_compensation",true)).put("catalogConfigured",SpicyCatalog.clientKey(getContext()).startsWith("sl_pk_")).put("catalogShared",SpicyCatalog.usesSharedKey(getContext()));com.music.spotui.stream.Tune.lyrics(config);if(nativeView!=null)nativeView.configure(config);else script("window.configureLyrics("+config.toString()+")");appliedSettingsRevision=settingsRevision;}catch(Throwable ignored){}}
    private void loadCover(){final String address=SpicyArt.address();if(!ready||!address.startsWith("https://"))return;if(address.equals(cover)){if(nativeView!=null&&currentArt!=null&&address.equals(currentArt.address))nativeView.setCover(currentArt);return;}cover=address;
        final WeakReference<SpicyLyrics> receiver=new WeakReference<SpicyLyrics>(this);
        SpicyArt.request(getContext(),address,new SpicyArt.Callback(){public void ready(SpicyArt.Entry entry){SpicyLyrics view=receiver.get();if(view==null||!address.equals(view.cover))return;if(entry==null){view.cover="";return;}view.currentArt=entry;if(view.nativeView!=null)view.nativeView.setCover(entry);else view.script("window.cover("+JSONObject.quote(entry.url)+")");}});
    }
    private void snapshot(){if(!ready)return;try{
        if(appliedSettingsRevision!=settingsRevision)publishSettings();
        if(SystemClock.uptimeMillis()-lastIdentity>700){lastIdentity=SystemClock.uptimeMillis();String t=SpicyData.stateValue("getTitle");if(!t.isEmpty())bind(t,SpicyData.stateValue("getSinger"),SpicyData.stateValue("getAlbum"),action);}
        if(!backdrop&&!lyricsPending&&!waitingMetadata&&SystemClock.uptimeMillis()-lastLyricRefresh>60000&&SpicyData.needsRefresh(loaded))load(true);
        boolean streamed=Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"webPlaybackActive"));
        if(streamed&&!backdrop)SpicyStreamClock.requestSampling();
        long position=SpicyData.playbackPosition(),sampledAt=SystemClock.elapsedRealtime();float speed=streamed?SpicyStreamClock.rate():1;
        if(!SongPlayer.INSTANCE.webPlaybackActive())try{Object parameters=SpicyData.call(SpicyData.call(SpicyData.player(),"getExoPlayer"),"getPlaybackParameters");if(parameters!=null)speed=parameters.getClass().getField("speed").getFloat(parameters);}catch(Throwable ignored){}
        long duration=SpicyData.position("getDuration");boolean isPlaying=Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"));String curId=SpicyData.currentId();
        boolean clockPlaying=streamed&&SpicyStreamClock.clockPlaying(isPlaying);
        if(nativeView!=null){nativeView.setPlayback(position,duration,isPlaying,streamed,clockPlaying,speed,curId,sampledAt,sampledAt);return;}
        JSONArray levels=new JSONArray();float beat=0;
        try{PlaybackVisualizerFrame frame=PlaybackVisualizer.INSTANCE.getFrames().getValue();beat=frame.getBeat();for(float value:new float[]{frame.getBass(),frame.getLowMid(),frame.getMid(),frame.getHighMid(),frame.getTreble()})levels.put(Math.max(0,Math.min(1,(double)value)));}catch(Throwable ignored){}
        JSONObject state=new JSONObject().put("position",position).put("duration",duration).put("playing",isPlaying).put("speed",speed).put("trackId",curId).put("levels",levels).put("beat",Math.max(0,Math.min(1,beat))).put("seed",String.format(java.util.Locale.ROOT,"#%06x",SpicyPalette.seed()&0xFFFFFF));
        if(streamed)state.put("clockPlaying",clockPlaying);
        String serialized=state.toString();if(!serialized.equals(lastSnapshot)){lastSnapshot=serialized;state.put("sampledAt",sampledAt);script("window.playback("+state.toString()+")");}
    }catch(Throwable ignored){}}
    private static final java.util.Set<SpicyLyrics> ATTACHED=java.util.Collections.newSetFromMap(new java.util.WeakHashMap<SpicyLyrics,Boolean>());
    private final android.graphics.Rect visibleRect=new android.graphics.Rect();
    private boolean activeView(){return attached&&SpicyPerformance.screenInteractive()&&getWindowVisibility()==VISIBLE&&isShown()&&(!inline||!fullForeground())&&getGlobalVisibleRect(visibleRect);}
    private final Runnable release=new Runnable(){public void run(){if(activeView()||web==null&&frame==null&&nativeView==null)return;ready=false;running=false;if(nativeView!=null){nativeView.setActive(false);nativeView.releaseTransientMemory();currentArt=null;return;}if(frame!=null){removeView(frame);frame.close();frame=null;currentArt=null;return;}removeView(web);web.removeJavascriptInterface("Spotishit");web.stopLoading();ResourceWeb.released(web);web.destroy();web=null;currentArt=null;}};
    private final Runnable ticker=new Runnable(){public void run(){if(!attached)return;boolean active=activeView();if(active&&web==null&&frame==null&&nativeView==null){if(useNative)createNative();else createWeb();}if(active!=running){running=active;if(nativeView!=null){nativeView.setActive(active);if(active){ready=true;main.removeCallbacks(release);}else main.postDelayed(release,2000);}else{script("window.active("+active+")");if(active){main.removeCallbacks(release);if(web!=null)web.onResume();if(frame!=null)frame.active(true);}else{if(web!=null)web.onPause();if(frame!=null)frame.active(false);main.postDelayed(release,2000);}}}if(active){if(!backdrop&&deferredLoad&&SpicyData.displayedReady(title,artist))load();else if(backdrop&&deferredLoad)loadCover();deferredLoad=false;snapshot();loadCover();}if(getWindowVisibility()==VISIBLE&&isShown()&&SpicyPerformance.screenInteractive())main.postDelayed(this,active&&Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"))?200:600);}};
    static void onScreenStateChanged(){
        for(SpicyLyrics view:new java.util.ArrayList<SpicyLyrics>(ATTACHED)){
            if(view==null||!view.attached)continue;
            view.main.removeCallbacks(view.ticker);
            view.main.post(view.ticker);
        }
    }
    private Activity activity(){Context c=getContext();while(c instanceof ContextWrapper){if(c instanceof Activity)return(Activity)c;c=((ContextWrapper)c).getBaseContext();}return c instanceof Activity?(Activity)c:null;}
    private void fullscreen(boolean value){if(com.music.spotui.desk.Desk.isActive()&&value)return;if(inline||backdrop)return;Activity activity=activity();if(activity==null)return;View decor=activity.getWindow().getDecorView();if(value&&!immersive)savedSystemUi=decor.getSystemUiVisibility();immersive=value;
        if(Build.VERSION.SDK_INT>=30){WindowInsetsController controller=decor.getWindowInsetsController();if(controller!=null){controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);if(value)controller.hide(WindowInsets.Type.systemBars());else controller.show(WindowInsets.Type.systemBars());}}
        else decor.setSystemUiVisibility(value?View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE:savedSystemUi);
        script("window.fullscreenState("+value+")");
    }
    private static void refreshInline(){SpicyLyrics view=inlineOwner.get();if(view!=null&&view.attached){view.main.removeCallbacks(view.ticker);view.ticker.run();}}
    protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        attached = true;
        ATTACHED.add(this);
        if (inline) {
            inlineOwner = new WeakReference<>(this);
        } else {
            fullOwner = new WeakReference<>(this);
            refreshInline();
        }
        main.removeCallbacks(release);
        if (!deferInlineRenderer || activeView()) {
            running = true;
            if (web == null && frame == null && nativeView == null) {
                if (useNative) createNative(); else createWeb();
            }
            if (nativeView != null) {
                ready = true;
                nativeView.setActive(true);
            } else {
                if (web != null) web.onResume();
                if (frame != null) frame.active(true);
                script("window.active(true)");
            }
        } else if (web != null || frame != null || nativeView != null) {
            main.postDelayed(release, 2000);
        }
        main.removeCallbacks(ticker);
        main.post(ticker);
        if (!inline) fullscreen(true);
    }
    protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        com.music.spotui.desk.Desk.lyricsVisibility(this);
        if(nativeView!=null){
            if(visibility!=VISIBLE){
                running=false;nativeView.setActive(false);main.removeCallbacks(release);main.postDelayed(release,2000);
            }else if(attached){
                main.removeCallbacks(release);main.removeCallbacks(ticker);main.post(ticker);
            }
        }
    }
    protected void onVisibilityChanged(View view,int visibility){super.onVisibilityChanged(view,visibility);com.music.spotui.desk.Desk.lyricsVisibility(this);}
    protected void onDetachedFromWindow(){attached=false;ATTACHED.remove(this);if(fullOwner.get()==this){fullOwner.clear();refreshInline();}if(inlineOwner.get()==this)inlineOwner.clear();running=false;main.removeCallbacks(ticker);main.postDelayed(release,com.music.spotui.desk.Desk.releaseDelay(2000));if(immersive)fullscreen(false);if(nativeView!=null){nativeView.setActive(false);}else{script("window.active(false)");if(web!=null)web.onPause();if(frame!=null)frame.active(false);}super.onDetachedFromWindow();}
    /** The current track id shown by this view. */
    public String track() { return track; }

    /** The current track title shown by this view. */
    public String title() { return title; }

    /** The current track artist shown by this view. */
    public String artist() { return artist; }

    /** The hosting view instance. */
    public View hostView() { return this; }

    /** Receives callbacks from the lyrics renderer. */
    public final class Bridge {
        /** The view that owns this bridge. */
        public SpicyLyrics owner() { return SpicyLyrics.this; }

        @JavascriptInterface public void setCatalogKey(final String key){if(key==null||key.length()>512)return;main.post(new Runnable(){public void run(){String value=key.trim();if(!value.isEmpty()&&!value.matches("sl_pk_[A-Za-z0-9_-]{8,480}")){String err="Use a publishable client key beginning with sl_pk_";if(nativeView!=null)nativeView.setCatalogConnectionState(err,false);else script("window.catalogConnectionState('Use a publishable client key beginning with sl_pk_',false)");return;}android.content.SharedPreferences.Editor edit=getContext().getSharedPreferences("settings_prefs",0).edit();if(value.isEmpty())edit.remove("spicy_client_key");else edit.putString("spicy_client_key",value);edit.apply();SpicyData.retry();settingsRevision++;String okMsg=value.isEmpty()?"Shared connection restored. Checking available syncs…":"Own client key saved. Checking available syncs…";if(nativeView!=null)nativeView.setCatalogConnectionState(okMsg,true);else script("window.catalogConnectionState("+JSONObject.quote(okMsg)+",true)");load(true);}});}
        @JavascriptInterface public void openCatalogDashboard(){main.post(new Runnable(){public void run(){try{getContext().startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse("https://developers.spicylyrics.org/catalog/spicy-player")));}catch(Throwable ignored){}}});}
        @JavascriptInterface public long uptime(){return SystemClock.elapsedRealtime();}
        @JavascriptInterface public void firstFrame(){main.post(new Runnable(){public void run(){final WebView target=web;if(target!=null)target.postVisualStateCallback(generation,new WebView.VisualStateCallback(){public void onComplete(long requestId){if(web==target&&ready&&startup!=null)startup.setVisibility(VISIBLE);}});}});}
        @JavascriptInterface public void saveLyricsSettings(final String value){if(value==null||value.length()>2048)return;main.post(new Runnable(){public void run(){try{JSONObject config=new JSONObject(value);getContext().getSharedPreferences("settings_prefs",0).edit().putInt("spicy_lyrics_offset",Math.max(-2000,Math.min(2000,config.optInt("offset")))).putInt("spicy_lyrics_scroll_lead",Math.max(0,Math.min(800,config.optInt("scrollLead",0)))).putBoolean("spicy_lyrics_smooth_scroll",config.optBoolean("smooth",true)).putBoolean("spicy_lyrics_horizontal",config.optBoolean("horizontal")).putBoolean("spicy_lyrics_romanized",config.optBoolean("romanized")).putBoolean("spicy_lyrics_seek_compensation",config.optBoolean("seekCompensation",true)).apply();settingsRevision++;}catch(Throwable ignored){}}});}
        @JavascriptInterface public void rememberScroll(final String id,final double top,final boolean manual){main.post(new Runnable(){public void run(){if(!track.equals(id))return;scrollTrack=id;scrollTop=Math.max(0,top);manualScroll=manual;}});}
        @JavascriptInterface public void openProfile(final String address){if(address==null||!address.matches("https://spicylyrics\\.org/uid/[A-Za-z0-9_-]+"))return;main.post(new Runnable(){public void run(){try{getContext().startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(address)));}catch(Throwable ignored){}}});}
        @JavascriptInterface public void action(final String name,final double value){main.post(new Runnable(){public void run(){try{
            if(name.equals("close")||name.equals("expand")){if(action!=null)action.run();}
            else if(name.equals("fullscreen")){if(action!=null)action.run();}
            else if(name.equals("retry")){SpicyData.retry();load();}
            else if(name.equals("seek")){if(!track.equals(SpicyData.currentId())||waitingMetadata)return;if(SongPlayer.INSTANCE.webPlaybackActive())SpicyStreamClock.invalidate();SongPlayer.INSTANCE.seekTo(Math.max(0L,(long)value));}
            else if(name.equals("play"))SpicyData.call(SpicyData.player(),Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"))?"pause":"play");
            else if(name.equals("next")||name.equals("previous")){if(SystemClock.uptimeMillis()-lastSkip<400)return;lastSkip=SystemClock.uptimeMillis();Object target=service.get();if(target!=null){java.lang.reflect.Method advance=target.getClass().getDeclaredMethod("advance",boolean.class,Integer.class,boolean.class);advance.setAccessible(true);advance.invoke(target,name.equals("next"),null,true);}}
        }catch(Throwable error){Log.w("SpicyPlayback","Control failed: "+error.getClass().getSimpleName());}}});}
    }
}
