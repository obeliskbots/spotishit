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
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Outline;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import androidx.core.graphics.Insets;
import androidx.media3.exoplayer.ExoPlayer;
import com.music.spotui.BuildConfig;
import com.music.spotui.cache.BackgroundBudget;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.lyrics.studio.StudioLyricsView;
import com.music.spotui.lyrics.studio.StudioPrefs;
import com.music.spotui.power.ScreenAwake;
import com.music.spotui.stream.PlaybackCommands;
import com.music.spotui.ui.components.InWindowSheets;
import com.music.spotui.update.NetworkNotice;
import java.io.ByteArrayInputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The view that shows the lyrics of the playing song: the card in Now Playing, the full screen, and
 * the lyrics of a TV.
 *
 * <p>It asks {@link SpicyData} for the lyrics and hands them, with the position, the cover and the
 * listener's settings, to a renderer: the Compose lyrics studio, the classic native view (always
 * on a TV), or a web page when that view fails. The renderer exists only while the view is seen.
 */
public final class SpicyLyrics extends FrameLayout {
    private static final String MEMORY_TAG = "SpicyMemory";
    private static final String PAGE = "file:///android_asset/spicy/";
    private static final String SETTINGS = "settings_prefs";
    private static final String FINDING = "Finding your lyrics…";

    /** How often a renderer is told the position, while music plays and otherwise. */
    private static final long TICK_PLAYING_MS = 200;

    private static final long TICK_MS = 600;

    /** How long a renderer is kept after its view was hidden. */
    private static final long RELEASE_AFTER_MS = 2000;

    /** How long a cover request may stay unanswered before it is made again. */
    private static final long COVER_RETRY_MS = 4000;

    /** How often lyrics that are due for a refresh are looked up again. */
    private static final long REFRESH_EVERY_MS = 60_000;

    /** The running playback service, which performs the skips asked for on the lyrics page. */
    private static WeakReference<PlaybackCommands> service = new WeakReference<>(null);

    private static WeakReference<SpicyLyrics> fullOwner = new WeakReference<>(null);
    private static WeakReference<SpicyLyrics> inlineOwner = new WeakReference<>(null);
    private static final Set<SpicyLyrics> ATTACHED = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * Rises with every change of the lyrics settings, so each view sees that it has to read them.
     */
    private static volatile int settingsRevision = 1;

    /**
     * Republishes the lyrics settings to every open lyrics view when they change in Settings, so
     * the lyrics follow the new options without being reopened. Held statically because
     * SharedPreferences keeps its listeners only weakly.
     */
    private static SharedPreferences.OnSharedPreferenceChangeListener settingsListener;

