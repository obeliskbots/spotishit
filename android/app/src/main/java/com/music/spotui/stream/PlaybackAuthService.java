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
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Headless service that refreshes the saved playback session in the background.
 *
 * <p>The player starts it when a stored account needs a new token. The service opens the
 * saved Spotify session in an off-screen web view, captures the client token it observes,
 * and reports the result back through {@link PlaybackAccounts}. Runs in the
 * {@code :spotify_playback_auth} process.
 */
public final class PlaybackAuthService extends Service {
    private PlaybackAuthView view;
    private Bundle request;
    private int activeStartId;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish(false);
    public void onCreate() { super.onCreate(); PlaybackProfile.acquire(); }
    public IBinder onBind(Intent intent) { return null; }
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getExtras() == null) { stopSelf(); return START_NOT_STICKY; }
        if (view != null) { cleanup(false); }
        activeStartId = startId;
        request = new Bundle(intent.getExtras());
        try {
            view = new PlaybackAuthView(this, request, credentials -> {
                Bundle result = getContentResolver().call(PlaybackAccounts.URI, "credentials", null, credentials);
                finish(result != null && result.getBoolean("ok"));
            }, status -> { if (status.phase == PlaybackAuthFlow.Phase.ERROR) { main.post(() -> { if (activeStartId == startId) { finish(false); } }); } });
            view.web.layout(0, 0, 1024, 768); main.postDelayed(timeout, 13000L); view.warm();
        } catch (Throwable error) { finish(false); }
        return START_NOT_STICKY;
    }
    private void finish(boolean success) {
        cleanup(success); stopSelfResult(activeStartId);
    }
    private void cleanup(boolean success) {
        main.removeCallbacks(timeout);
        if (!success && request != null) { try { getContentResolver().call(PlaybackAccounts.URI, "failed", null, request); } catch (Throwable ignored) { } }
        if (view != null) { view.close(); view = null; } request = null;
    }
    public void onDestroy() { main.removeCallbacks(timeout); if (view != null) { view.close(); view = null; } super.onDestroy(); PlaybackProfile.release(); }
}
