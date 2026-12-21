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

import android.app.Service;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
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
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Framework component for lyrics host. */
// Uses SurfaceControlViewHost, which exists from API 30. The service is bound only by LyricsRemote,
// which is used only when LyricsRemote.available() returns true (API 30 or later).
@android.annotation.SuppressLint("NewApi")
public final class LyricsHost extends Service {
    static final String DESCRIPTOR = "com.music.spotui.lyrics.LyricsHost";
    static final String CLIENT = "com.music.spotui.lyrics.LyricsHost.Client";
    static final int CREATE = 1, EVAL = 2, RESIZE = 3, ACTIVE = 4, DESTROY = 5;
    static final int READY = 1, BRIDGE = 2, FETCH = 3, GONE = 4;
    private static boolean suffixed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SparseArray<Session> sessions = new SparseArray<Session>();
    private int next = 1;

    private final Binder binder = new Binder() {
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code < CREATE || code > DESTROY) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            if (code == CREATE) {
                final IBinder token = data.readStrongBinder();
                final int display = data.readInt(), width = data.readInt(), height = data.readInt();
                final boolean inline = data.readInt() != 0;
                final IBinder callback = data.readStrongBinder();
                final Object[] result = new Object[2];
                final boolean[] abandoned = new boolean[1];
                final CountDownLatch done = new CountDownLatch(1);
                main.post(() -> {
                    Session session = null;
                    try {
                        session = create(token, display, width, height, inline, callback);
                        SurfaceControlViewHost.SurfacePackage surface = session.host.getSurfacePackage();
                        synchronized (result) {
                            if (!abandoned[0]) { result[0] = session.id; result[1] = surface; session = null; }
                            else if (surface != null) surface.release();
                        }
                    }
                    catch (Throwable error) { Log.w("SpicyRenderer", "Separate lyric surface unavailable: " + error.getClass().getSimpleName()); }
                    finally {
                        // A session whose id is not handed to the caller (the caller stopped
                        // waiting, or its surface could not be read) is closed, so its web view
                        // and surface host do not stay open until the service is unbound.
                        if (session != null) close(session.id);
                        done.countDown();
                    }
                });
                boolean answered = false;
                try { answered = done.await(8, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                final Integer sessionId;
                final SurfaceControlViewHost.SurfacePackage transfer;
                synchronized (result) {
                    if (!answered && result[0] == null) abandoned[0] = true;
                    sessionId = (Integer) result[0];
                    transfer = (SurfaceControlViewHost.SurfacePackage) result[1];
                }
                reply.writeNoException();
                reply.writeInt(sessionId == null ? -1 : sessionId);
                if (transfer != null) {
                    reply.writeInt(1);
                    try { transfer.writeToParcel(reply, 0); }
                    finally { transfer.release(); }
                }
                else reply.writeInt(0);
                return true;
            }
            final int id = data.readInt();
            if (code == EVAL) { final String script = data.readString(); main.post(() -> { Session s = sessions.get(id); if (s != null && s.web != null) s.web.evaluateJavascript(script, null); }); }
            else if (code == RESIZE) { final int w = data.readInt(), h = data.readInt(); main.post(() -> { Session s = sessions.get(id); if (s != null && w > 0 && h > 0) s.host.relayout(w, h); }); }
            else if (code == ACTIVE) { final boolean active = data.readInt() != 0; main.post(() -> { Session s = sessions.get(id); if (s != null && s.web != null) { if (active) s.web.onResume(); else s.web.onPause(); } }); }
            else main.post(() -> close(id));
            if (reply != null) reply.writeNoException();
            return true;
        }
    };

    /**
     * How long this process waits, once the last lyrics view has closed, before it exits. The
     * process exists only to host the classic lyrics page; keeping it, with its web view, after
     * the lyrics close only holds memory. Opening the lyrics again within this time reuses it.
     */
    private static final long IDLE_EXIT_MS = 10_000L;
    private static final Handler IDLE = new Handler(Looper.getMainLooper());
    private static final Runnable EXIT = () -> android.os.Process.killProcess(android.os.Process.myPid());

    public void onCreate() {
        super.onCreate();
        IDLE.removeCallbacks(EXIT);
        if (!suffixed) {
            suffixed = true;
            try { WebView.setDataDirectorySuffix("spotishit_lyrics"); } catch (Throwable ignored) { }
        }
    }

    public IBinder onBind(Intent intent) { return binder; }

    public boolean onUnbind(Intent intent) {
        for (int i = sessions.size() - 1; i >= 0; i--) close(sessions.keyAt(i));
        return false;
    }

    public void onDestroy() {
        for (int i = sessions.size() - 1; i >= 0; i--) close(sessions.keyAt(i));
        super.onDestroy();
        IDLE.removeCallbacks(EXIT);
        IDLE.postDelayed(EXIT, IDLE_EXIT_MS);
    }

