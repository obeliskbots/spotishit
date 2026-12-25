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
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.SurfaceControlViewHost;
import android.view.View;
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
import com.music.spotui.stream.PlaybackProfile;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Shows the classic lyrics page in a process of its own. The app's process shows its surface through
 * {@link LyricsRemote}, which also answers what the page asks for.
 */
// Uses SurfaceControlViewHost, which exists from API 30. The service is bound only by LyricsRemote,
// which is used only when LyricsRemote.available() returns true (API 30 or later).
@SuppressLint("NewApi")
public final class LyricsHost extends Service {
    private static final String LOG_TAG = "SpicyRenderer";

    /** The interface of this service and what a caller can ask of it. */
    static final String DESCRIPTOR = "com.music.spotui.lyrics.LyricsHost";
    static final int CREATE = 1;
    static final int EVAL = 2;
    static final int RESIZE = 3;
    static final int ACTIVE = 4;
    static final int DESTROY = 5;

    /** The interface of the caller and what a session tells or asks it. */
    static final String CLIENT = "com.music.spotui.lyrics.LyricsHost.Client";
    static final int READY = 1;
    static final int BRIDGE = 2;
    static final int FETCH = 3;
    static final int GONE = 4;

    private static final String PAGE = "file:///android_asset/spicy/index.html";
    private static final String PAGE_FOLDER = "file:///android_asset/spicy/";
    private static final String ART_FOLDER = PAGE_FOLDER + "art/";

    /** The name under which the scripts of the page reach {@link Bridge}. */
    private static final String BRIDGE_NAME = "Spotishit";

    private static final float CARD_RADIUS_DP = 25;
    private static final long CREATE_TIMEOUT_S = 8;

    /**
     * How long this process waits, once the last lyrics view has closed, before it exits. The
     * process exists only to host the classic lyrics page; keeping it, with its web view, after
     * the lyrics close only holds memory. Opening the lyrics again within this time reuses it.
     */
    private static final long IDLE_EXIT_MS = 10_000L;

    private static final Handler IDLE = new Handler(Looper.getMainLooper());
    private static final Runnable EXIT = () -> Process.killProcess(Process.myPid());

    /** Whether this process has named its own folder for the data of web views. */
    private static boolean dataFolderSet;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final SparseArray<Session> sessions = new SparseArray<>();
    private int nextId = 1;

