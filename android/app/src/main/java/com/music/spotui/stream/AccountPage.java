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
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Toast;
import com.music.spotui.accounts.SpotifyAccountPool;
import com.music.spotui.accounts.SpotifyAccountsActivity;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.ui.accounts.AccountSwitch;
import com.music.spotui.data.api.SpotifySession;
import com.music.spotui.drive.Drive;
import com.music.spotui.local.LocalLibraryStore;
import com.music.spotui.modes.AppModes;
import com.music.spotui.modes.Modes;
import com.music.spotui.playcount.SpotifyCatchup;
import com.music.spotui.ui.drive.DriveMarkDrawable;

/** The page "Account" of Settings: the music sources, the Spotify account and other services. */
final class AccountPage {
    private final SettingsHome settings;
    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;

    AccountPage(SettingsHome settings) {
        this.settings = settings;
        context = settings.context;
        host = settings.host;
        content = settings.content;
    }

    void open() {
        host.open("Account", SettingsHome.HOME, this::buildAccounts);
    }

    /** Account: the music sources, the Spotify account when there is one, and other services. */
    private void buildAccounts() {
        SettingsKit.header(content, "Music sources");
        appendMusicSources();
        boolean signedIn = signedIn();
        if (signedIn) spotifyAccount();
        // A car has no browser for the sign-in of a service, shows no notifications of a media app and
        // none of the app's own pages with music.
        if (!CarDevice.isCar(context)) {
            SettingsKit.header(content, "Services");
            driveRow(context, content, settings::openDrive);
            settings.row(
                    SoundIcons.WAVE,
                    ScrobbleSettings.TITLE,
                    ScrobbleSettings.summary(context),
                    () -> ScrobbleSettings.page(context, host, "Account"));
            settings.row(
                    SoundIcons.BELL,
                    NewReleaseSettings.TITLE,
                    NewReleaseSettings.summary(context),
                    () -> NewReleaseSettings.page(context, host, "Account"));
            settings.row(SoundIcons.SPARK, TuneUi.REPLAY, "", this::replay);
        }
        if (!signedIn) return;
        SettingsKit.group(content);
        SettingsKit.action(content, null, "Log out", SettingsKit.DANGER, this::askLogout);
    }

    /** The Spotify and Local switches. At least one of them stays on. */
    private void appendMusicSources() {
        Modes modes = AppModes.ensure(context);
        SettingsKit.switchRow(
                content,
                null,
                "Spotify",
                "Playlists, likes and Home",
                modes.getSpotify(),
                (button, checked) -> {
                    if (keptOn(button, checked, AppModes.localEnabled(context))) return;
                    AppModes.setSpotify(context, checked);
                    if (checked && !signedIn()) settings.navigateOut("login", null);
                });
        SettingsKit.switchRow(
                content,
                null,
                "Local",
                CarDevice.isCar(context) ? "Music files in this car" : "Music files on this phone",
                modes.getLocal(),
                (button, checked) -> {
                    if (keptOn(button, checked, AppModes.spotifyEnabled(context))) return;
                    AppModes.setLocal(context, checked);
                    if (checked) LocalLibraryStore.ensureStarted(context);
                });
    }

    /**
     * Turns the switch of a music source back on when it was the last one, and tells whether it
     * did. [otherOn] says whether the other source is on.
     */
    private boolean keptOn(CompoundButton button, boolean checked, boolean otherOn) {
        if (checked || otherOn) return false;
        button.setChecked(true);
        Lang.toast(context, "Keep at least one source on", Toast.LENGTH_SHORT).show();
        return true;
    }

    /** Whether an account of the Spotify screens is signed in. */
    private boolean signedIn() {
        return !SpotifySession.INSTANCE.spDc(context).isBlank();
    }

    private void askLogout() {
        AppAlert.confirm(
                context,
                "Log out of Spotify?",
                "Your saved downloads stay on this device.",
                "Log out",
                settings::logOut);
    }

    void replay() {
        TuneUi.replay(context, host, "Account", settings::openReplay);
    }

    /** The row that opens Google Drive, on phones that can be connected to it. */
    static void driveRow(Context context, LinearLayout content, Runnable open) {
        if (!Drive.available(context)) return;
        SettingsKit.row(
                content,
                new DriveMarkDrawable(SettingsKit.dp(context, SettingsKit.ICON)),
                "Google Drive",
                DriveMarkDrawable.accountName(context),
                open);
    }

    private void spotifyAccount() {
        SettingsKit.header(content, "Spotify");
        int added = SpotifyAccountPool.addedCount();
        String extra = switch (added) {
            case 0 -> "";
            case 1 -> Lang.t("1 extra");
            default -> Lang.format("{} extra", added);
        };
        settings.row(
                "people", "Spotify accounts", extra, () -> SpotifyAccountsActivity.open(context));
        if (added > 0) settings.row("sync", "Switch account", "", AccountSwitch.INSTANCE::show);
        if (CarDevice.isCar(context)) {
            // A car leaves the page of Catchup out: this switch is all there is to choose.
            SettingsKit.switchRow(
                    content,
                    settings.line("spark"),
                    "Spotify Catchup",
                    "Syncs missed plays with Spotify",
                    SpotifyCatchup.enabled(context),
                    (button, checked) -> SpotifyCatchup.setEnabled(context, checked));
        } else {
            settings.row("spark", "Spotify Catchup", SpotifyCatchup.summary(), settings::openCatchup);
        }
        settings.row("sync", "Spotify Sync", ConnectSettingsUi.summary(context), this::sync);
    }

    void sync() {
        host.open("Spotify Sync", "Account", () -> ConnectSettingsUi.append(context, content));
    }
}
