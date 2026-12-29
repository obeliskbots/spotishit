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
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.replay.stats.ArtistFacts;
import com.music.spotui.replay.stats.ListeningStats;
import com.music.spotui.ui.components.Haptics;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntFunction;
import org.json.JSONObject;

/**
 * Pages of Settings about how the app plays and is used: sound effects, skip rules, the Now Playing
 * layout, gestures, navigation, Replay and backups.
 *
 * <p>Each page is opened by the method of its name. After a change the page is built again, through
 * {@link #again} where the listener stays at the same place.
 */
public final class TuneUi {
    static final String EFFECTS = "Sound effects";
    static final String RULES = "Skip rules";
    static final String NOW = "Now Playing layout";
    static final String GESTURES = "Gestures and buttons";
    static final String NAVIGATION = "Navigation";
    static final String BACKUP = "Backup and restore";
    static final String REPLAY = "Replay";
    private static final String NEVER = "Never play list";
    private static final String SKIPPED = "Skipped automatically";
    private static final String CHOOSE = "Choose an action";

    /** What the settings of single songs are stored under, before the song's id. */
    private static final String[] SONG_KEYS = {"gain:", "trim:", "pin:", "pin_dl:"};

    /** The most and the fewest tabs the navigation bar can have. */
    private static final int MOST_TABS = 5;

    private static final int FEWEST_TABS = 2;

    /**
     * The icons of {@link Controls#ACTIONS}, {@link Controls#GESTURES} and so on, in their order.
     */
    private static final int[] ACTION_ICONS = {
        SoundIcons.CLOSE,
        SoundIcons.PLAY,
        SoundIcons.NEXT,
        SoundIcons.PREVIOUS,
        SoundIcons.RESET,
        SoundIcons.REWIND,
        SoundIcons.FORWARD,
        SoundIcons.HEART,
        SoundIcons.SHUFFLE,
        SoundIcons.MOON,
        SoundIcons.SPARK
    };

    private static final int[] GESTURE_ICONS = {
        SoundIcons.LEFT,
        SoundIcons.RIGHT,
        SoundIcons.TAP,
        SoundIcons.HOLD,
        SoundIcons.LEFT,
        SoundIcons.RIGHT,
        SoundIcons.HEADPHONES,
        SoundIcons.HEADPHONES,
        SoundIcons.HEADPHONES,
        SoundIcons.NEXT,
        SoundIcons.PREVIOUS
    };

    private static final int[] BUTTON_ICONS = {
        SoundIcons.SHUFFLE,
        SoundIcons.HEART,
        SoundIcons.SPARK,
        SoundIcons.MOON,
        SoundIcons.WAVE,
        SoundIcons.REWIND,
        SoundIcons.FORWARD,
        SoundIcons.CLOSE
    };

    private static final int[] TAB_ICONS = {
        SoundIcons.HOME,
        SoundIcons.SEARCH,
        SoundIcons.LIBRARY,
        SoundIcons.HEART,
        SoundIcons.DOWNLOAD,
        SoundIcons.HISTORY,
        SoundIcons.GEAR
    };

    private static final int[] SOURCE_ICONS = {SoundIcons.SOUND, SoundIcons.SONG, SoundIcons.WAVE};

    private TuneUi() {}

    /** Builds a page again and keeps its scroll position. */
    static void again(SoundSettings.Host host, Runnable page) {
        View scroller = (View) host.content().getParent();
        int y = scroller.getScrollY();
        page.run();
        scroller.post(() -> scroller.scrollTo(0, y));
    }

    /** The last row of a page, in red: it resets or clears something. */
    private static void dangerRow(LinearLayout content, String title, Runnable action) {
        SettingsKit.action(SettingsKit.group(content), null, title, SettingsKit.DANGER, action);
    }

    private static String percent(float share) {
        return Math.round(share * 100) + "%";
    }

    // ---- Playback sources ----

    /**
     * The Playback sources in the order the Playback chain tries them, built from the plugin host.
     */
    static List<PluginRoutes.SourceRow> sourceRows(Context context) {
        return PluginRoutes.INSTANCE.sourceRows(
                context, PluginRoutes.INSTANCE.playbackTier(context));
    }

    /**
     * Index of {@code kind} in the shipped source list, or -1 for a source the list does not name.
     */
    private static int sourceIndex(String kind) {
        return Arrays.asList(Tune.SOURCES).indexOf(kind);
    }

    /**
     * Icon for a sources row: the shipped icon for Monochrome and Direct, a cloud for other
     * plugins.
     */
    static int sourceIcon(String kind) {
        int index = sourceIndex(kind);
        return index < 0 ? SoundIcons.CLOUD : SOURCE_ICONS[index];
    }

    /**
     * Name for a sources row: the shipped name for Monochrome and Direct, the plugin's name
     * otherwise.
     */
    static String sourceName(PluginRoutes.SourceRow row) {
        int index = sourceIndex(row.getKind());
        return index < 0 ? row.getDisplayName() : Tune.SOURCE_NAMES[index];
    }

    // ---- Sound effects ----

    static void effects(Context context, SoundSettings.Host host, String parent) {
        host.open(EFFECTS, parent, () -> fillEffects(context, host, parent));
    }

