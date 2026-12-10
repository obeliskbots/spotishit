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

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ResultReceiver;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ProtectedAuthService extends Service {
    static final String EXTRA_COOKIE = "cookie";
    static final String EXTRA_RECEIVER = "receiver";
    static final String PROFILE = "spotishit_primary_web_auth";
    static final int RESULT_FAILED = 0;
    static final int RESULT_READY = 1;
    private CookieManager cookies;
    private ResultReceiver receiver;
    private WebView web;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Binder binder = new Binder();
    private final Runnable timeout = new Runnable() {
        @Override
        public final void run() {
            m16lambda$new$0$commusicspotuistreamProtectedAuthService();
        }
    };
    private boolean done = true;

    /* synthetic */ void m16lambda$new$0$commusicspotuistreamProtectedAuthService() {
        finish(false, "remote authentication timed out");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        PlaybackProfile.acquire();
    }

    @Override
    public IBinder onBind(Intent intent) {
        start(intent);
        return this.binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        finish(false, "remote authentication released");
        return false;
    }

    private void start(Intent intent) {
        ResultReceiver resultReceiver;
        if (!this.done) {
            finish(false, "remote authentication replaced");
        }
        this.done = false;
        if (intent == null) {
            resultReceiver = null;
        } else {
            resultReceiver = (ResultReceiver) (Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver.class) : intent.getParcelableExtra(EXTRA_RECEIVER));
        }
        this.receiver = resultReceiver;
        String stringExtra = intent != null ? intent.getStringExtra(EXTRA_COOKIE) : null;
        if (this.receiver == null || stringExtra == null || stringExtra.isEmpty() || stringExtra.length() >= 16384 || stringExtra.indexOf(59) >= 0 || stringExtra.indexOf(13) >= 0 || stringExtra.indexOf(10) >= 0) {
            finish(false, "remote authentication request invalid");
            return;
        }
        if (!PlaybackProfile.secondaryProcess() || !WebViewFeature.isFeatureSupported("MULTI_PROFILE")) {
            finish(false, "remote authentication profile unavailable");
            return;
        }
        this.main.postDelayed(this.timeout, 11000L);
        try {
            WebView webView = new WebView(this);
            this.web = webView;
            WebViewCompat.setProfile(webView, PROFILE);
            this.cookies = ProfileStore.getInstance().getOrCreateProfile(PROFILE).getCookieManager();
            WebSettings settings = this.web.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setMixedContentMode(RESULT_READY);
            settings.setMediaPlaybackRequiresUserGesture(true);
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
            Matcher matcher = Pattern.compile("Chrome/([0-9.]+)").matcher(WebSettings.getDefaultUserAgent(this));
            settings.setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + (matcher.find() ? matcher.group(RESULT_READY) : "149.0.0.0") + " Safari/537.36");
            this.web.setWebViewClient(new WebViewClient() {
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView webView2, WebResourceRequest webResourceRequest) {
                    try {
                        ProtectedAuthService.this.observe(webResourceRequest);
                        return null;
                    } catch (Throwable unused) {
                        return null;
                    }
                }
            });
            this.web.layout(RESULT_FAILED, RESULT_FAILED, 1024, 768);
            this.cookies.setCookie("https://open.spotify.com", "sp_dc=" + stringExtra + "; Domain=.spotify.com; Path=/; Secure; HttpOnly", new ValueCallback() {
                @Override
                public final void onReceiveValue(Object obj) {
                    m18lambda$start$1$commusicspotuistreamProtectedAuthService((Boolean) obj);
                }
            });
        } catch (Throwable th) {
            finish(false, "remote authentication failed=" + th.getClass().getSimpleName());
        }
    }

    /* synthetic */ void m18lambda$start$1$commusicspotuistreamProtectedAuthService(Boolean bool) {
        WebView webView;
        if (this.done || (webView = this.web) == null) {
            return;
        }
        webView.loadUrl("https://open.spotify.com/");
    }

    public void observe(WebResourceRequest webResourceRequest) {
        String scheme = webResourceRequest.getUrl().getScheme();
        String host = webResourceRequest.getUrl().getHost();
        if (!"https".equals(scheme) || host == null) {
            return;
        }
        if (host.equals("api-partner.spotify.com") || host.equals("spclient.wg.spotify.com") || host.endsWith("-spclient.spotify.com")) {
            String value = null;
            String value2 = null;
            for (Map.Entry<String, String> entry : webResourceRequest.getRequestHeaders().entrySet()) {
                if (entry.getKey().equalsIgnoreCase("authorization")) {
                    value = entry.getValue();
                }
                if (entry.getKey().equalsIgnoreCase("client-token")) {
                    value2 = entry.getValue();
                }
            }
            if (value == null || value2 == null || !value.startsWith("Bearer ")) {
                return;
            }
            final Bundle bundle = new Bundle();
            bundle.putString("scheme", scheme);
            bundle.putString("host", host);
            bundle.putString("authorization", value);
            bundle.putString("clientToken", value2);
            this.main.post(new Runnable() {
                @Override
                public final void run() {
                    m17lambda$observe$2$commusicspotuistreamProtectedAuthService(bundle);
                }
            });
        }
    }

    public void m17lambda$observe$2$commusicspotuistreamProtectedAuthService(Bundle bundle) {
        if (this.done) {
            return;
        }
        ResultReceiver resultReceiver = this.receiver;
        this.receiver = null;
        if (resultReceiver != null) {
            resultReceiver.send(RESULT_READY, bundle);
        }
        finish(true, "remote authentication ready");
    }

    private void finish(boolean z, String str) {
        if (this.done && this.receiver == null && this.web == null) {
            return;
        }
        this.done = true;
        this.main.removeCallbacks(this.timeout);
        ResultReceiver resultReceiver = this.receiver;
        this.receiver = null;
        if (!z && resultReceiver != null) {
            Bundle bundle = new Bundle();
            bundle.putString("reason", str);
            try {
                resultReceiver.send(RESULT_FAILED, bundle);
            } catch (Throwable unused) {
            }
        }
        WebView webView = this.web;
        if (webView != null) {
            try {
                webView.stopLoading();
                this.web.destroy();
            } catch (Throwable unused2) {
            }
            this.web = null;
        }
        CookieManager cookieManager = this.cookies;
        if (cookieManager != null) {
            try {
                cookieManager.removeAllCookies(null);
                this.cookies.flush();
            } catch (Throwable unused3) {
            }
        }
    }

    @Override
    public void onDestroy() {
        finish(false, "remote authentication service destroyed");
        super.onDestroy();
        PlaybackProfile.release();
    }
}
