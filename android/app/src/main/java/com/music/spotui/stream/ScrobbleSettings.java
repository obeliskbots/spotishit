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

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.scrobble.LastFmService;
import com.music.spotui.scrobble.ListenBrainzService;
import com.music.spotui.scrobble.Scrobbler;
import com.music.spotui.ui.components.Haptics;

/**
 * Settings > Account > Scrobbling: signing in to Last.fm and ListenBrainz, switching each one on or
 * off, now playing updates and the listens that are waiting to be sent. The page redraws itself
 * while it is shown when a sign-in finishes or the queue changes.
 */
final class ScrobbleSettings {
    static final String TITLE = "Scrobbling";

    private ScrobbleSettings() {}

    /** The line under the Scrobbling row on the Account page. */
    static String summary(Context context) {
        String lastFm = Scrobbler.lastFmUser();
        String brainz = Scrobbler.listenBrainzUser();
        if (lastFm.isEmpty() && brainz.isEmpty()) {
            return "Send what you play to Last.fm or ListenBrainz";
        }
        StringBuilder text = new StringBuilder();
        if (!lastFm.isEmpty()) text.append("Last.fm");
        if (!brainz.isEmpty()) text.append(text.length() > 0 ? " · " : "").append("ListenBrainz");
        int waiting = Scrobbler.pending(null);
        if (waiting > 0) {
            text.append(" · ").append(waiting == 1 ? "1 waiting" : waiting + " waiting");
        }
        return text.toString();
    }

    static void page(Context context, SoundSettings.Host host, String parent) {
        host.open(TITLE, parent, () -> {
            LinearLayout content = host.content();
            Runnable redraw = () -> TuneUi.again(host, () -> page(context, host, parent));
            watchWhileShown(content, redraw);
            SettingsRows.group(context, content, "Last.fm");
            lastFm(context, content, redraw);
            SettingsRows.group(context, content, "ListenBrainz");
            listenBrainz(context, content, redraw);
            SettingsRows.group(context, content, "Sending");
            sending(context, content);
        });
    }

    private static void sending(Context context, LinearLayout content) {
        SettingsRows.switchRow(
                context, content, SoundIcons.PLAY, "Now playing",
                "Show the song on your profile while it plays", Scrobbler.nowPlayingEnabled(),
                (button, on) -> Scrobbler.setNowPlayingEnabled(on));
        int waiting = Scrobbler.pending(null);
        String listens = waiting == 1 ? "1 listen" : waiting + " listens";
        TextView[] sending = new TextView[1];
        sending[0] = SettingsRows.navRow(
                context, content, SoundIcons.UPLOAD, "Waiting to be sent",
                waiting == 0 ? "Nothing waiting" : listens + " · tap to send now",
                () -> {
                    if (Scrobbler.pending(null) == 0) return;
                    Scrobbler.sendNow();
                    Lang.setText(sending[0], "Sending now");
                });
        SettingsRows.hint(
                context, content,
                "A song is sent once half of it, or four minutes, has played. Songs of 30 seconds or less are not sent. Listens made without a connection wait on this phone and are sent when the connection is back.");
    }

    private static void lastFm(Context context, LinearLayout content, Runnable redraw) {
        if (!Scrobbler.lastFmAvailable()) {
            SettingsRows.hint(
                    context, content,
                    "This build has no Last.fm application key, so Last.fm is not available. Builds made with a key in local.properties or a Gradle property show it here.");
            return;
        }
        String user = Scrobbler.lastFmUser();
        if (user.isEmpty()) {
            signIn(context, content, redraw);
            return;
        }
        boolean signedOut =
                Scrobbler.STATUS_SIGNED_OUT.equals(Scrobbler.status(LastFmService.LASTFM));
        SettingsRows.switchRow(
                context, content, SoundIcons.HEART, "Scrobble to Last.fm",
                detail(user, LastFmService.LASTFM), Scrobbler.enabled(LastFmService.LASTFM),
                (button, on) -> {
                    Scrobbler.setEnabled(LastFmService.LASTFM, on);
                    button.post(redraw);
                });
        if (signedOut) {
            SettingsRows.navRow(
                    context, content, SoundIcons.RESET, "Sign in again",
                    "Last.fm no longer accepts this sign-in. Waiting listens are kept.",
                    () -> Scrobbler.signInToLastFm(context));
        }
        SettingsRows.navRow(
                context, content, SoundIcons.CLOSE, "Sign out of Last.fm",
                "Listens that were not sent yet are removed",
                () -> AppAlert.confirm(
                        context, "Sign out of Last.fm?",
                        "Spotishit stops sending your listens to Last.fm, and listens that were not sent yet are removed.",
                        "Sign out",
                        () -> {
                            Scrobbler.signOutOfLastFm();
                            redraw.run();
                        }));
    }