    private static void fillEffects(Context context, SoundSettings.Host host, String parent) {
        LinearLayout content = host.content();
        boolean on = SpeedsAndEffects.fxOn(context);
        float[] values = SpeedsAndEffects.fxValues(context);
        String scene = SoundScenes.nameOf(values);
        int selected = SoundScenes.indexOf(scene);
        Runnable redraw = () -> again(host, () -> effects(context, host, parent));
        SettingsRows.switchRow(
                context, content, SoundIcons.SPARK, "Sound effects",
                on ? (selected >= 0 ? scene : "Your own mix") : "", on,
                (button, checked) -> {
                    applyEffects(context, checked, values);
                    redraw.run();
                });
        SettingsRows.group(context, content, "Pick an effect");
        for (int i = 0; i < SoundScenes.NAMES.length; i++) {
            float[] sceneValues = SoundScenes.VALUES[i];
            SettingsRows.radioRow(
                    context, content, EffectsCard.SCENE_ICONS[i], SoundScenes.NAMES[i],
                    SoundScenes.HINTS[i], on && selected == i, true,
                    () -> {
                        applyEffects(context, true, sceneValues);
                        redraw.run();
                    });
        }
        Knobs knobs =
                new Knobs(context, content, values, () -> applyEffects(context, true, values));
        addReverb(knobs, redraw);
        addMoreEffects(knobs);
        SettingsRows.hint(
                context, content, "Effects that change speed take over from saved speeds.");
        dangerRow(content, "Turn effects off", () -> {
            applyEffects(context, false, SoundScenes.VALUES[0]);
            effects(context, host, parent);
        });
    }

    private static void applyEffects(Context context, boolean on, float[] values) {
        SpeedsAndEffects.setFx(context, on, values);
        Controls.refreshButtons();
    }

    /**
     * The reverb part of the Sound effects page: four presets, then mix, decay, pre-delay, damping
     * and width (see {@link Reverb}). Damping and width start at "Auto", which is how the reverb
     * sounded before they could be set.
     */
    private static void addReverb(Knobs knobs, Runnable redraw) {
        float[] values = knobs.values;
        SettingsRows.group(knobs.context, knobs.content, "Reverb");
        int selected = Reverb.preset(
                values[SoundEffect.REVERB], values[SoundEffect.ROOM], values[SoundEffect.PREDELAY],
                values[SoundEffect.DAMPING], values[SoundEffect.REVERB_WIDTH]);
        SettingsRows.chips(
                knobs.context, knobs.content, Reverb.PRESETS, selected,
                i -> {
                    float[] preset = Reverb.VALUES[i];
                    values[SoundEffect.REVERB] = preset[0];
                    values[SoundEffect.ROOM] = preset[1];
                    values[SoundEffect.PREDELAY] = preset[2];
                    values[SoundEffect.DAMPING] = preset[3];
                    values[SoundEffect.REVERB_WIDTH] = preset[4];
                    knobs.save.run();
                    redraw.run();
                },
                null);
        knobs.addShare(SoundIcons.HALL, "Reverb mix", SoundEffect.REVERB);
        knobs.add(SoundIcons.HOME, "Decay", SoundEffect.ROOM, 0f, 1f, 20, Reverb::decayText);
        knobs.add(
                SoundIcons.TIMER, "Pre-delay", SoundEffect.PREDELAY, 0f, Reverb.MAX_PREDELAY_MS, 40,
                ms -> ms == 0 ? "None" : Math.round(ms) + " ms");
        float automaticDamping = Reverb.damping(values[SoundEffect.ROOM], 0f) / 0.9f;
        knobs.addAutomatic(SoundIcons.MOON, "Damping", SoundEffect.DAMPING, automaticDamping);
        knobs.addAutomatic(
                SoundIcons.BALANCE, "Reverb width", SoundEffect.REVERB_WIDTH, Reverb.AUTO_WIDTH);
    }

    private static void addMoreEffects(Knobs knobs) {
        SettingsRows.group(knobs.context, knobs.content, "More effects");
        knobs.addShare(SoundIcons.MOON, "Night mode", SoundEffect.COMPRESS);
        knobs.add(SoundIcons.BALANCE, "Stereo width", SoundEffect.WIDTH, -1f, 1f, 40, width -> {
            if (width == 0) return "Normal";
            return width < 0 ? "Narrower " + percent(-width) : "Wider " + percent(width);
        });
        knobs.addShare(SoundIcons.SPEAKER, "Speakers in a room", SoundEffect.CROSSFEED);
        knobs.add(
                SoundIcons.SPIN, "Circling speed", SoundEffect.PAN, 0f, 0.5f, 25,
                laps -> laps == 0 ? "Off" : String.format(Locale.ROOT, "%.0f s per lap", 1 / laps));
        knobs.addShare(SoundIcons.MIC, "Vocal remover", SoundEffect.VOCAL);
        knobs.add(
                SoundIcons.BASS, "Extra bass", SoundEffect.BASS, 0f, BassBoost.MAX_DB,
                Math.round(BassBoost.MAX_DB * 2),
                db -> db == 0 ? "Off" : String.format(Locale.ROOT, "+%.1f dB", db));
        knobs.addShare(SoundIcons.WAVE, "Warmth", SoundEffect.DRIVE);
        knobs.addCutoff(SoundIcons.WATER, "Muffle", SoundEffect.LOWPASS, false);
        knobs.addCutoff(SoundIcons.RADIO, "Thin out the bass", SoundEffect.HIGHPASS, true);
    }

