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
import android.widget.Switch;

public final class ProtectedSettings {
    private ProtectedSettings() {
    }

    public static void append(final Context context, LinearLayout linearLayout) {
        EngineSettings.append(context, linearLayout);
        PlaybackSettingsUi.section(context, linearLayout, "Spotify playback");
        LinearLayout linearLayoutCard = PlaybackSettingsUi.card(context);
        final Switch r7 = PlaybackSettingsUi.toggle(context, linearLayoutCard, "Stream from Spotify", "Play songs directly from Spotify. When off, Spotishit uses downloads, other sources and the web player", ProtectedSpotify.preferences(context).getBoolean("enabled", true), (CompoundButton.OnCheckedChangeListener) null);
        PlaybackSettingsUi.divider(context, linearLayoutCard);
        final Switch r0 = PlaybackSettingsUi.toggle(context, linearLayoutCard, "Spotify before other sources", "", ProtectedSpotify.preferences(context).getBoolean("first", false), (CompoundButton.OnCheckedChangeListener) null);
        final Runnable runnable = new Runnable() {
            @Override
            public final void run() {
                ProtectedSettings.lambda$append$1(context, r7, r0);
            }
        };
        r7.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public final void onCheckedChanged(CompoundButton compoundButton, boolean z) {
                ProtectedSettings.lambda$append$2(context, runnable, compoundButton, z);
            }
        });
        runnable.run();
        PlaybackSettingsUi.add(context, linearLayout, linearLayoutCard);
    }

    static /* synthetic */ void lambda$append$1(final Context context, Switch r6, Switch r7) {
        String str;
        boolean zRouteFirst = PlaybackSync.routeFirst(context);
        boolean zIsChecked = r6.isChecked();
        r7.setOnCheckedChangeListener(null);
        r7.setChecked(zIsChecked && (zRouteFirst || ProtectedSpotify.preferences(context).getBoolean("first", false)));
        r7.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public final void onCheckedChanged(CompoundButton compoundButton, boolean z) {
                ProtectedSettings.lambda$append$0(context, compoundButton, z);
            }
        });
        PlaybackSettingsUi.enabled(r7, zIsChecked && !zRouteFirst);
        if (!zIsChecked) {
            str = "Turn on Stream from Spotify to use this";
        } else if (zRouteFirst) {
            str = "Always on while Spotify Sync is on, so your plays can be counted. Downloaded songs still play first";
        } else {
            str = "Try Spotify before YouTube and other sources. Downloaded songs still play first";
        }
        PlaybackSettingsUi.detail(r7, str);
    }

    static /* synthetic */ void lambda$append$0(Context context, CompoundButton compoundButton, boolean z) {
        ProtectedSpotify.preferences(context).edit().putBoolean("first", z).apply();
        ProtectedDiagnostics.record(context, "User changed protected playback first=" + z);
    }

    static /* synthetic */ void lambda$append$2(Context context, Runnable runnable, CompoundButton compoundButton, boolean z) {
        ProtectedSpotify.preferences(context).edit().putBoolean("enabled", z).apply();
        ProtectedDiagnostics.record(context, "User changed native route enabled=" + z);
        if (!z) {
            ProtectedSpotify.disable();
        }
        runnable.run();
    }
}
