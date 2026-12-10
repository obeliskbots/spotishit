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

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;

/**
 * Holds the playback account and coordinates its sign-in.
 *
 * <p>The framework library uses the primary Spotify account. A second Spotify account may be
 * connected for playback, downloads and licenses; its cookies are stored encrypted in
 * {@code spotify_playback_secrets}, its short-lived token stays in memory, and the sign-in
 * screens run in the separate {@code :spotify_playback_auth} process. Direct reaches this
 * class reflectively, so the members listed in the Direct boundary keep their names,
 * descriptors and access flags.
 */
public final class PlaybackAccounts {
    static final Uri URI = Uri.parse("content://com.music.spotishit.playbackaccounts");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Context application;
    private static volatile State state;
    private static final Map<String, Request> REQUESTS = new java.util.concurrent.ConcurrentHashMap<>();
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static boolean showingSetup;
    private static String warmingRequest;
    private static String replayQuery;
    private static final ArrayList<Waiter> WAITERS = new ArrayList<>();
    private PlaybackAccounts() { }
    static SharedPreferences prefs(Context context) { return context.getSharedPreferences("spotify_playback", Context.MODE_PRIVATE); }
    static Context context() { return application; }
    private static SharedPreferences secrets(Context context) { return context.getSharedPreferences("spotify_playback_secrets", Context.MODE_PRIVATE); }
    public static void install(Context context) {
        if (context != null && !PlaybackProfile.secondaryProcess()) { application = context.getApplicationContext(); PlaybackOfflineNetwork.install(context); PlaybackArtwork.install(context); }
    }
    public static boolean configured() { return application != null && prefs(application).getBoolean("enabled", false); }
    static String epoch() { return application == null ? "" : prefs(application).getString("epoch", ""); }
    public static String primaryBearer() {
        try {
            Class<?> type = Class.forName("com.metrolist.spotify.Spotify");
            Object value = type.getMethod("getAccessToken").invoke(type.getField("INSTANCE").get(null));
            return PlaybackAccountPolicy.safe(value instanceof String ? (String) value : "");
        } catch (Throwable ignored) { return ""; }
    }
    public static String bearer() {
        State value = state;
        return PlaybackAccountPolicy.token(configured(), primaryBearer(), value != null && value.epoch.equals(epoch())
                && PlaybackAccountPolicy.fresh(value.observed, SystemClock.elapsedRealtime()) ? value.bearer : "");
    }
    static boolean fresh() { return !configured() || !bearer().isEmpty() && ProtectedWebAuth.current(bearer()) != null; }
    private static boolean setupPending(Context context) {
        SharedPreferences saved = prefs(context);
        return !PlaybackAccountPolicy.warmAllowed(saved.getString("pending_setup_id", ""),
                saved.getLong("pending_setup_begun", 0L), SystemClock.elapsedRealtime());
    }
    public static String cookie(Context context) { return cookie(context, "sp_dc"); }
    public static String keyCookie(Context context) { return cookie(context, "sp_key"); }
    private static String cookie(Context context, String name) {
        if (configured()) { return PlaybackVault.decrypt(secrets(context).getString(name, ""), epoch() + ":" + name); }
        try {
            Class<?> type = Class.forName("com.music.spotui.data.api.SpotifySession");
            return (String) type.getMethod(name.equals("sp_dc") ? "spDc" : "spKey", Context.class).invoke(type.getField("INSTANCE").get(null), context);
        } catch (Throwable ignored) { return context.getSharedPreferences("spotify_session", Context.MODE_PRIVATE).getString(name, ""); }
    }
    public static String browserContext() { return configured() ? "spotishit-playback-" + epoch() : null; }
    public static void configureBrowser(Object builder) {
        if (!configured()) { return; }
        try { builder.getClass().getMethod("contextId", String.class).invoke(builder, browserContext()); }
        catch (Throwable error) { throw new IllegalStateException("Playback browser isolation unavailable", error); }
    }
    public static void foreground(Activity activity) {
        if (PlaybackProfile.secondaryProcess()) { return; }
        install(activity); foreground = new WeakReference<>(activity); primaryAvailable();
    }
    public static void primaryAvailable() {
        // Direct playback follows the Spotify accounts list, so the separate playback account
        // prompt is no longer shown.
    }
    /**
     * Account key of the session Direct playback uses, or an empty string when it uses the
     * primary session. Keys of accounts from the Spotify accounts list start with {@code pool:}.
     */
    public static String account(Context context) {
        install(context);
        return application != null && configured() ? prefs(application).getString("account", "") : "";
    }