    /** Adds sliders that each change one of the effect values and save it. */
    private static final class Knobs {
        private final Context context;
        private final LinearLayout content;
        private final float[] values;
        private final Runnable save;

        /** The text shown for a value. */
        private interface Format {
            String text(float value);
        }

        Knobs(Context context, LinearLayout content, float[] values, Runnable save) {
            this.context = context;
            this.content = content;
            this.values = values;
            this.save = save;
        }

        void add(int icon, String name, int index, float min, float max, int steps, Format format) {
            float start = Math.max(min, Math.min(max, values[index]));
            int progress = Math.round((start - min) / (max - min) * steps);
            SettingsRows.slider(
                    context, content, icon, name, steps, progress,
                    step -> format.text(min + (max - min) * step / steps),
                    (step, user) -> {
                        if (!user) return;
                        float value = min + (max - min) * step / steps;
                        values[index] = Math.abs(value) < 1e-4f ? 0f : value;
                        // A reverb without a room would not be heard.
                        if (index == SoundEffect.REVERB && values[SoundEffect.ROOM] == 0 && value > 0) {
                            values[SoundEffect.ROOM] = 0.5f;
                        }
                        save.run();
                    },
                    null);
        }

        /** A slider from "Off" to 100 %. */
        void addShare(int icon, String name, int index) {
            add(icon, name, index, 0f, 1f, 20, share -> share == 0 ? "Off" : percent(share));
        }

        /** A slider for the cutoff frequency of a filter, along the curve of {@link #cutoff}. */
        void addCutoff(int icon, String name, int index, boolean highPass) {
            int steps = 20;
            int progress = Math.round(position(values[index], highPass) * steps);
            SettingsRows.slider(
                    context, content, icon, name, steps, progress,
                    step -> step == 0
                            ? "Off"
                            : Math.round(cutoff(step / (float) steps, highPass)) + " Hz",
                    (step, user) -> {
                        if (!user) return;
                        values[index] = cutoff(step / (float) steps, highPass);
                        save.run();
                    },
                    null);
        }

        /**
         * A 5 to 100 % slider for a value whose stored 0 means "automatic". While it is automatic
         * the slider sits at the automatic value and reads "Auto"; moving it stores the chosen
         * value.
         */
        void addAutomatic(int icon, String name, int index, float automatic) {
            int steps = 19;
            float start = values[index] > 0 ? values[index] : automatic;
            int progress =
                    Math.round((Math.max(0.05f, Math.min(1f, start)) - 0.05f) / 0.95f * steps);
            SettingsRows.slider(
                    context, content, icon, name, steps, progress,
                    step -> values[index] == 0 ? "Auto" : percent(0.05f + 0.95f * step / steps),
                    (step, user) -> {
                        if (!user) return;
                        values[index] = 0.05f + 0.95f * step / steps;
                        save.run();
                    },
                    null);
        }

        /** The frequency for a slider position from 0 to 1, on a scale the ear hears as even. */
        private static float cutoff(float position, boolean highPass) {
            if (position <= 0) return 0;
            return highPass
                    ? (float) (40 * Math.pow(20, position))
                    : (float) (12000 * Math.pow(0.03, position));
        }

        /** The slider position for a frequency; the inverse of {@link #cutoff}. */
        private static float position(float hz, boolean highPass) {
            if (hz <= 0) return 0;
            double position = highPass
                    ? Math.log(hz / 40.0) / Math.log(20)
                    : Math.log(hz / 12000.0) / Math.log(0.03);
            return (float) Math.max(0.05, Math.min(1, position));
        }
    }

    // ---- Skip rules ----

    static String rulesSummary(Context context) {
        int blocked = Tune.blocked(context).size();
        if (blocked > 0) return blocked + " blocked";
        SharedPreferences prefs = Tune.prefs(context);
        boolean rules = Tune.autoSkip(context)
                || prefs.getInt("artist_gap", 0) > 0
                || prefs.getInt("recent_days", 0) > 0;
        return rules ? "On" : "Off";
    }

    /**
     * Blocks a song or artist after a question, or allows a blocked one again. Without a {@code
     * track} it is the artist {@code target}.
     */
    static void changeBlock(
            Context context, String track, String target, boolean blocked, Runnable refresh) {
        boolean artist = track == null;
        Runnable apply = () -> {
            if (artist) {
                Tune.blockArtist(context, target, !blocked);
            } else {
                Tune.blockTrack(context, track, target, !blocked);
            }
            if (!blocked && plays(track, target)) Tune.step(true);
            refresh.run();
        };
        if (blocked) {
            apply.run();
            return;
        }
        String warning = artist
                ? "Spotishit will skip songs by this artist until you allow them again in Skip rules."
                : "Spotishit will skip this song until you allow it again in Skip rules.";
        AppAlert.confirm(
                context, artist ? "Never play this artist?" : "Never play this song?",
                target + "\n\n" + Lang.view(warning), "Never play", apply);
    }

