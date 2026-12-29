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
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.os.Binder;
import android.os.Build;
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
import com.music.spotui.threads.Workers;
import com.music.spotui.ui.components.Haptics;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * The app's side of the classic lyrics page that {@link LyricsHost} draws in a process of its own: a
 * {@link Frame} shows its surface, and the page's requests go to a {@link Client}. Main thread, except
 * where noted.
 */
// Uses SurfaceView host tokens and SurfaceControlViewHost, which exist from API 30. Callers use
// this class only after available() returns true, and available() requires API 30 or later.
@SuppressLint("NewApi")
final class LyricsRemote {
    private static final String LOG_TAG = "SpicyRenderer";

    /** How long the page is drawn by the app itself after the other process failed. */
    private static final long UNAVAILABLE_MS = 600_000L;

    /** How long the connection is kept after the last page was closed. */
    private static final long UNBIND_DELAY_MS = 1500L;

    /** The folder for files that a page asked for, which its process deletes when it opens them. */
    private static final String FILE_FOLDER = "spicy-frames";
    private static final long MAX_FILE_BYTES = 8L * 1024 * 1024;
    private static final long LEFT_FILE_AGE_MS = 60_000L;

    private static final float CARD_RADIUS_DP = 25f;

    /** What the owner of a page is told and asked. */
    interface Client {
        void ready();

        void bridge(String method, String text, double number, boolean flag);

        /** The process of the page has ended; the page is made again when it is needed. */
        void gone();

        /** The page cannot be shown this way. */
        void failed();

        /** Answers a request of the page. Called on a binder thread. */
        WebResourceResponse respond(String url);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Workers.single("SpicyLyricsHost");

    /** The open pages by their id. Guarded by itself, because binder threads read it. */
    private static final SparseArray<Frame> FRAMES = new SparseArray<>();

    /** Pages that are made once the service is connected. */
    private static final List<Frame> WAITING = new ArrayList<>();

    private static final Runnable UNBIND = LyricsRemote::unbind;

    private static Context application;
    private static IBinder host;
    private static boolean binding;
    private static int users;
    private static long unavailableUntil;

    /** Whether files left by an earlier run were removed in this process. */
    private static boolean leftFilesRemoved;

