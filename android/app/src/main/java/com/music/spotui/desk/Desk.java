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

package com.music.spotui.desk;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;

/** Coordinates the desktop playback interface. */
public final class Desk {
    static final String TAG = "SpotishitDesk";
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final int NOW = 0;
    static final int QUEUE = 1;
    static final int LYRICS = 2;

    private static WeakReference<Activity> owner = new WeakReference<Activity>(null);
    private static WeakReference<Object> navRef = new WeakReference<Object>(null);
    private static FrameLayout content;
    private static View compose;
    private static View centerBack;
    private static Shell shell;
    private static FrameLayout sideCard;
    private static FrameLayout rightCard;
    private static View sideHost;
    private static View rightHost;
    private static int hostedMode = -1;
    private static Object activeState;
    private static Object lyricsState;
    private static Drawable savedBackground;
    private static View.OnLayoutChangeListener sizeListener;
    private static Object destinationListener;
    private static Object listenedNav;
    private static View lastSearchRoot;
    private static View movedField;
    private static boolean ticking;
    private static boolean started = true;
    private static int lastW;
    private static int lastH;
    private static String route = "";
    private static float sideWidth = 280f;
    private static float rightWidth = 340f;
    private static boolean libraryCollapsed;
    private static boolean libraryRail;
    private static int actualRightWidth;
    private static Object paneState;
    private static String searchOrigin = "";

    static boolean active;
    static boolean rightOpen;
    static boolean rightShown;
    static boolean sideShown = true;
    static int rightMode = NOW;
    static Object playerVm;
    static final Now now = new Now();

    static DeskTop top;
    static DeskPlayer player;
    static DeskFull full;

    static int gap;
    static int topH;
    static int playerH;
    static int centerL;
    static int centerT;
    static int centerR;
    static int centerB;

    private Desk() {
    }

    static final class Now {
        String title = "";
        String singer = "";
        String album = "";
        String cover = "";
        String spotifyId = "";
        int id;
        boolean playing;
        boolean shuffle;
        com.music.spotui.di.TrackRepeat repeat = com.music.spotui.di.TrackRepeat.OFF;
        boolean liked;
        long position;
        long duration;
        List<?> queue = Collections.EMPTY_LIST;
        int index = -1;
        Object song;

        boolean empty() {
            return title.length() == 0;
        }
    }