    /** Whether {@code track}, or without one a song of {@code artist}, plays now. */
    private static boolean plays(String track, String artist) {
        PlayingSong now = PlayingSong.now();
        String lead = SongTag.lead(now.artist);
        return track == null ? artist.equals(lead) : track.equals(now.track);
    }

    static void rules(Context context, SoundSettings.Host host, String parent) {
        host.open(RULES, parent, () -> {
            LinearLayout content = host.content();
            Runnable redraw = () -> again(host, () -> rules(context, host, parent));
            addNeverPlay(context, host, content, redraw);
            addAutoSkip(context, host, content, redraw);
            addShuffleRules(context, content, redraw);
            addSongSettings(context, content, () -> rules(context, host, parent));
        });
    }

    private static void addNeverPlay(
            Context context, SoundSettings.Host host, LinearLayout content, Runnable redraw) {
        SettingsRows.group(context, content, "Never play");
        int blocked = Tune.blocked(context).size();
        SettingsRows.navRow(
                context, content, SoundIcons.BLOCK, NEVER,
                blocked == 0 ? "None" : String.valueOf(blocked),
                () -> never(context, host));
        PlayingSong now = PlayingSong.now();
        if (now.track == null) return;
        boolean songBlocked = Tune.blockedTrack(context, now.track);
        String song = now.title + (now.artist == null || now.artist.isEmpty() ? "" : " · " + now.artist);
        SettingsRows.navRow(
                context, content, SoundIcons.SONG,
                songBlocked ? "Allow this song again" : "Never play this song", now.title,
                () -> changeBlock(context, now.track, song, songBlocked, redraw));
        String artist = SongTag.lead(now.artist);
        if (artist == null || artist.isEmpty()) return;
        boolean artistBlocked = Tune.blockedArtist(context, artist);
        SettingsRows.navRow(
                context, content, SoundIcons.MIC,
                artistBlocked ? "Allow this artist again" : "Never play this artist", artist,
                () -> changeBlock(context, null, artist, artistBlocked, redraw));
    }

    private static void addAutoSkip(
            Context context, SoundSettings.Host host, LinearLayout content, Runnable redraw) {
        SettingsRows.group(context, content, "Songs you keep skipping");
        boolean autoSkip = Tune.autoSkip(context);
        SettingsRows.switchRow(
                context, content, SoundIcons.NEXT, "Skip them for me", "After several early skips",
                autoSkip,
                (button, on) -> {
                    Tune.prefs(context).edit().putBoolean("auto_skip", on).apply();
                    button.post(redraw);
                });
        if (!autoSkip) return;
        numberChips(
                context, content, "auto_skip_n", Tune.SKIP_COUNTS, Tune.skipLimit(context), 1,
                count -> count + " skips", redraw);
        int skipped = Tune.skipped(context).size();
        SettingsRows.navRow(
                context, content, SoundIcons.PLAYLIST, SKIPPED,
                skipped == 0 ? "None" : String.valueOf(skipped),
                () -> skipped(context, host));
    }

    private static void addShuffleRules(Context context, LinearLayout content, Runnable redraw) {
        SharedPreferences prefs = Tune.prefs(context);
        SettingsRows.group(context, content, "Same artist again after");
        numberChips(
                context, content, "artist_gap", Tune.GAPS, prefs.getInt("artist_gap", 0), 0,
                songs -> songs == 0 ? "Off" : songs + " songs", redraw);
        SettingsRows.group(context, content, "Leave out recent songs");
        numberChips(
                context, content, "recent_days", Tune.DAYS, prefs.getInt("recent_days", 0), 0,
                days -> {
                    if (days == 0) return "Off";
                    return days == 1 ? "Last day" : "Last " + days + " days";
                },
                redraw);
        SettingsRows.hint(context, content, "These two apply while shuffle is on.");
    }

    /**
     * Chips to choose one of {@code values}, which is stored under {@code key}. When {@code chosen}
     * is none of them the chip {@code fallback} is shown as chosen.
     */
    private static void numberChips(
            Context context, LinearLayout content, String key, int[] values, int chosen,
            int fallback, IntFunction<String> name, Runnable redraw) {
        String[] names = new String[values.length];
        int selected = fallback;
        for (int i = 0; i < values.length; i++) {
            names[i] = name.apply(values[i]);
            if (values[i] == chosen) selected = i;
        }
        SettingsRows.chips(
                context, content, names, selected,
                i -> {
                    Tune.prefs(context).edit().putInt(key, values[i]).apply();
                    redraw.run();
                },
                null);
    }

    private static void addSongSettings(Context context, LinearLayout content, Runnable reopen) {
        int songs = 0;
        for (String key : SONG_KEYS) songs += Tune.count(context, key);
        if (songs == 0) return;
        SettingsRows.group(context, content, "Song settings");
        SettingsRows.navRow(
                context, content, SoundIcons.TRASH, "Clear all song settings",
                String.valueOf(songs),
                () -> AppAlert.confirm(
                        context, "Clear all song settings?",
                        "Every song goes back to its normal volume, full length and automatic source.",
                        "Clear",
                        () -> {
                            clearSongSettings(context);
                            reopen.run();
                        }));
    }