    private final Binder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code < CREATE || code > DESTROY) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            if (code == CREATE) {
                answerCreate(data, reply);
                return true;
            }
            int id = data.readInt();
            if (code == EVAL) {
                String script = data.readString();
                main.post(() -> evaluate(id, script));
            } else if (code == RESIZE) {
                int width = data.readInt();
                int height = data.readInt();
                main.post(() -> resize(id, width, height));
            } else if (code == ACTIVE) {
                boolean active = data.readInt() != 0;
                boolean vibrates = data.readInt() != 0;
                main.post(() -> setActive(id, active, vibrates));
            } else {
                main.post(() -> close(id));
            }
            if (reply != null) reply.writeNoException();
            return true;
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        IDLE.removeCallbacks(EXIT);
        if (dataFolderSet) return;
        dataFolderSet = true;
        try {
            WebView.setDataDirectorySuffix("spotishit_lyrics");
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        closeAll();
        return false;
    }

    @Override
    public void onDestroy() {
        closeAll();
        super.onDestroy();
        IDLE.removeCallbacks(EXIT);
        IDLE.postDelayed(EXIT, IDLE_EXIT_MS);
    }

    /** Makes a session on the main thread and writes its id and surface into {@code reply}, or -1. */
    private void answerCreate(Parcel data, Parcel reply) {
        IBinder token = data.readStrongBinder();
        int display = data.readInt();
        int width = data.readInt();
        int height = data.readInt();
        boolean inline = data.readInt() != 0;
        IBinder callback = data.readStrongBinder();

        Handover handover = new Handover();
        main.post(() -> {
            Session session = null;
            try {
                session = create(token, display, width, height, inline, callback);
                if (handover.offer(session.id, session.host.getSurfacePackage())) session = null;
            } catch (Throwable error) {
                Log.w(LOG_TAG, "Separate lyric surface unavailable: " + error.getClass().getSimpleName());
            } finally {
                // A session whose id is not handed to the caller (the caller stopped
                // waiting, or its surface could not be read) is closed, so its web view
                // and surface host do not stay open until the service is unbound.
                if (session != null) close(session.id);
                handover.done.countDown();
            }
        });
        handover.await();
        reply.writeNoException();
        handover.writeTo(reply);
    }

    /** Hands a new session from the main thread to the binder thread that waits for it. */
    private static final class Handover {
        final CountDownLatch done = new CountDownLatch(1);
        private int id = -1;
        private SurfaceControlViewHost.SurfacePackage surface;
        private boolean abandoned;

        /** Returns false, and releases {@code surface}, when the caller no longer waits. */
        synchronized boolean offer(int id, SurfaceControlViewHost.SurfacePackage surface) {
            if (abandoned) {
                if (surface != null) surface.release();
                return false;
            }
            this.id = id;
            this.surface = surface;
            return true;
        }

        void await() {
            boolean answered = false;
            try {
                answered = done.await(CREATE_TIMEOUT_S, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            synchronized (this) {
                if (!answered && id == -1) abandoned = true;
            }
        }

        synchronized void writeTo(Parcel reply) {
            reply.writeInt(id);
            if (surface == null) {
                reply.writeInt(0);
                return;
            }
            reply.writeInt(1);
            try {
                surface.writeToParcel(reply, 0);
            } finally {
                surface.release();
            }
        }
    }

    private Session create(
            IBinder token, int displayId, int width, int height, boolean inline, IBinder callback) {
        DisplayManager displays = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Display display = displays.getDisplay(displayId);
        if (display == null || token == null || callback == null) {
            throw new IllegalStateException("display");
        }
        Session session = new Session(nextId++, callback);
        // The session is registered before anything is made for it, so that a failure part way
        // through is undone by close(), which releases whatever was made.
        sessions.put(session.id, session);
        PlaybackProfile.acquire();
        try {
            session.host = new SurfaceControlViewHost(this, display, token);
            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(Color.TRANSPARENT);
            if (inline) roundCorners(root);
            session.web = page(session);
            root.addView(session.web, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            session.host.setView(root, Math.max(1, width), Math.max(1, height));
            session.web.loadUrl(PAGE);
        } catch (Throwable error) {
            close(session.id);
            throw error;
        }
        return session;
    }

    private void roundCorners(View root) {
        float radius = CARD_RADIUS_DP * getResources().getDisplayMetrics().density;
        root.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        root.setClipToOutline(true);
    }

    /** The web view of {@code session}. It loads nothing by itself; other addresses go to the caller. */
    private WebView page(Session session) {
        WebView web = new WebView(this);
        session.web = web;
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setTextZoom(100);
        settings.setSupportZoom(false);
        web.addJavascriptInterface(new Bridge(session), BRIDGE_NAME);
        web.setWebViewClient(new PageClient(session));
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.w(LOG_TAG, message.message());
                }
                return true;
            }
        });
        return web;
    }

    /** Reports the state of the page to the caller and has it answer the page's requests. */
    private final class PageClient extends WebViewClient {
        private final Session session;

        PageClient(Session session) {
            this.session = session;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (session.web == view) session.send(READY, null, 0, false);
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (session.web == view) {
                session.send(GONE, null, 0, false);
                main.post(() -> close(session.id));
            }
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            boolean packaged = url.startsWith(PAGE_FOLDER) && !url.startsWith(ART_FOLDER);
            return packaged || url.startsWith("data:") ? null : session.fetch(url);
        }
    }

    private void evaluate(int id, String script) {
        Session session = sessions.get(id);
        if (session != null && session.web != null) session.web.evaluateJavascript(script, null);
    }

    private void resize(int id, int width, int height) {
        Session session = sessions.get(id);
        if (session != null && width > 0 && height > 0) session.host.relayout(width, height);
    }

    /** {@code vibrates} comes from the caller, as this process would not see that the setting changes. */
    private void setActive(int id, boolean active, boolean vibrates) {
        Session session = sessions.get(id);
        if (session == null || session.web == null) return;
        session.web.setHapticFeedbackEnabled(vibrates);
        if (active) session.web.onResume();
        else session.web.onPause();
    }

    private void closeAll() {
        for (int i = sessions.size() - 1; i >= 0; i--) close(sessions.keyAt(i));
    }

    private void close(int id) {
        Session session = sessions.get(id);
        if (session == null) return;
        sessions.remove(id);
        WebView web = session.web;
        session.web = null;
        if (web != null) {
            try {
                web.removeJavascriptInterface(BRIDGE_NAME);
                web.stopLoading();
                web.destroy();
            } catch (Throwable ignored) {
            }
        }
        if (session.host != null) {
            try {
                session.host.release();
            } catch (Throwable ignored) {
            }
        }
        PlaybackProfile.release();
    }

    /** One lyrics page and the way back to the view that shows it. */
    static final class Session {
        /** How the caller answers a {@link #FETCH}: nothing of its own, an empty text, or a file. */
        private static final int PASS = 0;
        private static final int FROM_FILE = 2;

        final int id;
        final IBinder callback;
        SurfaceControlViewHost host;
        WebView web;

        Session(int id, IBinder callback) {
            this.id = id;
            this.callback = callback;
        }

        void send(int code, String method, double number, boolean flag, String... texts) {
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken(CLIENT);
                data.writeInt(id);
                data.writeString(method);
                data.writeInt(texts.length);
                for (String text : texts) data.writeString(text);
                data.writeDouble(number);
                data.writeInt(flag ? 1 : 0);
                callback.transact(code, data, null, IBinder.FLAG_ONEWAY);
            } catch (Throwable ignored) {
            } finally {
                data.recycle();
            }
        }

        /** What the page gets for {@code url}; null lets the web view load it, which only works for packaged files. */
        WebResourceResponse fetch(String url) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(CLIENT);
                data.writeInt(id);
                data.writeString(url);
                callback.transact(FETCH, data, reply, 0);
                reply.readException();
                int kind = reply.readInt();
                if (kind == PASS) return null;
                String mime = reply.readString();
                String encoding = reply.readString();
                String path = reply.readString();
                if (kind == FROM_FILE && path != null) {
                    File file = new File(path);
                    FileInputStream stream = new FileInputStream(file);
                    // The open stream keeps the content readable, so the file need not stay.
                    file.delete();
                    return new WebResourceResponse(mime, encoding, stream);
                }
            } catch (Throwable ignored) {
            } finally {
                data.recycle();
                reply.recycle();
            }
            return new WebResourceResponse(
                    "text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
        }
    }

    /** What the scripts of the page can call. Each call goes on to the view that shows the page. */
    final class Bridge {
        private static final int MAX_KEY_LENGTH = 512;
        private static final int MAX_SETTINGS_LENGTH = 2048;
        private static final int MAX_ADDRESS_LENGTH = 512;
        private static final int MAX_ACTION_LENGTH = 64;

        private final Session session;

        Bridge(Session session) {
            this.session = session;
        }

        @JavascriptInterface
        public void setCatalogKey(String key) {
            if (fits(key, MAX_KEY_LENGTH)) session.send(BRIDGE, "setCatalogKey", 0, false, key);
        }

        @JavascriptInterface
        public void openCatalogDashboard() {
            session.send(BRIDGE, "openCatalogDashboard", 0, false);
        }

        @JavascriptInterface
        public long uptime() {
            return SystemClock.elapsedRealtime();
        }

        /** Reports when what the page has drawn by now is on the display. */
        @JavascriptInterface
        public void firstFrame() {
            main.post(() -> {
                WebView web = session.web;
                if (web == null) return;
                web.postVisualStateCallback(session.id, new WebView.VisualStateCallback() {
                    @Override
                    public void onComplete(long requestId) {
                        if (session.web == web) session.send(BRIDGE, "firstFrame", 0, false);
                    }
                });
            });
        }

        @JavascriptInterface
        public void saveLyricsSettings(String value) {
            if (fits(value, MAX_SETTINGS_LENGTH)) {
                session.send(BRIDGE, "saveLyricsSettings", 0, false, value);
            }
        }

        @JavascriptInterface
        public void rememberScroll(String id, double top, boolean manual) {
            session.send(BRIDGE, "rememberScroll", top, manual, id == null ? "" : id);
        }

        @JavascriptInterface
        public void openProfile(String address) {
            if (fits(address, MAX_ADDRESS_LENGTH)) {
                session.send(BRIDGE, "openProfile", 0, false, address);
            }
        }

        @JavascriptInterface
        public void action(String name, double value) {
            if (fits(name, MAX_ACTION_LENGTH)) session.send(BRIDGE, "action", value, false, name);
        }

        private boolean fits(String text, int longest) {
            return text != null && text.length() <= longest;
        }
    }
}