    public static void orient(Activity a) {
        try {
            Configuration c = a.getResources().getConfiguration();
            boolean large = c.smallestScreenWidthDp >= 600 || isChromebook(a);
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Rect bounds=a.getWindowManager().getMaximumWindowMetrics().getBounds();
                float density=a.getResources().getDisplayMetrics().density;
                large|=Math.min(bounds.width(),bounds.height())/density>=480f && Math.max(bounds.width(),bounds.height())/density>=840f;
            }
            a.setRequestedOrientation(large ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Throwable error) {
            a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
    }

    private static int chromebook = -1;

    static boolean isChromebook(Context c) {
        if (chromebook < 0) {
            boolean arc = false;
            try {
                arc = c.getPackageManager().hasSystemFeature("org.chromium.arc") || c.getPackageManager().hasSystemFeature("org.chromium.arc.device_management");
            } catch (Throwable ignored) {
            }
            chromebook = arc ? 1 : 0;
        }
        return chromebook == 1;
    }

    public static void attach(Activity a) {
        try {
            install(a);
        } catch (Throwable error) {
            Log.w(TAG, "attach failed", error);
        }
        DeskBattery.schedule(a);
    }

    private static void install(Activity a) {
        if (owner.get() != a) {
            teardown();
        }
        owner = new WeakReference<Activity>(a);
        FrameLayout host = (FrameLayout) a.findViewById(android.R.id.content);
        if (host == null) {
            return;
        }
        content = host;
        state();
        sizeListener = new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l != lastW || b - t != lastH) {
                    lastW = r - l;
                    lastH = b - t;
                    MAIN.post(EVALUATE);
                }
            }
        };
        host.addOnLayoutChangeListener(sizeListener);
        host.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            public void onChildViewAdded(View parent, View child) {
                if (active) {
                    MAIN.post(PLACE_SEARCH);
                }
            }

            public void onChildViewRemoved(View parent, View child) {
                if (child == lastSearchRoot) {
                    lastSearchRoot = null;
                    restorePill();
                }
            }
        });
        MAIN.post(EVALUATE);
    }

    private static final Runnable EVALUATE = new Runnable() {
        public void run() {
            evaluate();
        }
    };

    private static final Runnable PLACE_SEARCH = new Runnable() {
        public void run() {
            placeSearch();
        }
    };

    private static void teardown() {
        if (active) {
            leave();
        }
        if (content != null) {
            if (sizeListener != null) {
                content.removeOnLayoutChangeListener(sizeListener);
            }
            content.setOnHierarchyChangeListener(null);
        }
        unlisten();
        sizeListener = null;
        content = null;
        compose = null;
        centerBack = null;
        shell = null;
        sideCard = null;
        rightCard = null;
        sideHost = null;
        rightHost = null;
        hostedMode = -1;
        top = null;
        player = null;
        full = null;
        playerVm = null;
        lyricsState = null;
        lastW = 0;
        lastH = 0;
    }

    public static Activity activity() {
        return owner.get();
    }

    public static Object nav() {
        return navRef.get();
    }

    public static void nav(Object controller) {
        if (controller != null && navRef.get() != controller) {
            navRef = new WeakReference<Object>(controller);
            if (active) {
                MAIN.post(new Runnable() {
                    public void run() {
                        listen();
                        ensureSide();
                    }
                });
            }
        }
    }

    public static boolean bar(boolean visible) {
        Object state = state();
        if (state == null) {
            return visible && !active;
        }
        return visible && !DeskKit.yes(DeskKit.value(state));
    }

    private static Object hiddenModifier;
    private static Method thenMethod;

    public static Object hideModifier(Object modifier) {
        Object state = state();
        boolean hide = state == null ? active : DeskKit.yes(DeskKit.value(state));
        if (!hide || modifier == null) {
            return modifier;
        }
        try {
            if (hiddenModifier == null) {
                Class<?> mod = Class.forName("androidx.compose.ui.Modifier");
                Method size = Class.forName("androidx.compose.foundation.layout.SizeKt").getMethod("requiredSize-3ABfNKs", mod, float.class);
                Method clip = Class.forName("androidx.compose.ui.draw.ClipKt").getMethod("clipToBounds", mod);
                Object zero = size.invoke(null, field(null, "androidx.compose.ui.Modifier", "Companion"), Float.valueOf(0f));
                hiddenModifier = clip.invoke(null, zero);
                thenMethod = mod.getMethod("then", mod);
            }
            return thenMethod.invoke(hiddenModifier, modifier);
        } catch (Throwable error) {
            return modifier;
        }
    }

    public static boolean controls(boolean execute) {
        return execute && !isActive();
    }

    public static boolean stickySearch(boolean execute) {
        return execute && !isActive();
    }

    public static boolean ambience(boolean execute) {
        return execute;
    }

    public static boolean isActive() {
        Object value=state();
        return value==null?active:DeskKit.yes(DeskKit.value(value));
    }

    public static boolean staticAmbience() {
        return isActive();
    }

    public static Object stickyBar(Object bar) { return isActive() ? null : bar; }
    public static int legacyClickMask(int defaults) { return isActive() ? defaults & ~4 : defaults; }

    public static Object playerStack(Object modifier) {
        if(!isActive())return modifier;
        Object base=DeskKit.field(null,"androidx.compose.ui.Modifier","Companion");
        return DeskKit.statik("androidx.compose.foundation.layout.SizeKt","fillMaxWidth$default",base,Float.valueOf(0f),Integer.valueOf(1),null);
    }

    public static Object noStatusBarsPadding(Object modifier) {
        if (isActive()) {
            return modifier;
        }
        Object padded = DeskKit.statik("androidx.compose.foundation.layout.WindowInsetsPadding_androidKt", "statusBarsPadding", modifier);
        // Callers cast the result to a non-null Modifier, so a failed lookup returns the input
        // unchanged instead of null.
        return padded == null ? modifier : padded;
    }

    public static Object filterRowModifier(Object modifier, Object scroll) {
        return modifier;
    }

    public static Object noNavigationBarsPadding(Object modifier) {
        if (isActive()) {
            return modifier;
        }
        Object padded = DeskKit.statik("androidx.compose.foundation.layout.WindowInsetsPadding_androidKt", "navigationBarsPadding", modifier);
        // The Compose helper is a composable entry point; when the lookup cannot call it the
        // modifier is returned unchanged so the surrounding layout still composes.
        return padded == null ? modifier : padded;
    }

    public static float profileSpace(float dp) {
        return isActive() && dp >= 20f ? Math.max(16f, dp * 0.8f) : dp;
    }

    public static float headerSpace(float dp) {
        return isActive() ? 0f : dp;
    }

    public static Object heroModifier(Object modifier) {
        if (!isActive()) {
            return modifier;
        }
        return hideModifier(modifier == null ? DeskKit.field(null, "androidx.compose.ui.Modifier", "Companion") : modifier);
    }

    public static Object playerArtwork(Object modifier) {
        if (!isActive()) {
            return modifier;
        }
        Object base = DeskKit.field(null, "androidx.compose.ui.Modifier", "Companion");
        Object full = DeskKit.statik("androidx.compose.foundation.layout.SizeKt", "fillMaxWidth$default", base, Float.valueOf(0f), Integer.valueOf(1), null);
        DeskKit.value(paneState);
        float width = actualRightWidth > 0 ? actualRightWidth / DeskKit.density : rightWidth;
        return DeskKit.statik("androidx.compose.foundation.layout.SizeKt", "height-3ABfNKs", full, Float.valueOf(width - 32f));
    }

    public static boolean artistPopup(final String names, final Object callback) {
        if (!isActive()) {
            return false;
        }
        MAIN.post(new Runnable() {
            public void run() {
                dismissSearch();
                DeskProfile.dismiss();
                String target = DeskKit.str(DeskKit.statik("com.music.spotui.ui.navigation.RoutesKt", "artistRoute", DeskKit.firstArtist(names), ""));
                if (target.length() > 0 && callback instanceof kotlin.jvm.functions.Function1) {
                    ((kotlin.jvm.functions.Function1) callback).invoke(target);
                } else {
                    artist(DeskKit.firstArtist(names));
                }
            }
        });
        return true;
    }

    public static String lyricsScript(View view, String code) {
        // The TV lyrics stage draws its own background and artwork, so a lyrics view it owns is
        // rendered in the same full-screen desktop layout as the Desk full-screen player.
        boolean tvHost = com.music.spotui.ui.tv.TvLyricsBridge.owns(view);
        if ((isActive() || tvHost) && code.startsWith("window.init(") && !DeskKit.yes(DeskKit.field(view, null, "inline"))) {
            view.setBackgroundColor(0);
            Object startup = DeskKit.field(view, null, "startup");
            if (startup instanceof View) {
                ((View) startup).setAlpha(0f);
            }
        }
        if (!code.startsWith("window.init(")) {
            return code;
        }
        if (tvHost) {
            // Lyrics are read from across the room, so the TV uses a larger base size; the user's
            // lyric size setting still scales it.
            // The remote never focuses elements inside the lyrics, so the browser's keyboard focus
            // ring (a white and orange frame around the scrolling area) is hidden.
            return code + ";window.desktopMode(true,false);document.documentElement.style.setProperty('--lyric-size','clamp(32px,6.4vw,64px)')"
                + ";if(!document.getElementById('tv-no-focus-ring')){var s=document.createElement('style');s.id='tv-no-focus-ring';"
                + "s.textContent='*:focus,*:focus-visible{outline:none!important;box-shadow:none!important}';document.head.append(s)}";
        }
        return code + ";window.desktopMode(" + active + "," + (isActive() && (full==null || !full.isOpen())) + ")";
    }

    public static Object marquee(Object modifier, int iterations, int mode, int repeat, int delay, Object spacing, float velocity, int defaults, Object ignored) {
        return isActive() ? modifier : DeskKit.statik("androidx.compose.foundation.BasicMarqueeKt", "basicMarquee-1Mj1MLw$default", modifier, Integer.valueOf(iterations), Integer.valueOf(mode), Integer.valueOf(repeat), Integer.valueOf(delay), spacing, Float.valueOf(velocity), Integer.valueOf(defaults), ignored);
    }

    public static Object dotsModifier(Object modifier) {
        return isActive() ? DeskKit.statik("androidx.compose.ui.draw.RotateKt", "rotate", modifier, Float.valueOf(90f)) : modifier;
    }

    public static void lyricsVisibility(View view) {
        Handler handler = (Handler) DeskKit.field(view, null, "main");
        Runnable ticker = (Runnable) DeskKit.field(view, null, "ticker");
        if (handler == null || ticker == null || !DeskKit.yes(DeskKit.field(view, null, "attached"))) {
            return;
        }
        handler.removeCallbacks(ticker);
        if (view.getWindowVisibility() == View.VISIBLE && view.isShown()) {
            handler.post(ticker);
        } else {
            ticker.run();
            handler.removeCallbacks(ticker);
        }
    }

    public static long backdropInterval(long interval) {
        return isActive() ? 1000L : interval;
    }

    private static Object ambientState;

    public static Object ambientFloat(Object transition, float from, float to, Object spec, String label, Object composer, int flags, int defaults) {
        if (!isActive()) {
            return DeskKit.statik("androidx.compose.animation.core.InfiniteTransitionKt", "animateFloat", transition, Float.valueOf(from), Float.valueOf(to), spec, label, composer, Integer.valueOf(flags), Integer.valueOf(defaults));
        }
        if (ambientState == null) {
            ambientState = newState(Float.valueOf(0.25f));
        }
        return ambientState;
    }

    public static String canvas(String url) {
        Activity a = activity();
        if (url != null && isActive() && a != null && DeskKit.lowPower(a)) {
            return null;
        }
        return url;
    }

    public static float aspect(float ratio) {
        if (!isActive() || centerL == 0) {
            return ratio;
        }
        float widthDp = (lastW - centerL - centerR) / DeskKit.density;
        return Math.max(ratio, widthDp / 340f);
    }

    static int lastWidth() {
        return lastW;
    }

    static int lastHeight() {
        return lastH;
    }

    static float centerWidthDp() {
        DeskKit.value(paneState);
        return (lastW-centerL-centerR)/DeskKit.density;
    }

    public static long releaseDelay(long delay) { return isActive() ? 0L : delay; }

    public static long likedColor(long argb) {
        if (!isActive()) {
            return argb;
        }
        int c = (int) argb;
        switch (c) {
            case 0xff314e5a:
                return 0xff4a2470L;
            case 0xff22353c:
                return 0xff241430L;
            case 0xff3d6272:
                return 0xff5b2a8cL;
            case 0xff5a8798:
                return ((long) DeskKit.blend(DeskKit.brand, 0xff8b3dff, 0.35f)) & 0xffffffffL;
            default:
                return argb;
        }
    }

    public static int likedBar(int color) {
        if (!isActive()) {
            return color;
        }
        return DeskKit.blend(DeskKit.blend(0xff5b2a8c, DeskKit.brand, 0.18f), com.music.spotui.stream.ThemeStore.map(0xff182225), 0.42f);
    }

    public static boolean glowAnimated() {
        return !isActive();
    }

    public static Object lyricsCard(Object factory) {
        return DeskCard.wrapFactory(factory);
    }

    public static long libraryTitle(long size) {
        if (!isActive()) {
            return size;
        }
        float value = Float.intBitsToFloat((int) (size & 0xffffffffL));
        if (value <= 18f) {
            return size;
        }
        return (size & 0xffffffff00000000L) | (Float.floatToIntBits(18f) & 0xffffffffL);
    }

    public static float compact(float dp) {
        if (!isActive()) {
            return dp;
        }
        return Math.min(dp, 34f);
    }

    static void showAccount() {
        Object vm = viewModel("com.music.spotui.ui.viewmodel.LibraryViewModel");
        Object response = DeskKit.call(DeskKit.call(vm, "getAccount"), "getValue");
        Object account = DeskKit.call(response, "getData");
        if (account == null) {
            try {
                account = new com.music.spotui.data.entity.AccountModel();
            } catch (Throwable error) {
                return;
            }
        }
        final Object libraryVm = vm;
        DeskProfile.show(account, DeskHost.action(new Runnable() {
            public void run() {
                refreshLibrary();
            }
        }));
    }

    static void refreshLibrary() {
        DeskKit.call(viewModel("com.music.spotui.ui.viewmodel.LibraryViewModel"),"refresh");
        Object liked=DeskKit.field(null,"com.music.spotui.ui.viewmodel.LikedSongsViewModel","activeInstance");
        if(liked!=null)DeskKit.call(liked,"refresh");
    }

    static void expandLyrics() {
        if (full != null && full.isOpen()) {
            return;
        }
        showRight(LYRICS);
    }

    public static void lyricsState(Object state) {
        if (state != null) {
            lyricsState = state;
        }
    }

    public static boolean panelUp(Object nav) {
        if (!active) {
            return false;
        }
        if (full != null && full.isOpen()) {
            full.close();
            return true;
        }
        if (rightMode == QUEUE) {
            showRight(NOW);
        } else {
            closeRight();
        }
        return true;
    }

    public static boolean searchHidden(boolean hidden) {
        if (!active) {
            return hidden;
        }
        return hidden && searchMode() == 2;
    }

    public static int searchFit(int bottom) {
        if (!active) {
            return bottom;
        }
        if (searchMode() != 2) {
            return 0;
        }
        return Math.max(centerB, imeBottom());
    }

    public static void searchRender() {
        if (active) {
            placeSearch();
        }
    }

    public static void destroyed(Activity a) {
        try {
            if (a != null && a.isFinishing() && !a.isChangingConfigurations() && isChromebook(a)) {
                Object sp = songPlayer();
                if (sp != null) {
                    exact(sp, "pause", new Class<?>[0]);
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "close pause failed", error);
        }
        if (a == owner.get()) {
            teardown();
        }
    }

    private static int imeBottom() {
        try {
            if (content == null || Build.VERSION.SDK_INT < 30) {
                return 0;
            }
            WindowInsets wi = content.getRootWindowInsets();
            return wi == null ? 0 : wi.getInsets(WindowInsets.Type.ime()).bottom;
        } catch (Throwable error) {
            return 0;
        }
    }

    static Object field(Object target, String cls, String name) {
        return DeskKit.field(target, cls, name);
    }

    private static View searchRoot() {
        Object root = field(null, "com.music.spotui.play.SearchOverlay", "root");
        return root instanceof View ? (View) root : null;
    }

    private static int searchMode() {
        return DeskKit.num(field(null, "com.music.spotui.play.SearchOverlay", "mode"));
    }

    private static Object state() {
        if (activeState == null) {
            activeState = newState(Boolean.FALSE);
        }
        return activeState;
    }

    static Object newState(Object initial) {
        try {
            Class<?> kt = Class.forName("androidx.compose.runtime.SnapshotStateKt");
            for (Method m : kt.getMethods()) {
                if (m.getName().equals("mutableStateOf$default") && m.getParameterTypes().length == 4) {
                    return m.invoke(null, initial, null, Integer.valueOf(2), null);
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "state failed", error);
        }
        return null;
    }

    private static void evaluate() {
        Activity a = activity();
        if (a == null || content == null || a.isFinishing()) {
            return;
        }
        DeskKit.style(a);
        int w = content.getWidth();
        int h = content.getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        float d = DeskKit.density;
        boolean want = w / d >= 840f && h / d >= 480f;
        try {
            if (want && !active) {
                enter(a);
            } else if (!want && active) {
                leave();
            } else if (active) {
                relayout();
            }
        } catch (Throwable error) {
            Log.w(TAG, "layout switch failed", error);
        }
    }

    private static View findCompose() {
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child.getClass().getName().endsWith("ComposeView")) {
                return child;
            }
        }
        return null;
    }

    private static void enter(Activity a) {
        compose = findCompose();
        if (compose == null) {
            return;
        }
        float wDp = content.getWidth() / DeskKit.density;
        android.content.SharedPreferences prefs = a.getSharedPreferences("spotishit_desk",0);
        sideWidth = prefs.getFloat("side_width",280f);
        rightWidth = prefs.getFloat("right_width",340f);
        libraryCollapsed = prefs.getBoolean("library_collapsed",false);
        rightOpen = wDp >= 1280f;
        rightMode = NOW;
        sideShown = true;
        if (shell == null) {
            top = new DeskTop(a);
            player = new DeskPlayer(a);
            full = new DeskFull(a);
            sideCard = card(a);
            rightCard = card(a);
            shell = new Shell(a);
            shell.addView(top.view);
            shell.addView(sideCard);
            shell.addView(rightCard);
            shell.addView(full.view);
            shell.addView(player.view);
            centerBack = new View(a);
            centerBack.setBackground(DeskKit.card(DeskKit.card, 10, true));
        }
        if (centerBack.getParent() == null) {
            content.addView(centerBack, 0, new FrameLayout.LayoutParams(0, 0));
        }
        if (shell.getParent() == null) {
            content.addView(shell, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        savedBackground = content.getBackground();
        content.setBackgroundColor(DeskKit.bg);
        DeskKit.clip(compose, 10f, false);
        active = true;
        DeskKit.set(state(), Boolean.TRUE);
        captionMode(true);
        listen();
        ensureSide();
        if (rightOpen) {
            showRight(NOW);
        }
        relayout();
        String r = currentRoute();
        if (r.length() > 0) {
            onRoute(r);
        }
        tick();
    }

    private static void leave() {
        active = false;
        captionMode(false);
        DeskKit.set(state(), Boolean.FALSE);
        if (full != null) {
            full.close();
        }
        DeskProfile.dismiss();
        dropRight();
        dropSide();
        restorePill();
        if (shell != null && shell.getParent() != null) {
            content.removeView(shell);
        }
        if (centerBack != null && centerBack.getParent() != null) {
            content.removeView(centerBack);
        }
        if (compose != null) {
            ViewGroup.LayoutParams lp = compose.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) lp).setMargins(0, 0, 0, 0);
                compose.setLayoutParams(lp);
            }
            compose.setClipToOutline(false);
            compose.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            compose.setVisibility(View.VISIBLE);
        }
        View root = searchRoot();
        if (root != null && root.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) root.getLayoutParams();
            p.width = ViewGroup.LayoutParams.MATCH_PARENT;
            p.height = ViewGroup.LayoutParams.MATCH_PARENT;
            p.gravity = Gravity.NO_GRAVITY;
            p.leftMargin = 0;
            p.topMargin = 0;
            p.rightMargin = 0;
            root.setLayoutParams(p);
            root.setClipToOutline(false);
            root.setElevation(0);
        }
        if (content != null) {
            content.setBackground(savedBackground);
        }
    }

    private static FrameLayout card(Context c) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(DeskKit.card(DeskKit.card, 10, true));
        DeskKit.clip(f, 10, false);
        return f;
    }

    private static void ensureSide() {
        if (!active || sideHost != null || nav() == null || sideCard == null) {
            return;
        }
        Activity a = activity();
        if (a == null) {
            return;
        }
        try {
            sideHost = new DeskLibrary(a);
            sideCard.addView(sideHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable error) {
            Log.w(TAG, "library host failed", error);
        }
    }

    private static void dropSide() {
        if (sideHost != null && sideCard != null) {
            sideCard.removeView(sideHost);
        }
        sideHost = null;
    }

    static void showRight(int mode) {
        if (!active || rightCard == null) {
            return;
        }
        rightOpen = true;
        rightMode = mode;
        if (hostedMode != mode || rightHost == null) {
            dropRight();
            Activity a = activity();
            if (a != null && nav() != null) {
                try {
                    if (mode == LYRICS) {
                        rightHost = new DeskLyrics(a);
                    } else {
                    final Method screen = mode == QUEUE
                            ? DeskHost.composable("com.music.spotui.ui.screens.QueueScreenKt", "QueueScreen", 3)
                            : DeskHost.composable("com.music.spotui.ui.screens.PlayerScreenKt", "PlayerScreen", 3);
                    rightHost = DeskHost.view(a, new DeskHost.Body() {
                        public void compose(Object composer) {
                            Object n = nav();
                            if (n != null) {
                                DeskHost.call(screen, null, n, composer, Integer.valueOf(0));
                            }
                        }
                    });
                    }
                    rightCard.addView(rightHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    hostedMode = mode;
                } catch (Throwable error) {
                    Log.w(TAG, "panel host failed", error);
                }
            }
        }
        relayout();
    }

    static void closeRight() {
        rightOpen = false;
        dropRight();
        relayout();
    }

    private static void dropRight() {
        if (rightHost != null && rightCard != null) {
            DeskKit.call(rightHost, "disposeComposition");
            rightCard.removeView(rightHost);
        }
        rightHost = null;
        hostedMode = -1;
        lyricsState = null;
    }

    static void toggleRight(int mode) {
        if (full != null && full.isOpen()) {
            full.close();
        }
        if (rightOpen && rightMode == mode && rightHost != null) {
            closeRight();
        } else {
            showRight(mode);
        }
    }

    static void relayout() {
        if (!active || content == null || compose == null || shell == null) {
            return;
        }
        int w = content.getWidth();
        int h = content.getHeight();
        int statusTop = 0;
        int navBottom = 0;
        try {
            WindowInsets wi = content.getRootWindowInsets();
            if (wi != null && (full == null || !full.isOpen())) {
                if (Build.VERSION.SDK_INT >= 30) {
                    statusTop = wi.getInsets(WindowInsets.Type.statusBars()).top;
                    navBottom = wi.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } else {
                    statusTop = wi.getSystemWindowInsetTop();
                    navBottom = wi.getStableInsetBottom();
                }
            }
        } catch (Throwable ignored) {
        }
        gap = DeskKit.dp(8);
        int captionTop = 0;
        int captionReserve = 0;
        try {
            WindowInsets wi = content.getRootWindowInsets();
            if (wi != null && Build.VERSION.SDK_INT >= 30 && (full == null || !full.isOpen())) {
                captionTop = wi.getInsets(WindowInsets.Type.captionBar()).top;
                if (captionTop > 0 && transparentCaption) {
                    captionReserve = captionButtons(wi, content.getWidth());
                }
            }
        } catch (Throwable ignored) {
        }
        if (captionReserve > 0) {
            topH = Math.max(DeskKit.dp(60), captionTop) + statusTop;
        } else {
        topH = DeskKit.dp(52) + Math.max(statusTop, captionTop);
        }
        top.captionReserve(captionReserve, captionTop);
        top.resize(w);
        playerH = DeskKit.dp(72) + navBottom;
        float wDp = w / DeskKit.density;
        int sideW = DeskKit.dp(libraryCollapsed ? 72f : Math.max(200f, Math.min(520f, sideWidth)));
        int rightW = DeskKit.dp(Math.max(256f, Math.min(520f, rightWidth)));
        int minCenter = DeskKit.dp(420);
        sideW = Math.min(sideW, Math.max(DeskKit.dp(72), w - gap * 3 - minCenter));
        rightW = Math.min(rightW, Math.max(DeskKit.dp(256), w - DeskKit.dp(72) - gap * 4 - minCenter));
        actualRightWidth = rightW;
        boolean wantRight = rightOpen && rightHost != null;
        sideShown = true;
        int centerWidth = w - gap * 3 - sideW - (wantRight ? rightW + gap : 0);
        if (centerWidth < minCenter && wantRight) {
            sideW = DeskKit.dp(72);
            centerWidth = w - gap * 3 - sideW - rightW - gap;
        }
        rightShown = wantRight && centerWidth >= minCenter;
        if (!rightShown) {
            sideShown = true;
        }
        libraryRail = sideW <= DeskKit.dp(80);
        if (sideHost instanceof DeskLibrary) ((DeskLibrary) sideHost).rail(libraryRail);
        int left = sideShown ? gap + sideW + gap : gap;
        int rightEdge = rightShown ? w - gap - rightW - gap : w - gap;
        centerL = left;
        centerT = topH;
        centerR = w - rightEdge;
        centerB = playerH;
        Long size = Long.valueOf(((long)(rightEdge-left) << 32) | ((long)rightW & 0xffffffffL));
        if (paneState == null) paneState = newState(size); else DeskKit.set(paneState,size);
        shell.place(gap, sideShown ? sideW : 0, rightShown ? rightW : 0);
        FrameLayout.LayoutParams bp = (FrameLayout.LayoutParams) centerBack.getLayoutParams();
        bp.width = Math.max(0, rightEdge - left);
        bp.height = Math.max(0, h - topH - playerH);
        bp.leftMargin = left;
        bp.topMargin = topH;
        centerBack.setLayoutParams(bp);
        int inset = 0;
        if (route.startsWith(routeOf("Settings")) || route.startsWith(routeOf("Login"))) {
            inset = Math.max(0, (rightEdge - left - DeskKit.dp(880)) / 2);
        }
        ViewGroup.LayoutParams lp = compose.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
            int l = centerL + inset;
            int r = centerR + inset;
            if (m.leftMargin != l || m.topMargin != centerT || m.rightMargin != r || m.bottomMargin != centerB) {
                m.setMargins(l, centerT, r, centerB);
                compose.setLayoutParams(m);
            }
        }
        boolean covered = full != null && full.isOpen();
        if (covered) {
            full.resize();
        }
        sideCard.setVisibility(sideShown && !covered ? View.VISIBLE : View.GONE);
        rightCard.setVisibility(rightShown && !covered ? View.VISIBLE : View.GONE);
        top.view.setVisibility(covered ? View.INVISIBLE : View.VISIBLE);
        compose.setVisibility(covered ? View.INVISIBLE : View.VISIBLE);
        centerBack.setVisibility(covered ? View.INVISIBLE : View.VISIBLE);
        placeSearch();
        player.panels();
        DeskProfile.relayout();
    }

    private static boolean transparentCaption;

    private static void captionMode(boolean on) {
        Activity a = activity();
        if (a == null || Build.VERSION.SDK_INT < 35) {
            transparentCaption = false;
            return;
        }
        try {
            android.view.WindowInsetsController c = a.getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsAppearance(on ? 0x100 : 0, 0x100);
                transparentCaption = on;
            }
        } catch (Throwable error) {
            transparentCaption = false;
        }
    }

    private static int captionButtons(WindowInsets wi, int width) {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            return DeskKit.dp(150);
        }
        try {
            Object rects = WindowInsets.class.getMethod("getBoundingRects", int.class).invoke(wi, Integer.valueOf(WindowInsets.Type.captionBar()));
            if (rects instanceof List) {
                int left = width;
                for (Object o : (List<?>) rects) {
                    if (o instanceof Rect && ((Rect) o).left > width / 2) {
                        left = Math.min(left, ((Rect) o).left);
                    }
                }
                if (left < width) {
                    return width - left;
                }
            }
        } catch (Throwable ignored) {
        }
        return DeskKit.dp(150);
    }

    private static void placeSearch() {
        if (!active || content == null || top == null) {
            return;
        }
        View root = searchRoot();
        if (full != null && full.isOpen() && root != null) {
            dismissSearch();
            return;
        }
        if (root == null || root.getParent() != content) {
            restorePill();
            return;
        }
        lastSearchRoot = root;
        Object in = field(null, "com.music.spotui.play.SearchOverlay", "input");
        if (in instanceof EditText) {
            EditText input = (EditText) in;
            View fieldView = (View) input.getParent();
            if (fieldView != null && fieldView.getParent() != top.slot) {
                ViewGroup row = (ViewGroup) fieldView.getParent();
                if (row != null) {
                    row.removeView(fieldView);
                    row.setVisibility(View.GONE);
                }
                top.adopt(fieldView, input);
                movedField = fieldView;
                input.requestFocus();
            }
        }
        Object header = field(null, "com.music.spotui.play.SearchOverlay", "header");
        if (header instanceof View) {
            View h = (View) header;
            h.setBackgroundColor(DeskKit.card);
            if (h.getPaddingTop() != 0) {
                h.setPadding(h.getPaddingLeft(), 0, h.getPaddingRight(), h.getPaddingBottom());
            }
        }
        if (!(root.getLayoutParams() instanceof FrameLayout.LayoutParams)) {
            return;
        }
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) root.getLayoutParams();
        int mode = searchMode();
        boolean changed;
        if (mode != 2) {
            Rect pill = top.pillRect(content);
            int width = Math.min(DeskKit.dp(480), Math.max(pill.width(), DeskKit.dp(300)));
            android.widget.ListView list = (android.widget.ListView) field(null,"com.music.spotui.play.SearchOverlay","listView");
            int rows = list != null && list.getAdapter() != null ? list.getAdapter().getCount() : 4;
            int wanted = Math.min(420, Math.max(96, rows * 48 + 8));
            int height = Math.min(DeskKit.dp(wanted), content.getHeight() - pill.bottom - Math.max(playerH,imeBottom()) - DeskKit.dp(8));
            changed = p.width != width || p.height != height || p.leftMargin != pill.left || p.topMargin != pill.bottom + DeskKit.dp(6);
            p.width = width;
            p.height = Math.max(DeskKit.dp(96), height);
            p.gravity = Gravity.TOP | Gravity.START;
            p.leftMargin = pill.left;
            p.topMargin = pill.bottom + DeskKit.dp(6);
            p.rightMargin = 0;
            p.bottomMargin = 0;
            root.setElevation(DeskKit.dp(18));
        } else {
            changed = p.width != ViewGroup.LayoutParams.MATCH_PARENT || p.height != ViewGroup.LayoutParams.MATCH_PARENT || p.leftMargin != centerL || p.topMargin != centerT || p.rightMargin != centerR || p.bottomMargin != Math.max(centerB, imeBottom());
            p.width = ViewGroup.LayoutParams.MATCH_PARENT;
            p.height = ViewGroup.LayoutParams.MATCH_PARENT;
            p.gravity = Gravity.NO_GRAVITY;
            p.leftMargin = centerL;
            p.topMargin = centerT;
            p.rightMargin = centerR;
            p.bottomMargin = Math.max(centerB, imeBottom());
            root.setElevation(0);
        }
        if (changed) {
            root.setLayoutParams(p);
        }
        if (!root.getClipToOutline()) {
            DeskKit.clip(root, 10f, false);
        }
        compactSearch(root);
    }

    private static void compactSearch(View view) {
        if(view instanceof android.widget.ImageView && "More options".equals(view.getContentDescription()) && !(((android.widget.ImageView)view).getDrawable() instanceof DeskIcons)){
            ((android.widget.ImageView)view).setImageDrawable(new DeskIcons(DeskIcons.MORE,DeskKit.sub,DeskKit.dp(22)));
        }
        if (view instanceof android.widget.TextView && !(view instanceof EditText)) {
            android.widget.TextView text = (android.widget.TextView)view;
            float sp = text.getTextSize() / text.getResources().getDisplayMetrics().scaledDensity;
            if (sp > 14.1f) text.setTextSize(14f);
            else if (sp > 12.1f && text.getTypeface() != null && !text.getTypeface().isBold()) text.setTextSize(12f);
        }
        if (view instanceof android.widget.ListView) {
            android.widget.ListView list = (android.widget.ListView)view;
            for (int i=0;i<list.getChildCount();i++) {
                View child = list.getChildAt(i);
                ViewGroup.LayoutParams lp = child.getLayoutParams();
                if (lp != null && lp.height > DeskKit.dp(56)) { lp.height = DeskKit.dp(56); child.setLayoutParams(lp); }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) compactSearch(group.getChildAt(i));
        }
    }

    public static boolean searchRouteMatches(boolean original, String destination) {
        return active ? destination.equals(searchOrigin) : original;
    }

    public static void searchHit(Object hit) {
        if (!active) return;
        int type = DeskKit.num(DeskKit.field(hit,null,"type"));
        if (type != 1 && type != 6) return;
        String text = DeskKit.str(field(null,"com.music.spotui.play.SearchOverlay","text"));
        final String query = text.isEmpty() ? DeskKit.str(DeskKit.field(hit,null,"title")) : text;
        MAIN.post(() -> { if (searchRoot()!=null) DeskKit.statik("com.music.spotui.play.SearchOverlay","submit",query); });
    }

    public static void pointer(android.view.MotionEvent event) {
        if (!active || event.getActionMasked()!=android.view.MotionEvent.ACTION_DOWN || content==null) return;
        View root=searchRoot();
        if (root==null || searchMode()==2 || top==null) return;
        int[] origin=new int[2];content.getLocationOnScreen(origin);
        int x=(int)event.getRawX()-origin[0], y=(int)event.getRawY()-origin[1];
        Rect box=new Rect(); root.getHitRect(box);
        if (!box.contains(x,y) && !top.pillRect(content).contains(x,y)) dismissSearch();
    }

    private static void restorePill() {
        if (movedField != null && top != null) {
            ViewGroup parent = (ViewGroup) movedField.getParent();
            if (parent != null) {
                parent.removeView(movedField);
            }
            movedField = null;
        }
        if (top != null) {
            top.release();
        }
    }

    private static void listen() {
        Object nav = nav();
        if (nav == null || nav == listenedNav) {
            return;
        }
        unlisten();
        try {
            final Class<?> type = Class.forName("androidx.navigation.NavController$OnDestinationChangedListener");
            destinationListener = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if (method.getName().equals("onDestinationChanged") && args != null && args.length > 1) {
                        final String r = DeskKit.str(DeskKit.call(args[1], "getRoute"));
                        MAIN.post(new Runnable() {
                            public void run() {
                                onRoute(r);
                            }
                        });
                        return null;
                    }
                    if (method.getName().equals("hashCode")) {
                        return Integer.valueOf(System.identityHashCode(proxy));
                    }
                    if (method.getName().equals("equals")) {
                        return Boolean.valueOf(args != null && proxy == args[0]);
                    }
                    if (method.getName().equals("toString")) {
                        return "DeskRoutes";
                    }
                    return null;
                }
            });
            Method add = DeskKit.method(nav.getClass(), "addOnDestinationChangedListener", 1);
            if (add != null) {
                add.invoke(nav, destinationListener);
                listenedNav = nav;
            }
        } catch (Throwable error) {
            Log.w(TAG, "route listener failed", error);
        }
    }

    private static void unlisten() {
        if (listenedNav != null && destinationListener != null) {
            try {
                Method remove = DeskKit.method(listenedNav.getClass(), "removeOnDestinationChangedListener", 1);
                if (remove != null) {
                    remove.invoke(listenedNav, destinationListener);
                }
            } catch (Throwable ignored) {
            }
        }
        listenedNav = null;
        destinationListener = null;
    }

    private static void onRoute(String r) {
        route = r == null ? "" : r;
        if (!active) {
            return;
        }
        String base = route.indexOf('/') > 0 ? route.substring(0, route.indexOf('/')) : route;
        int q = base.indexOf('?');
        if (q > 0) {
            base = base.substring(0, q);
        }
        if (base.equals(routeOf("Player"))) {
            popOrHome();
            showRight(NOW);
            return;
        }
        if (base.equals(routeOf("Queue"))) {
            popOrHome();
            showRight(QUEUE);
            return;
        }
        if (base.equals(routeOf("Library"))) {
            popOrHome();
            return;
        }
        relayout();
        if (top != null) {
            top.update();
        }
    }

    private static void popOrHome() {
        Object nav = nav();
        if (nav == null) {
            return;
        }
        if (DeskKit.call(nav, "getPreviousBackStackEntry") != null) {
            exact(nav, "popBackStack", new Class<?>[0]);
        } else {
            root("Home");
        }
    }

    static void tick() {
        if (ticking) {
            return;
        }
        ticking = true;
        MAIN.post(TICKER);
    }

    private static final Runnable TICKER = new Runnable() {
        public void run() {
            if (!active || shell == null || content == null) {
                ticking = false;
                return;
            }
            boolean visible = shell.isAttachedToWindow() && shell.getWindowVisibility() == View.VISIBLE && started;
            if (!visible) {
                ticking = false;
                return;
            }
            try {
                read();
                player.update(now);
                if (full != null && full.isOpen()) {
                    full.update(now);
                }
                if (sideHost == null) {
                    ensureSide();
                }
                if (sideHost instanceof DeskLibrary) ((DeskLibrary) sideHost).update();
                if (rightHost instanceof DeskLyrics) ((DeskLyrics) rightHost).update();
                DeskVolume.ensure();
            } catch (Throwable error) {
                Log.w(TAG, "tick failed", error);
            }
            boolean focused = shell.hasWindowFocus();
            MAIN.postDelayed(this, focused ? 1000L : 2500L);
        }
    };

    public static void stopped(Activity a) {
        Activity current = owner.get();
        if (current != null && current != a && !current.isFinishing() && !current.isDestroyed()) {
            return;
        }
        DeskKit.statik("com.music.spotui.lyrics.SpicyPerformance", "foreground", Boolean.FALSE);
        started(false);
    }

    public static void started(boolean value) {
        started = value;
        if (!value) {
            MAIN.removeCallbacks(TICKER);
            ticking = false;
            DeskProfile.dismiss();
            if (player != null) {
                player.sleep();
            }
        }
        if (value && active) {
            tick();
            if (player != null) {
                player.wake();
            }
        }
    }

    static Object viewModel(String className) {
        Activity a = activity();
        if (a == null) {
            return null;
        }
        try {
            Class<?> ownerType = Class.forName("androidx.lifecycle.ViewModelStoreOwner");
            Class<?> provider = Class.forName("androidx.lifecycle.ViewModelProvider");
            Object p = provider.getConstructor(ownerType).newInstance(a);
            return provider.getMethod("get", Class.class).invoke(p, Class.forName(className));
        } catch (Throwable error) {
            Log.w(TAG, "view model " + className + " failed", error);
            return null;
        }
    }

    static Object playerVm() {
        if (playerVm == null) {
            playerVm = viewModel("com.music.spotui.ui.viewmodel.PlayerViewModel");
        }
        return playerVm;
    }

    static Object songPlayer() {
        return field(null, "com.music.spotui.di.SongPlayer", "INSTANCE");
    }

    static void read() {
        Object vm = playerVm();
        Now n = now;
        if (vm == null) {
            return;
        }
        n.title = DeskKit.str(DeskKit.value(DeskKit.call(vm, "getCurrentSongTitle")));
        n.singer = DeskKit.str(DeskKit.value(DeskKit.call(vm, "getCurrentSongSinger")));
        n.album = DeskKit.str(DeskKit.value(DeskKit.call(vm, "getCurrentSongAlbum")));
        n.cover = DeskKit.str(DeskKit.value(DeskKit.call(vm, "getCurrentSongCoverUri")));
        n.id = DeskKit.num(DeskKit.value(DeskKit.call(vm, "getCurrentSongId")));
        n.playing = DeskKit.yes(DeskKit.value(DeskKit.call(vm, "getCurrentSongPlayingState")));
        n.shuffle = DeskKit.yes(DeskKit.value(DeskKit.call(vm, "getShuffleState")));
        Object repeat = DeskKit.value(DeskKit.call(vm, "getTrackRepeat"));
        if (repeat instanceof com.music.spotui.di.TrackRepeat) n.repeat = (com.music.spotui.di.TrackRepeat) repeat;
        Object q = DeskKit.value(DeskKit.call(vm, "getQueue"));
        n.queue = q instanceof List ? (List<?>) q : Collections.EMPTY_LIST;
        n.song = null;
        int hint = DeskKit.num(DeskKit.value(DeskKit.call(vm, "getCurrentSongIndex")));
        int[] guesses = {n.index, hint, n.index + 1, n.index - 1};
        n.index = -1;
        for (int g : guesses) {
            if (g >= 0 && g < n.queue.size() && DeskKit.num(DeskKit.call(n.queue.get(g), "getId")) == n.id) {
                n.index = g;
                n.song = n.queue.get(g);
                break;
            }
        }
        for (int i = 0; n.song == null && i < n.queue.size(); i++) {
            Object s = n.queue.get(i);
            if (DeskKit.num(DeskKit.call(s, "getId")) == n.id) {
                n.index = i;
                n.song = s;
            }
        }
        n.spotifyId = n.song == null ? "" : DeskKit.str(DeskKit.call(n.song, "getSpotifyTrackId"));
        Object sp = songPlayer();
        n.position = DeskKit.lng(DeskKit.call(sp, "getCurrentPosition"));
        n.duration = DeskKit.lng(DeskKit.call(sp, "getDuration"));
        if (n.duration <= 0 && n.song != null) {
            n.duration = DeskKit.num(DeskKit.call(n.song, "getDurationMs"));
        }
        n.liked = n.id != 0 && liked(n.id);
    }

    static boolean liked(int id) {
        Activity a = activity();
        if (a == null) {
            return false;
        }
        Object v = DeskKit.statik("com.music.spotui.data.preferences.LikedSongPrefKt", "isSongLiked", a, String.valueOf(id));
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        return a.getSharedPreferences("LikedSongs", 0).contains(String.valueOf(id));
    }

    static void refreshSoon() {
        MAIN.postDelayed(new Runnable() {
            public void run() {
                read();
                if (player != null) {
                    player.update(now);
                }
            }
        }, 150);
    }

    static void togglePlay() {
        DeskKit.call(songPlayer(), "togglePlayback");
        refreshSoon();
    }

    static void next() {
        Object vm = playerVm();
        Activity a = activity();
        if (vm == null || a == null || now.queue.isEmpty()) {
            return;
        }
        exact(vm, "playNextSongs", new Class<?>[]{List.class, Context.class}, now.queue, a);
        likeSync(vm);
    }

    static void previous() {
        Object vm = playerVm();
        Activity a = activity();
        if (vm == null || a == null || now.queue.isEmpty()) {
            return;
        }
        exact(vm, "playPreviousSong", new Class<?>[]{List.class, Context.class}, now.queue, a);
        likeSync(vm);
    }

    private static void likeSync(final Object vm) {
        MAIN.postDelayed(new Runnable() {
            public void run() {
                read();
                exact(vm, "updateLikeState", new Class<?>[]{boolean.class}, Boolean.valueOf(now.liked));
                if (player != null) {
                    player.update(now);
                }
            }
        }, 250);
    }

    static void seek(long ms) {
        exact(songPlayer(), "seekTo", new Class<?>[]{long.class}, Long.valueOf(Math.max(0L, ms)));
        now.position = ms;
    }

    static void shuffle() {
        exact(playerVm(), "updateShuffleState", new Class<?>[]{boolean.class}, Boolean.valueOf(!now.shuffle));
        now.shuffle = !now.shuffle;
    }

    static void repeat() {
        DeskKit.call(playerVm(), "cycleTrackRepeat");
        now.repeat = now.repeat.next();
    }

    static void like() {
        Activity a = activity();
        if (a == null || now.id == 0) {
            return;
        }
        final int id = now.id;
        final boolean want = !now.liked;
        try {
            Object sync = field(null, "com.music.spotui.data.api.SpotifySync", "INSTANCE");
            Class<?> function1 = Class.forName("kotlin.jvm.functions.Function1");
            // The liked state changes only after Spotify confirms the change. The callback
            // runs on the main thread with true when the change was applied.
            Object onDone = java.lang.reflect.Proxy.newProxyInstance(
                Desk.class.getClassLoader(),
                new Class<?>[]{function1},
                new java.lang.reflect.InvocationHandler() {
                    public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                        if (args != null && args.length == 1 && Boolean.TRUE.equals(args[0]) && now.id == id) {
                            now.liked = want;
                            exact(playerVm(), "updateLikeState", new Class<?>[]{boolean.class}, Boolean.valueOf(want));
                            DeskKit.statik("com.music.spotui.play.LikeBus", "failed", want ? "Added to Liked Songs" : "Removed from Liked Songs");
                        }
                        return kotlin.Unit.INSTANCE;
                    }
                });
            exact(sync, "setLiked", new Class<?>[]{Context.class, int.class, String.class, boolean.class, function1}, a, Integer.valueOf(id), now.spotifyId, Boolean.valueOf(want), onDone);
        } catch (Throwable error) {
            Log.w(TAG, "like failed", error);
        }
    }

    static void devices() {
        Activity a = activity();
        if (a != null) {
            com.music.spotui.connect.ConnectUi.showDevices(a);
        }
    }

    static Object exact(Object target, String name, Class<?>[] types, Object... args) {
        if (target == null) {
            return null;
        }
        try {
            return target.getClass().getMethod(name, types).invoke(target, args);
        } catch (Throwable error) {
            Log.w(TAG, name + " failed: " + error);
            return null;
        }
    }

    static String routeOf(String name) {
        Object r = field(null, "com.music.spotui.ui.navigation.Routes$" + name, "INSTANCE");
        String s = DeskKit.str(DeskKit.call(r, "getRoute"));
        return s.length() > 0 ? s : name.toLowerCase();
    }

    static String currentRoute() {
        Object dest = DeskKit.call(nav(), "getCurrentDestination");
        return DeskKit.str(DeskKit.call(dest, "getRoute"));
    }

    static String concreteRoute() {
        Object entry = DeskKit.call(nav(), "getCurrentBackStackEntry");
        String pattern = DeskKit.str(DeskKit.call(DeskKit.call(entry, "getDestination"), "getRoute"));
        Object args = DeskKit.call(entry, "getArguments");
        if (!(args instanceof Bundle) || pattern.indexOf('{') < 0) {
            return pattern;
        }
        Bundle b = (Bundle) args;
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < pattern.length()) {
            int open = pattern.indexOf('{', i);
            int close = open < 0 ? -1 : pattern.indexOf('}', open);
            if (open < 0 || close < 0) {
                out.append(pattern, i, pattern.length());
                break;
            }
            out.append(pattern, i, open);
            Object v = b.get(pattern.substring(open + 1, close));
            out.append(android.net.Uri.encode(v == null ? "" : String.valueOf(v)));
            i = close + 1;
        }
        return out.toString();
    }

    static void go(String r) {
        Object nav = nav();
        if (nav == null || r == null || r.length() == 0) {
            return;
        }
        if (full != null && full.isOpen()) {
            full.close();
        }
        DeskTop.forward.clear();
        try {
            ((androidx.navigation.NavController) nav).navigate(r);
        } catch (Throwable error) {
            Log.w(TAG, "navigate " + r + " failed", error);
        }
    }

    static void root(String name) {
        Object nav = nav();
        if (nav == null) {
            return;
        }
        if (full != null && full.isOpen()) {
            full.close();
        }
        String target = routeOf(name);
        try {
            Method m = DeskKit.method(Class.forName("com.music.spotui.ui.navigation.MainBottomNavigationKt"), "navigateToRootTab", 3);
            if (m != null) {
                m.invoke(null, nav, currentRoute(), target);
                return;
            }
        } catch (Throwable error) {
            Log.w(TAG, "root tab failed", error);
        }
        go(target);
    }

    static void artist(String name) {
        if (name != null && name.length() > 0) {
            go(DeskKit.str(DeskKit.statik("com.music.spotui.ui.navigation.RoutesKt", "artistRoute", name, "")));
        }
    }

    static void album(String name, String artist) {
        if (name != null && name.length() > 0) {
            go(DeskKit.str(DeskKit.statik("com.music.spotui.ui.navigation.RoutesKt", "albumRoute", name, artist == null ? "" : artist)));
        }
    }

    static void back() {
        Activity a = activity();
        if (a == null) {
            return;
        }
        if (full != null && full.isOpen()) {
            full.close();
            return;
        }
        String before = concreteRoute();
        View search = searchRoot();
        boolean overlay = search != null && search.isShown();
        if (!overlay && nav() != null && DeskKit.call(nav(), "getPreviousBackStackEntry") == null) {
            return;
        }
        try {
            a.onBackPressed();
        } catch (Throwable error) {
            Log.w(TAG, "back failed", error);
        }
        String after = concreteRoute();
        if (!overlay && before.length() > 0 && !before.equals(after) && before.indexOf('{') < 0) {
            DeskTop.forward.push(before);
        }
    }

    static void openSearch() {
        View root = searchRoot();
        if (root != null && root.getParent() == content) {
            Object in = field(null, "com.music.spotui.play.SearchOverlay", "input");
            if (in instanceof View) {
                ((View) in).requestFocus();
            }
            return;
        }
        searchOrigin = currentRoute();
        Object vm = viewModel("com.music.spotui.ui.viewmodel.SearchViewModel");
        DeskKit.statik("com.music.spotui.play.SearchOverlay","capture",vm,activity(),nav(),newState(""));
        MAIN.postDelayed(new Runnable() {
            public void run() {
                if (active && started && (full == null || !full.isOpen())) {
                    DeskKit.statik("com.music.spotui.play.SearchOverlay", "focus", Boolean.TRUE);
                }
            }
        }, 30);
    }

    static void toggleLyrics() {
        if (full != null && full.isOpen()) {
            full.toggleLyrics();
            return;
        }
        toggleRight(LYRICS);
    }

    private static void setLyrics(final boolean value, final int attempt) {
        if (lyricsState != null) {
            DeskKit.set(lyricsState, Boolean.valueOf(value));
            return;
        }
        if (attempt < 12) {
            MAIN.postDelayed(new Runnable() {
                public void run() {
                    setLyrics(value, attempt + 1);
                }
            }, 150);
        }
    }

    static boolean lyricsOpen() {
        return rightOpen && rightMode == LYRICS && rightHost != null;
    }

    static void collapseLibrary(boolean collapsed) {
        if(!collapsed && rightOpen && lastW/DeskKit.density-sideWidth-rightWidth-32f<420f){
            rightOpen=false;
            dropRight();
        }
        libraryCollapsed = collapsed;
        android.content.Context c = activity();
        if (c != null) c.getSharedPreferences("spotishit_desk",0).edit().putBoolean("library_collapsed",collapsed).apply();
        relayout();
    }

    static void resizePane(boolean right, float width, boolean save) {
        float available = lastW / DeskKit.density - 420f - 32f;
        float other = right ? (libraryRail ? 72f : sideWidth) : (rightShown ? rightWidth : 0f);
        float value = Math.max(right ? 256f : 200f, Math.min(Math.min(520f, available - other), width));
        if (right) rightWidth = value; else { sideWidth = value; libraryCollapsed = false; }
        relayout();
        if (save && activity() != null) activity().getSharedPreferences("spotishit_desk",0).edit().putFloat(right ? "right_width" : "side_width",value).putBoolean("library_collapsed",libraryCollapsed).apply();
    }

    static void toggleFull() {
        if (full == null) {
            return;
        }
        if (full.isOpen()) {
            full.close();
        } else if (!now.empty()) {
            dismissSearch();
            DeskProfile.dismiss();
            dropRight();
            full.open();
        }
    }

    private static void dismissSearch() {
        DeskKit.statik("com.music.spotui.play.SearchOverlay", "close", Integer.valueOf(0));
        Activity a = activity();
        if (a != null) {
            View focused = a.getCurrentFocus();
            if (focused != null) {
                InputMethodManager ime = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (ime != null) {
                    ime.hideSoftInputFromWindow(focused.getWindowToken(), 0);
                }
                focused.clearFocus();
            }
        }
    }

    static void fullClosed() {
        if (rightOpen) {
            showRight(rightMode);
        }
        relayout();
        MAIN.postDelayed(RELAYOUT, 250);
        MAIN.postDelayed(RELAYOUT, 700);
    }

    private static final Runnable RELAYOUT = new Runnable() {
        public void run() {
            relayout();
        }
    };

    public static boolean key(KeyEvent e) {
        if (!active || e == null) {
            return false;
        }
        try {
            return handleKey(e);
        } catch (Throwable error) {
            return false;
        }
    }

    private static boolean typing() {
        Activity a = activity();
        if (a == null) {
            return true;
        }
        View focus = a.getCurrentFocus();
        if (focus instanceof EditText || (focus != null && focus.onCheckIsTextEditor())) {
            return true;
        }
        try {
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            return imm != null && compose != null && imm.isActive(compose) && imm.isAcceptingText();
        } catch (Throwable error) {
            return false;
        }
    }

    private static boolean handleKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        boolean ctrl = e.isCtrlPressed();
        if (code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BACK) {
            if (DeskProfile.isOpen()) {
                if (!down) {
                    DeskProfile.dismiss();
                }
                return true;
            }
            if (full != null && full.isOpen()) {
                if (!down) {
                    full.close();
                }
                return true;
            }
            View search = searchRoot();
            if (code == KeyEvent.KEYCODE_ESCAPE && search != null && search.getParent() == content) {
                if (!down) {
                    Activity a = activity();
                    if (a != null) {
                        a.onBackPressed();
                    }
                }
                return true;
            }
            return false;
        }
        if (code == KeyEvent.KEYCODE_F11 || (ctrl && code == KeyEvent.KEYCODE_F)) {
            if (first) {
                toggleFull();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_SPACE && !ctrl && !e.isAltPressed() && !typing()) {
            if (first) {
                togglePlay();
            }
            return true;
        }
        if (ctrl && !typing() && (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_LEFT)) {
            if (first) {
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    next();
                } else {
                    previous();
                }
            }
            return true;
        }
        if (ctrl && !typing() && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
            if (down) {
                DeskVolume.setGain(DeskVolume.gain() + (code == KeyEvent.KEYCODE_DPAD_UP ? 0.05f : -0.05f));
                if (player != null) {
                    player.volumeChanged();
                }
            }
            return true;
        }
        if (ctrl && (code == KeyEvent.KEYCODE_K || code == KeyEvent.KEYCODE_L)) {
            if (first) {
                openSearch();
            }
            return true;
        }
        if (e.isAltPressed() && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (first) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    back();
                } else {
                    DeskTop.goForward();
                }
            }
            return true;
        }
        return false;
    }

    static final class Shell extends ViewGroup {
        private int sideW;
        private int rightW;
        private final Grip leftGrip;
        private final Grip rightGrip;

        Shell(Context c) {
            super(c);
            setMotionEventSplittingEnabled(true);
            leftGrip = new Grip(c,false);
            rightGrip = new Grip(c,true);
            addView(leftGrip);
            addView(rightGrip);
        }

        void place(int gap, int sideW, int rightW) {
            this.sideW = sideW;
            this.rightW = rightW;
            requestLayout();
        }

        protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int h = MeasureSpec.getSize(hs);
            setMeasuredDimension(w, h);
            int midH = Math.max(0, h - topH - playerH);
            exact(top.view, w, topH);
            exact(sideCard, sideW, midH);
            exact(rightCard, rightW, midH);
            exact(full.view, w, h);
            exact(player.view, w, playerH);
            boolean covered=full!=null && full.isOpen();
            leftGrip.setVisibility(covered || libraryRail ? GONE : VISIBLE);
            rightGrip.setVisibility(covered || rightW==0 ? GONE : VISIBLE);
            exact(leftGrip,DeskKit.dp(12),midH);
            exact(rightGrip,DeskKit.dp(12),midH);
        }

        private static void exact(View v, int w, int h) {
            if (v.getVisibility() == GONE) {
                return;
            }
            v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.max(0, h), MeasureSpec.EXACTLY));
        }

        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int h = b - t;
            top.view.layout(0, 0, w, topH);
            if (sideCard.getVisibility() != GONE) {
                sideCard.layout(gap, topH, gap + sideW, h - playerH);
            }
            if (rightCard.getVisibility() != GONE) {
                rightCard.layout(w - gap - rightW, topH, w - gap, h - playerH);
            }
            if (full.view.getVisibility() != GONE) {
                full.view.layout(0, 0, w, h);
            }
            player.view.layout(0, h - playerH, w, h);
            int half=DeskKit.dp(6);
            int leftX=gap+sideW+gap/2;
            int rightX=w-gap-rightW-gap/2;
            leftGrip.layout(leftX-half,topH,leftX+half,h-playerH);
            rightGrip.layout(rightX-half,topH,rightX+half,h-playerH);
        }

        public boolean shouldDelayChildPressedState() {
            return false;
        }
    }

    static final class Grip extends View {
        private final boolean right;
        private float start;
        private float width;

        Grip(Context c,boolean right) {
            super(c);this.right=right;
            setFocusable(true);
            com.music.spotui.stream.Lang.describe(this, right?"Resize right sidebar":"Resize your library");
            setPointerIcon(android.view.PointerIcon.getSystemIcon(c,android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW));
            setOnHoverListener((v,e) -> {
                setBackgroundColor(e.getActionMasked()==android.view.MotionEvent.ACTION_HOVER_EXIT?0:DeskKit.alpha(DeskKit.text,0.16f));
                return false;
            });
        }

        public boolean onTouchEvent(android.view.MotionEvent event) {
            if (event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN) {
                start=event.getRawX();
                width=(right?rightCard.getWidth():sideCard.getWidth())/DeskKit.density;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            if (event.getActionMasked()==android.view.MotionEvent.ACTION_MOVE || event.getActionMasked()==android.view.MotionEvent.ACTION_UP) {
                float delta=(event.getRawX()-start)/DeskKit.density;
                resizePane(right,width+(right?-delta:delta),event.getActionMasked()==android.view.MotionEvent.ACTION_UP);
                return true;
            }
            return true;
        }

        public boolean onKeyDown(int key,KeyEvent event) {
            if (key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT) {
                float step=key==KeyEvent.KEYCODE_DPAD_RIGHT?16f:-16f;
                resizePane(right,(right?rightWidth:sideWidth)+(right?-step:step),true);
                return true;
            }
            return super.onKeyDown(key,event);
        }
    }
}
