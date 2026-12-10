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

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.music.spotui.auth.SocialLoginWebViewSupport;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Sign-in web view and session capture for the playback account.
 *
 * <p>Loads the Spotify sign-in page, watches the navigation, and captures the bearer token
 * and client token the page uses against Spotify's spclient hosts. A second off-screen view
 * restores a saved session. Every external URL is checked against an allow list before it
 * loads.
 */
final class PlaybackAuthView {
    static final class Event {
        final PlaybackAuthFlow.Phase phase;
        final String message;
        Event(PlaybackAuthFlow.Phase phase, String message) { this.phase = phase; this.message = message; }
    }
    final WebView web;
    final PlaybackAuthFlow flow = new PlaybackAuthFlow();
    private final Context context;
    private final Bundle request;
    private final Consumer<Bundle> ready;
    private final Consumer<Event> status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView popup;
    private WebView bootstrap;
    private Runnable timeout;
    private String report = "Spotishit account setup " + ProtectedDiagnostics.RELEASE;
    private long begun;
    PlaybackAuthView(Context context, Bundle request, Consumer<Bundle> ready, Consumer<Event> status) {
        PlaybackProfile.require(); this.context = context; this.request = new Bundle(request);
        this.ready = ready; this.status = status;
        web = new WebView(context); configure(web, false); web.setWebViewClient(client(false, 0));
        web.setWebChromeClient(chromeClient());
    }
    private void configure(WebView view, boolean desktop) {
        WebSettings settings = view.getSettings();
        if (desktop) {
            settings.setJavaScriptEnabled(true); settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false); settings.setAllowContentAccess(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW); settings.setMediaPlaybackRequiresUserGesture(true);
            String standard = WebSettings.getDefaultUserAgent(context);
            java.util.regex.Matcher version = java.util.regex.Pattern.compile("Chrome/([0-9.]+)").matcher(standard);
            settings.setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                    + (version.find() ? version.group(1) : "149.0.0.0") + " Safari/537.36");
            settings.setUseWideViewPort(true); settings.setLoadWithOverviewMode(true);
        } else {
            SocialLoginWebViewSupport.configureForOAuth(view);
            new com.music.spotui.auth.SpotifyLoginTransport(view, CookieManager::getInstance).install();
            settings.setAllowFileAccess(false); settings.setAllowContentAccess(false);
            settings.setMediaPlaybackRequiresUserGesture(true);
        }
    }
    private WebChromeClient chromeClient() {
        return new WebChromeClient() {
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) { return false; }
                releasePopup();
                WebView child = new WebView(context);
                configure(child, false);
                child.setWebViewClient(new WebViewClient() {
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest resource) {
                        Uri uri = resource.getUrl();
                        if ("intent".equalsIgnoreCase(uri.getScheme())) {
                            String fallback = SocialLoginWebViewSupport.extractIntentFallbackUrl(uri.toString());
                            if (fallback != null) {
                                Uri parsed = Uri.parse(fallback);
                                if (PlaybackAuthFlow.allowed(parsed.getScheme(), parsed.getHost())) {
                                    v.loadUrl(fallback);
                                }
                            }
                            return true;
                        }
                        if (!"https".equals(uri.getScheme())) { return true; }
                        return resource.isForMainFrame() && !PlaybackAuthFlow.allowed(uri.getScheme(), uri.getHost());
                    }
                });
                child.setWebChromeClient(new WebChromeClient() {
                    public void onCloseWindow(WebView window) { releasePopup(); }
                });
                if (web.getParent() instanceof ViewGroup) {
                    popup = child;
                    ((ViewGroup) web.getParent()).addView(child, new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(child);
                resultMsg.sendToTarget();
                return true;
            }
            public void onCloseWindow(WebView window) { releasePopup(); }
        };
    }
    private WebViewClient client(boolean hidden, int ticket) {
        return new WebViewClient() {
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest resource) {
                try {
                    if (hidden && flow.current(ticket) && flow.phase() == PlaybackAuthFlow.Phase.PREPARING
                            && PlaybackAccountPolicy.origin(resource.getUrl().getScheme(), resource.getUrl().getHost())) {
                        Map<String,String> headers = resource.getRequestHeaders();
                        String authorization = PlaybackAccountPolicy.header(headers, "Authorization");
                        String token = PlaybackAccountPolicy.header(headers, "client-token");
                        if (authorization.startsWith("Bearer ") && authorization.length() > 7 && !token.isEmpty()
                                && flow.capturing(ticket)) { main.post(() -> capture(ticket, authorization.substring(7), token)); }
                    }
                } catch (Throwable ignored) { }
                return null;
            }
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest resource) {
                if (!flow.current(ticket)) { return true; }
                Uri uri = resource.getUrl();
                if ("intent".equalsIgnoreCase(uri.getScheme())) {
                    String fallback = SocialLoginWebViewSupport.extractIntentFallbackUrl(uri.toString());
                    if (fallback != null) {
                        Uri parsed = Uri.parse(fallback);
                        if (PlaybackAuthFlow.allowed(parsed.getScheme(), parsed.getHost())) {
                            view.loadUrl(fallback);
                        }
                    }
                    return true;
                }
                if (!"https".equals(uri.getScheme())) { return true; }
                if (!resource.isForMainFrame()) { return false; }
                if (!PlaybackAuthFlow.allowed(uri.getScheme(), uri.getHost())) { return true; }
                if (!hidden && PlaybackAuthFlow.player(uri.getScheme(), uri.getHost())) {
                    redirect(ticket); return !cookie().isEmpty();
                }
                return false;
            }
            public void onPageStarted(WebView view, String url, Bitmap icon) {
                if (!flow.current(ticket)) { return; }
                if (!hidden && player(url)) { redirect(ticket); }
                else if (hidden && flow.current(ticket) && "accounts.spotify.com".equals(Uri.parse(url).getHost())) {
                    fail(ticket, "session-expired", 0, "Your playback session has expired. Sign in again.");
                }
            }
            public void onPageCommitVisible(WebView view, String url) {
                if (!hidden && flow.current(ticket)) { PlaybackLoginPage.apply(context, view, url); }
            }
            public void onPageFinished(WebView view, String url) {
                if (!hidden && flow.current(ticket)) { PlaybackLoginPage.apply(context, view, url); }
                if (!hidden && flow.current(ticket) && player(url)) { redirect(ticket); }
            }
            public void onReceivedError(WebView view, WebResourceRequest resource, WebResourceError error) {
                if (resource.isForMainFrame() && (hidden || flow.phase() == PlaybackAuthFlow.Phase.SIGN_IN)) { fail(ticket, "network", error.getErrorCode(),
                        "Couldn't reach Spotify. Check your connection, then retry."); }
            }
            public void onReceivedHttpError(WebView view, WebResourceRequest resource, WebResourceResponse response) {
                if (resource.isForMainFrame() && (hidden || flow.phase() == PlaybackAuthFlow.Phase.SIGN_IN)) { fail(ticket, "page-http", response.getStatusCode(),
                        "Spotify couldn't load sign-in. Wait a moment, then retry."); }
            }
        };
    }
    private boolean player(String url) {
        if (url == null) { return false; }
        Uri uri = Uri.parse(url); return PlaybackAuthFlow.player(uri.getScheme(), uri.getHost());
    }
    private String cookie() { return PlaybackAccountPolicy.cookie(CookieManager.getInstance().getCookie("https://open.spotify.com"), "sp_dc"); }
    private int begin() {
        releasePopup(); releaseBootstrap(); main.removeCallbacksAndMessages(null); int ticket = flow.begin();
        web.setWebViewClient(client(false, ticket));
        begun = SystemClock.elapsedRealtime(); evidence("sign-in", 0); return ticket;
    }
    void login() {
        if (flow.phase() == PlaybackAuthFlow.Phase.CLOSED) { return; }
        begin(); status.accept(new Event(PlaybackAuthFlow.Phase.SIGN_IN, "Sign in on Spotify's secure page."));
        web.loadUrl(PlaybackLoginPage.URL);
    }
    void warm() {
        int ticket = begin(); Bundle saved = call("cookie", request);
        if (!saved.getBoolean("ok") || saved.getString("sp_dc", "").isEmpty()) {
            fail(ticket, "saved-session-missing", 0, "Sign in to the playback account again."); return;
        }
        CookieManager.getInstance().setCookie("https://open.spotify.com", "sp_dc=" + saved.getString("sp_dc")
                + "; Domain=.spotify.com; Path=/; Secure; HttpOnly", accepted -> {
            if (!flow.current(ticket)) { return; }
            if (Boolean.TRUE.equals(accepted)) { redirect(ticket); }
            else { fail(ticket, "cookie-rejected", 0, "Spotify's saved session could not be restored. Sign in again."); }
        });
    }
    private void redirect(int ticket) {
        if (!flow.preparing(ticket)) { return; }
        status.accept(new Event(PlaybackAuthFlow.Phase.PREPARING, "Preparing your playback account…"));
        evidence("preparing", 0);
        timeout = () -> fail(ticket, "auth-timeout", 0, "Spotify took too long to prepare sign-in. Please retry.");
        main.postDelayed(timeout, 20000L); waitForCookie(ticket, 0);
    }
    private void waitForCookie(int ticket, int retry) {
        if (!flow.current(ticket) || flow.phase() != PlaybackAuthFlow.Phase.PREPARING) { return; }
        if (cookie().isEmpty()) {
            if (retry < 12) { main.postDelayed(() -> waitForCookie(ticket, retry + 1), 250L); }
            else { fail(ticket, "sign-in-cookie-missing", 0, "Spotify hasn't completed sign-in yet. Sign in again."); }
            return;
        }
        try {
            web.stopLoading(); releaseBootstrap();
            bootstrap = new WebView(context); configure(bootstrap, true);
            bootstrap.setWebViewClient(client(true, ticket)); bootstrap.layout(0, 0, 1024, 768);
            evidence("desktop-auth-start", 0); bootstrap.loadUrl("https://open.spotify.com/");
        } catch (Throwable error) { fail(ticket, "browser-unavailable", 0, "Spotify sign-in couldn't be prepared. Please retry."); }
    }
    private void capture(int ticket, String bearer, String clientToken) {
        if (!flow.current(ticket) || flow.phase() != PlaybackAuthFlow.Phase.CAPTURING) { return; }
        String cookies = CookieManager.getInstance().getCookie("https://open.spotify.com");
        String spDc = PlaybackAccountPolicy.cookie(cookies, "sp_dc"), spKey = PlaybackAccountPolicy.cookie(cookies, "sp_key");
        if (spDc.isEmpty()) { fail(ticket, "session-cookie-lost", 0, "Spotify sign-in ended. Please sign in again."); return; }
        evidence("genuine-client-auth-observed", 0); releaseBootstrap();
        Bundle credentials = new Bundle(request); credentials.putString("bearer", bearer); credentials.putString("client", clientToken);
        credentials.putString("sp_dc", spDc); credentials.putString("sp_key", spKey);
        if (!flow.review(ticket)) { return; }
        if (timeout != null) { main.removeCallbacks(timeout); }
        evidence("session-captured", 0); CookieManager.getInstance().flush(); ready.accept(credentials);
    }
    private void fail(int ticket, String stage, int code, String message) {
        if (!flow.error(ticket)) { return; }
        main.removeCallbacksAndMessages(null); releaseBootstrap(); web.stopLoading(); evidence(stage, code);
        status.accept(new Event(PlaybackAuthFlow.Phase.ERROR, message));
    }
    private void evidence(String stage, int code) {
        String line = "stage=" + stage + " code=" + code + " elapsedMs=" + (SystemClock.elapsedRealtime() - begun);
        if (report.length() < 6000) { report += "\n" + line; }
        try { Bundle data = new Bundle(request); data.putString("stage", stage); data.putInt("code", code); call("diagnostic", data); }
        catch (Throwable ignored) { }
    }
    String report() { return report; }
    Bundle call(String method, Bundle input) {
        Bundle result = context.getContentResolver().call(PlaybackAccounts.URI, method, null, input);
        return result == null ? new Bundle() : result;
    }
    void check() {
        if (flow.phase() == PlaybackAuthFlow.Phase.CLOSED) { return; }
        int ticket = begin(); if (cookie().isEmpty()) { login(); } else { redirect(ticket); }
    }
    void switchAccount() {
        if (flow.phase() == PlaybackAuthFlow.Phase.CLOSED) { return; }
        PlaybackProfile.require(); int ticket = begin(); web.stopLoading();
        WebStorage.getInstance().deleteAllData(); web.clearCache(false);
        status.accept(new Event(PlaybackAuthFlow.Phase.PREPARING, "Opening a fresh Spotify sign-in…"));
        CookieManager.getInstance().removeAllCookies(value -> { if (flow.current(ticket)) { login(); } });
    }
    private void releasePopup() {
        if (popup != null) {
            try {
                if (popup.getParent() instanceof ViewGroup) { ((ViewGroup) popup.getParent()).removeView(popup); }
                popup.stopLoading(); popup.destroy();
            } catch (Throwable ignored) { }
            popup = null;
        }
    }
    private void releaseBootstrap() {
        if (bootstrap != null) { try { bootstrap.stopLoading(); bootstrap.destroy(); } catch (Throwable ignored) { } bootstrap = null; }
    }
    void close() {
        flow.close(); main.removeCallbacksAndMessages(null); releasePopup(); releaseBootstrap();
        try { web.stopLoading(); web.destroy(); } catch (Throwable ignored) { }
    }
}