    private static void clearSongSettings(Context context) {
        SharedPreferences prefs = Tune.prefs(context);
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            for (String prefix : SONG_KEYS) {
                if (key.startsWith(prefix)) editor.remove(key);
            }
        }
        editor.apply();
        SoundFx.touch();
    }

    /** The blocked songs and artists. */
    static void never(Context context, SoundSettings.Host host) {
        host.open(NEVER, RULES, () -> {
            LinearLayout content = host.content();
            List<String[]> blocked = Tune.blocked(context);
            if (blocked.isEmpty()) {
                SettingsRows.status(
                        context, content, SoundIcons.BLOCK, "Nothing blocked",
                        "Block a song from This song in Now Playing");
                return;
            }
            SettingsRows.group(context, content, "Tap to allow again");
            for (String[] item : blocked) {
                boolean artist = item[2].equals("artist");
                SettingsRows.navRow(
                        context, content, artist ? SoundIcons.MIC : SoundIcons.SONG,
                        item[1].isEmpty() ? item[0].substring(5) : item[1],
                        artist ? "Artist" : "Song",
                        () -> {
                            Tune.prefs(context).edit().remove(item[0]).apply();
                            again(host, () -> never(context, host));
                        });
            }
            dangerRow(
                    content, "Allow everything again",
                    () -> AppAlert.confirm(
                            context, "Allow everything again?",
                            "Every blocked song and artist can play again.", "Allow",
                            () -> {
                                SharedPreferences.Editor editor = Tune.prefs(context).edit();
                                for (String[] item : blocked) {
                                    editor.remove(item[0]);
                                }
                                editor.apply();
                                never(context, host);
                            }));
        });
    }

    /** The songs that are skipped because the listener kept skipping them. */
    private static void skipped(Context context, SoundSettings.Host host) {
        host.open(SKIPPED, RULES, () -> {
            LinearLayout content = host.content();
            List<String[]> songs = Tune.skipped(context);
            if (songs.isEmpty()) {
                SettingsRows.status(
                        context, content, SoundIcons.NEXT, "No songs yet",
                        "Songs you skip early often show up here");
                return;
            }
            SettingsRows.group(context, content, "Tap to play again");
            for (String[] item : songs) {
                SettingsRows.navRow(context, content, SoundIcons.SONG, item[1], "", () -> {
                    Tune.forgetSkips(context, item[0].substring(5));
                    again(host, () -> skipped(context, host));
                });
            }
            dangerRow(content, "Forget all skips", () -> {
                Tune.forgetSkips(context, null);
                skipped(context, host);
            });
        });
    }

    // ---- Rows that can be moved ----

    private static View iconButton(
            Context context, int kind, String description, boolean enabled, Runnable action) {
        ImageView view = SettingsRows.icon(context, kind, SettingsKit.TEXT, 20);
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setBackground(SettingsKit.pressRound(context));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        Lang.describe(view, description);
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.25f);
        view.setFocusable(enabled);
        view.setClickable(enabled);
        if (enabled) {
            view.setOnClickListener(clicked -> {
                Haptics.play(clicked, HapticFeedbackConstants.CLOCK_TICK);
                action.run();
            });
        }
        return view;
    }

    /**
     * A row with move and hide buttons, placed in the current group like the other rows. Without an
     * {@code eye} action the hide button is left out and the row only moves.
     */
    static void orderRow(
            Context context, LinearLayout content, int icon, String title, String detail,
            int number, boolean off, boolean canUp, boolean canDown, Runnable up, Runnable down,
            Runnable eye) {
        LinearLayout row = SettingsKit.frame(context, SettingsRows.glyph(context, icon));
        int inset = SettingsRows.dp(context, 4);
        row.setPaddingRelative(row.getPaddingStart(), inset, inset, inset);
        if (row.getChildCount() > 0) row.getChildAt(0).setAlpha(off ? 0.4f : 1f);
        LinearLayout labels = SettingsRows.labels(context, title, detail, null);
        labels.setAlpha(off ? 0.5f : 1f);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        int size = SettingsRows.dp(context, 40);
        row.addView(
                iconButton(context, SoundIcons.UP, "Move " + title + " up", canUp, up), size, size);
        row.addView(
                iconButton(context, SoundIcons.DOWN, "Move " + title + " down", canDown, down),
                size, size);
        if (eye != null) {
            int kind = off ? SoundIcons.EYE_OFF : SoundIcons.EYE;
            row.addView(
                    iconButton(context, kind, Lang.t(title) + ", " + Lang.t(off ? "Show" : "Hide"),
                            true, eye),
                    size, size);
        }
        String state = eye == null ? "" : off ? ", hidden" : ", showing";
        Lang.describe(row, title + state + ", position " + number);
        SettingsKit.slot(content).add(row, true);
    }

    // ---- Now Playing layout ----

    static void now(Context context, SoundSettings.Host host, String parent) {
        host.open(NOW, parent, () -> {
            LinearLayout content = host.content();
            addCards(context, content, () -> again(host, () -> now(context, host, parent)));
            SettingsRows.group(context, content, "Parts of the player");
            for (int i = 0; i < NowLayout.PARTS.length; i++) {
                String id = NowLayout.PARTS[i];
                SettingsRows.switchRow(
                        context, content, NowLayout.PART_ICONS[i], NowLayout.PART_NAMES[i], "",
                        NowLayout.partOn(context, id),
                        (button, on) -> NowLayout.setPartOn(context, id, on));
            }
            dangerRow(
                    content, "Reset Now Playing layout",
                    () -> AppAlert.confirm(
                            context, "Reset Now Playing layout?",
                            "Now Playing goes back to its usual parts in the usual order.", "Reset",
                            () -> {
                                NowLayout.reset(context);
                                now(context, host, parent);
                            }));
        });
    }

    /** The cards under the player, which can be moved and hidden. */
    private static void addCards(Context context, LinearLayout content, Runnable redraw) {
        List<String> order = NowLayout.order(context);
        List<String> cards = new ArrayList<>(order);
        cards.remove("sleep");
        Set<String> hidden = NowLayout.hiddenSet(context);
        SettingsRows.group(context, content, "Cards under the player");
        for (int i = 0; i < cards.size(); i++) {
            int position = i;
            String id = cards.get(i);
            int card = Controls.index(NowLayout.CARDS, id);
            boolean off = hidden.contains(id);
            orderRow(
                    context, content, NowLayout.CARD_ICONS[card], NowLayout.CARD_NAMES[card],
                    off ? "Hidden" : "", i + 1, off, i > 0, i < cards.size() - 1,
                    () -> {
                        swapCards(context, order, id, cards.get(position - 1));
                        redraw.run();
                    },
                    () -> {
                        swapCards(context, order, id, cards.get(position + 1));
                        redraw.run();
                    },
                    () -> {
                        NowLayout.setHidden(context, id, !off);
                        redraw.run();
                    });
        }
    }

    private static void swapCards(Context context, List<String> order, String one, String other) {
        Collections.swap(order, order.indexOf(one), order.indexOf(other));
        NowLayout.setOrder(context, order);
    }

    // ---- Replay ----

    /**
     * Replay: the artist genre lookups (only when the build carries a Last.fm application key) and
     * a way to remove the recorded months. {@code open} shows Replay itself, which also opens from
     * the profile sidebar.
     */
    static void replay(Context context, SoundSettings.Host host, String parent, Runnable open) {
        host.open(REPLAY, parent, () -> {
            LinearLayout content = host.content();
            Runnable redraw = () -> again(host, () -> replay(context, host, parent, open));
            int months = ListeningStats.monthCount();
            SettingsRows.navRow(
                    context, content, SoundIcons.PLAY, "Open Replay",
                    months == 0 ? "" : months == 1 ? "1 month" : months + " months", open);
            if (ArtistFacts.genresSupported()) {
                SettingsRows.switchRow(
                        context, content, SoundIcons.STAR, "Artist genres",
                        "Sends artist names to Last.fm", ArtistFacts.INSTANCE.getGenresEnabled(),
                        (button, on) -> {
                            ArtistFacts.setGenresEnabled(context, on);
                            button.post(redraw);
                        });
            }
            SettingsRows.hint(
                    context, content,
                    "A song counts after half of it, or four minutes, has played.");
            dangerRow(
                    content, "Clear Replay history",
                    () -> AppAlert.confirm(
                            context, "Clear Replay history?",
                            "Every song, artist and minute Replay counted on this phone is removed. Your listening history list is kept.",
                            "Clear",
                            () -> {
                                ListeningStats.clear();
                                redraw.run();
                            }));
        });
    }

    // ---- Gestures and buttons ----

    static void gestures(Context context, SoundSettings.Host host, String parent) {
        host.open(GESTURES, parent, () -> {
            LinearLayout content = host.content();
            Runnable reopen = () -> gestures(context, host, parent);
            SettingsRows.group(context, content, "Now Playing cover");
            addGestures(context, host, content, 0, 4, reopen);
            SettingsRows.group(context, content, "Mini player");
            addGestures(context, host, content, 4, 6, reopen);
            SettingsRows.group(context, content, "Headset or earbud button");
            addGestures(context, host, content, 6, Controls.GESTURES.length, reopen);
            SettingsRows.hint(
                    context, content,
                    "Many earbuds send double and triple taps as Next and Previous.");
            SettingsRows.group(context, content, "Notification and lock screen");
            addSlot(context, host, content, 0, "Left button", reopen);
            addSlot(context, host, content, 1, "Right button", reopen);
            SettingsRows.hint(context, content, "Shown next to Previous, Play and Next.");
            dangerRow(content, "Reset gestures and buttons", () -> {
                Controls.reset(context);
                reopen.run();
            });
        });
    }

    /** The rows of the gestures from {@code first} up to, but not including, {@code end}. */
    private static void addGestures(
            Context context, SoundSettings.Host host, LinearLayout content, int first, int end,
            Runnable reopen) {
        for (int i = first; i < end; i++) {
            String gesture = Controls.GESTURES[i];
            String name = Controls.GESTURE_NAMES[i];
            String action = Controls.action(context, gesture);
            int selected = Controls.index(Controls.ACTIONS, action);
            SettingsRows.navRow(
                    context, content, GESTURE_ICONS[i], name,
                    "sleep".equals(action) ? "Custom" : Controls.actionName(action),
                    () -> choose(
                            context, host, name, Controls.ACTIONS, Controls.ACTION_NAMES,
                            ACTION_ICONS, selected,
                            pick -> {
                                Controls.setAction(context, gesture, Controls.ACTIONS[pick]);
                                reopen.run();
                            }));
        }
    }

    /** The row of a button of the notification, to the left or right of the usual ones. */
    private static void addSlot(
            Context context, SoundSettings.Host host, LinearLayout content, int slot, String name,
            Runnable reopen) {
        String button = Controls.button(context, slot);
        boolean custom = "sleep".equals(button);
        int selected = Controls.index(Controls.BUTTONS, button);
        boolean known = selected >= 0 && selected < BUTTON_ICONS.length && selected < Controls.BUTTON_NAMES.length;
        SettingsRows.navRow(
                context, content, custom || !known ? SoundIcons.BELL : BUTTON_ICONS[selected], name,
                custom ? "Custom" : known ? Controls.BUTTON_NAMES[selected] : "",
                () -> choose(
                        context, host, name, Controls.BUTTONS, Controls.BUTTON_NAMES, BUTTON_ICONS,
                        selected,
                        pick -> {
                            Controls.setButton(context, slot, Controls.BUTTONS[pick]);
                            reopen.run();
                        }));
    }

    /** The page on which an action is chosen for a gesture or button. */
    private static void choose(
            Context context, SoundSettings.Host host, String heading, String[] values,
            String[] names, int[] icons, int selected, SettingsRows.Pick pick) {
        host.open(CHOOSE, GESTURES, () -> {
            LinearLayout content = host.content();
            SettingsRows.group(context, content, heading);
            for (int i = 0; i < names.length; i++) {
                if ("sleep".equals(values[i])) continue;
                int index = i;
                SettingsRows.radioRow(
                        context, content, icons[i], names[i], "", selected == i, true,
                        () -> pick.pick(index));
            }
        });
    }

    // ---- Navigation ----

    static void navigation(Context context, SoundSettings.Host host, String parent) {
        host.open(NAVIGATION, parent, () -> {
            LinearLayout content = host.content();
            Runnable redraw = () -> again(host, () -> navigation(context, host, parent));
            List<String> tabs = Controls.tabNames(context);
            addTabs(context, content, tabs, redraw);
            addSpareTabs(context, content, tabs, redraw);
            addStartTab(context, content, tabs, redraw);
            SettingsKit.Group last = SettingsKit.group(content);
            SettingsKit.action(last, null, "Reset navigation", SettingsKit.DANGER, () -> {
                Controls.resetTabs(context);
                navigation(context, host, parent);
            });
        });
    }

    private static void addTabs(
            Context context, LinearLayout content, List<String> tabs, Runnable redraw) {
        SettingsRows.group(context, content, "Tabs in the bar");
        for (int i = 0; i < tabs.size(); i++) {
            int position = i;
            int tab = Controls.index(Controls.TABS, tabs.get(i));
            orderRow(
                    context, content, TAB_ICONS[tab], Controls.TAB_NAMES[tab], "", i + 1, false,
                    i > 0, i < tabs.size() - 1,
                    () -> {
                        swapTabs(context, tabs, position, position - 1);
                        redraw.run();
                    },
                    () -> {
                        swapTabs(context, tabs, position, position + 1);
                        redraw.run();
                    },
                    () -> {
                        if (tabs.size() <= FEWEST_TABS) {
                            SettingsRows.toast(context, "Keep at least 2 tabs");
                            return;
                        }
                        List<String> next = new ArrayList<>(tabs);
                        next.remove(position);
                        Controls.setTabs(context, next);
                        redraw.run();
                    });
        }
    }

    private static void swapTabs(Context context, List<String> tabs, int one, int other) {
        List<String> next = new ArrayList<>(tabs);
        Collections.swap(next, one, other);
        Controls.setTabs(context, next);
    }

    private static void addSpareTabs(
            Context context, LinearLayout content, List<String> tabs, Runnable redraw) {
        List<String> spare = new ArrayList<>(Arrays.asList(Controls.TABS));
        spare.removeAll(tabs);
        if (spare.isEmpty()) return;
        boolean full = tabs.size() >= MOST_TABS;
        SettingsRows.group(context, content, "Add a tab");
        for (String id : spare) {
            int tab = Controls.index(Controls.TABS, id);
            SettingsRows.navRow(
                    context, content, TAB_ICONS[tab], Controls.TAB_NAMES[tab],
                    full ? "Bar full" : "Add",
                    () -> {
                        if (full) {
                            SettingsRows.toast(context, "The bar holds up to 5 tabs");
                            return;
                        }
                        List<String> next = new ArrayList<>(tabs);
                        next.add(id);
                        Controls.setTabs(context, next);
                        redraw.run();
                    });
        }
    }

    private static void addStartTab(
            Context context, LinearLayout content, List<String> tabs, Runnable redraw) {
        SettingsRows.group(context, content, "Open Spotishit on");
        String start = Controls.startTab(context);
        for (String id : tabs) {
            int tab = Controls.index(Controls.TABS, id);
            SettingsRows.radioRow(
                    context, content, TAB_ICONS[tab], Controls.TAB_NAMES[tab], "", start.equals(id),
                    true,
                    () -> {
                        Controls.setStartTab(context, id);
                        redraw.run();
                    });
        }
    }

    // ---- Backup and restore ----

    static void backup(
            Context context, SoundSettings.Host host, String parent, Runnable openDrive) {
        host.open(BACKUP, parent, () -> {
            LinearLayout content = host.content();
            AccountPage.driveRow(context, content, openDrive);
            addAutoBackup(
                    context, content,
                    () -> again(host, () -> backup(context, host, parent, openDrive)));
            addFileBackup(context, content);
            addCodeBackup(context, content);
            SettingsRows.navRow(
                    context, SettingsKit.group(content), SoundIcons.INFO, "What is included",
                    String.valueOf(Backup.FILE_NAMES.length + Backup.SETTINGS_NAMES.length),
                    () -> included(context));
            SettingsRows.hint(
                    context, content,
                    "Accounts, downloads and listening history are never included.");
        });
    }

    /** The Automatic backup rows: a file chosen once, written again by a daily job. */
    private static void addAutoBackup(Context context, LinearLayout content, Runnable redraw) {
        SettingsRows.group(context, content, "Automatic backup");
        TextView status;
        if (!AutoBackup.enabled(context)) {
            status = SettingsRows.navRow(
                    context, content, SoundIcons.CLOUD, "Back up automatically", "Off",
                    () -> Backup.chooseAuto(context));
        } else {
            status = SettingsRows.navRow(
                    context, content, SoundIcons.CLOUD, "Back up now", AutoBackup.status(context),
                    () -> AutoBackup.runNow(context, true));
            SettingsRows.navRow(
                    context, content, SoundIcons.SAVE, "Backup file", AutoBackup.place(context),
                    () -> Backup.chooseAuto(context));
            SettingsKit.action(
                    content, null, "Stop automatic backups", SettingsKit.DANGER,
                    () -> AppAlert.confirm(
                            context, "Stop automatic backups?",
                            "Spotishit stops updating the backup file. The file itself is not deleted.",
                            "Stop",
                            () -> AutoBackup.stop(context)));
        }
        SettingsRows.hint(context, content, "Saved once a day when something changed.");
        AutoBackup.listen(status, redraw::run);
    }

    private static void addFileBackup(Context context, LinearLayout content) {
        SettingsRows.group(context, content, "As a file");
        SettingsRows.navRow(
                context, content, SoundIcons.DOWNLOAD, "Save settings to a file", "",
                () -> Backup.open(context, true));
        SettingsRows.navRow(
                context, content, SoundIcons.UPLOAD, "Restore from a file", "",
                () -> AppAlert.confirm(
                        context, "Restore from a file?",
                        "Your current settings are replaced by the ones in the backup.",
                        "Choose file",
                        () -> Backup.open(context, false)));
    }

    private static void addCodeBackup(Context context, LinearLayout content) {
        SettingsRows.group(context, content, "As a code");
        SettingsKit.copyRow(
                content, SettingsRows.glyph(context, SoundIcons.COPY), "Copy settings as a code",
                () -> Backup.copy(context));
        SettingsRows.navRow(
                context, content, SoundIcons.PASTE, "Paste a settings code", "",
                () -> pasteCode(context));
    }

    /** Restores the settings from the code on the clipboard, after a question. */
    private static void pasteCode(Context context) {
        String settings;
        try {
            settings = Backup.decode(Backup.clipboard(context));
            new JSONObject(settings).getJSONObject("files");
        } catch (Throwable error) {
            SettingsRows.toast(context, "Copy a settings code first");
            return;
        }
        AppAlert.confirm(
                context, "Use these settings?",
                "Your current settings are replaced by the ones in the code.", "Use them",
                () -> restoreCode(context, settings));
    }

    private static void restoreCode(Context context, String settings) {
        try {
            Backup.restore(context, settings);
            SettingsRows.toast(context, "Settings restored");
            SettingsRows.recreate(context);
        } catch (Throwable error) {
            SettingsRows.toast(context, "That code didn't work");
        }
    }

    /** Lists what a backup holds, in a dialog, so the page itself stays short. */
    private static void included(Context context) {
        List<String> names = new ArrayList<>(Arrays.asList(Backup.FILE_NAMES));
        Collections.addAll(names, Backup.SETTINGS_NAMES);
        included(context, names);
    }

    /**
     * Lists what one group of settings in Google Drive holds: the look of the app, or everything
     * else.
     */
    public static void included(Context context, boolean look) {
        included(context, SettingsBackup.names(look));
    }

    private static void included(Context context, List<String> names) {
        StringBuilder list = new StringBuilder();
        for (String name : names) list.append("• ").append(Lang.t(name)).append('\n');
        list.setLength(list.length() - 1);
        Lang.positive(Lang.title(AppAlert.builder(context), "What is included"), "OK", null)
                .setMessage(list)
                .show();
    }
}
