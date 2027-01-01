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

import static com.music.spotui.stream.SettingsRows.card;
import static com.music.spotui.stream.SettingsRows.chips;
import static com.music.spotui.stream.SettingsRows.dp;
import static com.music.spotui.stream.SettingsRows.fillChips;
import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.hint;
import static com.music.spotui.stream.SettingsRows.label;
import static com.music.spotui.stream.SettingsRows.muted;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.slider;
import static com.music.spotui.stream.SettingsRows.switchRow;
import static com.music.spotui.stream.SettingsRows.toast;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.ui.components.Haptics;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The page "Equalizer". It edits the equalizer of the song that plays now when the song has one
 * of its own, and otherwise the shared one, or the one of the device that is connected.
 *
 * <p>Its sliders move in half decibels.
 */
final class EqualizerPage {
    /**
     * The song for which the Equalizer page edits the shared equalizer although that song has an
     * equalizer of its own. For every other song the page opens on the song's own equalizer.
     */
    private static String editSharedFor;

    static void open(Context context, SoundSettings.Host host) {
        host.open(
                SoundSettings.EQUALIZER, SoundSettings.SOUND,
                () -> new EqualizerPage(context, host).build());
    }

    /** The page "Headphones" for the equalizer that the Equalizer page would open with. */
    static void headphones(Context context, SoundSettings.Host host) {
        PlayingSong now = PlayingSong.now();
        boolean forSong = SavedEqualizers.hasSongEq(context, now.track)
                && !now.track.equals(editSharedFor);
        HeadphoneSettings.open(context, host, forSong ? now : null);
    }

    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;

    /** The song that plays now, when it is music: podcast episodes keep the shared sound. */
    private final PlayingSong now;

    private final String track;
    private final String songName;

    /** Whether the song has an equalizer of its own, and whether the page edits that one. */
    private final boolean songOwn;

    private final boolean forSong;
    private final EqualizerProfile profile;
    private final EqualizerGraph graph;
    private final SeekBar[] bandBars = new SeekBar[EqualizerPresets.BANDS.length];
    private Switch master;
    private LinearLayout presetChips;
    private TextView presetHint;
    private TextView headphones;
    private SeekBar bassBar;
    private SeekBar levelBar;

    /** True while the page moves its own controls, which the listener did not do. */
    private boolean syncing;

    /** The equalizer as it was before the finger on the graph moved a band, or null. */
    private EqualizerProfile beforeDrag;

    EqualizerPage(Context context, SoundSettings.Host host) {
        this.context = context;
        this.host = host;
        content = host.content();
        now = PlayingSong.now();
        track = now.track == null || SongTag.isSpoken(now.track) ? null : now.track;
        songOwn = SavedEqualizers.hasSongEq(context, track);
        forSong = songOwn && !track.equals(editSharedFor);
        profile = forSong
                ? SavedEqualizers.songProfile(context, track)
                : SavedEqualizers.profile(context);
        songName = now.title == null || now.title.isEmpty()
                ? "this song"
                : "\u201c" + now.title + "\u201d";
        graph = new EqualizerGraph(context);
    }

    void build() {
        if (track != null) addScope();
        addMaster();
        if (!forSong) addDevice();
        addGraph();
        addPresets();
        addBoost();
        addBands();
        addReset();
        addSongs();
    }

    private void save() {
        if (forSong) {
            SavedEqualizers.saveSongProfile(context, track, now.title, now.artist, profile);
        } else {
            SavedEqualizers.saveProfile(context, profile);
        }
    }

    /** Lets a change be heard before it is saved. */
    private void preview() {
        if (forSong) {
            SoundFx.previewSong(context, track, profile);
        } else {
            SoundFx.preview(context, profile);
        }
    }

    /** Switches the equalizer on: every change does. */
    private void enable() {
        if (profile.on) return;
        profile.on = true;
        syncing = true;
        master.setChecked(true);
        syncing = false;
        graph.set(profile);
    }