    /**
     * Runs the ticker of every view that shows the remote lyrics surface as soon as the first
     * in-window sheet opens or the last one closes. That surface is drawn above the app's window,
     * so the ticker hides it before the sheet's first frame and shows it again afterwards.
     */
    private static final Runnable SHEETS = () -> {
        for (SpicyLyrics view : new ArrayList<>(ATTACHED)) {
            if (view != null && view.attached && view.frame != null) {
                view.main.removeCallbacks(view.ticker);
                view.ticker.run();
            }
        }
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable ticker = this::tick;
    private final Runnable release = this::releaseRenderer;
    private final Runnable connectionChanged = () -> main.post(this::lookAgain);
    private final Bridge bridge = new Bridge();

    /** The small card in Now Playing; otherwise the view fills the screen. */
    private final boolean inline;

    /** The lines beside the cover on the lyrics page of a TV. */
    private final boolean stage;

    private final boolean deferInlineRenderer;
    private boolean attached;
    private Runnable action;

    // The renderer: one of nativeView, frame (a page in a process of its own) and web.
    private boolean useNative;
    private boolean useStudio;
    private LyricsSurface nativeView;
    private LyricsRemote.Frame frame;
    private WebView web;

    /** The background that is seen until the renderer has drawn, and under a native one. */
    private SpicyBackdrop startup;

    /** Whether the renderer can be called, and whether it was told to draw. */
    private boolean ready;

    private boolean running;

    /** The last position the page was told. */
    private String lastSnapshot = "";

    private int appliedSettingsRevision;

    /** Whether another lyrics style was chosen than the one on screen. */
    private boolean styleChanged;

    /** True while the settings panel of the lyrics page is open, as the page reports it. */
    private boolean settingsOpen;

    // The song and its lyrics.
    private String title = "";
    private String artist = "";
    private String album = "";
    private String track = "";

    /** Rises with every request, so a late answer to an earlier one is not shown. */
    private int generation;

    private JSONObject loaded;
    private String lastStatus = FINDING;
    private boolean lyricsPending = true;

    /** Whether the player has not said yet which song the shown title belongs to. */
    private boolean waitingMetadata;

    /** Whether the lyrics are to be looked up once the screen is on. */
    private boolean deferredLoad;

    private long lastLyricRefresh;

    /** The {@link SpicyData#retriedAt} this view last looked its lyrics up with. */
    private long seenRetry = SpicyData.retriedAt();

    /** The state of the connection at the last lookup. */
    private int loadedGeneration;

    private long lastIdentity;

    /**
     * Whether the last answer came from a lookup that left a lyrics extension out (while the app
     * was hidden), and the track for which the one immediate lookup in front has been made.
     */
    private boolean incompleteAnswer;

    private String followedUp = "";
    private String translationSignature = "";

    /** How the lyrics fit the recording that plays, and the recording this was measured for. */
    private LyricsRecording.Fit recording;

    private String recordingKey = "";

    private SpicyArt.Entry currentArt;
    private String cover = "";
    private long coverRequestedAt;

    private final OffloadClock clock = new OffloadClock();

    /** Where the listener scrolled the page to, and in which song. */
    private String scrollTrack = "";

    private double scrollTop;
    private boolean manualScroll;
    private long lastSkip;

    private final LyricsSystemBars bars = new LyricsSystemBars();
    private final Rect visibleRect = new Rect();

    /**
     * Whether the full-screen lyrics currently cover this inline view. On a phone the full-screen
     * view is opaque and drawn over the whole Now Playing screen, so while it shows, the inline
     * view's children are hidden: the renderer then drops the drawing buffers they hold. They are
     * shown again as soon as the full-screen view closes (see {@link #refreshInline()}). Layouts
     * that show both views side by side, such as the large-screen layout, keep the inline view
     * visible (see {@link #coveredByFull()}). A child whose visibility was changed by other code in
     * the meantime keeps that visibility, and the remote lyrics surface is left alone because it
     * already hides itself while inactive.
     */
    private boolean covered;

    private final ArrayList<View> coveredChildren = new ArrayList<>();

    /** The keep-screen-on choice, as read at {@link #awakeRevision} of the lyrics settings. */
    private int awakeMode = StudioPrefs.AWAKE_PLAYING;

    private int awakeRevision;

    /**
     * Back on the full screen lyrics: closes the settings of the classic style when they are open.
     * They are a panel of the lyrics page. Returns false when Back should leave the lyrics.
     */
    public static boolean back() {
        SpicyLyrics view = fullOwner.get();
        if (view == null || !view.settingsOpen) return false;
        view.settingsOpen = false;
        view.script("document.getElementById('lyrics-settings').close()");
        return true;
    }

    /** Whether the lyrics fill the screen and are seen. */
    public static boolean fullForeground() {
        SpicyLyrics view = fullOwner.get();
        return view != null
                && view.attached
                && view.getWindowVisibility() == VISIBLE
                && view.isShown();
    }

    private static void watchSettings(Context context) {
        if (settingsListener != null) return;
        settingsListener = (prefs, key) -> {
            if (key == null || key.startsWith("spicy_lyrics_")) settingsRevision++;
        };
        context.getApplicationContext()
                .getSharedPreferences(SETTINGS, 0)
                .registerOnSharedPreferenceChangeListener(settingsListener);
    }

    /** Called when the playback service starts. */
    public static <T extends Context & PlaybackCommands> void attachService(T target) {
        service = new WeakReference<>(target);
        SpicyPerformance.attach(target);
    }

    /**
     * A lyrics view: the card in Now Playing when {@code inline}, else the full screen. The
     * renderer's close and expand buttons run {@code action}.
     */
    public static View build(
            Context context, boolean inline, Runnable action, String title, String artist,
            String album) {
        SpicyLyrics view = new SpicyLyrics(context, inline);
        view.bind(title, artist, album, action);
        return view;
    }

    /** True when the Compose lyrics studio is the chosen lyrics style (the default). */
    public static boolean studioStyle(Context context) {
        return !"classic"
                .equals(
                        context.getSharedPreferences(SETTINGS, 0)
                                .getString("spicy_lyrics_style", "studio"));
    }

    /** Whether lyrics are shown in the lyrics studio. TVs have the classic style only. */
    private static boolean studioChosen(Context context) {
        return !BuildConfig.IS_TV && studioStyle(context);
    }

    /** The moving background of the lyrics alone. */
    public static View background(Context context) {
        SpicyPerformance.attach(context);
        return new SpicyBackdrop(context);
    }

    /** Shows another song in a view from {@link #build}. */
    public static void bind(View view, String title, String artist, String album, Runnable action) {
        if (view instanceof SpicyLyrics) ((SpicyLyrics) view).bind(title, artist, album, action);
    }

    private SpicyLyrics(Context context, boolean inline) {
        super(context);
        this.inline = inline;
        stage = BuildConfig.IS_TV && !inline;
        setBackgroundColor(inline ? 0x00000000 : SpicyPalette.seed());
        if (inline) setPadding(dp(16), dp(8), dp(16), dp(24));
        deferInlineRenderer = inline && BackgroundBudget.lowEndDevice(context);
        useNative = true;
        useStudio = studioChosen(context);
        SpicyPerformance.attach(context);
        watchSettings(context);
        if (!deferInlineRenderer) createRenderer();
    }

    private SharedPreferences settings() {
        return getContext().getSharedPreferences(SETTINGS, 0);
    }

    // ---- The renderers ----

    private void createRenderer() {
        if (useNative) {
            createNative();
        } else {
            createWeb();
        }
    }

    private boolean hasRenderer() {
        return web != null || frame != null || nativeView != null;
    }

    /**
     * Forgets what the last renderer was told and shows the background until the new one has drawn.
     * The lyrics page of a TV has a background of its own, which is seen through a native renderer.
     */
    private void beginRenderer(boolean nativeRenderer) {
        ready = false;
        cover = "";
        lastSnapshot = "";
        if (nativeRenderer && stage) {
            setBackgroundColor(0);
            return;
        }
        if (startup == null) {
            startup = new SpicyBackdrop(getContext(), nativeRenderer, !inline);
            addView(startup, new LayoutParams(-1, -1));
        }
        startup.setVisibility(VISIBLE);
    }

    /** Rounds the corners of a view on the card in Now Playing. */
    private void roundCorners(View view) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View outlined, Outline outline) {
                outline.setRoundRect(0, 0, outlined.getWidth(), outlined.getHeight(), dp(25));
            }
        });
        view.setClipToOutline(true);
    }

    private void createNative() {
        try {
            Context context = getContext();
            beginRenderer(true);
            nativeView = useStudio
                    ? new StudioLyricsView(context, inline, bridge)
                    : new SpicyNativeLyricsView(context, inline, stage, bridge);
            if (inline) roundCorners(startup);
            addView(nativeView.view(), new LayoutParams(-1, -1));
            ready = true;
            publishSettings();
            publishLyrics();
            loadCover();
            snapshot();
            if (manualScroll && track.equals(scrollTrack)) nativeView.restoreScroll(scrollTop);
            nativeView.setActive(running);
            if (bars.immersive()) updateButtonSpace();
            Log.i(
                    MEMORY_TAG,
                    (useStudio ? "Lyrics studio" : "Classic lyrics view")
                            + " active inline="
                            + inline);
        } catch (Throwable error) {
            Log.w(MEMORY_TAG, "Native lyrics unavailable, falling back to web renderer", error);
            if (nativeView != null) {
                removeView(nativeView.view());
                nativeView = null;
            }
            useStudio = false;
            if (startup != null) {
                removeView(startup);
                startup = null;
            }
            useNative = false;
            createWeb();
        }
    }

    /**
     * Shows the lyrics in the style chosen while they were open. A settings sheet belongs to the
     * style it was opened from, so the change waits until it is closed.
     */
    private void changeStyle() {
        if (nativeView == null || nativeView.showsSettings() || InWindowSheets.isOpen()) return;
        nativeView.setActive(false);
        removeView(nativeView.view());
        nativeView = null;
        removeView(startup);
        startup = null;
        useStudio = !useStudio;
        createNative();
    }

    /** Shows the lyrics page, in a process of its own where the phone supports that. */
    private void createWeb() {
        if (LyricsRemote.available()) {
            createRemote();
        } else {
            createLocal();
        }
        if (bars.immersive()) updateButtonSpace();
    }

    private void createRemote() {
        InWindowSheets.addListener(SHEETS);
        beginRenderer(false);
        frame = LyricsRemote.open(getContext(), inline, new RemotePage());
        // A surface created while an in-window sheet is open starts hidden, as the ticker would
        // leave it.
        if (InWindowSheets.isOpen()) frame.hideForSheet(true);
        addView(frame, new LayoutParams(-1, -1));
    }

    /** Receives the calls of the lyrics page in the other process. */
    private final class RemotePage implements LyricsRemote.Client {
        @Override
        public void ready() {
            if (frame != null) pageReady();
        }

        @Override
        public void bridge(String method, String text, double number, boolean flag) {
            remoteBridge(method, text, number, flag);
        }

        @Override
        public void gone() {
            remoteGone();
        }

        @Override
        public void failed() {
            LyricsRemote.Frame lost = frame;
            frame = null;
            ready = false;
            if (lost != null) {
                removeView(lost);
                lost.close();
            }
            if (attached) {
                createLocal();
                web.onResume();
            }
        }

        @Override
        public WebResourceResponse respond(String url) {
            WebResourceResponse picture = picture(url);
            return picture != null ? picture : nothing();
        }
    }

    /** Tells a page that has loaded what to show. */
    private void pageReady() {
        ready = true;
        script("window.init(" + inline + ")");
        publishSettings();
        publishLyrics();
        loadCover();
        snapshot();
        if (manualScroll && track.equals(scrollTrack)) {
            script("window.restoreScroll(" + scrollTop + ")");
        }
        script("window.active(" + (running && !sheetHidden()) + ")");
        firstFrame();
    }

    /** Whether the remote lyrics surface is hidden because an in-window sheet is open. */
    private boolean sheetHidden() {
        return frame != null && frame.sheetHidden;
    }

    /** The cover or profile picture at {@code url} for the page, or null when it is no picture. */
    private WebResourceResponse picture(String url) {
        if (currentArt != null && url.equals(currentArt.url)) {
            return new WebResourceResponse(
                    "image/jpeg", "UTF-8", new ByteArrayInputStream(currentArt.jpeg));
        }
        WebResourceResponse artwork = SpicyArt.response(url);
        if (artwork != null) return artwork;
        if (!SpicyAvatars.allowed(url)) return null;
        return new WebResourceResponse("image/png", null, SpicyAvatars.load(getContext(), url));
    }

    /** The answer to every address that the page has no business with. */
    private static WebResourceResponse nothing() {
        return new WebResourceResponse(
                "text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
    }

    private void remoteGone() {
        settingsOpen = false;
        forgetPage();
        if (frame != null) {
            removeView(frame);
            frame.close();
            frame = null;
        }
        Log.i(MEMORY_TAG, "Separate lyric process exit handled without interrupting audio");
    }

    /** Clears what belonged to a page whose process has ended; the ticker makes a new one. */
    private void forgetPage() {
        ready = false;
        running = false;
        currentArt = null;
        cover = "";
        lastSnapshot = "";
        main.removeCallbacks(release);
        main.removeCallbacks(ticker);
        if (attached) main.postDelayed(ticker, 200);
    }

    private void remoteBridge(String method, String text, double number, boolean flag) {
        if ("setCatalogKey".equals(method)) {
            bridge.setCatalogKey(text);
        } else if ("openCatalogDashboard".equals(method)) {
            bridge.openCatalogDashboard();
        } else if ("saveLyricsSettings".equals(method)) {
            bridge.saveLyricsSettings(text);
        } else if ("rememberScroll".equals(method)) {
            bridge.rememberScroll(text, number, flag);
        } else if ("openProfile".equals(method)) {
            bridge.openProfile(text);
        } else if ("action".equals(method)) {
            bridge.action(text, number);
        } else if ("firstFrame".equals(method) && ready && startup != null) {
            startup.setVisibility(VISIBLE);
        }
    }

    /** Shows the lyrics page in a WebView of the app's own process. */
    private void createLocal() {
        beginRenderer(false);
        web = new WebView(getContext());
        ResourceWeb.created(web);
        web.setBackgroundColor(0x00000000);
        web.setOverScrollMode(OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        if (inline) {
            roundCorners(web);
            roundCorners(startup);
        }
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setTextZoom(100);
        settings.setSupportZoom(false);
        web.addJavascriptInterface(new Bridge(), "Spotishit");
        web.setWebViewClient(new LocalPage());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.w("SpicyRenderer", message.message());
                }
                return true;
            }
        });
        addView(web, new LayoutParams(-1, -1));
        web.loadUrl(PAGE + "index.html");
    }

    /**
     * Lets the page in {@link #web} load its own files and the pictures of the song, and nothing
     * else.
     */
    private final class LocalPage extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            ResourceWeb.ready(view);
            pageReady();
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            ResourceWeb.released(view);
            if (view == web) {
                forgetPage();
                removeView(view);
                web = null;
            }
            try {
                view.destroy();
            } catch (Throwable ignored) {
            }
            Log.i(MEMORY_TAG, "Lyric renderer exit handled without interrupting audio");
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(
                WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            WebResourceResponse picture = picture(url);
            if (picture != null) return picture;
            return url.startsWith(PAGE) || url.startsWith("data:") ? null : nothing();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onMeasure(int width, int height) {
        if (inline) height = MeasureSpec.makeMeasureSpec(dp(360), MeasureSpec.EXACTLY);
        super.onMeasure(width, height);
    }

    /**
     * Restarts the frame ticker when this view becomes visible, and runs it once more and stops it
     * when hidden.
     */
    private void visibilityChanged() {
        if (!attached) return;
        main.removeCallbacks(ticker);
        if (getWindowVisibility() == VISIBLE && isShown()) {
            main.post(ticker);
        } else {
            ticker.run();
            main.removeCallbacks(ticker);
        }
    }

    /**
     * Adjusts the page start-up script for the TV lyrics stage. That stage draws its own background
     * and artwork, and lyrics are read from across the room, so a full-screen view it owns uses the
     * page's wide layout with a larger base size (the user's lyric size setting still scales it).
     * The remote never focuses elements inside the lyrics, so the browser's keyboard focus ring is
     * hidden. Other views get the script unchanged.
     */
    private String tvScript(String code) {
        if (!code.startsWith("window.init(") || !stage) return code;
        setBackgroundColor(0);
        if (startup != null) startup.setAlpha(0f);
        return code
                + ";window.desktopMode(true,false);document.documentElement.style.setProperty('--lyric-size','clamp(32px,6.4vw,64px)')"
                + ";if(!document.getElementById('tv-no-focus-ring')){var s=document.createElement('style');s.id='tv-no-focus-ring';"
                + "s.textContent='*:focus,*:focus-visible{outline:none!important;box-shadow:none!important}';document.head.append(s)}";
    }

    /** Runs {@code code} in the lyrics page. */
    private void script(String code) {
        code = tvScript(code);
        if (ready && web != null) {
            web.evaluateJavascript(code, null);
        } else if (ready && frame != null) {
            frame.eval(code);
        }
    }

    /** Has the page say when it has drawn; see {@link Bridge#firstFrame}. */
    private void firstFrame() {
        script(
                "requestAnimationFrame(function(){requestAnimationFrame(function(){Spotishit.firstFrame()})})");
    }

    // ---- The song and its lyrics ----

    private void bind(String newTitle, String newArtist, String newAlbum, Runnable newAction) {
        action = newAction;
        newTitle = newTitle == null ? "" : newTitle;
        newArtist = newArtist == null ? "" : newArtist;
        newAlbum = newAlbum == null ? "" : newAlbum;
        boolean coherent = PlayingTrack.displayedReady(newTitle, newArtist);
        String id = PlayingTrack.displayedId(newTitle, newArtist);
        if (title.equals(newTitle)
                && artist.equals(newArtist)
                && album.equals(newAlbum)
                && track.equals(id)
                && waitingMetadata == !coherent) {
            return;
        }
        title = newTitle;
        artist = newArtist;
        album = newAlbum;
        track = id;
        waitingMetadata = !coherent;
        if (!SpicyPerformance.screenInteractive()) {
            forgetLyrics();
            lyricsPending = coherent;
            deferredLoad = coherent;
        } else if (coherent) {
            load();
        } else {
            forgetLyrics();
            publishLyrics();
            loadCover();
        }
    }

    /**
     * Another view of this song, or null: the card in Now Playing for the full screen. What it has
     * loaded can be shown at once.
     */
    private SpicyLyrics sameSong() {
        if (title.isEmpty()) return null;
        for (SpicyLyrics view : ATTACHED) {
            if (view != this
                    && view.track.equals(track)
                    && view.title.equals(title)
                    && view.artist.equals(artist)) {
                return view;
            }
        }
        return null;
    }

    /** Drops the lyrics and the answer of a lookup that is still running. */
    private void forgetLyrics() {
        generation++;
        loaded = null;
        lyricsPending = true;
        lastStatus = FINDING;
    }

    /** Looks missing lyrics up again once the connection is back after the last lookup. */
    private void lookAgain() {
        if (!attached || loaded != null || lyricsPending || waitingMetadata) return;
        if (NetworkNotice.connectivityGeneration() != loadedGeneration) load();
    }

    private void load() {
        load(false);
    }

    /**
     * Looks the lyrics up. With {@code retain}, and when another view has them already, the loaded
     * ones are shown until the answer comes.
     */
    private void load(boolean retain) {
        if (!SpicyPerformance.screenInteractive()) {
            deferredLoad = true;
            return;
        }
        deferredLoad = false;
        lastLyricRefresh = SystemClock.uptimeMillis();
        seenRetry = SpicyData.retriedAt();
        loadedGeneration = NetworkNotice.connectivityGeneration();
        if (!PlayingTrack.displayedReady(title, artist)) {
            forgetLyrics();
            waitingMetadata = true;
            publishLyrics();
            return;
        }
        generation++;
        if (!retain) {
            SpicyLyrics other = sameSong();
            loaded = other == null ? null : other.loaded;
        }
        lyricsPending = true;
        incompleteAnswer = false;
        lastStatus = FINDING;
        publishLyrics();
        long duration = PlayingTrack.displayedDuration(title, artist);
        SpicyData.request(getContext(), track, title, artist, album, duration, new Answer(this));
        loadCover();
    }

    /** Hands the answer of a lookup to the view, unless the view has gone or asked again since. */
    private static final class Answer implements SpicyData.Callback {
        private final WeakReference<SpicyLyrics> receiver;
        private final int request;
        private final String requestedTrack;

        Answer(SpicyLyrics view) {
            receiver = new WeakReference<>(view);
            request = view.generation;
            requestedTrack = view.track;
        }

        @Override
        public void done(JSONObject data, String status, boolean cached) {
            done(data, status, cached, false);
        }

        /** Saved lyrics are shown while the lookup runs; only its own answer can be incomplete. */
        @Override
        public void preview(JSONObject data, boolean incomplete) {
            done(data, "", true, false);
        }

        @Override
        public void done(JSONObject data, String status, boolean cached, boolean incomplete) {
            SpicyLyrics view = receiver.get();
            if (view != null && request == view.generation) {
                view.show(requestedTrack, data, status, cached, incomplete);
            }
        }
    }

    private void show(
            String requestedTrack, JSONObject data, String status, boolean cached,
            boolean incomplete) {
        if (!PlayingTrack.displayedReady(title, artist)
                || !requestedTrack.equals(PlayingTrack.displayedId(title, artist))) {
            waitingMetadata = true;
            return;
        }
        loaded = data;
        incompleteAnswer = incomplete;
        lyricsPending = false;
        lastStatus = status;
        publishLyrics();
        requestTranslation();
        if (data != null && !cached && data.optBoolean("catalogRemote")) {
            showCatalogStatus("Spicy database connected", true);
        } else if (status.startsWith("Spicy Lyrics")) {
            showCatalogStatus(status, false);
        }
    }

    private void showCatalogStatus(String status, boolean connected) {
        if (nativeView != null) {
            nativeView.setCatalogConnectionState(status, connected);
        } else {
            script(
                    "window.catalogConnectionState("
                            + JSONObject.quote(status)
                            + ","
                            + connected
                            + ")");
        }
    }

    /**
     * The key a machine translation of the shown lyrics and the listener's timing are stored under.
     */
    private String songKey() {
        return LyricsTrackOffsets.song(track, title, artist);
    }

    /**
     * Asks for a machine translation of the loaded lyrics when translation is on and the file has
     * none in the chosen language; the lyrics are shown again when it arrives.
     */
    private void requestTranslation() {
        if (loaded == null) return;
        final int request = generation;
        WeakReference<SpicyLyrics> receiver = new WeakReference<>(this);
        LyricsTranslator.ensure(getContext(), songKey(), loaded, () -> {
            SpicyLyrics view = receiver.get();
            if (view != null && view.generation == request) view.publishLyrics();
        });
    }

    /** Hands the lyrics to the renderer. */
    private void publishLyrics() {
        JSONObject shown = LyricsFit.shown(getContext(), loaded, songKey(), recording);
        if (nativeView != null) {
            nativeView.setLyrics(
                    title, artist, track, shown, lyricsPending || waitingMetadata, lastStatus);
            return;
        }
        try {
            JSONObject message = new JSONObject()
                    .put("title", title)
                    .put("artist", artist)
                    .put("id", track)
                    .put("data", shown == null ? JSONObject.NULL : shown)
                    .put("loading", lyricsPending || waitingMetadata)
                    .put("status", lastStatus);
            script("window.lyrics(" + message.toString() + ")");
        } catch (Throwable ignored) {
        }
    }

    /** Hands the listener's settings to the renderer. */
    private void publishSettings() {
        try {
            JSONObject config = LyricsConfig.of(getContext());
            if (nativeView != null) {
                nativeView.configure(config);
                studioBackdrop(config);
            } else {
                script("window.configureLyrics(" + config.toString() + ")");
            }
            appliedSettingsRevision = settingsRevision;
            styleChanged = useNative && studioChosen(getContext()) != useStudio;
            String signature = LyricsTranslator.signature(getContext());
            if (!signature.equals(translationSignature)) {
                boolean first = translationSignature.isEmpty();
                translationSignature = signature;
                if (!first && loaded != null) {
                    publishLyrics();
                    requestTranslation();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * The Studio draws its own background when the listener picks the blurred cover, a dark or a
     * black background; the animated backdrop under it is then hidden, which also stops its
     * rendering.
     */
    private void studioBackdrop(JSONObject config) {
        if (!useStudio || startup == null) return;
        boolean own = config.optInt("background", 0) != 0;
        startup.setVisibility(own ? GONE : VISIBLE);
    }

    /**
     * Loads the playing song's cover for the renderer. While a request for the same address is
     * outstanding nothing is repeated; when the artwork was never delivered (a failed download, or
     * the renderer released it while the screen was off) it is asked for again after a few seconds,
     * so the cover does not stay empty for the rest of the song.
     */
    private void loadCover() {
        final String address = SpicyArt.address();
        if (!ready || !SpicyArt.loadable(address)) return;
        // The native renderer of a TV shows no cover.
        if (nativeView != null && stage) return;
        if (address.equals(cover)) {
            if (currentArt != null && address.equals(currentArt.address)) {
                if (nativeView != null) nativeView.setCover(currentArt);
                return;
            }
            if (SystemClock.uptimeMillis() - coverRequestedAt < COVER_RETRY_MS) return;
        }
        cover = address;
        SpicyLyrics other = sameSong();
        if (other != null && other.currentArt != null && address.equals(other.currentArt.address)) {
            showCover(other.currentArt);
            return;
        }
        coverRequestedAt = SystemClock.uptimeMillis();
        WeakReference<SpicyLyrics> receiver = new WeakReference<>(this);
        SpicyArt.request(getContext(), address, entry -> {
            SpicyLyrics view = receiver.get();
            if (view != null && address.equals(view.cover)) view.showCover(entry);
        });
    }

    /** Shows a cover that has arrived; without one, the next tick asks again after the retry delay. */
    private void showCover(SpicyArt.Entry entry) {
        if (entry == null) {
            coverRequestedAt = SystemClock.uptimeMillis();
            return;
        }
        currentArt = entry;
        if (nativeView != null) {
            nativeView.setCover(entry);
        } else {
            script("window.cover(" + JSONObject.quote(entry.url) + ")");
        }
    }

    // ---- The position ----

    /** The speed the player plays at, or the chosen speed before a player exists. */
    private static float playerSpeed() {
        ExoPlayer player = SongPlayer.INSTANCE.getExoPlayer();
        return player == null
                ? SongPlayer.INSTANCE.getPlaybackSpeed()
                : player.getPlaybackParameters().speed;
    }

    /** Brings the renderer up to date: settings, song and position. */
    private void snapshot() {
        if (!ready) return;
        try {
            if (appliedSettingsRevision != settingsRevision) publishSettings();
            if (styleChanged) changeStyle();
            followSong();
            refreshLyrics();
            publishPosition();
        } catch (Throwable ignored) {
        }
    }

    private void followSong() {
        if (SystemClock.uptimeMillis() - lastIdentity > 700) {
            lastIdentity = SystemClock.uptimeMillis();
            String playing = PlayingTrack.title();
            if (!playing.isEmpty()) {
                bind(playing, PlayingTrack.artist(), PlayingTrack.album(), action);
            }
        }
        if (!track.equals(recordingKey.split("\\|", 2)[0])) recording = null;
    }

    /**
     * Looks up lyrics that are due for a refresh, at most every 60 s. An incomplete answer is
     * looked up once more at once while the view is in front, and so are all lyrics after a source
     * was switched on or off.
     */
    private void refreshLyrics() {
        if (lyricsPending || waitingMetadata) return;
        String shownKey = track + "|" + title + "|" + artist;
        if (incompleteAnswer && !shownKey.equals(followedUp) && SpicyPerformance.analyze()) {
            followedUp = shownKey;
            load(true);
        } else if (seenRetry != SpicyData.retriedAt()) {
            load(true);
        } else if (SystemClock.uptimeMillis() - lastLyricRefresh > REFRESH_EVERY_MS
                && (SpicyData.needsRefresh(loaded)
                        || incompleteAnswer && SpicyPerformance.analyze())) {
            load(true);
        }
    }

    private void publishPosition() throws JSONException {
        boolean streamed = SongPlayer.INSTANCE.webPlaybackActive();
        if (streamed) SpicyStreamClock.requestSampling();
        long position = PlayingTrack.playbackPosition();
        long sampledAt = SystemClock.elapsedRealtime();
        float speed = streamed ? SpicyStreamClock.rate() : playerSpeed();
        long duration = PlayingTrack.duration();
        boolean playing = PlayingTrack.playing();
        String playingId = PlayingTrack.currentId();
        boolean clockPlaying = streamed && SpicyStreamClock.clockPlaying(playing);
        if (!streamed) position = clock.smooth(position, sampledAt, playing, playingId, speed);
        checkRecording(duration, playingId);
        if (nativeView != null) {
            nativeView.setPlayback(
                    position, duration, playing, streamed, clockPlaying, speed, playingId,
                    sampledAt, sampledAt);
            return;
        }
        JSONObject state = new JSONObject()
                .put("position", position)
                .put("duration", duration)
                .put("playing", playing)
                .put("speed", speed)
                .put("trackId", playingId);
        LyricsSound.put(state);
        state.put("seed", String.format(Locale.ROOT, "#%06x", SpicyPalette.seed() & 0xFFFFFF));
        if (streamed) state.put("clockPlaying", clockPlaying);
        String snapshot = state.toString();
        if (!snapshot.equals(lastSnapshot)) {
            lastSnapshot = snapshot;
            state.put("sampledAt", sampledAt);
            script("window.playback(" + state + ")");
        }
    }

    /** Starts the check of the lyrics against the playing recording once per track and length. */
    private void checkRecording(long duration, String playingId) {
        if (loaded == null
                || lyricsPending
                || waitingMetadata
                || duration < 5000
                || !track.equals(playingId)
                || track.isEmpty()) {
            return;
        }
        String key = track
                + "|"
                + duration / 1000
                + "|"
                + loaded.optString("source")
                + "|"
                + loaded.optLong("savedAt");
        if (key.equals(recordingKey)) return;
        recordingKey = key;
        recording = null;
        final String requested = track;
        final JSONObject data = loaded;
        LyricsRecording.check(
                track, title, artist, album,
                PlayingTrack.displayedDuration(title, artist), duration,
                data,
                fit -> {
                    if (!requested.equals(track) || data != loaded) return;
                    boolean changed = recording == null
                            || !recording.state.equals(fit.state)
                            || recording.interceptMs != fit.interceptMs;
                    recording = fit;
                    if (changed && !"match".equals(fit.state) && !fit.state.isEmpty()) {
                        publishLyrics();
                    }
                });
    }

    // ---- When the renderer works ----

    /** Whether any part of the view is seen. */
    private boolean activeView() {
        return attached
                && SpicyPerformance.screenInteractive()
                && getWindowVisibility() == VISIBLE
                && isShown()
                && (!inline || !coveredByFull())
                && getGlobalVisibleRect(visibleRect);
    }

    /**
     * Frees the renderer of a view that is not seen any more. A native one only frees its pictures.
     */
    private void releaseRenderer() {
        if (activeView() || !hasRenderer()) return;
        ready = false;
        running = false;
        if (nativeView != null) {
            nativeView.setActive(false);
            nativeView.releaseTransientMemory();
            cover = "";
        } else if (frame != null) {
            removeView(frame);
            frame.close();
            frame = null;
        } else {
            removeView(web);
            web.removeJavascriptInterface("Spotishit");
            web.stopLoading();
            ResourceWeb.released(web);
            web.destroy();
            web = null;
        }
        currentArt = null;
    }

    /**
     * True when the full-screen lyrics view is shown in the same window. It covers the whole
     * window, so nothing of this inline view can be seen, also before it is measured and wherever
     * the inline card was scrolled.
     */
    private boolean coveredByFull() {
        SpicyLyrics full = fullOwner.get();
        return full != null && fullForeground() && full.getWindowToken() == getWindowToken();
    }

    private void cover(boolean value) {
        if (covered == value) return;
        covered = value;
        coverChildren(this, value, coveredChildren);
    }

    /**
     * Hides the visible children of {@code parent} other than surfaces and records them in {@code
     * hidden} ({@code value} true), or shows again the recorded children that are still in {@code
     * parent} and still hidden ({@code value} false) and clears the record.
     */
    static void coverChildren(ViewGroup parent, boolean value, List<View> hidden) {
        if (value) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                if (child.getVisibility() == VISIBLE && !(child instanceof SurfaceView)) {
                    child.setVisibility(INVISIBLE);
                    hidden.add(child);
                }
            }
        } else {
            for (View child : hidden) {
                if (child.getParent() == parent && child.getVisibility() == INVISIBLE) {
                    child.setVisibility(VISIBLE);
                }
            }
            hidden.clear();
        }
    }

    /**
     * Keeps the screen on while this full-screen lyrics view is shown, as chosen in the lyrics
     * settings: never, while music plays, or always. It sets the view's keep-screen-on flag, which
     * the window applies only while the view is attached and visible, so the screen can turn off
     * again as soon as the lyrics close or the app is hidden. With "While playing" the flag follows
     * the player on every tick, so a paused song lets the screen time out as usual. The inline card
     * never keeps the screen on.
     */
    private void applyAwake() {
        if (inline) return;
        if (awakeRevision != settingsRevision) {
            awakeRevision = settingsRevision;
            try {
                awakeMode = StudioPrefs.awakeMode(settings());
            } catch (Throwable ignored) {
            }
        }
        // "While playing" also lets the display sleep on battery saver, on a low battery and after
        // a long time without a touch (power.ScreenAwake); "Always" is the listener's explicit
        // choice.
        boolean on = attached
                && (awakeMode == StudioPrefs.AWAKE_ALWAYS
                        || awakeMode == StudioPrefs.AWAKE_PLAYING
                                && PlayingTrack.playing()
                                && ScreenAwake.whilePlaying(getContext()));
        if (getKeepScreenOn() != on) setKeepScreenOn(on);
    }

    /** Runs again and again while the view is seen; see {@link #TICK_PLAYING_MS}. */
    private void tick() {
        if (!attached) return;
        applyAwake();
        if (inline) cover(coveredByFull());
        boolean active = activeView();
        if (active && !hasRenderer()) createRenderer();
        boolean sheet = frame != null && InWindowSheets.isOpen();
        if (sheet && !frame.sheetHidden) {
            script("window.active(false)");
            frame.hideForSheet(true);
        }
        if (active != running) activate(active);
        if (frame != null && !sheet && frame.sheetHidden) {
            frame.hideForSheet(false);
            if (active) script("window.active(true)");
        }
        boolean live = active && !sheetHidden();
        if (live) {
            if (deferredLoad && PlayingTrack.displayedReady(title, artist)) load();
            deferredLoad = false;
            snapshot();
            loadCover();
        }
        if (getWindowVisibility() == VISIBLE && isShown() && SpicyPerformance.screenInteractive()) {
            main.postDelayed(ticker, live && PlayingTrack.playing() ? TICK_PLAYING_MS : TICK_MS);
        }
    }

    /** Starts or stops the renderer's drawing. A stopped one is released after a while. */
    private void activate(boolean active) {
        running = active;
        if (nativeView != null) {
            nativeView.setActive(active);
            if (active) ready = true;
        } else {
            script("window.active(" + (active && !sheetHidden()) + ")");
            if (web != null && active) web.onResume();
            if (web != null && !active) web.onPause();
            if (frame != null) frame.active(active);
        }
        if (active) {
            main.removeCallbacks(release);
        } else {
            main.postDelayed(release, RELEASE_AFTER_MS);
        }
    }

    /** Called when the screen turns on or off. */
    static void onScreenStateChanged() {
        for (SpicyLyrics view : new ArrayList<>(ATTACHED)) {
            if (view == null || !view.attached) continue;
            view.main.removeCallbacks(view.ticker);
            view.main.post(view.ticker);
        }
    }

    private Activity activity() {
        Context context = getContext();
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return context instanceof Activity ? (Activity) context : null;
    }

    // ---- Full screen ----

    /** Shows the lyrics full screen or returns to the normal window; see {@link LyricsSystemBars}. */
    private void fullscreen(boolean full) {
        if (inline) return;
        Activity activity = activity();
        if (activity == null) return;
        bars.show(activity.getWindow().getDecorView(), full);
        updateButtonSpace();
        script("window.fullscreenState(" + full + ")");
    }

    /**
     * Gives the full-screen renderer the space the navigation buttons take, so its controls stay
     * above or beside them. A renderer that does not place its own controls is padded instead.
     */
    private void updateButtonSpace() {
        if (inline) return;
        Insets space = bars.buttons(this);
        boolean placed = nativeView != null
                && nativeView.setNavigationButtons(space.left, space.right, space.bottom);
        if (placed) {
            setPadding(0, 0, 0, 0);
        } else {
            setPadding(space.left, 0, space.right, space.bottom);
        }
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (!inline && bars.immersive()) post(this::updateButtonSpace);
    }

    /**
     * The small card in Now Playing leaves vertical drags to the Now Playing list. A web renderer
     * asks its parents not to take a drag over when it scrolls its page, so on the card that
     * request is not passed on; the native renderers already leave such drags alone on the card.
     */
    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallow) {
        if (inline && disallow && nativeView == null) return;
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    /** Lets the card in Now Playing see at once that the full screen opened or closed. */
    private static void refreshInline() {
        SpicyLyrics view = inlineOwner.get();
        if (view != null && view.attached) {
            view.main.removeCallbacks(view.ticker);
            view.ticker.run();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        ATTACHED.add(this);
        NetworkNotice.addConnectivityListener(connectionChanged);
        if (inline) {
            inlineOwner = new WeakReference<>(this);
        } else {
            fullOwner = new WeakReference<>(this);
            refreshInline();
        }
        main.removeCallbacks(release);
        if (!deferInlineRenderer || activeView()) {
            running = true;
            if (!hasRenderer()) createRenderer();
            if (nativeView != null) {
                ready = true;
                nativeView.setActive(true);
            } else {
                if (web != null) web.onResume();
                if (frame != null && InWindowSheets.isOpen()) frame.hideForSheet(true);
                if (frame != null) frame.active(true);
                script("window.active(" + !sheetHidden() + ")");
            }
        } else if (hasRenderer()) {
            main.postDelayed(release, RELEASE_AFTER_MS);
        }
        main.removeCallbacks(ticker);
        main.post(ticker);
        if (!inline) fullscreen(true);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        visibilityChanged();
        if (nativeView != null) {
            if (visibility != VISIBLE) {
                running = false;
                nativeView.setActive(false);
                main.removeCallbacks(release);
                main.postDelayed(release, RELEASE_AFTER_MS);
            } else if (attached) {
                main.removeCallbacks(release);
                main.removeCallbacks(ticker);
                main.post(ticker);
            }
        }
    }

    @Override
    protected void onVisibilityChanged(View view, int visibility) {
        super.onVisibilityChanged(view, visibility);
        visibilityChanged();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        setKeepScreenOn(false);
        ATTACHED.remove(this);
        NetworkNotice.removeConnectivityListener(connectionChanged);
        if (fullOwner.get() == this) {
            fullOwner.clear();
            refreshInline();
        }
        if (inlineOwner.get() == this) inlineOwner.clear();
        cover(false);
        running = false;
        main.removeCallbacks(ticker);
        main.postDelayed(release, RELEASE_AFTER_MS);
        if (bars.immersive()) fullscreen(false);
        if (nativeView != null) {
            nativeView.setActive(false);
        } else {
            script("window.active(false)");
            if (web != null) web.onPause();
            if (frame != null) frame.active(false);
        }
        super.onDetachedFromWindow();
    }

    /** The current track id shown by this view. */
    public String track() {
        return track;
    }

    /** The current track title shown by this view. */
    public String title() {
        return title;
    }

    /** The current track artist shown by this view. */
    public String artist() {
        return artist;
    }

    /** The hosting view instance. */
    public View hostView() {
        return this;
    }

    // ---- What the renderer asks for ----

    /**
     * What a renderer can ask of the app. The lyrics page calls the annotated methods by name, on a
     * thread of its own; every request is carried out on the main thread.
     */
    public final class Bridge {
        private String savedStudioTrack = "";
        private int savedStudioRow, savedStudioOffset;
        public void saveStudioRow(String id, int row, int offset, double top, boolean manual) {
            if (!track.equals(id)) return;
            savedStudioTrack = manual ? id : "";
            savedStudioRow = row;
            savedStudioOffset = offset;
            scrollTrack = id;
            scrollTop = Math.max(0, top);
            manualScroll = manual;
        }
        public int[] studioRow(String id) {
            return !id.isEmpty() && savedStudioTrack.equals(id) ? new int[]{savedStudioRow, savedStudioOffset} : null;
        }
        /** The view that owns this bridge. */
        public SpicyLyrics owner() {
            return SpicyLyrics.this;
        }

        /**
         * Saves the listener's own key for the Spicy Lyrics catalog, or the app's when it is empty.
         */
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
                String status = value.isEmpty()
                        ? "Checking available lyric sources…"
                        : "Own client key saved. Checking available syncs…";
                showCatalogStatus(status, true);
                load(true);
            });
        }

        @JavascriptInterface
        public void openCatalogDashboard() {
            main.post(() -> {
                try {
                    open("https://developers.spicylyrics.org/dashboard");
                } catch (Throwable ignored) {
                }
            });
        }

        /** The clock that positions are sampled on. */
        @JavascriptInterface
        public long uptime() {
            return SystemClock.elapsedRealtime();
        }

        /** Called when the page has drawn, so the background behind it is seen. */
        @JavascriptInterface
        public void firstFrame() {
            main.post(() -> {
                WebView target = web;
                if (target == null) return;
                target.postVisualStateCallback(generation, new WebView.VisualStateCallback() {
                    @Override
                    public void onComplete(long requestId) {
                        if (web == target && ready && startup != null) {
                            startup.setVisibility(VISIBLE);
                        }
                    }
                });
            });
        }

        /** Saves the settings of the page's own panel, a JSON object. */
        @JavascriptInterface
        public void saveLyricsSettings(String value) {
            if (value == null || value.length() > 2048) return;
            main.post(() -> {
                try {
                    JSONObject config = new JSONObject(value);
                    int offset = Math.max(-2000, Math.min(2000, config.optInt("offset")));
                    int scrollLead = Math.max(0, Math.min(800, config.optInt("scrollLead", 0)));
                    settings()
                            .edit()
                            .putInt("spicy_lyrics_offset", offset)
                            .putInt("spicy_lyrics_scroll_lead", scrollLead)
                            .putBoolean(
                                    "spicy_lyrics_smooth_scroll", config.optBoolean("smooth", true))
                            .putBoolean("spicy_lyrics_horizontal", config.optBoolean("horizontal"))
                            .putBoolean("spicy_lyrics_romanized", config.optBoolean("romanized"))
                            .putBoolean(
                                    "spicy_lyrics_seek_compensation",
                                    config.optBoolean("seekCompensation", true))
                            .apply();
                    settingsRevision++;
                } catch (Throwable ignored) {
                }
            });
        }

        /** Notes where the listener scrolled to, for a page that is made anew. */
        @JavascriptInterface
        public void rememberScroll(String id, double top, boolean manual) {
            main.post(() -> {
                if (!track.equals(id)) return;
                savedStudioTrack = "";
                scrollTrack = id;
                scrollTop = Math.max(0, top);
                manualScroll = manual;
            });
        }

        /**
         * Opens the page of a person who made lyrics, or of the lyrics themselves, in the browser.
         */
        @JavascriptInterface
        public void openProfile(String address) {
            if (address == null
                    || !(address.matches("https://spicylyrics\\.org/uid/[A-Za-z0-9_-]+")
                            || address.matches("https://lrc\\.red/(?:s/[A-Z0-9]{12})?")
                            || address.matches(
                                    "https://unison\\.boidu\\.dev/(?:song/[A-Za-z0-9_-]{11}|curator/[a-f0-9]{64})"))) {
                return;
            }
            main.post(() -> {
                try {
                    open(address);
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }

        private void open(String address) {
            getContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
        }

        /**
         * Saves the listener's timing for the current song, in milliseconds, and redraws the
         * lyrics. Does nothing when {@code song}, a value of {@link LyricsTrackOffsets#song}, is
         * not the current song any more.
         */
        public void setTiming(String song, int ms) {
            main.post(() -> {
                if (loaded == null || song.isEmpty() || !songKey().equals(song)) return;
                LyricsTrackOffsets.set(getContext(), song, ms);
                publishLyrics();
            });
        }

        /** Applies a Quick look from the Studio settings sheet and redraws the lyrics. */
        public void applyLyricsLook(int index) {
            main.post(() -> {
                StudioPrefs.applyLook(settings(), index);
                settingsRevision++;
                publishSettings();
            });
        }

        /** Returns every Studio lyrics option to its default and redraws the lyrics. */
        public void resetLyricsLook() {
            main.post(() -> {
                SharedPreferences prefs = settings();
                StudioPrefs.reset(prefs);
                prefs.edit()
                        .remove("spicy_lyrics_dots")
                        .remove("spicy_lyrics_backing")
                        .remove("spicy_lyrics_smooth_scroll")
                        .remove("spicy_lyrics_romanized")
                        .apply();
                settingsRevision++;
                publishSettings();
            });
        }

        /** Applies a preference from the Studio settings sheet to the active renderer. */
        public void saveSetting(String setting, Object value) {
            main.post(() -> {
                String key = "spicy_lyrics_" + setting;
                SharedPreferences.Editor edit = settings().edit();
                if (value instanceof Boolean) {
                    edit.putBoolean(key, (Boolean) value);
                } else if (value instanceof Integer) {
                    edit.putInt(key, (Integer) value);
                } else if (value instanceof String) {
                    edit.putString(key, (String) value);
                } else {
                    return;
                }
                edit.apply();
                settingsRevision++;
                publishSettings();
                if ("auto_timing".equals(setting)) publishLyrics();
            });
        }

        /** Carries out a control of the renderer, such as "play" or, with a position, "seek". */
        @JavascriptInterface
        public void action(String name, double value) {
            main.post(() -> {
                try {
                    perform(name, value);
                } catch (Throwable error) {
                    Log.w("SpicyPlayback", "Control failed: " + error.getClass().getSimpleName());
                }
            });
        }

        private void perform(String name, double value) throws Exception {
            switch (name) {
                case "close":
                case "expand":
                case "fullscreen":
                    if (action != null) action.run();
                    break;
                case "retry":
                    SpicyData.retry();
                    load();
                    break;
                case "settings":
                    settingsOpen = value != 0;
                    break;
                case "translation":
                    saveSetting("translate", value != 0);
                    break;
                case "studio":
                    saveSetting("style", value != 0 ? "studio" : "classic");
                    break;
                case "ttml-status":
                    script("window.ttmlState(" + LyricsImport.status(this) + ")");
                    break;
                case "ttml-import":
                    LyricsImport.pick(this);
                    break;
                case "ttml-remove":
                    LyricsImport.remove(this);
                    break;
                case "seek":
                    seek((long) value);
                    break;
                case "play":
                    if (PlayingTrack.playing()) {
                        SongPlayer.INSTANCE.pause();
                    } else {
                        SongPlayer.INSTANCE.play();
                    }
                    break;
                case "next":
                case "previous":
                    skip(name.equals("next"));
                    break;
                default:
            }
        }

        private void seek(long position) {
            if (!track.equals(PlayingTrack.currentId()) || waitingMetadata) return;
            if (SongPlayer.INSTANCE.webPlaybackActive()) SpicyStreamClock.invalidate();
            SongPlayer.INSTANCE.seekTo(Math.max(0L, position));
        }

        /** Skips, but not twice for one press. */
        private void skip(boolean next) {
            if (SystemClock.uptimeMillis() - lastSkip < 400) return;
            lastSkip = SystemClock.uptimeMillis();
            PlaybackCommands commands = service.get();
            if (commands != null) commands.skip(next);
        }
    }
}
