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

package com.music.spotui.stream;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.music.spotui.lyrics.ResourceWeb;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ProtectedAuthBootstrap {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Job active;

    private ProtectedAuthBootstrap() {
    }

    static void ensure(Context context, String str, BooleanSupplier booleanSupplier, Consumer<Boolean> consumer, Consumer<String> consumer2) {
        ensure(context, str, booleanSupplier, consumer, consumer2, false);
    }

    public static void ensure(final Context context, final String str, final BooleanSupplier booleanSupplier, final Consumer<Boolean> consumer, final Consumer<String> consumer2, final boolean z) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public final void run() {
                    ProtectedAuthBootstrap.ensure(context, str, booleanSupplier, consumer, consumer2, z);
                }
            });
            return;
        }
        if (booleanSupplier.getAsBoolean()) {
            if (PlaybackAccounts.configured()) {
                PlaybackAccounts.ensure(context, booleanSupplier, new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        ProtectedAuthBootstrap.lambda$ensure$1(consumer2, consumer, (Boolean) obj);
                    }
                });
                return;
            }
            if (!z && ProtectedWebAuth.current(str) != null) {
                consumer.accept(true);
                return;
            }
            Job job = active;
            if (job != null && job.baseline.equals(str) && !active.finished) {
                active.waiters.add(new Waiter(booleanSupplier, consumer));
                return;
            }
            Job job2 = active;
            if (job2 != null) {
                job2.finish(false, "replaced authentication preparation");
            }
            Job job3 = new Job(context.getApplicationContext(), str, consumer2);
            job3.waiters.add(new Waiter(booleanSupplier, consumer));
            active = job3;
            job3.open();
        }
    }

    static /* synthetic */ void lambda$ensure$1(Consumer consumer, Consumer consumer2, Boolean bool) {
        consumer.accept(bool.booleanValue() ? "Secondary Spotify playback authentication ready" : "Secondary Spotify playback account needs sign-in");
        consumer2.accept(bool);
    }

    private static final class Waiter {
        final Consumer<Boolean> ready;
        final BooleanSupplier valid;

        Waiter(BooleanSupplier booleanSupplier, Consumer<Boolean> consumer) {
            this.valid = booleanSupplier;
            this.ready = consumer;
        }
    }

    static final class Job {
        final String baseline;
        final Context context;
        volatile boolean finished;
        boolean local;
        ServiceConnection remote;
        final Consumer<String> report;
        WebView web;
        final List<Waiter> waiters = new ArrayList();
        final long begun = SystemClock.elapsedRealtime();
        final Runnable timeout = new Runnable() {
            @Override
            public final void run() {
                m11lambda$new$0$commusicspotuistreamProtectedAuthBootstrap$Job();
            }
        };
        final Runnable watch = new Runnable() {
            @Override
            public void run() {
                if (Job.this.finished) {
                    return;
                }
                if (Job.this.valid()) {
                    ProtectedAuthBootstrap.MAIN.postDelayed(this, 250L);
                } else {
                    Job.this.finish(false, "stale authentication preparation cancelled");
                }
            }
        };

        /* synthetic */ void m11lambda$new$0$commusicspotuistreamProtectedAuthBootstrap$Job() {
            finish(false, "Spotify client authentication timed out");
        }

        Job(Context context, String str, Consumer<String> consumer) {
            this.context = context;
            this.baseline = str;
            this.report = consumer;
        }

        boolean valid() {
            if (!this.baseline.equals(NbStream.bearer())) {
                return false;
            }
            Iterator<Waiter> it = this.waiters.iterator();
            while (it.hasNext()) {
                if (it.next().valid.getAsBoolean()) {
                    return true;
                }
            }
            return false;
        }

        void open() {
            ProtectedAuthBootstrap.MAIN.post(this.watch);
            if (remote(this.context.getSharedPreferences("spotify_session", 0).getString("sp_dc", ""))) {
                ProtectedAuthBootstrap.MAIN.postDelayed(this.timeout, 13000L);
                this.report.accept("preparing genuine signed-in Spotify client authentication in temporary separate-process WebView");
            } else {
                openLocal();
            }
        }

        boolean remote(String str) {
            if (!str.isEmpty() && str.length() < 16384 && str.indexOf(59) < 0 && str.indexOf(13) < 0 && str.indexOf(10) < 0) {
                try {
                    Intent intentPutExtra = new Intent(this.context, (Class<?>) ProtectedAuthService.class).setData(Uri.parse("spotishit-auth://primary/" + this.begun + "/" + System.identityHashCode(this))).putExtra("cookie", str).putExtra("receiver", new ResultReceiver(ProtectedAuthBootstrap.MAIN) {
                        @Override
                        protected void onReceiveResult(int i, Bundle bundle) {
                            Job.this.received(i, bundle);
                        }
                    });
                    AnonymousClass3 anonymousClass3 = new AnonymousClass3();
                    if (!this.context.bindService(intentPutExtra, anonymousClass3, 1)) {
                        try {
                            this.context.unbindService(anonymousClass3);
                        } catch (Throwable unused) {
                        }
                        return false;
                    }
                    this.remote = anonymousClass3;
                    return true;
                } catch (Throwable unused2) {
                }
            }
            return false;
        }

        class AnonymousClass3 implements ServiceConnection {
            @Override
            public void onServiceConnected(ComponentName componentName, IBinder iBinder) {
            }

            AnonymousClass3() {
            }

            /* synthetic */ void m13x5f663ee() {
                Job.this.fallback("remote authentication process ended");
            }

            @Override
            public void onServiceDisconnected(ComponentName componentName) {
                ProtectedAuthBootstrap.MAIN.post(new Runnable() {
                    @Override
                    public final void run() {
                        m13x5f663ee();
                    }
                });
            }
        }

        void received(int i, Bundle bundle) {
            if (this.finished || this.local) {
                return;
            }
            if (i != 1 || bundle == null) {
                fallback("remote authentication unavailable: " + (bundle == null ? "no result" : bundle.getString("reason", "failed")));
                return;
            }
            HashMap map = new HashMap();
            map.put("authorization", bundle.getString("authorization"));
            map.put("client-token", bundle.getString("clientToken"));
            if (this.baseline.equals(NbStream.bearer())) {
                ProtectedWebAuth.observe(bundle.getString("scheme"), bundle.getString("host"), map, this.baseline, SystemClock.elapsedRealtime());
            }
            ProtectedWebAuth.State stateCurrent = ProtectedWebAuth.current(this.baseline);
            if (stateCurrent != null && stateCurrent.observed >= this.begun) {
                finish(true, "genuine Spotify client authentication prepared in separate process; main process stays WebView-free");
            } else {
                fallback("remote authentication returned no usable pair");
            }
        }

        void fallback(String str) {
            if (this.finished || this.local) {
                return;
            }
            release();
            try {
                this.report.accept(str + "; using temporary in-process WebView");
            } catch (Throwable unused) {
            }
            ProtectedAuthBootstrap.MAIN.removeCallbacks(this.timeout);
            openLocal();
        }

        void release() {
            ServiceConnection serviceConnection = this.remote;
            this.remote = null;
            if (serviceConnection != null) {
                try {
                    this.context.unbindService(serviceConnection);
                } catch (Throwable unused) {
                }
            }
        }

        void openLocal() {
            this.local = true;
            ProtectedAuthBootstrap.MAIN.postDelayed(this.timeout, 8000L);
            try {
                WebView webView = new WebView(this.context);
                this.web = webView;
                ResourceWeb.foreign(webView);
                WebSettings settings = this.web.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setMixedContentMode(1);
                settings.setMediaPlaybackRequiresUserGesture(true);
                settings.setUseWideViewPort(true);
                settings.setLoadWithOverviewMode(true);
                Matcher matcher = Pattern.compile("Chrome/([0-9.]+)").matcher(WebSettings.getDefaultUserAgent(this.context));
                settings.setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + (matcher.find() ? matcher.group(1) : "149.0.0.0") + " Safari/537.36");
                this.web.setWebViewClient(new AnonymousClass4());
                this.web.layout(0, 0, 1024, 768);
                String string = this.context.getSharedPreferences("spotify_session", 0).getString("sp_dc", "");
                if (!string.isEmpty() && string.length() < 16384 && string.indexOf(59) < 0 && string.indexOf(13) < 0 && string.indexOf(10) < 0) {
                    CookieManager.getInstance().setCookie("https://open.spotify.com", "sp_dc=" + string + "; Domain=.spotify.com; Path=/; Secure; HttpOnly", new ValueCallback() {
                        @Override
                        public final void onReceiveValue(Object obj) {
                            m12x728654ee((Boolean) obj);
                        }
                    });
                } else {
                    load();
                }
                this.report.accept("preparing genuine signed-in Spotify client authentication in temporary system WebView");
            } catch (Throwable th) {
                finish(false, "authentication preparation failed=" + th.getClass().getSimpleName());
            }
        }

        class AnonymousClass4 extends WebViewClient {
            AnonymousClass4() {
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView webView, WebResourceRequest webResourceRequest) {
                try {
                    if (Job.this.finished || !Job.this.baseline.equals(NbStream.bearer())) {
                        return null;
                    }
                    ProtectedWebAuth.observe(webResourceRequest, Job.this.baseline);
                    ProtectedWebAuth.State stateCurrent = ProtectedWebAuth.current(Job.this.baseline);
                    if (stateCurrent == null || stateCurrent.observed < Job.this.begun) {
                        return null;
                    }
                    ProtectedAuthBootstrap.MAIN.post(new Runnable() {
                        @Override
                        public final void run() {
                            m14x9838dd26();
                        }
                    });
                    return null;
                } catch (Throwable unused) {
                    return null;
                }
            }

            /** Android ends the app with the page's renderer unless the page handles its loss. */
            @Override
            public boolean onRenderProcessGone(WebView webView, RenderProcessGoneDetail detail) {
                Job.this.finish(false, "authentication page renderer ended");
                return true;
            }

            /* synthetic */ void m14x9838dd26() {
                Job.this.finish(true, "genuine Spotify client authentication prepared; temporary WebView released");
            }
        }

        /* synthetic */ void m12x728654ee(Boolean bool) {
            load();
        }

        void load() {
            if (this.finished || !valid()) {
                return;
            }
            this.web.loadUrl("https://open.spotify.com/");
        }

        void finish(boolean z, String str) {
            if (this.finished) {
                return;
            }
            this.finished = true;
            ProtectedAuthBootstrap.MAIN.removeCallbacks(this.timeout);
            ProtectedAuthBootstrap.MAIN.removeCallbacks(this.watch);
            release();
            WebView webView = this.web;
            if (webView != null) {
                try {
                    webView.stopLoading();
                    ResourceWeb.released(this.web);
                    this.web.destroy();
                } catch (Throwable unused) {
                }
                this.web = null;
            }
            if (ProtectedAuthBootstrap.active == this) {
                ProtectedAuthBootstrap.active = null;
            }
            try {
                this.report.accept(str + "; elapsedMs=" + (SystemClock.elapsedRealtime() - this.begun));
            } catch (Throwable unused2) {
            }
            ArrayList<Waiter> arrayList = new ArrayList(this.waiters);
            this.waiters.clear();
            for (Waiter waiter : arrayList) {
                try {
                    if (waiter.valid.getAsBoolean()) {
                        waiter.ready.accept(Boolean.valueOf(z));
                    }
                } catch (Throwable unused3) {
                }
            }
        }
    }
}