    private Session create(IBinder token, int displayId, int width, int height, boolean inline, IBinder callback) {
        Display display = ((DisplayManager) getSystemService(DISPLAY_SERVICE)).getDisplay(displayId);
        if (display == null || token == null || callback == null) throw new IllegalStateException("display");
        final Session session = new Session(next++, callback);
        // The session is registered before anything is made for it, so that a failure part way
        // through is undone by close(), which releases whatever was made.
        sessions.put(session.id, session);
        com.music.spotui.stream.PlaybackProfile.acquire();
        try {
            session.host = new SurfaceControlViewHost(this, display, token);
            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(0x00000000);
            if (inline) {
                final float radius = 25 * getResources().getDisplayMetrics().density;
                root.setOutlineProvider(new ViewOutlineProvider() {
                    public void getOutline(View view, android.graphics.Outline outline) { outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius); }
                });
                root.setClipToOutline(true);
            }
            WebView web = new WebView(this);
            session.web = web;
            web.setBackgroundColor(0x00000000);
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
            web.addJavascriptInterface(new Bridge(session), "Spotishit");
            web.setWebViewClient(new WebViewClient() {
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
                public void onPageFinished(WebView view, String url) { if (session.web == view) session.send(READY, null, 0, false); }
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (session.web == view) { session.send(GONE, null, 0, false); main.post(() -> close(session.id)); }
                    return true;
                }
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    if (url.startsWith("file:///android_asset/spicy/") && !url.startsWith("file:///android_asset/spicy/art/") || url.startsWith("data:")) return null;
                    return session.fetch(url);
                }
            });
            web.setWebChromeClient(new WebChromeClient() {
                public boolean onConsoleMessage(ConsoleMessage message) {
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.w("SpicyRenderer", message.message());
                    return true;
                }
            });
            root.addView(web, new FrameLayout.LayoutParams(-1, -1));
            session.host.setView(root, Math.max(1, width), Math.max(1, height));
            web.loadUrl("file:///android_asset/spicy/index.html");
        } catch (Throwable error) {
            close(session.id);
            throw error;
        }
        return session;
    }

    private void close(int id) {
        Session session = sessions.get(id);
        if (session == null) return;
        sessions.remove(id);
        WebView web = session.web;
        session.web = null;
        if (web != null) {
            try { web.removeJavascriptInterface("Spotishit"); web.stopLoading(); web.destroy(); } catch (Throwable ignored) { }
        }
        if (session.host != null) {
            try { session.host.release(); } catch (Throwable ignored) { }
        }
        com.music.spotui.stream.PlaybackProfile.release();
    }

    static final class Session {
        final int id;
        final IBinder callback;
        SurfaceControlViewHost host;
        WebView web;

        Session(int id, IBinder callback) { this.id = id; this.callback = callback; }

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
            } finally { data.recycle(); }
        }

        WebResourceResponse fetch(String url) {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(CLIENT);
                data.writeInt(id);
                data.writeString(url);
                callback.transact(FETCH, data, reply, 0);
                reply.readException();
                int kind = reply.readInt();
                if (kind == 0) return null;
                String mime = reply.readString(), encoding = reply.readString(), path = reply.readString();
                if (kind == 2 && path != null) {
                    File file = new File(path);
                    FileInputStream stream = new FileInputStream(file);
                    file.delete();
                    return new WebResourceResponse(mime, encoding, stream);
                }
            } catch (Throwable ignored) {
            } finally { data.recycle(); reply.recycle(); }
            return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
        }
    }

    final class Bridge {
        private final Session session;
        Bridge(Session session) { this.session = session; }
        @JavascriptInterface public void setCatalogKey(String key) { if (key != null && key.length() <= 512) session.send(BRIDGE, "setCatalogKey", 0, false, key); }
        @JavascriptInterface public void openCatalogDashboard() { session.send(BRIDGE, "openCatalogDashboard", 0, false); }
        @JavascriptInterface public long uptime() { return SystemClock.elapsedRealtime(); }
        @JavascriptInterface public void firstFrame() {
            main.post(() -> {
                WebView web = session.web;
                if (web != null) web.postVisualStateCallback(session.id, new WebView.VisualStateCallback() {
                    public void onComplete(long requestId) { if (session.web == web) session.send(BRIDGE, "firstFrame", 0, false); }
                });
            });
        }
        @JavascriptInterface public void saveLyricsSettings(String value) { if (value != null && value.length() <= 2048) session.send(BRIDGE, "saveLyricsSettings", 0, false, value); }
        @JavascriptInterface public void rememberScroll(String id, double top, boolean manual) { session.send(BRIDGE, "rememberScroll", top, manual, id == null ? "" : id); }
        @JavascriptInterface public void openProfile(String address) { if (address != null && address.length() <= 512) session.send(BRIDGE, "openProfile", 0, false, address); }
        @JavascriptInterface public void action(String name, double value) { if (name != null && name.length() <= 64) session.send(BRIDGE, "action", value, false, name); }
    }
}
