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

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.SurfaceControlViewHost;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.webkit.WebResourceResponse;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Uses SurfaceView host tokens and SurfaceControlViewHost, which exist from API 30. Callers use
// this class only after available() returns true, and available() requires API 30 or later.
@android.annotation.SuppressLint("NewApi")
final class LyricsRemote {
    interface Client {
        void ready();
        void bridge(String method, String text, double number, boolean flag);
        void gone();
        void failed();
        WebResourceResponse respond(String url);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(task -> { Thread thread = new Thread(task, "SpicyLyricsHost"); thread.setDaemon(true); return thread; });
    private static final SparseArray<Frame> FRAMES = new SparseArray<Frame>();
    private static final List<Frame> WAITING = new ArrayList<Frame>();
    private static Context application;
    private static IBinder host;
    private static boolean binding;
    private static int users;
    private static long unavailableUntil;
    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder service) {
            host = service;
            binding = false;
            List<Frame> waiting = new ArrayList<Frame>(WAITING);
            WAITING.clear();
            for (Frame frame : waiting) frame.create();
        }
        public void onServiceDisconnected(ComponentName name) {
            host = null;
            // The binder thread reads FRAMES under its lock, so the table is copied and cleared under
            // the same lock; the frames are told afterwards, on this thread.
            List<Frame> lost = new ArrayList<Frame>();
            synchronized (FRAMES) {
                for (int i = FRAMES.size() - 1; i >= 0; i--) lost.add(FRAMES.valueAt(i));
                FRAMES.clear();
            }
            for (Frame frame : lost) frame.lost();
        }
    };
    private static final Binder CALLBACK = new Binder() {
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code < LyricsHost.READY || code > LyricsHost.GONE) return false;
            data.enforceInterface(LyricsHost.CLIENT);
            final int id = data.readInt();
            if (code == LyricsHost.FETCH) {
                String url = data.readString();
                Frame frame;
                synchronized (FRAMES) { frame = FRAMES.get(id); }
                respond(frame == null ? null : frame.client, url, reply);
                return true;
            }
            final String method = data.readString();
            int count = data.readInt();
            final String text = count > 0 ? data.readString() : null;
            for (int i = 1; i < count; i++) data.readString();
            final double number = data.readDouble();
            final boolean flag = data.readInt() != 0;
            MAIN.post(() -> {
                Frame frame;
                synchronized (FRAMES) { frame = FRAMES.get(id); }
                if (frame == null || frame.closed) return;
                if (code == LyricsHost.READY) frame.client.ready();
                else if (code == LyricsHost.GONE) frame.client.gone();
                else frame.client.bridge(method, text, number, flag);
            });
            return true;
        }
    };

    private LyricsRemote() {}

    static boolean available() {
        return android.os.Build.VERSION.SDK_INT >= 30 && SystemClock.elapsedRealtime() >= unavailableUntil;
    }

    private static void respond(Client client, String url, Parcel reply) {
        reply.writeNoException();
        WebResourceResponse response = null;
        try { response = client == null ? null : client.respond(url); } catch (Throwable ignored) { }
        if (response == null || response.getData() == null) {
            reply.writeInt(response == null ? 1 : 1);
            reply.writeString("text/plain");
            reply.writeString("UTF-8");
            reply.writeString(null);
            return;
        }
        File file = null;
        try (InputStream input = response.getData()) {
            File folder = new File(application.getCacheDir(), "spicy-frames");
            folder.mkdirs();
            file = File.createTempFile("frame-", ".bin", folder);
            try (FileOutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[16384];
                int read;
                long total = 0;
                while ((read = input.read(buffer)) > 0 && total < 8L * 1024 * 1024) { output.write(buffer, 0, read); total += read; }
            }
            reply.writeInt(2);
            reply.writeString(response.getMimeType());
            reply.writeString(response.getEncoding());
            reply.writeString(file.getAbsolutePath());
        } catch (Throwable error) {
            if (file != null) file.delete();
            reply.writeInt(1);
            reply.writeString("text/plain");
            reply.writeString("UTF-8");
            reply.writeString(null);
        }
    }

    // Whether files left in spicy-frames by an earlier run were removed in this process.
    private static boolean framesSwept;

    static Frame open(Context context, boolean inline, Client client) {
        application = context.getApplicationContext();
        if (!framesSwept) {
            framesSwept = true;
            // The lyrics process deletes each frame file as soon as it opens it. A file is left only
            // when that process ended between the reply and the open; those are removed here.
            final File folder = new File(application.getCacheDir(), "spicy-frames");
            WORK.execute(() -> {
                File[] files = folder.listFiles();
                if (files == null) return;
                long cutoff = System.currentTimeMillis() - 60_000L;
                for (File file : files) if (file.lastModified() < cutoff) file.delete();
            });
        }
        Frame frame = new Frame(context, inline, client);
        users++;
        if (host == null && !binding) {
            binding = true;
            try {
                if (!application.bindService(new Intent(application, LyricsHost.class), CONNECTION, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) {
                    binding = false;
                    unavailableUntil = SystemClock.elapsedRealtime() + 600000L;
                }
            } catch (Throwable error) {
                binding = false;
                unavailableUntil = SystemClock.elapsedRealtime() + 600000L;
            }
        }
        return frame;
    }

    private static void finished() {
        if (--users > 0) return;
        users = 0;
        MAIN.postDelayed(UNBIND, 1500L);
    }

    private static final Runnable UNBIND = () -> {
        if (users > 0 || application == null || (host == null && !binding)) return;
        try { application.unbindService(CONNECTION); } catch (Throwable ignored) { }
        host = null;
        binding = false;
    };

    static final ViewOutlineProvider ROUNDED = new ViewOutlineProvider() {
        public void getOutline(View view, Outline outline) {
            outline.setRoundRect(view.getPaddingLeft(), view.getPaddingTop(), view.getWidth() - view.getPaddingRight(), view.getHeight() - view.getPaddingBottom(), 25f * view.getResources().getDisplayMetrics().density);
        }
    };

    static final class Frame extends SurfaceView implements SurfaceHolder.Callback {
        final boolean inline;
        final Client client;
        int id = -1;
        boolean closed, requested, failedReported;

        Frame(Context context, boolean inline, Client client) {
            super(context);
            this.inline = inline;
            this.client = client;
            setZOrderOnTop(true);
            getHolder().setFormat(PixelFormat.TRANSLUCENT);
            getHolder().addCallback(this);
        }

        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            MAIN.removeCallbacks(UNBIND);
            if (inline && getParent() instanceof View) {
                View card = (View) getParent();
                card.setOutlineProvider(ROUNDED);
                card.setClipToOutline(true);
            }
            request();
        }

        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (id > 0) send(LyricsHost.RESIZE, w, h, null);
            else request();
        }

        public void surfaceCreated(SurfaceHolder holder) { request(); }
        public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { }
        public void surfaceDestroyed(SurfaceHolder holder) { }

        private void request() {
            if (closed || requested || !isAttachedToWindow() || getWidth() <= 0 || getHeight() <= 0 || getHostToken() == null || getDisplay() == null) return;
            requested = true;
            if (host == null) { if (!WAITING.contains(this)) WAITING.add(this); return; }
            create();
        }

        void create() {
            if (closed) return;
            final IBinder token = getHostToken();
            final int display = getDisplay() == null ? 0 : getDisplay().getDisplayId();
            final int w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
            final IBinder target = host;
            if (target == null || token == null) { fail(); return; }
            WORK.execute(() -> {
                Parcel data = Parcel.obtain(), reply = Parcel.obtain();
                int created = -1;
                SurfaceControlViewHost.SurfacePackage surface = null;
                try {
                    data.writeInterfaceToken(LyricsHost.DESCRIPTOR);
                    data.writeStrongBinder(token);
                    data.writeInt(display);
                    data.writeInt(w);
                    data.writeInt(h);
                    data.writeInt(inline ? 1 : 0);
                    data.writeStrongBinder(CALLBACK);
                    target.transact(LyricsHost.CREATE, data, reply, 0);
                    reply.readException();
                    created = reply.readInt();
                    if (reply.readInt() != 0) surface = SurfaceControlViewHost.SurfacePackage.CREATOR.createFromParcel(reply);
                } catch (Throwable error) {
                    Log.w("SpicyRenderer", "Separate lyric process unavailable: " + error.getClass().getSimpleName());
                } finally { data.recycle(); reply.recycle(); }
                final int result = created;
                final SurfaceControlViewHost.SurfacePackage package_ = surface;
                MAIN.post(() -> attach(result, package_));
            });
        }

        private void attach(int created, SurfaceControlViewHost.SurfacePackage surface) {
            if (created <= 0 || surface == null) { fail(); return; }
            if (closed) { id = created; send(LyricsHost.DESTROY, 0, 0, null); surface.release(); return; }
            id = created;
            synchronized (FRAMES) { FRAMES.put(id, this); }
            setChildSurfacePackage(surface);
            if (getWidth() > 0 && getHeight() > 0) send(LyricsHost.RESIZE, getWidth(), getHeight(), null);
            // A pause requested before the remote page existed is sent now that it has an id.
            if (!activeState || sheetHidden) applyShown();
        }

        private void fail() {
            if (failedReported || closed) return;
            failedReported = true;
            unavailableUntil = SystemClock.elapsedRealtime() + 600000L;
            client.failed();
        }

        void lost() {
            if (closed) return;
            id = -1;
            requested = false;
            client.gone();
        }

        void eval(String script) { if (id > 0) send(LyricsHost.EVAL, 0, 0, script); }

        /** Whether the lyrics view that owns this surface is active. */
        boolean activeState = true;
        /** Whether an in-window sheet of the app currently hides this surface. */
        boolean sheetHidden;

        void active(boolean value) {
            activeState = value;
            applyShown();
        }

        /**
         * Hides this surface while an in-window sheet is open ({@code value} true). The surface is
         * placed above the app's window, so it would otherwise be drawn over the sheet and its scrim.
         * The page is paused but kept, so the lyrics show again at once when the sheet closes.
         */
        void hideForSheet(boolean value) {
            sheetHidden = value;
            applyShown();
        }

        private void applyShown() {
            boolean shown = activeState && !sheetHidden;
            setVisibility(shown ? VISIBLE : INVISIBLE);
            if (id > 0) send(LyricsHost.ACTIVE, shown ? 1 : 0, 0, null);
        }

        void close() {
            if (closed) return;
            closed = true;
            setVisibility(INVISIBLE);
            WAITING.remove(this);
            if (id > 0) {
                send(LyricsHost.DESTROY, 0, 0, null);
                synchronized (FRAMES) { FRAMES.remove(id); }
            }
            finished();
        }

        private void send(int code, int first, int second, String text) {
            IBinder target = host;
            if (target == null || id <= 0) return;
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken(LyricsHost.DESCRIPTOR);
                data.writeInt(id);
                if (code == LyricsHost.EVAL) data.writeString(text);
                else if (code == LyricsHost.RESIZE) { data.writeInt(first); data.writeInt(second); }
                else if (code == LyricsHost.ACTIVE) data.writeInt(first);
                target.transact(code, data, null, IBinder.FLAG_ONEWAY);
            } catch (Throwable ignored) {
            } finally { data.recycle(); }
        }
    }
}
