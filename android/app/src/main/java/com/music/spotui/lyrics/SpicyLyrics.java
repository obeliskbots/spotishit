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
    private LyricsSurface nativeView;
    private boolean useStudio;
    private LyricsRecording.Fit recording;
    private String recordingKey="";
    private final java.util.ArrayDeque<double[]> clockSamples=new java.util.ArrayDeque<double[]>();
    private String clockTrack="";
    private float clockSpeed=1;
    private final Bridge bridge=new Bridge();
    private SpicyBackdrop startup;
    private SpicyArt.Entry currentArt;
    private String lastSnapshot="";
    private boolean running;
    private Runnable action;
    private boolean attached,ready,immersive;
    /** True while full screen keeps the navigation buttons on screen (two- or three-button navigation). */
    private boolean keepButtons;
    private int generation,savedSystemUi;
    private String title="",artist="",album="",track="",cover="";
    private JSONObject loaded;
    private String lastStatus="Finding your lyrics…";
    private boolean lyricsPending=true,waitingMetadata,deferredLoad;
    private long lastIdentity,lastSkip;
    private long lastLyricRefresh;
    /**
     * Whether the last answer came from a lookup that left a lyrics extension out (while the app
     * was hidden), and the track for which the one immediate lookup in front has been made.
     */
    private boolean incompleteAnswer;
    private String followedUp="";
    private String scrollTrack="";
    private double scrollTop;
    private boolean manualScroll;
    private static volatile int settingsRevision=1;
    private int appliedSettingsRevision;
    /** How long a cover request may stay unanswered before it is made again. */
    private static final long COVER_RETRY_MS=4000;
    private long coverRequestedAt;
    /**
     * Republishes the lyrics settings to every open lyrics view when they change in Settings,
     * so the lyrics follow the new options without being reopened. Held statically because
     * SharedPreferences keeps its listeners only weakly.
     */
    private static android.content.SharedPreferences.OnSharedPreferenceChangeListener settingsListener;
    private static void watchSettings(Context context){
        if(settingsListener!=null)return;
        settingsListener=(prefs,key)->{if(key==null||key.startsWith("spicy_lyrics_"))settingsRevision++;};
        context.getApplicationContext().getSharedPreferences("settings_prefs",0).registerOnSharedPreferenceChangeListener(settingsListener);
    }
    public static void attachService(Object target){service=new WeakReference<Object>(target);if(target instanceof Context)SpicyPerformance.attach((Context)target);}
    public static View build(Context context,boolean inline,Runnable action,String title,String artist,String album){SpicyLyrics view=new SpicyLyrics(context,inline,false);view.bind(title,artist,album,action);return view;}
    /** True when the Compose lyrics studio is the chosen lyrics style (the default). */
    public static boolean studioStyle(Context context){return !"classic".equals(context.getSharedPreferences("settings_prefs",0).getString("spicy_lyrics_style","studio"));}
    public static View background(Context context){SpicyPerformance.attach(context);return new SpicyBackdrop(context);}
    public static void bind(View view,String title,String artist,String album,Runnable action){if(view instanceof SpicyLyrics)((SpicyLyrics)view).bind(title,artist,album,action);}
    private SpicyLyrics(Context context,boolean small,boolean background){
        super(context);inline=small;backdrop=background;setBackgroundColor(inline?0x00000000:SpicyPalette.seed());
        if(inline)setPadding(dp(16),dp(8),dp(16),dp(24));
        deferInlineRenderer = inline
                && com.music.spotui.cache.BackgroundBudget.lowEndDevice(context);
        useStudio = !backdrop && !com.music.spotui.BuildConfig.IS_TV
                && studioStyle(context);
        useNative = useStudio || !backdrop && !com.music.spotui.BuildConfig.IS_TV
                && com.music.spotui.cache.BackgroundBudget.lowEndDevice(context);
        SpicyPerformance.attach(context);
        watchSettings(context);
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
            nativeView=useStudio?new com.music.spotui.lyrics.studio.StudioLyricsView(context,inline,bridge):new SpicyNativeLyricsView(context,inline,bridge);
            if(inline){
                ViewOutlineProvider outline=new ViewOutlineProvider(){public void getOutline(View view,android.graphics.Outline outline){outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),dp(25));}};
                startup.setOutlineProvider(outline);startup.setClipToOutline(true);
            }
            addView(nativeView.view(),new LayoutParams(-1,-1));
            ready=true;
            publishSettings();
            publishLyrics();
            loadCover();
            snapshot();
            if(manualScroll&&track.equals(scrollTrack))nativeView.restoreScroll(scrollTop);
            nativeView.setActive(running);
            if(immersive)updateButtonSpace();
            Log.i("SpicyMemory",(useStudio?"Lyrics studio":"Native low-RAM lyrics view")+" active inline="+inline);
        }catch(Throwable error){
            Log.w("SpicyMemory","Native lyrics unavailable, falling back to web renderer",error);
            if(nativeView!=null){removeView(nativeView.view());nativeView=null;}
            useStudio=false;
            if(startup!=null){removeView(startup);startup=null;}
            useNative=false;
            createWeb();
        }
    }
    private void createWeb(){
        if(LyricsRemote.available()&&!backdrop){createRemote();}
        else createLocal();
        if(immersive)updateButtonSpace();
    }
    private void createRemote(){
        Context context=getContext();ready=false;cover="";lastSnapshot="";
        com.music.spotui.ui.components.InWindowSheets.addListener(SHEETS);
        if(startup==null){startup=new SpicyBackdrop(context,false,!inline);addView(startup,new LayoutParams(-1,-1));}startup.setVisibility(VISIBLE);
        frame=LyricsRemote.open(context,inline,new LyricsRemote.Client(){
            public void ready(){if(frame!=null)pageReady();}
            public void bridge(String method,String text,double number,boolean flag){remoteBridge(method,text,number,flag);}
            public void gone(){remoteGone();}
            public void failed(){LyricsRemote.Frame lost=frame;frame=null;ready=false;if(lost!=null){removeView(lost);lost.close();}if(attached){createLocal();web.onResume();}}
            public WebResourceResponse respond(String url){return resource(url);}
        });
        // A surface created while an in-window sheet is open starts hidden, as the ticker would leave it.
        if(com.music.spotui.ui.components.InWindowSheets.isOpen())frame.hideForSheet(true);
        addView(frame,new LayoutParams(-1,-1));
    }
    private void pageReady(){ready=true;script("window.init("+inline+")");publishSettings();if(backdrop)script("window.backgroundMode()");else publishLyrics();loadCover();snapshot();if(manualScroll&&track.equals(scrollTrack))script("window.restoreScroll("+scrollTop+")");script("window.active("+(running&&!sheetHidden())+")");firstFrame();}
    /** Whether the remote lyrics surface is hidden because an in-window sheet is open. */
    private boolean sheetHidden(){return frame!=null&&frame.sheetHidden;}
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
    /** Restarts the frame ticker when this view becomes visible, and runs it once more and stops it when hidden. */
    private void visibilityChanged(){
        if(!attached)return;
        main.removeCallbacks(ticker);
        if(getWindowVisibility()==VISIBLE&&isShown())main.post(ticker);
        else{ticker.run();main.removeCallbacks(ticker);}
    }
    /**
     * Adjusts the page start-up script for the TV lyrics stage. That stage draws its own
     * background and artwork, and lyrics are read from across the room, so a full-screen view it
     * owns uses the page's wide layout with a larger base size (the user's lyric size setting
     * still scales it). The remote never focuses elements inside the lyrics, so the browser's
     * keyboard focus ring is hidden. Other views get the script unchanged.
     */
    private String tvScript(String code){
        if(!code.startsWith("window.init(")||!com.music.spotui.ui.tv.TvLyricsBridge.owns(this))return code;
        if(!inline){setBackgroundColor(0);if(startup!=null)startup.setAlpha(0f);}
        return code+";window.desktopMode(true,false);document.documentElement.style.setProperty('--lyric-size','clamp(32px,6.4vw,64px)')"
            +";if(!document.getElementById('tv-no-focus-ring')){var s=document.createElement('style');s.id='tv-no-focus-ring';"
            +"s.textContent='*:focus,*:focus-visible{outline:none!important;box-shadow:none!important}';document.head.append(s)}";
    }
    private void script(String code){code=tvScript(code);if(ready&&web!=null)web.evaluateJavascript(code,null);else if(ready&&frame!=null)frame.eval(code);}
    private void firstFrame(){script("requestAnimationFrame(function(){requestAnimationFrame(function(){Spotishit.firstFrame()})})");}
    private void bind(String t,String a,String al,Runnable callback){
        action=callback;t=t==null?"":t;a=a==null?"":a;al=al==null?"":al;boolean coherent=SpicyData.displayedReady(t,a);String id=SpicyData.displayedId(t,a);
        if(!title.equals(t)||!artist.equals(a)||!album.equals(al)||!track.equals(id)||waitingMetadata != !coherent){title=t;artist=a;album=al;track=id;waitingMetadata=!coherent;if(!SpicyPerformance.screenInteractive()){generation++;loaded=null;lyricsPending=coherent;deferredLoad=coherent;lastStatus="Finding your lyrics…";return;}if(backdrop)loadCover();else if(coherent)load();else{generation++;loaded=null;lyricsPending=true;lastStatus="Finding your lyrics…";publishLyrics();loadCover();}}
    }
    private void load(){load(false);}
    private void load(boolean retain){if(!SpicyPerformance.screenInteractive()){deferredLoad=true;return;}deferredLoad=false;lastLyricRefresh=SystemClock.uptimeMillis();if(!SpicyData.displayedReady(title,artist)){generation++;loaded=null;waitingMetadata=true;lyricsPending=true;lastStatus="Finding your lyrics…";publishLyrics();return;}final int request=++generation;final String requestedTrack=track;if(!retain)loaded=null;lyricsPending=true;incompleteAnswer=false;lastStatus="Finding your lyrics…";publishLyrics();
        WeakReference<SpicyLyrics> receiver = new WeakReference<>(this);
        SpicyData.request(getContext(), track, title, artist, album, SpicyData.displayedDuration(title, artist),
                new SpicyData.Callback() { public void done(JSONObject data, String status, boolean cached) { done(data, status, cached, false); }
                // Saved lyrics are shown while the lookup runs; only its own answer can be incomplete.
                public void preview(JSONObject data, boolean incomplete) { done(data, "", true, false); }
                public void done(JSONObject data, String status, boolean cached, boolean incomplete) {
                    SpicyLyrics view = receiver.get();
                    if (view == null || request != view.generation) return;
                    if (!SpicyData.displayedReady(view.title, view.artist)
                            || !requestedTrack.equals(SpicyData.displayedId(view.title, view.artist))) {
                        view.waitingMetadata = true;
                        return;
                    }
                    view.loaded = data;
                    view.incompleteAnswer = incomplete;
                    view.lyricsPending = false;
                    view.lastStatus = status;
                    view.publishLyrics();
                    view.requestTranslation();
                    if (data != null && !cached && data.optBoolean("catalogRemote")) {
                        view.showCatalogStatus("Spicy database connected", true);
                    } else if (status.startsWith("Spicy Lyrics")) {
                        view.showCatalogStatus(status, false);
                    }
                }});
        loadCover();
    }

    private void showCatalogStatus(String status, boolean connected) {
        if (nativeView != null) nativeView.setCatalogConnectionState(status, connected);
        else script("window.catalogConnectionState(" + JSONObject.quote(status) + "," + connected + ")");
    }
    /**
     * The lyrics as shown: the loaded file with the listener's timing for this song added, the
     * automatic timing check undone when the listener turned it off, and the move measured for
     * the playing recording applied. A "timingInfo" entry tells the renderer what was done.
     */
    private JSONObject shownLyrics(){
        if(loaded==null)return null;
        try{
            boolean auto=getContext().getSharedPreferences("settings_prefs",0).getBoolean("spicy_lyrics_auto_timing",true);
            JSONObject check=loaded.optJSONObject("timingCheck");
            double slope=1,intercept=0;
            if(!auto&&check!=null&&check.optBoolean("applied")){double a=check.optDouble("slope",1),b=check.optDouble("interceptMs",check.optDouble("offsetMs",0));if(a>0.5&&a<2){slope=1/a;intercept=-b/a;}}
            LyricsRecording.Fit fit=recording;
            long recordingShift=0;
            if(auto&&fit!=null&&"aligned".equals(fit.state)){intercept=fit.slope*intercept+fit.interceptMs;slope=fit.slope*slope;recordingShift=Math.round(fit.interceptMs);}
            int offset=LyricsTrackOffsets.get(getContext(),track);
            intercept+=offset;
            JSONObject shown=LyricsTiming.transformed(loaded,slope,intercept);
            JSONObject info=new JSONObject().put("trackOffsetMs",offset).put("autoApplied",auto&&check!=null&&check.optBoolean("applied"))
                    .put("autoChecked",check!=null&&check.optBoolean("checked")).put("autoReference",check==null?"":check.optString("reference"))
                    .put("autoOffsetMs",check==null?0:check.optLong("offsetMs")).put("recording",fit==null?"":fit.state)
                    .put("recordingDeltaMs",fit==null?0:fit.deltaMs).put("recordingShiftMs",recordingShift);
            shown.put("timingInfo",info);
            JSONObject translated=LyricsTranslator.shown(getContext(),translationKey(),shown);
            return translated==null?shown:translated;
        }catch(Throwable error){return loaded;}
    }
    /** The key a machine translation of the shown lyrics is stored under. */
    private String translationKey(){return track.isEmpty()?(title+"|"+artist).toLowerCase(java.util.Locale.ROOT):track;}
    private String translationSignature="";
    /**
     * Asks for a machine translation of the loaded lyrics when translation is on and the file
     * has none in the chosen language; the lyrics are shown again when it arrives.
     */
    private void requestTranslation(){
        if(loaded==null)return;
        final int request=generation;
        WeakReference<SpicyLyrics> receiver=new WeakReference<>(this);
        LyricsTranslator.ensure(getContext(),translationKey(),loaded,()->{SpicyLyrics view=receiver.get();if(view!=null&&view.generation==request)view.publishLyrics();});
    }
    private void publishLyrics(){
        JSONObject shown=shownLyrics();
        if(nativeView!=null){nativeView.setLyrics(title,artist,track,shown,lyricsPending||waitingMetadata,lastStatus);return;}
        try{JSONObject message=new JSONObject().put("title",title).put("artist",artist).put("id",track).put("data",shown==null?JSONObject.NULL:shown).put("loading",lyricsPending||waitingMetadata).put("status",lastStatus);script("window.lyrics("+message.toString()+")");}catch(Throwable ignored){}
    }
    private void publishSettings(){try{android.content.SharedPreferences prefs=getContext().getSharedPreferences("settings_prefs",0);JSONObject config=new JSONObject().put("offset",prefs.getInt("spicy_lyrics_offset",0)).put("scrollLead",prefs.getInt("spicy_lyrics_scroll_lead",0)).put("smooth",prefs.getBoolean("spicy_lyrics_smooth_scroll",true)).put("horizontal",prefs.getBoolean("spicy_lyrics_horizontal",false)).put("romanized",prefs.getBoolean("spicy_lyrics_romanized",false)).put("seekCompensation",prefs.getBoolean("spicy_lyrics_seek_compensation",true)).put("catalogConfigured",SpicyCatalog.clientKey(getContext()).startsWith("sl_pk_")).put("catalogShared",SpicyCatalog.usesSharedKey(getContext())).put("translate",LyricsTranslator.enabled(getContext())).put("translate_online",LyricsTranslator.onlineAllowed(getContext())).put("translate_to",LyricsTranslator.storedTarget(getContext()));com.music.spotui.stream.Tune.lyrics(config);config.put("lightEffects",com.music.spotui.cache.BackgroundBudget.lowEndDevice(getContext()));if(nativeView!=null){nativeView.configure(config);studioBackdrop(config);}else script("window.configureLyrics("+config.toString()+")");appliedSettingsRevision=settingsRevision;String signature=LyricsTranslator.signature(getContext());if(!signature.equals(translationSignature)){boolean first=translationSignature.isEmpty();translationSignature=signature;if(!first&&loaded!=null){publishLyrics();requestTranslation();}}}catch(Throwable ignored){}}
    /**
     * Loads the playing song's cover for the renderer. While a request for the same address is
     * outstanding nothing is repeated; when the artwork was never delivered (a failed download,
     * or the renderer released it while the screen was off) it is asked for again after a few
     * seconds, so the cover does not stay empty for the rest of the song.
     */
    /**
     * The Studio draws its own background when the listener picks the blurred cover, a dark or
     * a black background; the animated backdrop under it is then hidden, which also stops its
     * rendering.
     */
    private void studioBackdrop(JSONObject config){
        if(!useStudio||startup==null)return;
        boolean own=config.optInt("background",0)!=0;
        startup.setVisibility(own?GONE:VISIBLE);
    }
    private void loadCover(){final String address=SpicyArt.address();if(!ready||!address.startsWith("https://"))return;if(address.equals(cover)){if(currentArt!=null&&address.equals(currentArt.address)){if(nativeView!=null)nativeView.setCover(currentArt);return;}if(SystemClock.uptimeMillis()-coverRequestedAt<COVER_RETRY_MS)return;}cover=address;coverRequestedAt=SystemClock.uptimeMillis();
        final WeakReference<SpicyLyrics> receiver=new WeakReference<SpicyLyrics>(this);
        SpicyArt.request(getContext(),address,new SpicyArt.Callback(){public void ready(SpicyArt.Entry entry){SpicyLyrics view=receiver.get();if(view==null||!address.equals(view.cover))return;if(entry==null){view.cover="";return;}view.currentArt=entry;if(view.nativeView!=null)view.nativeView.setCover(entry);else view.script("window.cover("+JSONObject.quote(entry.url)+")");}});
    }
    private void snapshot(){if(!ready)return;try{
        if(appliedSettingsRevision!=settingsRevision)publishSettings();
        if(SystemClock.uptimeMillis()-lastIdentity>700){lastIdentity=SystemClock.uptimeMillis();String t=SpicyData.stateValue("getTitle");if(!t.isEmpty())bind(t,SpicyData.stateValue("getSinger"),SpicyData.stateValue("getAlbum"),action);}
        if(!track.equals(recordingKey.split("\\|",2)[0])){recording=null;}
        // An incomplete answer is looked up once more at once while the view is in front, and
        // then no more often than every 60 s, like any lyrics due for a refresh.
        String shownKey=track+"|"+title+"|"+artist;
        if(!backdrop&&!lyricsPending&&!waitingMetadata&&incompleteAnswer&&!shownKey.equals(followedUp)&&SpicyPerformance.analyze()){followedUp=shownKey;load(true);}
        else if(!backdrop&&!lyricsPending&&!waitingMetadata&&SystemClock.uptimeMillis()-lastLyricRefresh>60000&&(SpicyData.needsRefresh(loaded)||incompleteAnswer&&SpicyPerformance.analyze()))load(true);
        boolean streamed=Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"webPlaybackActive"));
        if(streamed&&!backdrop)SpicyStreamClock.requestSampling();
        long position=SpicyData.playbackPosition(),sampledAt=SystemClock.elapsedRealtime();float speed=streamed?SpicyStreamClock.rate():SongPlayer.INSTANCE.getPlaybackSpeed();
        if(!SongPlayer.INSTANCE.webPlaybackActive())try{Object parameters=SpicyData.call(SpicyData.call(SpicyData.player(),"getExoPlayer"),"getPlaybackParameters");if(parameters!=null)speed=parameters.getClass().getField("speed").getFloat(parameters);}catch(Throwable ignored){}
        long duration=SpicyData.position("getDuration");boolean isPlaying=Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"));String curId=SpicyData.currentId();
        boolean clockPlaying=streamed&&SpicyStreamClock.clockPlaying(isPlaying);
        if(!streamed)position=smoothPosition(position,sampledAt,isPlaying,curId,speed);
        if(!backdrop)checkRecording(duration,curId);
        if(nativeView!=null){nativeView.setPlayback(position,duration,isPlaying,streamed,clockPlaying,speed,curId,sampledAt,sampledAt);return;}
        JSONArray levels=new JSONArray();float beat=0;
        try{PlaybackVisualizerFrame frame=PlaybackVisualizer.INSTANCE.getFrames().getValue();beat=frame.getBeat();for(float value:new float[]{frame.getBass(),frame.getLowMid(),frame.getMid(),frame.getHighMid(),frame.getTreble()})levels.put(Math.max(0,Math.min(1,(double)value)));}catch(Throwable ignored){}
        JSONObject state=new JSONObject().put("position",position).put("duration",duration).put("playing",isPlaying).put("speed",speed).put("trackId",curId).put("levels",levels).put("beat",Math.max(0,Math.min(1,beat))).put("seed",String.format(java.util.Locale.ROOT,"#%06x",SpicyPalette.seed()&0xFFFFFF));
        if(streamed)state.put("clockPlaying",clockPlaying);
        String serialized=state.toString();if(!serialized.equals(lastSnapshot)){lastSnapshot=serialized;state.put("sampledAt",sampledAt);script("window.playback("+state.toString()+")");}
    }catch(Throwable ignored){}}
    /**
     * The player's position with the steps of audio offload removed. With offload the player
     * reports its position in steps of about a quarter second, always at or behind the true
     * position, so the largest (reading - speed x time) of the last two seconds is the closest
     * estimate. A reading well behind it (a seek back or a stall), a new track, a new speed or a
     * pause starts over. The result is never more than 350 ms ahead of the reading.
     */
    private long smoothPosition(long reported,long now,boolean playing,String id,float speed){
        if(!playing||!id.equals(clockTrack)||Math.abs(speed-clockSpeed)>0.001f){clockSamples.clear();clockTrack=id;clockSpeed=speed;if(!playing)return reported;}
        double offset=reported-(double)speed*now,best=Double.NEGATIVE_INFINITY;
        for(double[] sample:clockSamples)best=Math.max(best,sample[1]);
        if(best!=Double.NEGATIVE_INFINITY&&offset<best-400)clockSamples.clear();
        clockSamples.addLast(new double[]{now,offset});
        while(clockSamples.size()>1&&now-clockSamples.peekFirst()[0]>2000)clockSamples.removeFirst();
        best=Double.NEGATIVE_INFINITY;for(double[] sample:clockSamples)best=Math.max(best,sample[1]);
        long estimate=(long)(best+(double)speed*now);
        return Math.max(reported,Math.min(reported+350,estimate));
    }
    /** Starts the check of the lyrics against the playing recording once per track and length. */
    private void checkRecording(long duration,String curId){
        if(loaded==null||lyricsPending||waitingMetadata||duration<5000||!track.equals(curId)||track.isEmpty())return;
        String key=track+"|"+duration/1000+"|"+loaded.optString("source")+"|"+loaded.optLong("savedAt");
        if(key.equals(recordingKey))return;
        recordingKey=key;
        recording=null;
        final String requested=track;final JSONObject data=loaded;
        LyricsRecording.check(track,title,artist,album,SpicyData.displayedDuration(title,artist),duration,data,fit->{
            if(!requested.equals(track)||data!=loaded)return;
            boolean changed=recording==null||!recording.state.equals(fit.state)||recording.interceptMs!=fit.interceptMs;
            recording=fit;
            if(changed&&!"match".equals(fit.state)&&!fit.state.isEmpty())publishLyrics();
        });
    }
    private static final java.util.Set<SpicyLyrics> ATTACHED=java.util.Collections.newSetFromMap(new java.util.WeakHashMap<SpicyLyrics,Boolean>());
    private final android.graphics.Rect visibleRect=new android.graphics.Rect();
    private boolean activeView(){return attached&&SpicyPerformance.screenInteractive()&&getWindowVisibility()==VISIBLE&&isShown()&&(!inline||!coveredByFull())&&getGlobalVisibleRect(visibleRect);}
    private final Runnable release=new Runnable(){public void run(){if(activeView()||web==null&&frame==null&&nativeView==null)return;ready=false;running=false;if(nativeView!=null){nativeView.setActive(false);nativeView.releaseTransientMemory();currentArt=null;cover="";return;}if(frame!=null){removeView(frame);frame.close();frame=null;currentArt=null;return;}removeView(web);web.removeJavascriptInterface("Spotishit");web.stopLoading();ResourceWeb.released(web);web.destroy();web=null;currentArt=null;}};
    /**
     * Whether the full-screen lyrics currently cover this inline view. On a phone the full-screen
     * view is opaque and drawn over the whole Now Playing screen, so while it shows, the inline
     * view's children are hidden: the renderer then drops the drawing buffers they hold. They are
     * shown again as soon as the full-screen view closes (see {@link #refreshInline()}). Layouts
     * that show both views side by side, such as the large-screen layout, keep the inline view
     * visible (see {@link #coveredByFull()}). A child whose visibility was changed by other code
     * in the meantime keeps that visibility, and the remote lyrics surface is left alone because
     * it already hides itself while inactive.
     */
    private boolean covered;
    /**
     * True when the full-screen lyrics view is shown in the same window. It covers the whole
     * window, so nothing of this inline view can be seen, also before it is measured and wherever
     * the inline card was scrolled.
     */
    private boolean coveredByFull(){
        SpicyLyrics full=fullOwner.get();
        return full!=null&&fullForeground()&&full.getWindowToken()==getWindowToken();
    }
    private final java.util.ArrayList<View> coveredChildren=new java.util.ArrayList<View>();
    private void cover(boolean value){if(covered==value)return;covered=value;coverChildren(this,value,coveredChildren);}
    /**
     * Hides the visible children of {@code parent} other than surfaces and records them in
     * {@code hidden} ({@code value} true), or shows again the recorded children that are still
     * in {@code parent} and still hidden ({@code value} false) and clears the record.
     */
    static void coverChildren(ViewGroup parent,boolean value,java.util.List<View> hidden){
        if(value){for(int i=0;i<parent.getChildCount();i++){View child=parent.getChildAt(i);if(child.getVisibility()==VISIBLE&&!(child instanceof android.view.SurfaceView)){child.setVisibility(INVISIBLE);hidden.add(child);}}}
        else{for(View child:hidden)if(child.getParent()==parent&&child.getVisibility()==INVISIBLE)child.setVisibility(VISIBLE);hidden.clear();}
    }
    /** The keep-screen-on choice, as read at {@link #awakeRevision} of the lyrics settings. */
    private int awakeMode=com.music.spotui.lyrics.studio.StudioPrefs.AWAKE_PLAYING;
    private int awakeRevision;
    /**
     * Keeps the screen on while this full-screen lyrics view is shown, as chosen in the lyrics
     * settings: never, while music plays, or always. It sets the view's keep-screen-on flag, which
     * the window applies only while the view is attached and visible, so the screen can turn off
     * again as soon as the lyrics close or the app is hidden. With "While playing" the flag
     * follows the player on every tick, so a paused song lets the screen time out as usual. The
     * inline card and the backdrop never keep the screen on.
     */
    private void applyAwake(){
        if(inline||backdrop)return;
        if(awakeRevision!=settingsRevision){
            awakeRevision=settingsRevision;
            try{awakeMode=com.music.spotui.lyrics.studio.StudioPrefs.awakeMode(getContext().getSharedPreferences("settings_prefs",0));}catch(Throwable ignored){}
        }
        // "While playing" also lets the display sleep on battery saver, on a low battery and after a
        // long time without a touch (power.ScreenAwake); "Always" is the listener's explicit choice.
        boolean on=attached&&(awakeMode==com.music.spotui.lyrics.studio.StudioPrefs.AWAKE_ALWAYS
                ||awakeMode==com.music.spotui.lyrics.studio.StudioPrefs.AWAKE_PLAYING&&Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"))
                &&com.music.spotui.power.ScreenAwake.whilePlaying(getContext()));
        if(getKeepScreenOn()!=on)setKeepScreenOn(on);
    }
    private final Runnable ticker=new Runnable(){public void run(){if(!attached)return;applyAwake();if(inline)cover(coveredByFull());boolean active=activeView();if(active&&web==null&&frame==null&&nativeView==null){if(useNative)createNative();else createWeb();}boolean sheet=frame!=null&&com.music.spotui.ui.components.InWindowSheets.isOpen();if(sheet&&!frame.sheetHidden){script("window.active(false)");frame.hideForSheet(true);}if(active!=running){running=active;if(nativeView!=null){nativeView.setActive(active);if(active){ready=true;main.removeCallbacks(release);}else main.postDelayed(release,2000);}else{script("window.active("+(active&&!sheetHidden())+")");if(active){main.removeCallbacks(release);if(web!=null)web.onResume();if(frame!=null)frame.active(true);}else{if(web!=null)web.onPause();if(frame!=null)frame.active(false);main.postDelayed(release,2000);}}}if(frame!=null&&!sheet&&frame.sheetHidden){frame.hideForSheet(false);if(active)script("window.active(true)");}boolean live=active&&!sheetHidden();if(live){if(!backdrop&&deferredLoad&&SpicyData.displayedReady(title,artist))load();else if(backdrop&&deferredLoad)loadCover();deferredLoad=false;snapshot();loadCover();}if(getWindowVisibility()==VISIBLE&&isShown()&&SpicyPerformance.screenInteractive())main.postDelayed(this,live&&Boolean.TRUE.equals(SpicyData.call(SpicyData.player(),"isPlaying"))?200:600);}};
    /**
     * Runs the ticker of every view that shows the remote lyrics surface as soon as the first
     * in-window sheet opens or the last one closes. That surface is drawn above the app's window,
     * so the ticker hides it before the sheet's first frame and shows it again afterwards.
     */
    private static final Runnable SHEETS=()->{for(SpicyLyrics view:new java.util.ArrayList<SpicyLyrics>(ATTACHED)){if(view!=null&&view.attached&&view.frame!=null){view.main.removeCallbacks(view.ticker);view.ticker.run();}}};
    static void onScreenStateChanged(){
        for(SpicyLyrics view:new java.util.ArrayList<SpicyLyrics>(ATTACHED)){
            if(view==null||!view.attached)continue;
            view.main.removeCallbacks(view.ticker);
            view.main.post(view.ticker);
        }
    }
    private Activity activity(){Context c=getContext();while(c instanceof ContextWrapper){if(c instanceof Activity)return(Activity)c;c=((ContextWrapper)c).getBaseContext();}return c instanceof Activity?(Activity)c:null;}
    /**
     * Shows the lyrics full screen or returns to the normal window. With gesture navigation both
     * system bars are hidden and a swipe brings them back. With two- or three-button navigation
     * only the status bar is hidden: the buttons stay where the listener expects them, the lyrics
     * background still reaches the screen edge behind them, and the renderer keeps its controls
     * above them (see updateButtonSpace).
     */
    private void fullscreen(boolean value){if(inline||backdrop)return;Activity activity=activity();if(activity==null)return;View decor=activity.getWindow().getDecorView();if(value&&!immersive){savedSystemUi=decor.getSystemUiVisibility();keepButtons=buttonNavigation(decor);}immersive=value;
        if(Build.VERSION.SDK_INT>=30){WindowInsetsController controller=decor.getWindowInsetsController();if(controller!=null){controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);if(value){controller.hide(keepButtons?WindowInsets.Type.statusBars():WindowInsets.Type.systemBars());if(keepButtons)controller.show(WindowInsets.Type.navigationBars());}else controller.show(WindowInsets.Type.systemBars());}}
        else decor.setSystemUiVisibility(value?(keepButtons?View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE:View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE):savedSystemUi);
        if(!value)keepButtons=false;
        updateButtonSpace();
        script("window.fullscreenState("+value+")");
    }
    /**
     * Whether the phone uses two- or three-button navigation. The tappable-element insets cover
     * only bars that take taps, so they are zero with gesture navigation. Before Android 10 every
     * navigation bar has buttons.
     */
    private static boolean buttonNavigation(View decor){
        if(Build.VERSION.SDK_INT<29)return true;
        WindowInsets insets=decor.getRootWindowInsets();
        if(insets==null)return false;
        android.graphics.Insets tappable=Build.VERSION.SDK_INT>=30?insets.getInsets(WindowInsets.Type.tappableElement()):insets.getTappableElementInsets();
        return tappable.bottom>0||tappable.left>0||tappable.right>0;
    }
    /**
     * Gives the full-screen renderer the space the navigation buttons take, so its controls stay
     * above or beside them. A renderer that does not place its own controls is padded instead.
     */
    private void updateButtonSpace(){
        if(inline||backdrop)return;
        int left=0,right=0,bottom=0;
        WindowInsets insets=keepButtons&&immersive?getRootWindowInsets():null;
        if(insets!=null){
            if(Build.VERSION.SDK_INT>=30){android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.tappableElement());left=bars.left;right=bars.right;bottom=bars.bottom;}
            else if(Build.VERSION.SDK_INT>=29){android.graphics.Insets bars=insets.getTappableElementInsets();left=bars.left;right=bars.right;bottom=bars.bottom;}
            else{left=insets.getStableInsetLeft();right=insets.getStableInsetRight();bottom=insets.getStableInsetBottom();}
        }
        boolean placed=nativeView!=null&&nativeView.setNavigationButtons(left,right,bottom);
        if(placed)setPadding(0,0,0,0);else setPadding(left,0,right,bottom);
    }
    protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);if(!inline&&!backdrop&&immersive)post(this::updateButtonSpace);}
    /**
     * The small card in Now Playing leaves vertical drags to the Now Playing list. A web renderer
     * asks its parents not to take a drag over when it scrolls its page, so on the card that request
     * is not passed on; the native renderers already leave such drags alone on the card.
     */
    public void requestDisallowInterceptTouchEvent(boolean disallow){if(inline&&disallow&&nativeView==null)return;super.requestDisallowInterceptTouchEvent(disallow);}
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
                if (frame != null && com.music.spotui.ui.components.InWindowSheets.isOpen()) frame.hideForSheet(true);
                if (frame != null) frame.active(true);
                script("window.active(" + !sheetHidden() + ")");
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
        visibilityChanged();
        if(nativeView!=null){
            if(visibility!=VISIBLE){
                running=false;nativeView.setActive(false);main.removeCallbacks(release);main.postDelayed(release,2000);
            }else if(attached){
                main.removeCallbacks(release);main.removeCallbacks(ticker);main.post(ticker);
            }
        }
    }
    protected void onVisibilityChanged(View view,int visibility){super.onVisibilityChanged(view,visibility);visibilityChanged();}
    protected void onDetachedFromWindow(){attached=false;setKeepScreenOn(false);ATTACHED.remove(this);if(fullOwner.get()==this){fullOwner.clear();refreshInline();}if(inlineOwner.get()==this)inlineOwner.clear();cover(false);running=false;main.removeCallbacks(ticker);main.postDelayed(release,2000);if(immersive)fullscreen(false);if(nativeView!=null){nativeView.setActive(false);}else{script("window.active(false)");if(web!=null)web.onPause();if(frame!=null)frame.active(false);}super.onDetachedFromWindow();}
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

        @JavascriptInterface
        public void setCatalogKey(String key) {
            if (key == null || key.length() > 512) return;
            main.post(() -> {
                String value = key.trim();
                if (!SpicyCatalog.savePersonalKey(getContext(), value)) {
                    showCatalogStatus("Use a publishable client key beginning with sl_pk_", false);
                    return;
                }
                SpicyData.retry();
                settingsRevision++;
                String status = value.isEmpty() ? "Checking available lyric sources…"
                        : "Own client key saved. Checking available syncs…";
                showCatalogStatus(status, true);
                load(true);
            });
        }
        @JavascriptInterface public void openCatalogDashboard(){main.post(new Runnable(){public void run(){try{getContext().startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse("https://developers.spicylyrics.org/dashboard")));}catch(Throwable ignored){}}});}
        @JavascriptInterface public long uptime(){return SystemClock.elapsedRealtime();}
        @JavascriptInterface public void firstFrame(){main.post(new Runnable(){public void run(){final WebView target=web;if(target!=null)target.postVisualStateCallback(generation,new WebView.VisualStateCallback(){public void onComplete(long requestId){if(web==target&&ready&&startup!=null)startup.setVisibility(VISIBLE);}});}});}
        @JavascriptInterface public void saveLyricsSettings(final String value){if(value==null||value.length()>2048)return;main.post(new Runnable(){public void run(){try{JSONObject config=new JSONObject(value);getContext().getSharedPreferences("settings_prefs",0).edit().putInt("spicy_lyrics_offset",Math.max(-2000,Math.min(2000,config.optInt("offset")))).putInt("spicy_lyrics_scroll_lead",Math.max(0,Math.min(800,config.optInt("scrollLead",0)))).putBoolean("spicy_lyrics_smooth_scroll",config.optBoolean("smooth",true)).putBoolean("spicy_lyrics_horizontal",config.optBoolean("horizontal")).putBoolean("spicy_lyrics_romanized",config.optBoolean("romanized")).putBoolean("spicy_lyrics_seek_compensation",config.optBoolean("seekCompensation",true)).apply();settingsRevision++;}catch(Throwable ignored){}}});}
        /** Turns the translation under each line on or off from the Classic settings dialog. */
        @JavascriptInterface public void setTranslation(final boolean on){main.post(()->saveSetting("translate",on));}
        @JavascriptInterface public void rememberScroll(final String id,final double top,final boolean manual){main.post(new Runnable(){public void run(){if(!track.equals(id))return;scrollTrack=id;scrollTop=Math.max(0,top);manualScroll=manual;}});}
        @JavascriptInterface public void openProfile(final String address){
            if(address==null||!(
                    address.matches("https://spicylyrics\\.org/uid/[A-Za-z0-9_-]+")
                    ||address.matches("https://lrc\\.red/(?:s/[A-Z0-9]{12})?")
                    ||address.matches("https://unison\\.boidu\\.dev/(?:song/[A-Za-z0-9_-]{11}|curator/[a-f0-9]{64})")
            ))return;
            main.post(()->{try{getContext().startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(address)));}catch(android.content.ActivityNotFoundException ignored){}});
        }
        /** Saves the listener's timing for the current song, in milliseconds, and redraws the lyrics. */
        public void setTiming(String expectedTrack, int ms) {
            main.post(() -> {
                if (loaded == null || track.isEmpty() || !track.equals(expectedTrack)) return;
                LyricsTrackOffsets.set(getContext(), track, ms);
                publishLyrics();
            });
        }

        /** Applies a Quick look from the Studio settings sheet and redraws the lyrics. */
        public void applyLyricsLook(int index) {
            main.post(() -> {
                com.music.spotui.lyrics.studio.StudioPrefs.applyLook(getContext().getSharedPreferences("settings_prefs", 0), index);
                settingsRevision++;
                publishSettings();
            });
        }

        /** Returns every Studio lyrics option to its default and redraws the lyrics. */
        public void resetLyricsLook() {
            main.post(() -> {
                android.content.SharedPreferences prefs = getContext().getSharedPreferences("settings_prefs", 0);
                com.music.spotui.lyrics.studio.StudioPrefs.reset(prefs);
                prefs.edit().remove("spicy_lyrics_dots").remove("spicy_lyrics_backing").remove("spicy_lyrics_smooth_scroll").remove("spicy_lyrics_romanized").apply();
                settingsRevision++;
                publishSettings();
            });
        }

        /** Applies a preference from the Studio settings sheet to the active renderer. */
        public void saveSetting(String setting, Object value) {
            main.post(() -> {
                String key = "spicy_lyrics_" + setting;
                android.content.SharedPreferences.Editor edit = getContext().getSharedPreferences("settings_prefs", 0).edit();
                if (value instanceof Boolean) edit.putBoolean(key, (Boolean) value);
                else if (value instanceof Integer) edit.putInt(key, (Integer) value);
                else if (value instanceof String) edit.putString(key, (String) value);
                else return;
                edit.apply();
                settingsRevision++;
                publishSettings();
                if ("auto_timing".equals(setting)) publishLyrics();
            });
        }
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