    private static void signIn(Context context, LinearLayout content, Runnable redraw) {
        if (Scrobbler.getLastFmSignInPending()) {
            SettingsRows.navRow(
                    context, content, SoundIcons.TIMER, "Waiting for last.fm",
                    "Allow Spotishit in your browser, then come back. Tap to stop waiting.",
                    () -> {
                        Scrobbler.cancelLastFmSignIn();
                        redraw.run();
                    });
        } else {
            SettingsRows.navRow(
                    context, content, SoundIcons.PLUS, "Sign in to Last.fm",
                    "Opens last.fm in your browser, where you allow Spotishit",
                    () -> Scrobbler.signInToLastFm(context));
        }
    }

    private static void listenBrainz(Context context, LinearLayout content, Runnable redraw) {
        String user = Scrobbler.listenBrainzUser();
        if (user.isEmpty()) {
            SettingsRows.navRow(
                    context, content, SoundIcons.PLUS, "Add your ListenBrainz token",
                    "Copy it from your settings on listenbrainz.org",
                    () -> askToken(context));
            SettingsRows.navRow(
                    context, content, SoundIcons.SEARCH, "Find your token",
                    "listenbrainz.org/settings",
                    () -> openTokenPage(context));
            return;
        }
        boolean signedOut = Scrobbler.STATUS_SIGNED_OUT.equals(
                Scrobbler.status(ListenBrainzService.LISTENBRAINZ));
        SettingsRows.switchRow(
                context, content, SoundIcons.STAR, "Submit to ListenBrainz",
                detail(user, ListenBrainzService.LISTENBRAINZ),
                Scrobbler.enabled(ListenBrainzService.LISTENBRAINZ),
                (button, on) -> {
                    Scrobbler.setEnabled(ListenBrainzService.LISTENBRAINZ, on);
                    button.post(redraw);
                });
        if (signedOut) {
            SettingsRows.navRow(
                    context, content, SoundIcons.RESET, "Add a new token",
                    "ListenBrainz no longer accepts the saved token. Waiting listens are kept.",
                    () -> askToken(context));
        }
        SettingsRows.navRow(
                context, content, SoundIcons.CLOSE, "Remove ListenBrainz token",
                "Listens that were not sent yet are removed",
                () -> AppAlert.confirm(
                        context, "Remove ListenBrainz token?",
                        "Spotishit stops sending your listens to ListenBrainz, and listens that were not sent yet are removed.",
                        "Remove",
                        () -> {
                            Scrobbler.disconnectListenBrainz();
                            redraw.run();
                        }));
    }

    private static void openTokenPage(Context context) {
        Uri page = Uri.parse("https://listenbrainz.org/settings/");
        try {
            context.startActivity(
                    new Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception unavailable) {
            SettingsRows.toast(context, "No browser found");
        }
    }

    /** "Signed in as name", followed by the last send or the last problem. */
    private static String detail(String user, String service) {
        StringBuilder text = new StringBuilder(Lang.format("Signed in as {}", user));
        String status = Scrobbler.status(service);
        long sent = Scrobbler.lastSent(service);
        int waiting = Scrobbler.pending(service);
        if (Scrobbler.STATUS_SIGNED_OUT.equals(status)) {
            text.append(" · ").append(Lang.t("needs a new sign-in"));
        } else if (!status.isEmpty() && waiting > 0) {
            text.append(" · ").append(Lang.t(status));
        } else if (sent > 0) {
            text.append(" · ")
                    .append(Lang.t("last sent"))
                    .append(" ")
                    .append(
                            DateUtils.getRelativeTimeSpanString(
                                    sent, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS));
        }
        return text.toString();
    }

    private static void askToken(Context context) {
        EditText field = new EditText(context);
        Haptics.follow(field);
        field.setSingleLine(true);
        field.setInputType(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        field.setHint(Lang.t("User token"));
        AlertDialog.Builder form = Lang.message(
                AppAlert.form(context, "ListenBrainz token", field),
                "Paste the user token from listenbrainz.org/settings. Spotishit keeps it encrypted on this phone.");
        Lang.positive(form, "Connect", (dialog, which) -> {
            String token = field.getText().toString().trim();
            if (!token.isEmpty()) Scrobbler.connectListenBrainz(token);
        }).show();
    }

    /** Redraws the page when the scrobbler reports a change, for as long as the page is shown. */
    private static void watchWhileShown(LinearLayout content, Runnable redraw) {
        View marker = new View(content.getContext());
        content.addView(marker, new LinearLayout.LayoutParams(0, 0));
        final boolean[] watching = {false};
        Scrobbler.Watcher watcher = () -> {
            if (marker.isAttachedToWindow()) redraw.run();
        };
        Runnable start = () -> {
            if (!watching[0]) {
                watching[0] = true;
                Scrobbler.watch(watcher);
            }
        };
        Runnable stop = () -> {
            if (watching[0]) {
                watching[0] = false;
                Scrobbler.unwatch(watcher);
            }
        };
        marker.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View attached) {
                start.run();
            }

            @Override
            public void onViewDetachedFromWindow(View detached) {
                stop.run();
            }
        });
        if (marker.isAttachedToWindow()) start.run();
    }
}