    /** Shows the preset that the bands are now. */
    private void refresh() {
        String[] names = presetNames();
        int selected = Arrays.asList(names).indexOf(profile.preset);
        fillChips(
                context, presetChips, names, selected,
                i -> pickPreset(names[i]),
                i -> holdPreset(names[i]));
        Lang.setText(presetHint, presetText());
        if (headphones != null) Lang.setText(headphones, headphonesText());
    }

    private static int step(float db) {
        return Math.round((db + 12) * 2);
    }

    private static float decibels(int step) {
        return step / 2f - 12;
    }

    /** The choice between the shared equalizer and one for the song that plays. */
    private void addScope() {
        String[] scopes = {"Every song", "This song"};
        chips(
                context, content, scopes, forSong ? 1 : 0,
                i -> {
                    if (i == 1) {
                        // The song starts from the sound it has now, then keeps its own
                        // changes.
                        if (!SavedEqualizers.hasSongEq(context, track)) {
                            EqualizerProfile start = SavedEqualizers.profile(context).copy();
                            start.on = true;
                            SavedEqualizers.saveSongProfile(
                                    context, track, now.title, now.artist, start);
                        }
                        editSharedFor = null;
                    } else {
                        editSharedFor = track;
                    }
                    open(context, host);
                },
                null);
        hint(context, content, scopeText());
    }

    private String scopeText() {
        if (forSong) {
            return "Saved for "
                    + songName
                    + ". It comes back every time this song plays, also after a restart.";
        }
        if (songOwn) {
            return songName
                    + " keeps its own equalizer. Changes here apply to every other song.";
        }
        return "Choose This song to give "
                + songName
                + " a sound of its own that is remembered.";
    }

    private void addMaster() {
        master = switchRow(
                context, content, SoundIcons.EQ, "Equalizer",
                forSong
                        ? "The sound of " + songName
                        : "Shape the sound with a preset or your own curve",
                profile.on,
                (button, on) -> {
                    if (syncing) return;
                    profile.on = on;
                    graph.set(profile);
                    save();
                });
    }

    private void addDevice() {
        if (CarDevice.isCar(context)) return;
        SoundRoute route = SoundFx.route();
        boolean perDevice = SavedEqualizers.perDevice(context);
        navRow(
                context, content, SoundIcons.forRoute(route.kind),
                perDevice ? "Saved for " + route.name : "Same equalizer on every device",
                perDevice
                        ? "Each device remembers its own sound · Manage devices"
                        : "Turn on separate settings per device",
                () -> SavedEqualizerPages.devices(context, host));
    }

    private void addGraph() {
        LinearLayout card = card(context, content);
        graph.set(profile);
        graph.listener = new EqualizerGraph.Listener() {
            @Override
            public void moved(int band, float value) {
                if (beforeDrag == null) beforeDrag = profile.copy();
                enable();
                profile.bands[band] = value;
                profile.name(EqualizerPresets.matchPreset(context, profile.bands));
                preview();
                syncing = true;
                bandBars[band].setProgress(step(value));
                syncing = false;
            }

            @Override
            public void done() {
                if (beforeDrag == null) return;
                beforeDrag = null;
                save();
                refresh();
            }

            @Override
            public void taken() {
                if (beforeDrag == null) return;
                profile.restore(beforeDrag);
                beforeDrag = null;
                graph.set(profile);
                syncing = true;
                master.setChecked(profile.on);
                for (int i = 0; i < bandBars.length; i++) {
                    bandBars[i].setProgress(step(profile.bands[i]));
                }
                syncing = false;
                preview();
            }
        };
        card.addView(graph, new LinearLayout.LayoutParams(-1, dp(context, 230)));
        TextView tip =
                label(context, "Drag the dots up or down to shape your sound", 12, 0, muted());
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.topMargin = dp(context, 8);
        card.addView(tip, place);
    }

