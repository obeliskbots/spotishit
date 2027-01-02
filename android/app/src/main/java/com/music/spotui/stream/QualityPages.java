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
import android.widget.LinearLayout;
import com.music.spotui.extensions.LosslessPrompt;
import com.music.spotui.extensions.LosslessSources;
import com.music.spotui.extensions.SourceRules;
import com.music.spotui.net.DataMode;
import com.music.spotui.ui.extensions.BitNotice;
import com.music.spotui.ui.extensions.LosslessSetupNotice;
import com.music.spotui.ui.plugins.PluginsActivity;
import java.util.Arrays;

/**
 * The pages "Wi-Fi quality", "Mobile data quality", "Download quality" and "Data use" of Settings,
 * and the values their rows show.
 */
final class QualityPages {
    /** Titles of the quality pages, which also hold the source order of the chosen quality. */
    static final String WIFI_QUALITY = "Wi-Fi quality";

    static final String CELL_QUALITY = "Mobile data quality";
    static final String DOWNLOAD_QUALITY = "Download quality";

    /** Title of the page with the choices Online, Data saver and Offline. */
    static final String DATA_PAGE = "Data use";

    /** Names of the three quality settings, as the rows and pages use them. */
    static final String WIFI_KEY = "wifi_quality";

    static final String CELL_KEY = "cell_quality";

    static final String DOWNLOAD_KEY = "download_quality";

    private static final String LOSSLESS = "lossless";
    private static final String[] QUALITY_VALUES = {"128", "320", LOSSLESS};
    private static final String[] QUALITY_NAMES = {"Data saver", "High", "Lossless"};
    private static final String[] QUALITY_DETAILS = {"", "320 kbps", "FLAC"};

    /** The extension store with its Lossless filter switched on. */
    private static final String LOSSLESS_STORE = "extensions?filter=lossless";

    private final SettingsHome settings;
    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;

    QualityPages(SettingsHome settings) {
        this.settings = settings;
        context = settings.context;
        host = settings.host;
        content = settings.content;
    }

    /** Whether [key] is the Download quality setting rather than a streaming one. */
    private static boolean isDownloadKey(String key) {
        return DOWNLOAD_KEY.equals(key);
    }

    /** The preference that holds the quality setting [key] (see `SettingsPref`). */
    private static String qualityPreference(String key) {
        return switch (key) {
            case DOWNLOAD_KEY -> "download_quality";
            case WIFI_KEY -> "stream_quality_wifi";
            default -> "stream_quality_cellular";
        };
    }

    /**
     * The stored value of the quality setting [key]. Streaming defaults to High and downloads to
     * Lossless until the listener picks another value.
     */
    private String storedQuality(String key) {
        return context.getSharedPreferences(SettingsHome.PREFERENCES, Context.MODE_PRIVATE)
                .getString(qualityPreference(key), isDownloadKey(key) ? "LOSSLESS" : "HIGH");
    }

    /** The name of the quality on Wi-Fi. */
    String wifiName() {
        return name(WIFI_KEY);
    }

    /** The name of the quality on mobile data. */
    String cellName() {
        return name(CELL_KEY);
    }

    private String name(String key) {
        int index = Arrays.asList(QUALITY_VALUES).indexOf(qualityValue(key));
        return QUALITY_NAMES[index < 0 ? 1 : index];
    }

    /** The value of a Quality row: the quality and the source asked first at it. */
    String summary(String key) {
        String name = name(key);
        try {
            String tier = QualityOrder.tierFor(storedQuality(key));
            String first = QualityOrder.first(context, isDownloadKey(key), tier);
            if (first != null) return Lang.t(name) + " · " + Lang.format("{} first", first);
        } catch (Throwable ignored) {
        }
        return name;
    }

    /** The choice ("128", "320" or "lossless") that is stored for the setting [key]. */
    private String qualityValue(String key) {
        return switch (storedQuality(key)) {
            case "LOSSLESS" -> LOSSLESS;
            case "NORMAL", "LOW" -> "128";
            default -> "320";
        };
    }

    /** Saves [value] ("128", "320" or "lossless") for the setting [key]. */
    private void saveQuality(String key, String value) {
        // Data saver keeps its stored value for streaming ("NORMAL"); for downloads it asks for the
        // smallest files ("LOW", the Data saver tier).
        String stored = switch (value) {
            case LOSSLESS -> "LOSSLESS";
            case "128" -> isDownloadKey(key) ? "LOW" : "NORMAL";
            default -> "HIGH";
        };
        context.getSharedPreferences(SettingsHome.PREFERENCES, 0)
                .edit()
                .putString(qualityPreference(key), stored)
                .apply();
    }

    /**
     * The value of a row that opens the Data use page: [state], and "Starts offline" when that is
     * on.
     */
    String dataSummary(String state) {
        String value = Lang.t(state);
        return DataMode.startOffline(context) ? value + " · " + Lang.t("Starts offline") : value;
    }

    /**
     * Data use: Online, Data saver or Offline, and Start offline. The same choices are on the Data
     * saver row of the profile panel and the data tag beside the Home profile picture ({@link
     * com.music.spotui.net.DataModeTag}).
     */
    void dataMode(String parent) {
        host.open(DATA_PAGE, parent, () -> buildDataMode(parent));
    }