    private static final ServiceConnection CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            host = service;
            binding = false;
            List<Frame> waiting = new ArrayList<>(WAITING);
            WAITING.clear();
            for (Frame frame : waiting) frame.create();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            host = null;
            // The binder thread reads FRAMES under its lock, so the table is copied and cleared under
            // the same lock; the frames are told afterwards, on this thread.
            List<Frame> lost = new ArrayList<>();
            synchronized (FRAMES) {
                for (int i = FRAMES.size() - 1; i >= 0; i--) lost.add(FRAMES.valueAt(i));
                FRAMES.clear();
            }
            for (Frame frame : lost) frame.lost();
        }
    };

    /** Receives what the pages say and ask, on binder threads. */
    private static final Binder CALLBACK = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code < LyricsHost.READY || code > LyricsHost.GONE) return false;
            data.enforceInterface(LyricsHost.CLIENT);
            int id = data.readInt();
            if (code == LyricsHost.FETCH) {
                String url = data.readString();
                Frame frame = frame(id);
                respond(frame == null ? null : frame.client, url, reply);
                return true;
            }
            String method = data.readString();
            int count = data.readInt();
            String text = count > 0 && data.dataAvail() > 0 ? data.readString() : null;
            // The methods take one text; more would stand before the number.
            for (int i = 1; i < count && data.dataAvail() > 0; i++) data.readString();
            double number = data.readDouble();
            boolean flag = data.readInt() != 0;
            MAIN.post(() -> {
                Frame frame = frame(id);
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
        return Build.VERSION.SDK_INT >= 30 && SystemClock.elapsedRealtime() >= unavailableUntil;
    }

    private static void markUnavailable() {
        unavailableUntil = SystemClock.elapsedRealtime() + UNAVAILABLE_MS;
    }

    private static Frame frame(int id) {
        synchronized (FRAMES) {
            return FRAMES.get(id);
        }
    }

    /** Answers a request of a page with a file, which the other process can open, or with nothing. */
    private static void respond(Client client, String url, Parcel reply) {
        reply.writeNoException();
        WebResourceResponse response = null;
        try {
            if (client != null) response = client.respond(url);
        } catch (Throwable ignored) {
        }
        File file = response == null || response.getData() == null ? null : fileOf(response);
        if (file == null) {
            reply.writeInt(1);
            reply.writeString("text/plain");
            reply.writeString("UTF-8");
            reply.writeString(null);
        } else {
            reply.writeInt(2);
            reply.writeString(response.getMimeType());
            reply.writeString(response.getEncoding());
            reply.writeString(file.getAbsolutePath());
        }
    }

    private static File fileOf(WebResourceResponse response) {
        File file = null;
        try (InputStream input = response.getData()) {
            File folder = new File(application.getCacheDir(), FILE_FOLDER);
            folder.mkdirs();
            file = File.createTempFile("frame-", ".bin", folder);
            write(input, file);
            return file;
        } catch (Throwable error) {
            if (file != null) file.delete();
            return null;
        }
    }

    private static void write(InputStream input, File file) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            byte[] buffer = new byte[16384];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1 && total < MAX_FILE_BYTES) {
                int taken = (int) Math.min(read, MAX_FILE_BYTES - total);
                output.write(buffer, 0, taken);
                total += taken;
            }
        }
    }

    /** The lyrics process deletes each file as soon as it opens it. A file is left only when that process ended in between. */
    private static void removeLeftFiles(File folder) {
        File[] files = folder.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - LEFT_FILE_AGE_MS;
        for (File file : files) {
            if (file.lastModified() < cutoff) file.delete();
        }
    }

    /** A view for a new page, which is made once the view has a size and a window. */
    static Frame open(Context context, boolean inline, Client client) {
        application = context.getApplicationContext();
        if (!leftFilesRemoved) {
            leftFilesRemoved = true;
            File folder = new File(application.getCacheDir(), FILE_FOLDER);
            WORK.execute(() -> removeLeftFiles(folder));
        }
        Frame frame = new Frame(context, inline, client);
        users++;
        if (host == null && !binding) bind();
        return frame;
    }

    private static void bind() {
        binding = true;
        boolean bound = false;
        try {
            bound = application.bindService(
                    new Intent(application, LyricsHost.class),
                    CONNECTION,
                    Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (Throwable ignored) {
        }
        if (bound) return;
        binding = false;
        markUnavailable();
    }

    private static void finished() {
        if (--users > 0) return;
        users = 0;
        MAIN.postDelayed(UNBIND, UNBIND_DELAY_MS);
    }

    private static void unbind() {
        if (users > 0 || application == null || (host == null && !binding)) return;
        try {
            application.unbindService(CONNECTION);
        } catch (Throwable ignored) {
        }
        host = null;
        binding = false;
    }

    /** The round corners of the lyrics card in Now Playing. */
    private static final ViewOutlineProvider ROUNDED = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            outline.setRoundRect(
                    view.getPaddingLeft(),
                    view.getPaddingTop(),
                    view.getWidth() - view.getPaddingRight(),
                    view.getHeight() - view.getPaddingBottom(),
                    CARD_RADIUS_DP * view.getResources().getDisplayMetrics().density);
        }
    };

    /** The view in which one page is seen. */
    static final class Frame extends SurfaceView implements SurfaceHolder.Callback {
        final boolean inline;
        final Client client;

        /** The id of the page in the other process, or -1 while there is none. */
        int id = -1;
        boolean closed;
        private boolean requested;
        private boolean failureReported;

        /** Whether the lyrics view that owns this surface is active. */
        private boolean active = true;

        /** Whether an in-window sheet of the app currently hides this surface. */
        boolean sheetHidden;

        Frame(Context context, boolean inline, Client client) {
            super(context);
            this.inline = inline;
            this.client = client;
            setZOrderOnTop(true);
            getHolder().setFormat(PixelFormat.TRANSLUCENT);
            getHolder().addCallback(this);
            Haptics.follow(this);
        }

        /** The page vibrates in the other process, which is told what the listener chose. */
        @Override
        public void setHapticFeedbackEnabled(boolean enabled) {
            super.setHapticFeedbackEnabled(enabled);
            if (id > 0 && !closed) applyShown();
        }

        @Override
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

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            if (id > 0) send(LyricsHost.RESIZE, width, height, null);
            else request();
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            request();
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {}

        /** Asks for the page once everything it needs is known. */
        private void request() {
            if (closed || requested || !isAttachedToWindow()) return;
            if (getWidth() <= 0 || getHeight() <= 0) return;
            if (getHostToken() == null || getDisplay() == null) return;
            requested = true;
            if (host != null) create();
            // The other process could not be started, so nothing would ever answer this frame. It
            // hands over to the page in the app instead of staying empty.
            else if (!available()) MAIN.post(this::fail);
            else if (!WAITING.contains(this)) WAITING.add(this);
        }

        void create() {
            if (closed) return;
            IBinder token = getHostToken();
            int display = getDisplay() == null ? 0 : getDisplay().getDisplayId();
            int width = Math.max(1, getWidth());
            int height = Math.max(1, getHeight());
            IBinder target = host;
            if (target == null || token == null) {
                fail();
                return;
            }
            WORK.execute(() -> create(target, token, display, width, height));
        }

        /** Waits for the other process to make the page, away from the main thread. */
        private void create(IBinder target, IBinder token, int display, int width, int height) {
            int created = -1;
            SurfaceControlViewHost.SurfacePackage surface = null;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(LyricsHost.DESCRIPTOR);
                data.writeStrongBinder(token);
                data.writeInt(display);
                data.writeInt(width);
                data.writeInt(height);
                data.writeInt(inline ? 1 : 0);
                data.writeStrongBinder(CALLBACK);
                target.transact(LyricsHost.CREATE, data, reply, 0);
                reply.readException();
                created = reply.readInt();
                if (reply.readInt() != 0) {
                    surface = SurfaceControlViewHost.SurfacePackage.CREATOR.createFromParcel(reply);
                }
            } catch (Throwable error) {
                Log.w(LOG_TAG, "Separate lyric process unavailable: " + error.getClass().getSimpleName());
            } finally {
                data.recycle();
                reply.recycle();
            }
            int newId = created;
            SurfaceControlViewHost.SurfacePackage newSurface = surface;
            MAIN.post(() -> attach(newId, newSurface));
        }

        private void attach(int created, SurfaceControlViewHost.SurfacePackage surface) {
            if (created <= 0 || surface == null) {
                fail();
                return;
            }
            id = created;
            if (closed) {
                send(LyricsHost.DESTROY, 0, 0, null);
                surface.release();
                return;
            }
            synchronized (FRAMES) {
                FRAMES.put(id, this);
            }
            setChildSurfacePackage(surface);
            if (getWidth() > 0 && getHeight() > 0) {
                send(LyricsHost.RESIZE, getWidth(), getHeight(), null);
            }
            // A pause requested before the remote page existed is sent now that it has an id.
            if (!active || sheetHidden || !isHapticFeedbackEnabled()) applyShown();
        }

        private void fail() {
            if (failureReported || closed) return;
            failureReported = true;
            markUnavailable();
            client.failed();
        }

        void lost() {
            if (closed) return;
            id = -1;
            requested = false;
            client.gone();
        }

        void eval(String script) {
            if (id > 0) send(LyricsHost.EVAL, 0, 0, script);
        }

        void active(boolean value) {
            active = value;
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
            boolean shown = active && !sheetHidden;
            setVisibility(shown ? VISIBLE : INVISIBLE);
            if (id > 0) send(LyricsHost.ACTIVE, shown ? 1 : 0, isHapticFeedbackEnabled() ? 1 : 0, null);
        }

        void close() {
            if (closed) return;
            closed = true;
            setVisibility(INVISIBLE);
            WAITING.remove(this);
            if (id > 0) {
                send(LyricsHost.DESTROY, 0, 0, null);
                synchronized (FRAMES) {
                    FRAMES.remove(id);
                }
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
                if (code == LyricsHost.EVAL) {
                    data.writeString(text);
                } else if (code == LyricsHost.RESIZE || code == LyricsHost.ACTIVE) {
                    data.writeInt(first);
                    data.writeInt(second);
                }
                target.transact(code, data, null, IBinder.FLAG_ONEWAY);
            } catch (Throwable ignored) {
            } finally {
                data.recycle();
            }
        }
    }
}
