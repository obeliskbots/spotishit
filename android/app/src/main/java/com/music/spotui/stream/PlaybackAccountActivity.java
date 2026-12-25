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
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.music.spotui.ui.window.PageScrollView;

/**
 * Account setup screen for the optional playback account.
 *
 * <p>Explains what the second account is used for, opens the Spotify sign-in page in this
 * activity, and asks the user to confirm the captured session before the account provider
 * stores it. Runs in the {@code :spotify_playback_auth} process, so the sign-in web view
 * never shares storage with the main library session.
 */
public final class PlaybackAccountActivity extends Activity {
    private PlaybackAuthView auth;
    private Bundle request;
    private FrameLayout body;
    private TextView step;
    private TextView origin;
    private ProgressBar progress;
    private Bundle captured;
    private boolean started;
    private boolean committed;
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        PlaybackProfile.acquire();
        request = saved == null ? getIntent().getExtras() : saved.getBundle("request");
        getWindow().setStatusBarColor(Color.TRANSPARENT); getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        if (Build.VERSION.SDK_INT >= 29) { getWindow().setNavigationBarContrastEnforced(false); }
        LinearLayout root = PlaybackSetupUi.column(this, 0); root.setBackgroundColor(ThemeStore.map(PlaybackSetupUi.BACKGROUND));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else { view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom()); }
            return insets;
        });
        LinearLayout toolbar = new LinearLayout(this); toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPaddingRelative(dp(12), dp(10), dp(20), dp(10));
        Button back = PlaybackSetupUi.button(this, "‹", false, this::back); back.setTextSize(26);
        Lang.describe(back, "Back from account setup"); toolbar.addView(back, new LinearLayout.LayoutParams(dp(48), -2));
        LinearLayout label = PlaybackSetupUi.column(this, 0); label.setPaddingRelative(dp(14), 0, 0, 0);
        label.addView(PlaybackSetupUi.text(this, "Spotishit", 18, true));
        step = PlaybackSetupUi.text(this, "Playback account", 12, false); step.setTextColor(ThemeStore.map(PlaybackSetupUi.MUTED)); label.addView(step);
        toolbar.addView(label, new LinearLayout.LayoutParams(0, -2, 1)); root.addView(toolbar);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progress.setIndeterminate(true);
        progress.setIndeterminateTintList(ColorStateList.valueOf(ThemeStore.map(PlaybackSetupUi.ACCENT))); progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        origin = PlaybackSetupUi.text(this, "Spotify sign-in · accounts.spotify.com", 12, false);
        origin.setTextColor(ThemeStore.map(PlaybackSetupUi.MUTED)); origin.setPadding(dp(20), dp(10), dp(20), dp(10));
        origin.setVisibility(View.GONE); root.addView(origin);
        body = new FrameLayout(this); root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root); root.requestApplyInsets();
        if (Build.VERSION.SDK_INT >= 33) { getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::back); }
        if (request == null || request.getString("request", "").isEmpty()) { error("Account setup could not open. Return to Settings and try again.", false); return; }
        if (saved != null && saved.getBoolean("committed")) { committed = true; setResult(RESULT_OK); finish(); }
        else { intro(); if (saved != null && saved.getBoolean("started")) { open(true); } }
    }
    private int dp(int value) { return PlaybackSetupUi.dp(this, value); }
    private LinearLayout panel(String eyebrow, String heading, String detail) {
        if (auth != null && auth.web.getParent() == body) { body.removeView(auth.web); }
        body.removeAllViews(); origin.setVisibility(View.GONE);
        ScrollView scroll = new PageScrollView(this); scroll.setFillViewport(true); scroll.setClipToPadding(false);
        LinearLayout column = PlaybackSetupUi.column(this, 24);
        TextView caption = PlaybackSetupUi.text(this, eyebrow, 12, true); caption.setTextColor(ThemeStore.map(PlaybackSetupUi.ACCENT)); column.addView(caption);
        PlaybackSetupUi.add(column, PlaybackSetupUi.text(this, heading, 30, true), 18);
        TextView description = PlaybackSetupUi.text(this, detail, 15, false); description.setTextColor(ThemeStore.map(PlaybackSetupUi.MUTED));
        PlaybackSetupUi.add(column, description, 12); scroll.addView(column); body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        return column;
    }
    private void intro() {
        started = false; captured = null; Lang.setText(step, "Playback account · optional"); progress.setVisibility(View.INVISIBLE);
        LinearLayout column = panel("YOUR ACCOUNTS", "Your library.\nSeparate playback.", "Connect a second Spotify account to handle playback in Spotishit.");
        PlaybackSetupUi.roles(this, column, "Second account · audio, downloads and licenses");
        PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Sign in to Spotify", true, () -> open(false)), 28);
        PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Not now", false, this::finish), 12);
        TextView note = PlaybackSetupUi.text(this, "You can change this later in Settings. Sign-in happens on Spotify's own page.", 12, false);
        note.setTextColor(ThemeStore.map(PlaybackSetupUi.MUTED)); PlaybackSetupUi.add(column, note, 18);
    }
    private void open(boolean retry) {
        started = true; captured = null;
        try {
            Bundle lease = getContentResolver().call(PlaybackAccounts.URI, "cookie", null, request);
            if (lease == null || !lease.getBoolean("ok")) { renewRequest(); return; }
            if (auth == null) { auth = new PlaybackAuthView(this, request, this::review, this::event); }
            if (retry) { auth.check(); } else { auth.login(); }
        } catch (Throwable failure) { error("Spotify sign-in couldn't open. Please try again.", true); }
    }
    private void event(PlaybackAuthView.Event event) {
        if (isFinishing() || isDestroyed()) { return; }
        if (event.phase == PlaybackAuthFlow.Phase.SIGN_IN) {
            body.removeAllViews(); body.addView(auth.web, new FrameLayout.LayoutParams(-1, -1));
            Lang.setText(step, "1 of 2 · Sign in"); origin.setVisibility(View.VISIBLE); progress.setVisibility(View.INVISIBLE);
        } else if (event.phase == PlaybackAuthFlow.Phase.ERROR) { error(event.message, true); }
        else {
            Lang.setText(step, "2 of 2 · Prepare sign-in"); progress.setVisibility(View.VISIBLE);
            LinearLayout column = panel("JUST A MOMENT", "Connecting your\nplayback account", event.message);
            ProgressBar spinner = new ProgressBar(this); spinner.setIndeterminateTintList(ColorStateList.valueOf(ThemeStore.map(PlaybackSetupUi.ACCENT)));
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(dp(44), dp(44)); layout.topMargin = dp(28); column.addView(spinner, layout);
            TextView note = PlaybackSetupUi.text(this, "This completes automatically. Playback stays inside Spotishit.", 14, false);
            note.setTextColor(ThemeStore.map(PlaybackSetupUi.MUTED)); PlaybackSetupUi.add(column, note, 24);
            PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Cancel", false, this::back), 28);
        }
    }
    private void review(Bundle credentials) {
        if (isFinishing() || isDestroyed()) { return; }
        captured = credentials; progress.setVisibility(View.INVISIBLE); Lang.setText(step, "2 of 2 · Your confirmation");
        LinearLayout column = panel("YOUR SIGN-IN", "Use this sign-in?", "Confirm that you signed in to the Spotify account you want to use for playback.");
        PlaybackSetupUi.role(this, column, "The account you just signed in to", "Audio, downloads and licenses");
        PlaybackSetupUi.role(this, column, "Your library stays connected", "Playlists, likes and browsing use your primary account.");
        PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Confirm and return", true, this::save), 28);
        PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Use another account", false, this::switchAccount), 12);
    }
    private void save() {
        if (captured == null || committed) { return; }
        Bundle result = null;
        try {
            Bundle confirmed = new Bundle(captured); confirmed.putBoolean("manual_confirmed", true);
            result = getContentResolver().call(PlaybackAccounts.URI, "credentials", null, confirmed);
        }
        catch (Throwable ignored) { }
        if (result == null || !result.getBoolean("ok")) { error("This setup session couldn't be saved. Please start sign-in again.", true); return; }
        committed = true; if (auth != null) { auth.close(); auth = null; }
        setResult(RESULT_OK); Lang.toast(this, "Playback sign-in saved", Toast.LENGTH_SHORT).show(); finish();
    }
    private void error(String message, boolean retry) {
        progress.setVisibility(View.INVISIBLE); Lang.setText(step, "Connection needs attention");
        LinearLayout column = panel("LET'S TRY AGAIN", "Couldn't connect yet", message);
        if (retry) {
            PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Try again", true, () -> {
                if (captured != null) { renewRequest(); } else { open(true); }
            }), 28);
            PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Sign in again", false, this::switchAccount), 12);
            Button[] details = new Button[1];
            details[0] = PlaybackSetupUi.button(this, "Copy connection details", false, () -> {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) { clipboard.setPrimaryClip(ClipData.newPlainText("Spotishit account setup", auth == null ? "Account setup could not initialize" : auth.report()));
                    CopiedLabel.show(details[0], "Copy connection details"); }
            }); PlaybackSetupUi.add(column, details[0], 12);
        }
        PlaybackSetupUi.add(column, PlaybackSetupUi.button(this, "Return to Spotishit", false, this::finish), 12);
    }
    private void renewRequest() {
        try {
            if (auth != null) { auth.close(); auth = null; }
            getContentResolver().call(PlaybackAccounts.URI, "failed", null, request);
            request = getContentResolver().call(PlaybackAccounts.URI, "setup", null, new Bundle());
            captured = null; open(false);
        } catch (Throwable error) { error("Return to Settings and open account setup again.", false); }
    }
    private void switchAccount() {
        if (captured != null && auth != null && auth.flow.phase() != PlaybackAuthFlow.Phase.REVIEW) { renewRequest(); return; }
        captured = null;
        try { if (auth == null) { open(false); } else { started = true; auth.switchAccount(); } }
        catch (Throwable error) { error("Couldn't open another sign-in. Please retry.", true); }
    }
    private void back() {
        if (committed || !started) { finish(); return; }
        if (auth != null) { auth.close(); auth = null; }
        intro();
    }
    public void onBackPressed() { back(); }
    protected void onSaveInstanceState(Bundle saved) {
        saved.putBundle("request", request); saved.putBoolean("started", started && !committed);
        saved.putBoolean("committed", committed); super.onSaveInstanceState(saved);
    }
    protected void onDestroy() {
        if (isFinishing() && !committed && request != null) {
            try { getContentResolver().call(PlaybackAccounts.URI, "failed", null, request); } catch (Throwable ignored) { }
        }
        if (auth != null) { auth.close(); auth = null; }
        super.onDestroy();
        PlaybackProfile.release();
    }
}