    /** Records that the configured session is the accounts-list entry {@code account}, without changing it. */
    public static void adopt(Context context, String account) {
        install(context);
        if (application != null && configured()) { prefs(application).edit().putString("account", account).commit(); }
    }

    /**
     * Makes Direct playback use the session of an account from the Spotify accounts list. The
     * session is stored the same way as a signed-in playback account, so the existing token
     * refresh opens it in the background when Direct next needs a licence. Nothing changes when
     * {@code account} is already in use. Playback that depends on the previous session stops.
     */
    public static boolean usePoolAccount(Context context, String account, String spDc, String spKey, String name) {
        install(context);
        if (application == null || spDc == null || spDc.isEmpty() || account == null || account.isEmpty()) { return false; }
        SharedPreferences saved = prefs(application);
        if (configured() && account.equals(saved.getString("account", ""))) { return true; }
        String scope = UUID.randomUUID().toString();
        try {
            stopPlaybackOnMain();
            state = null; REQUESTS.clear(); completeWarm(false);
            boolean stored = secrets(application).edit().putString("sp_dc", PlaybackVault.encrypt(spDc, scope + ":sp_dc"))
                    .putString("sp_key", PlaybackVault.encrypt(spKey == null ? "" : spKey, scope + ":sp_key")).commit();
            if (!stored) { throw new IllegalStateException("Playback session could not be saved"); }
            stored = saved.edit().putBoolean("enabled", true).putBoolean("setup_seen", true).putString("epoch", scope)
                    .putString("name", name == null || name.isEmpty() ? "Spotify account" : name).putString("account", account)
                    .remove("pending_setup_id").remove("pending_setup_epoch").remove("pending_setup_begun").commit();
            if (!stored) { throw new IllegalStateException("Playback account could not be saved"); }
            ProtectedDiagnostics.record(application, "Direct playback uses an account from the Spotify accounts list");
            return true;
        } catch (Throwable error) {
            ProtectedDiagnostics.record(application, "Direct account change unavailable=" + error.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Moves Direct playback to another session without stopping what is playing. Used after a
     * licence request was answered with HTTP 429: the source that is playing keeps playing, and
     * the next Direct licence is requested with the new session. An empty {@code account} means
     * the primary session. Returns true when the change was stored.
     */
    public static boolean switchQuietly(Context context, String account, String spDc, String spKey, String name) {
        install(context);
        if (application == null) { return false; }
        SharedPreferences saved = prefs(application);
        try {
            if (account == null || account.isEmpty()) {
                if (!configured()) { return true; }
                state = null; REQUESTS.clear(); completeWarm(false); ProtectedPreparation.clear();
                saved.edit().putBoolean("enabled", false).putString("epoch", UUID.randomUUID().toString())
                        .remove("name").remove("account").commit();
                secrets(application).edit().remove("sp_dc").remove("sp_key").commit();
                ProtectedDiagnostics.record(application, "Direct playback moved to the primary account after a rate limit");
                return true;
            }
            if (spDc == null || spDc.isEmpty()) { return false; }
            if (configured() && account.equals(saved.getString("account", ""))) { return true; }
            String scope = UUID.randomUUID().toString();
            state = null; REQUESTS.clear(); completeWarm(false); ProtectedPreparation.clear();
            boolean stored = secrets(application).edit().putString("sp_dc", PlaybackVault.encrypt(spDc, scope + ":sp_dc"))
                    .putString("sp_key", PlaybackVault.encrypt(spKey == null ? "" : spKey, scope + ":sp_key")).commit();
            if (!stored) { return false; }
            stored = saved.edit().putBoolean("enabled", true).putBoolean("setup_seen", true).putString("epoch", scope)
                    .putString("name", name == null || name.isEmpty() ? "Spotify account" : name).putString("account", account)
                    .remove("pending_setup_id").remove("pending_setup_epoch").remove("pending_setup_begun").commit();
            if (stored) { ProtectedDiagnostics.record(application, "Direct playback moved to another account after a rate limit"); }
            return stored;
        } catch (Throwable error) {
            ProtectedDiagnostics.record(application, "Direct account move unavailable=" + error.getClass().getSimpleName());
            return false;
        }
    }

    /** Makes Direct playback use the primary session again. Nothing changes when it already does. */
    public static void usePrimary(Context context) {
        install(context);
        if (application == null || !configured()) { return; }
        if (Looper.myLooper() == Looper.getMainLooper()) { disconnect(application); return; }
        CountDownLatch done = new CountDownLatch(1);
        MAIN.post(() -> { try { disconnect(application); } finally { done.countDown(); } });
        try { done.await(4, TimeUnit.SECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    public static void open(Context context) {
        install(context);
        Bundle request = command(context, "setup", new Bundle());
        completeWarm(false);
        context.stopService(new Intent(context, PlaybackAuthService.class));
        try {
            Class<?> owner = Class.forName("com.music.spotui.di.SongPlayer"); owner.getMethod("pause").invoke(owner.getField("INSTANCE").get(null));
        } catch (Throwable ignored) { }
        Intent intent = new Intent(context, PlaybackAccountActivity.class).putExtras(request);
        if (!(context instanceof Activity)) { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); }
        context.startActivity(intent);
    }
    public static void appendSettings(Context context, LinearLayout column) {
        install(context);
        PlaybackSettingsUi.section(context, column, "Playback account");
        LinearLayout box = PlaybackSettingsUi.card(context);
        TextView status = PlaybackSettingsUi.text(context, "", 15, 0, PlaybackSetupUi.MUTED);
        status.setPadding(0, PlaybackSetupUi.dp(context, 16), 0, 0);
        box.addView(status);
        Button login = PlaybackSettingsUi.button(context, "Add playback account", true, () -> open(context)); PlaybackSettingsUi.place(context, box, login, 20);
        Button remove = PlaybackSettingsUi.button(context, "Use primary for playback", false, () -> {
            AlertDialog dialog = PlaybackSetupUi.prompt(context, "Use your primary account?",
                    "Audio, downloads and licenses will use your primary account again. Your library stays connected.",
                    "Use primary account", () -> disconnect(context), "Keep playback account", null); dialog.show();
        }); PlaybackSettingsUi.place(context, box, remove, 0);
        Handler updates = new Handler(Looper.getMainLooper());
        Runnable refresh = new Runnable() {
            public void run() {
                boolean secondary = configured();
                status.setText(secondary ? "Library · primary account\nPlayback · " + prefs(context).getString("name", "Secondary account")
                        + (fresh() ? "\nConnected" : "\nSaved · refreshes when you play")
                        : "One account handles your library and playback. Add a second account to separate them.");
                login.setText(secondary ? "Change playback account" : "Add playback account");
                remove.setVisibility(secondary ? android.view.View.VISIBLE : android.view.View.GONE);
                if (box.isAttachedToWindow()) { updates.postDelayed(this, 1200L); }
            }
        };
        box.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(android.view.View view) { updates.removeCallbacks(refresh); updates.post(refresh); }
            public void onViewDetachedFromWindow(android.view.View view) { updates.removeCallbacks(refresh); }
        }); refresh.run();
        PlaybackSettingsUi.add(context, column, box);
    }
    static void ensure(Context context, BooleanSupplier valid, Consumer<Boolean> ready) {
        install(context);
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> ensure(context, valid, ready)); return; }
        if (!valid.getAsBoolean()) { return; }
        if (!configured() || fresh()) { ready.accept(true); return; }
        if (setupPending(context)) { ready.accept(false); return; }
        WAITERS.add(new Waiter(valid, ready));
        if (warmingRequest != null) { return; }
        Bundle request = command(context, "warm", new Bundle()); warmingRequest = request.getString("request");
        try { context.startService(new Intent(context, PlaybackAuthService.class).putExtras(request)); }
        catch (Throwable error) { completeWarm(false); return; }
        MAIN.postDelayed(() -> { if (warmingRequest != null && warmingRequest.equals(request.getString("request"))) { completeWarm(false); } }, 14000L);
    }
    static boolean await(Context context, BooleanSupplier valid) throws InterruptedException {
        if (!configured() || fresh()) { return true; }
        CountDownLatch latch = new CountDownLatch(1); boolean[] result = {false};
        ensure(context, valid, success -> { result[0] = success; latch.countDown(); });
        return latch.await(15, TimeUnit.SECONDS) && result[0] && valid.getAsBoolean();
    }
    private static void completeWarm(boolean success) {
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> completeWarm(success)); return; }
        warmingRequest = null;
        ArrayList<Waiter> completed = new ArrayList<>(WAITERS); WAITERS.clear();
        for (Waiter waiter : completed) { if (waiter.valid.getAsBoolean()) { waiter.ready.accept(success); } }
    }
    static Bundle command(Context context, String method, Bundle input) {
        install(context); Bundle result = new Bundle(); SharedPreferences saved = prefs(context);
        if (method.equals("setup") || method.equals("warm")) {
            if (method.equals("warm") && !configured()) { return result; }
            if (method.equals("warm") && setupPending(context)) { result.putBoolean("setup_busy", true); return result; }
            String id = UUID.randomUUID().toString(); String scope = method.equals("setup") ? UUID.randomUUID().toString() : epoch();
            REQUESTS.entrySet().removeIf(entry -> !PlaybackAccountPolicy.request(entry.getKey(), entry.getKey(), entry.getValue().begun, SystemClock.elapsedRealtime()));
            while (REQUESTS.size() >= 4) { REQUESTS.remove(REQUESTS.keySet().iterator().next()); }
            REQUESTS.put(id, new Request(scope, method.equals("setup"), SystemClock.elapsedRealtime()));
            if (method.equals("setup")) {
                saved.edit().putString("pending_setup_id", id).putString("pending_setup_epoch", scope)
                        .putLong("pending_setup_begun", SystemClock.elapsedRealtime()).commit();
            }
            result.putString("request", id); result.putString("epoch", scope); return result;
        }
        String id = input.getString("request", ""); Request request = REQUESTS.get(id);
        if (request == null && PlaybackAccountPolicy.request(saved.getString("pending_setup_id", ""), id,
                saved.getLong("pending_setup_begun", 0L), SystemClock.elapsedRealtime())) {
            request = new Request(saved.getString("pending_setup_epoch", ""), true, saved.getLong("pending_setup_begun", 0L));
            REQUESTS.put(id, request);
        }
        if (request == null || !PlaybackAccountPolicy.request(id, id, request.begun, SystemClock.elapsedRealtime())
                || !request.epoch.equals(input.getString("epoch", "")) || !request.setup && !request.epoch.equals(epoch())
                || request.setup && !id.equals(saved.getString("pending_setup_id", ""))) {
            result.putBoolean("ok", false); return result;
        }
        if (method.equals("cookie")) {
            if (!request.setup && setupPending(context)) { result.putBoolean("ok", false); return result; }
            result.putString("sp_dc", request.setup ? "" : cookie(context));
            result.putString("sp_key", request.setup ? "" : keyCookie(context)); result.putBoolean("ok", true); return result;
        }
        if (method.equals("diagnostic")) {
            String stage = input.getString("stage", "");
            if (java.util.Arrays.asList("sign-in", "preparing", "desktop-auth-start", "genuine-client-auth-observed", "session-captured",
                    "network", "page-http", "auth-timeout", "session-expired", "saved-session-missing",
                    "cookie-rejected", "sign-in-cookie-missing", "session-cookie-lost", "browser-unavailable").contains(stage)) {
                int code = input.getInt("code", 0);
                if (code >= -16 && code <= 599) { ProtectedDiagnostics.record(context, "Playback account setup stage=" + stage + " code=" + code); result.putBoolean("ok", true); }
            }
            return result;
        }
        if (method.equals("failed")) {
            REQUESTS.remove(id);
            if (request.setup && id.equals(saved.getString("pending_setup_id", ""))) {
                saved.edit().remove("pending_setup_id").remove("pending_setup_epoch").remove("pending_setup_begun").commit();
            }
            if (id.equals(warmingRequest)) { completeWarm(false); }
            result.putBoolean("ok", true); return result;
        }
        if (!method.equals("credentials")) { return result; }
        if (!PlaybackAccountPolicy.confirmed(request.setup, input.getBoolean("manual_confirmed"))
                || !request.setup && setupPending(context)) { return result; }
        String bearer = PlaybackAccountPolicy.safe(input.getString("bearer", ""));
        String client = PlaybackAccountPolicy.safe(input.getString("client", ""));
        String spDc = PlaybackAccountPolicy.safe(input.getString("sp_dc", ""));
        String spKey = PlaybackAccountPolicy.safe(input.getString("sp_key", ""));
        String account = request.setup ? "session:" + request.epoch : saved.getString("account", "session:" + request.epoch);
        if (bearer.isEmpty() || client.isEmpty() || spDc.isEmpty()) { return result; }
        try {
            if (request.setup) { stopPlaybackOnMain(); }
            if (request.setup && !id.equals(saved.getString("pending_setup_id", ""))) { return result; }
            String name = request.setup ? "Playback account" : saved.getString("name", "Playback account");
            boolean stored = secrets(context).edit().putString("sp_dc", PlaybackVault.encrypt(spDc, request.epoch + ":sp_dc"))
                    .putString("sp_key", PlaybackVault.encrypt(spKey, request.epoch + ":sp_key"))
                    .commit();
            if (!stored) { throw new IllegalStateException("Playback session could not be saved"); }
            stored = saved.edit().putBoolean("enabled", true).putBoolean("setup_seen", true).putString("epoch", request.epoch)
                    .putString("name", name).putString("account", account)
                    .remove("pending_setup_id").remove("pending_setup_epoch").remove("pending_setup_begun").commit();
            if (!stored) { throw new IllegalStateException("Playback account could not be saved"); }
            state = new State(request.epoch, bearer, SystemClock.elapsedRealtime());
            Map<String,String> headers = new HashMap<>(); headers.put("Authorization", "Bearer " + bearer); headers.put("client-token", client);
            ProtectedWebAuth.observe("https", "spclient.wg.spotify.com", headers, bearer, SystemClock.elapsedRealtime());
            REQUESTS.remove(id); if (id.equals(warmingRequest)) { completeWarm(true); }
            ProtectedDiagnostics.record(context, request.setup ? "User-confirmed Spotify playback sign-in saved; primary data session retained" : "Separate Spotify playback authentication refreshed without profile lookup");
            result.putBoolean("ok", true); return result;
        } catch (Throwable error) {
            ProtectedDiagnostics.record(context, "Playback account storage unavailable=" + error.getClass().getSimpleName()); return result;
        }
    }
    private static void disconnect(Context context) {
        stopPlayback(); state = null; REQUESTS.clear(); completeWarm(false); ProtectedWebAuth.clear();
        prefs(context).edit().putBoolean("enabled", false).putString("epoch", UUID.randomUUID().toString())
                .remove("name").remove("account").remove("pending_setup_id").remove("pending_setup_epoch").remove("pending_setup_begun").commit();
        secrets(context).edit().remove("sp_dc").remove("sp_key").commit();
        ProtectedDiagnostics.record(context, "User selected primary Spotify account for playback");
    }
    private static void stopPlaybackOnMain() throws InterruptedException {
        if (Looper.myLooper() == Looper.getMainLooper()) { stopPlayback(); return; }
        CountDownLatch done = new CountDownLatch(1); MAIN.post(() -> { try { stopPlayback(); } finally { done.countDown(); } });
        if (!done.await(4, TimeUnit.SECONDS)) { throw new IllegalStateException("Playback transition busy"); }
    }
    private static void stopPlayback() {
        try { ProviderBridge.current().downloadOperation("cancelQueued", new Class<?>[0]); }
        catch (Throwable ignored) { }
        try {
            Class<?> owner = Class.forName("com.music.spotui.di.SongPlayer");
            Object query = get(owner, "currentRequest"); replayQuery = query instanceof String && !((String) query).isEmpty() ? (String) query : null;
            Field token = owner.getDeclaredField("currentRequestToken"); token.setAccessible(true); token.setLong(null, token.getLong(null) + 1L);
            ProtectedSpotify.selection();
            try { owner.getMethod("stop").invoke(owner.getField("INSTANCE").get(null)); } catch (Throwable ignored) { }
            Object player = get(owner, "player"); if (player != null) { ((androidx.media3.common.Player) player).clearMediaItems(); }
            ProtectedPreparation.clear(); ProtectedWebAuth.clear(); NbStream.setPreparing(false);
            if (application != null) {
                SharedPreferences saved = ProtectedSpotify.preferences(application); SharedPreferences.Editor edit = saved.edit();
                for (String name : saved.getAll().keySet()) { if (name.startsWith("primary_failed_")) { edit.remove(name); } }
                edit.apply();
            }
            resetBrowser();
        } catch (Throwable error) { if (application != null) { ProtectedDiagnostics.record(application, "Account playback reset=" + error.getClass().getSimpleName()); } }
    }
    private static Object get(Class<?> type, String name) throws Exception { Field field = type.getDeclaredField(name); field.setAccessible(true); return field.get(null); }
    private static void set(Class<?> type, String name, Object value) throws Exception { Field field = type.getDeclaredField(name); field.setAccessible(true); field.set(null, value); }
    private static void resetBrowser() throws Exception {
        Class<?> type = Class.forName("com.music.spotui.di.SpotifyWebPlayer"); Object owner = type.getField("INSTANCE").get(null);
        try { Method detach = type.getDeclaredMethod("detachSurface"); detach.setAccessible(true); detach.invoke(owner); } catch (Throwable ignored) { }
        Object port = get(type, "bridgePort");
        if (port != null) { try { port.getClass().getMethod("disconnect").invoke(port); } catch (Throwable ignored) { } }
        Object view = get(type, "geckoView");
        if (view != null) { try { view.getClass().getMethod("releaseSession").invoke(view); } catch (Throwable ignored) { } }
        Object session = get(type, "geckoSession");
        if (session != null) { try { session.getClass().getMethod("close").invoke(session); } catch (Throwable ignored) { } }
        for (String field : new String[] {"bridgePort", "geckoSession", "activeGeckoMediaSession"}) { set(type, field, null); }
        for (String field : new String[] {"authenticated", "controlsAvailable", "bridgeConnected", "authCookiesCaptured", "browserParkedForNativePlayback", "loginStateKnown"}) { set(type, field, false); }
        com.music.spotui.di.SpotifyWebPlayer.INSTANCE.setPageReady(false);
        com.music.spotui.di.SpotifyWebPlayer.INSTANCE.setPlaybackRequested(false);
        set(type, "loginRequired", true);
        set(type, "currentDocumentUri", "");
        for (Field field : type.getDeclaredFields()) {
            if (field.getType().getName().contains("GeckoSession$SessionState")) { field.setAccessible(true); field.set(null, null); }
        }
    }
    public static void mintedFromBrowser(String token, long expires) {
        if (configured()) { return; }
        try { Class<?> type = Class.forName("com.music.spotui.data.api.SpotifyTokenProvider"); type.getMethod("setMintedToken", String.class, long.class).invoke(type.getField("INSTANCE").get(null), token, expires); }
        catch (Throwable ignored) { }
    }
    public static void cookieFromBrowser(Context context, String cookie) {
        if (configured()) { return; }
        try { Class<?> type = Class.forName("com.music.spotui.data.api.SpotifySession"); type.getMethod("setSpDc", Context.class, String.class).invoke(type.getField("INSTANCE").get(null), context, cookie); }
        catch (Throwable ignored) { }
    }
    public static boolean browserTokenValid() {
        if (configured()) { return fresh(); }
        try { Class<?> type = Class.forName("com.music.spotui.data.api.SpotifyTokenProvider"); return Boolean.TRUE.equals(type.getMethod("isTokenValid").invoke(type.getField("INSTANCE").get(null))); }
        catch (Throwable ignored) { return false; }
    }
    static void selected() { replayQuery = null; }
    public static boolean replayOnPlay() {
        if (replayQuery == null || application == null) { return false; }
        String query = replayQuery; replayQuery = null;
        try {
            Class<?> owner = Class.forName("com.music.spotui.di.SongPlayer");
            owner.getMethod("playSong", String.class, Context.class).invoke(owner.getField("INSTANCE").get(null), query, application);
            return true;
        } catch (Throwable ignored) { return true; }
    }
    public static JSONObject primaryCatalog(JSONObject request) {
        if (!configured()) { return null; }
        JSONObject result = new JSONObject();
        java.net.HttpURLConnection connection = null;
        try {
            result.put("type", "api-proxy-response").put("id", request.optString("id", "primary-library"));
            java.net.URL url = new java.net.URL(request.optString("url"));
            if (!url.getProtocol().equals("https") || !(url.getHost().equals("api.spotify.com") || url.getHost().equals("api-partner.spotify.com"))
                    || url.getPort() != -1 && url.getPort() != 443) { throw new IllegalStateException(); }
            if (Looper.myLooper() == Looper.getMainLooper()) { throw new IllegalStateException(); }
            String token = primaryBearer(); if (token.isEmpty()) { throw new IllegalStateException(); }
            String method = request.optString("method", "GET").toUpperCase(java.util.Locale.ROOT);
            if (!java.util.Arrays.asList("GET", "POST", "PUT", "DELETE").contains(method)) { throw new IllegalStateException(); }
            connection = (java.net.HttpURLConnection) url.openConnection(); connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000); connection.setReadTimeout(10000); connection.setRequestMethod(method);
            JSONObject headers = request.optJSONObject("headers");
            if (headers != null) {
                java.util.Iterator<String> names = headers.keys();
                while (names.hasNext()) {
                    String name = names.next(); String value = PlaybackAccountPolicy.safe(headers.optString(name));
                    if (java.util.Arrays.asList("accept", "accept-language", "content-type", "spotify-app-version", "app-platform").contains(name.toLowerCase(java.util.Locale.ROOT))) {
                        connection.setRequestProperty(name, value);
                    }
                }
            }
            connection.setRequestProperty("Authorization", "Bearer " + token);
            String body = request.optString("body", "");
            if (!body.isEmpty() && !method.equals("GET")) {
                if (body.length() > 2097152) { throw new IllegalStateException(); }
                connection.setDoOutput(true);
                try (java.io.OutputStream stream = connection.getOutputStream()) { stream.write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            }
            int status = connection.getResponseCode(); java.io.InputStream input = status >= 200 && status < 400 ? connection.getInputStream() : connection.getErrorStream();
            String response = "";
            if (input != null) {
                try (java.io.InputStream stream = input; java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream()) {
                    byte[] block = new byte[4096]; int count;
                    while ((count = stream.read(block)) != -1) { if (bytes.size() + count > 2097152) { throw new IllegalStateException(); } bytes.write(block, 0, count); }
                    response = bytes.toString(java.nio.charset.StandardCharsets.UTF_8.name());
                }
            }
            result.put("ok", status >= 200 && status < 300).put("status", status)
                    .put("contentType", connection.getContentType() == null ? "application/json" : connection.getContentType()).put("body", response);
        } catch (Throwable error) {
            try { result.put("ok", false).put("status", 503).put("contentType", "application/json").put("body", "{\"error\":\"primary-library-session-unavailable\"}"); }
            catch (Throwable ignored) { }
        } finally { if (connection != null) { connection.disconnect(); } }
        return result;
    }
    private static final class State {
        final String epoch, bearer; final long observed;
        State(String epoch, String bearer, long observed) { this.epoch = epoch; this.bearer = bearer; this.observed = observed; }
    }
    private static final class Request {
        final String epoch; final boolean setup; final long begun;
        Request(String epoch, boolean setup, long begun) { this.epoch = epoch; this.setup = setup; this.begun = begun; }
    }
    private static final class Waiter {
        final BooleanSupplier valid; final Consumer<Boolean> ready;
        Waiter(BooleanSupplier valid, Consumer<Boolean> ready) { this.valid = valid; this.ready = ready; }
    }
}