    private void buildDataMode(String parent) {
        int mode = DataMode.mode();
        String[] names = {"Online", "Data saver", "Offline"};
        String[] details = {
            "Everything as usual", "Light on mobile data", "No internet, downloads play"
        };
        int[] values = {DataMode.NORMAL, DataMode.SAVER, DataMode.OFFLINE};
        for (int i = 0; i < values.length; i++) {
            int value = values[i];
            SettingsKit.choice(content, null, names[i], details[i], value == mode, true, () -> {
                DataMode.set(context, value);
                settings.stayInPlace();
                dataMode(parent);
            });
        }
        SettingsKit.switchRow(
                SettingsKit.group(content),
                null,
                "Start offline",
                "Every time the app opens",
                DataMode.startOffline(context),
                (button, checked) -> DataMode.setStartOffline(context, checked));
        SettingsRows.hint(context, content, "Data saver changes nothing on Wi-Fi.");
    }

    void wifi() {
        choices(WIFI_KEY, WIFI_QUALITY);
    }

    void cell() {
        choices(CELL_KEY, CELL_QUALITY);
    }

    void download() {
        choices(DOWNLOAD_KEY, DOWNLOAD_QUALITY);
    }

    /** Opens the quality page of the connection in use, which holds the order of the sources. */
    void streaming() {
        if (Tune.wifi(context)) {
            wifi();
        } else {
            cell();
        }
    }

    /**
     * A quality page: the three qualities, then the order of sources asked at the chosen quality
     * ({@link SourceOrganizer}), then one switch: Follow my order exactly on the Wi-Fi and Mobile
     * data pages, Find the best quality on the Download page at Lossless.
     */
    void choices(String key, String heading) {
        host.open(heading, "Playback", () -> buildQualityChoices(key, heading));
    }

    private void buildQualityChoices(String key, String heading) {
        boolean downloads = isDownloadKey(key);
        String selected = qualityValue(key);
        Runnable rebuild = () -> {
            settings.stayInPlace();
            choices(key, heading);
        };
        for (int i = 0; i < QUALITY_VALUES.length; i++) {
            String value = QUALITY_VALUES[i];
            SettingsKit.choice(
                    content,
                    null,
                    QUALITY_NAMES[i],
                    QUALITY_DETAILS[i],
                    value.equals(selected),
                    true,
                    () -> chooseQuality(key, value, selected, rebuild));
        }
        String tier = QualityOrder.tierFor(storedQuality(key));
        SourceOrganizer.append(
                context, content, downloads, tier, downloads ? null : key, rebuild);
        if (!downloads) {
            appendStrictOrder(QualityOrder.losslessTier(tier));
        } else if (QualityOrder.losslessTier(tier)) {
            appendBestQuality();
        }
    }

    /** Saves the quality [value] for [key], after the questions that Lossless streaming asks. */
    private void chooseQuality(String key, String value, String selected, Runnable rebuild) {
        boolean losslessStreaming = !isDownloadKey(key) && LOSSLESS.equals(value);
        if (losslessStreaming && !ProviderBridge.current().available(value, context)) {
            // No installed extension returns lossless audio, so Lossless would change nothing. The
            // store opens on its Lossless filter instead, and once a lossless source is installed
            // it offers to switch this setting.
            LosslessPrompt.remember(context, key);
            openLosslessStore();
            return;
        }
        if (!losslessStreaming || LOSSLESS.equals(selected)) {
            saveQuality(key, value);
            rebuild.run();
            return;
        }
        // Lossless streams start later than High, so the listener confirms it.
        BitNotice.losslessStreaming(context, WIFI_KEY.equals(key), name(key), () -> {
            saveQuality(key, value);
            rebuild.run();
            // Lossless sources that still need an account or an API key are named right away, so
            // the listener knows why they do not play yet.
            LosslessSetupNotice.afterLosslessOn(context);
        });
    }

    private void openLosslessStore() {
        settings.navigateOut(
                LOSSLESS_STORE,
                () -> PluginsActivity.open(context, PluginsActivity.ROUTE_LOSSLESS));
    }

    private void appendStrictOrder(boolean losslessOrder) {
        SettingsKit.switchRow(
                SettingsKit.group(content),
                null,
                "Follow my order exactly",
                // At Lossless the sources are slower and refuse more often, so asking them one at a
                // time delays songs.
                losslessOrder ? "Songs may start slower" : "",
                SourceRules.strict(context),
                (button, checked) -> SourceRules.setStrict(context, checked));
    }

    /** The last row of the Download quality page at Lossless. */
    private void appendBestQuality() {
        if (!LosslessSources.INSTANCE.anyActive(LosslessSources.Use.DOWNLOAD)) {
            SettingsRows.navRow(
                    context,
                    SettingsKit.group(content),
                    SoundIcons.STAR,
                    "Get a lossless source",
                    "",
                    this::openLosslessStore);
            return;
        }
        // Every lossless source is asked for each download and the best file is kept.
        SettingsKit.switchRow(
                SettingsKit.group(content),
                SettingsRows.glyph(context, SoundIcons.STAR),
                "Find the best quality",
                "",
                SourceRules.bestQuality(context),
                (button, checked) -> SourceRules.setBestQuality(context, checked));
    }
}