    private void addPresets() {
        group(context, content, "Presets");
        String[] names = presetNames();
        presetChips = chips(
                context, content, names, Arrays.asList(names).indexOf(profile.preset),
                i -> pickPreset(names[i]),
                i -> holdPreset(names[i]));
        presetHint = label(context, presetText(), 12, 0, muted());
        presetHint.setPadding(dp(context, 20), 0, dp(context, 20), dp(context, 4));
        content.addView(presetHint);
        if (!CarDevice.isCar(context)) headphones = navRow(
                context, content, SoundIcons.HEADPHONES, SoundSettings.HEADPHONES, headphonesText(),
                () -> HeadphoneSettings.open(context, host, forSong ? now : null));
        navRow(
                context, content, SoundIcons.SAVE, "Save as my preset",
                "Keep this curve to use again. Long-press your preset to delete it.",
                this::askPresetName);
    }

    private void addBoost() {
        group(context, content, "Boost");
        bassBar = slider(
                context, content, SoundIcons.BASS, "Bass boost",
                Math.round(BassBoost.MAX_DB * 2), Math.round(profile.bass * 2),
                step -> step == 0 ? "Off" : String.format(Locale.ROOT, "+%.1f dB", step / 2f),
                (step, user) -> {
                    if (!user) return;
                    enable();
                    profile.bass = step / 2f;
                    graph.set(profile);
                    preview();
                },
                this::save);
        levelBar = slider(
                context, content, SoundIcons.PREAMP, "Overall level", 36, step(profile.preamp),
                step -> EqualizerGraph.db(decibels(step)),
                (step, user) -> {
                    if (!user) return;
                    enable();
                    profile.preamp = decibels(step);
                    graph.set(profile);
                    preview();
                },
                this::save);
    }

    /** A slider for every band, which a screen reader can use. They are hidden at first. */
    private void addBands() {
        group(context, content, "Fine-tune");
        LinearLayout bands = new LinearLayout(context);
        bands.setOrientation(LinearLayout.VERTICAL);
        bands.setVisibility(View.GONE);
        String closed = "Sliders for all 10 bands, handy with a screen reader";
        TextView[] detail = new TextView[1];
        detail[0] =
                navRow(context, content, SoundIcons.GRID, "Adjust each band", closed, () -> {
                    boolean show = bands.getVisibility() != View.VISIBLE;
                    bands.setVisibility(show ? View.VISIBLE : View.GONE);
                    Lang.setText(detail[0], show ? "Tap to hide the band sliders" : closed);
                });
        content.addView(bands, new LinearLayout.LayoutParams(-1, -2));
        for (int i = 0; i < EqualizerPresets.BANDS.length; i++) bandBars[i] = bandSlider(bands, i);
    }

    private SeekBar bandSlider(LinearLayout parent, int band) {
        return slider(
                context, parent, -1, EqualizerGraph.frequencyText(EqualizerPresets.BANDS[band]), 48,
                step(profile.bands[band]),
                step -> EqualizerGraph.db(decibels(step)),
                (step, user) -> {
                    if (syncing || !user) return;
                    enable();
                    profile.bands[band] = decibels(step);
                    profile.name(EqualizerPresets.matchPreset(context, profile.bands));
                    graph.set(profile);
                    preview();
                },
                () -> {
                    save();
                    refresh();
                });
    }

    private void addReset() {
        navRow(
                context, content, SoundIcons.RESET, "Reset equalizer",
                "Flat curve, no bass boost, normal level",
                () -> {
                    profile.bands = new float[EqualizerPresets.BANDS.length];
                    profile.bass = 0;
                    profile.endCorrection();
                    profile.preamp = 0;
                    profile.name("Flat");
                    save();
                    open(context, host);
                });
    }

    private void addSongs() {
        group(context, content, "Songs");
        if (forSong) {
            navRow(
                    context, content, SoundIcons.ALL, "Use the shared equalizer for this song",
                    "Forgets the sound saved for " + songName,
                    () -> {
                        SavedEqualizers.forgetSongProfile(context, track);
                        editSharedFor = null;
                        open(context, host);
                    });
        }
        int saved = SavedEqualizers.savedSongEqs(context).size();
        navRow(
                context, content, SoundIcons.SAVE, "Songs with their own equalizer",
                saved == 0 ? "None yet" : saved == 1 ? "1 song" : saved + " songs",
                () -> SavedEqualizerPages.songs(context, host));
    }

