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
import android.content.SharedPreferences;
import java.util.UUID;

/**
 * Package-local bridge allowing the TV sync subsystem to export and restore Spotishit preferences,
 * language selection, and optional playback account cookies without altering the public or frozen
 * API surface of [Backup], [Lang], or [PlaybackAccounts].
 */
public final class TvSyncStreamBridge {

    private TvSyncStreamBridge() { }

    /** Exports all user preferences handled by [Backup] as a JSON string, or null on error. */
    public static String exportPreferencesJson(Context context) {
        try {
            return Backup.export(context);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Restores a JSON payload produced by [exportPreferencesJson] and refreshes live caches. */
    public static boolean restorePreferencesJson(Context context, String json) {
        if (json == null || json.isEmpty()) return false;
        try {
            Backup.restore(context, json);
            ThemeStore.init(context);
            LookUi.init(context);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns the persisted language tag (for example, `en-US` or `es`). */
    public static String languageTag(Context context) {
        try {
            return Lang.prefs(context).getString("tag", Lang.DEFAULT);
        } catch (Throwable ignored) {
            return Lang.DEFAULT;
        }
    }

    /** Persists and loads the language tag [tag]. */
    public static void applyLanguageTag(Context context, String tag) {
        if (tag == null || tag.trim().isEmpty()) return;
        try {
            Lang.prefs(context).edit().putString("tag", tag.trim()).commit();
            Lang.init(context);
        } catch (Throwable ignored) {
        }
    }

    /** True when a dedicated secondary playback account is configured on this device. */
    public static boolean hasPlaybackAccount(Context context) {
        try {
            PlaybackAccounts.install(context);
            return PlaybackAccounts.configured();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns the secondary playback account's `sp_dc` cookie, or empty when not configured. */
    public static String playbackAccountSpDc(Context context) {
        if (!hasPlaybackAccount(context)) return "";
        try {
            String value = PlaybackAccounts.cookie(context);
            return value == null ? "" : value;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Returns the secondary playback account's `sp_key` cookie, or empty when not configured. */
    public static String playbackAccountSpKey(Context context) {
        if (!hasPlaybackAccount(context)) return "";
        try {
            String value = PlaybackAccounts.keyCookie(context);
            return value == null ? "" : value;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * Stores synced secondary playback account cookies into the same encrypted vault used by
     * [PlaybackAccounts] so the Direct playback boundary uses the same account on TV.
     */
    public static void applyPlaybackAccount(Context context, boolean enabled, String spDc, String spKey) {
        try {
            PlaybackAccounts.install(context);
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences("spotify_playback", Context.MODE_PRIVATE);
            SharedPreferences secrets = context.getApplicationContext()
                    .getSharedPreferences("spotify_playback_secrets", Context.MODE_PRIVATE);
            if (!enabled || spDc == null || spDc.trim().isEmpty()) {
                if (prefs.getBoolean("enabled", false)) {
                    secrets.edit().clear().commit();
                    prefs.edit().putBoolean("enabled", false).remove("epoch").remove("account").commit();
                }
                return;
            }
            String epoch = UUID.randomUUID().toString();
            String safeKey = spKey == null ? "" : spKey.trim();
            secrets.edit()
                    .putString("sp_dc", PlaybackVault.encrypt(spDc.trim(), epoch + ":sp_dc"))
                    .putString("sp_key", PlaybackVault.encrypt(safeKey, epoch + ":sp_key"))
                    .commit();
            prefs.edit()
                    .putBoolean("enabled", true)
                    .putBoolean("setup_seen", true)
                    .putString("epoch", epoch)
                    .putString("name", "Playback account (synced)")
                    .putString("account", "session:" + epoch)
                    .commit();
        } catch (Throwable ignored) {
        }
    }
}