    /**
     * The built-in presets, then the listener's own; first of all the curve when it is neither.
     */
    private String[] presetNames() {
        List<String> names = new ArrayList<>(Arrays.asList(EqualizerPresets.PRESETS));
        JSONArray own = EqualizerPresets.userPresets(context);
        for (int i = 0; i < own.length(); i++) {
            JSONObject preset = own.optJSONObject(i);
            if (preset != null) names.add(preset.optString("name"));
        }
        if ("Custom".equals(profile.preset)
                || profile.corrected() && !names.contains(profile.preset)) {
            names.add(0, profile.preset);
        }
        return names.toArray(new String[0]);
    }

    /** The line under the presets. */
    private String presetText() {
        int preset = Arrays.asList(EqualizerPresets.PRESETS).indexOf(profile.preset);
        if (preset >= 0) return EqualizerPresets.PRESET_HINTS[preset];
        if (profile.corrected()) return "AutoEq";
        return profile.preset.equals("Custom") ? "Your own curve" : "Your saved preset";
    }

    /** The value of the row "Headphones": the chosen model while its correction is in use. */
    private String headphonesText() {
        return profile.corrected() ? Lang.name(profile.phones) : "None";
    }

    private void pickPreset(String name) {
        float[] bands = EqualizerPresets.presetBands(context, name);
        if (bands == null) return;
        enable();
        // The Bass boost preset also uses the bass band processing, which small speakers can
        // play.
        profile.bass = EqualizerPresets.bassForPreset(profile.preset, name, profile.bass);
        profile.endCorrection();
        profile.bands = bands;
        profile.name(name);
        graph.set(profile);
        syncing = true;
        for (int i = 0; i < bandBars.length; i++) bandBars[i].setProgress(step(bands[i]));
        bassBar.setProgress(Math.round(profile.bass * 2));
        levelBar.setProgress(step(profile.preamp));
        syncing = false;
        save();
        refresh();
    }

    /** Offers to delete a preset of the listener's own. */
    private void holdPreset(String name) {
        if (Arrays.asList(EqualizerPresets.PRESETS).contains(name)) {
            toast(context, "Can't delete built-in presets");
            return;
        }
        // The curve that is neither, or the correction of a headphone model.
        if (EqualizerPresets.presetBands(context, name) == null) return;
        AppAlert.confirm(
                context, "Delete " + name + "?",
                "This removes the saved preset. Devices using it keep their current sound.",
                "Delete",
                () -> {
                    EqualizerPresets.deleteUserPreset(context, name);
                    refresh();
                });
    }

    private void askPresetName() {
        EditText input = new EditText(context);
        Haptics.follow(input);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        Lang.setHint(input, "My sound");
        input.setSingleLine(true);
        AlertDialog.Builder form = AppAlert.form(context, "Name your preset", input);
        Lang.positive(form, "Save", (dialog, which) -> {
            String name = freeName(input.getText().toString().trim(), profile.phones);
            EqualizerPresets.saveUserPreset(context, name, profile.bands);
            profile.name(name);
            enable();
            save();
            refresh();
        }).show();
    }

    /**
     * The name to save a preset under: never that of a built-in one, of the headphone model
     * {@code phones} whose correction is in use, nor "Custom".
     */
    private static String freeName(String typed, String phones) {
        String name = typed.isEmpty() ? "My sound" : typed;
        if (name.equals(phones)) name = name + " (mine)";
        for (String builtIn : EqualizerPresets.PRESETS) {
            if (builtIn.equalsIgnoreCase(name)) name = name + " (mine)";
        }
        return name.equals("Custom") ? "My custom" : name;
    }
}
