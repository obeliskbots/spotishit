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
import com.music.spotui.ui.plugins.PluginsActivity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Framework component for tune ui. */
public final class TuneUi {
    static final String EFFECTS = "Sound effects", SLEEP = "Sleep timer", RULES = "Skip rules", NEVER = "Never play list", SKIPPED = "Skipped automatically",
            NOW = "Now Playing layout", GESTURES = "Gestures and buttons", NAVIGATION = "Navigation", BACKUP = "Backup and restore", CHOOSE = "Choose an action";
    static final int[] ACTION_ICONS = {SoundIcons.CLOSE, SoundIcons.PLAY, SoundIcons.NEXT, SoundIcons.PREVIOUS, SoundIcons.RESET, SoundIcons.REWIND, SoundIcons.FORWARD, SoundIcons.HEART, SoundIcons.SHUFFLE, SoundIcons.MOON, SoundIcons.SPARK};
    static final int[] GESTURE_ICONS = {SoundIcons.LEFT, SoundIcons.RIGHT, SoundIcons.TAP, SoundIcons.HOLD, SoundIcons.LEFT, SoundIcons.RIGHT, SoundIcons.HEADPHONES, SoundIcons.HEADPHONES, SoundIcons.HEADPHONES, SoundIcons.NEXT, SoundIcons.PREVIOUS};
    static final int[] BUTTON_ICONS = {SoundIcons.SHUFFLE, SoundIcons.HEART, SoundIcons.SPARK, SoundIcons.MOON, SoundIcons.WAVE, SoundIcons.REWIND, SoundIcons.FORWARD, SoundIcons.CLOSE};
    static final int[] TAB_ICONS = {SoundIcons.HOME, SoundIcons.SEARCH, SoundIcons.LIBRARY, SoundIcons.HEART, SoundIcons.DOWNLOAD, SoundIcons.HISTORY, SoundIcons.GEAR};
    static final int[] SOURCE_ICONS = {SoundIcons.SOUND, SoundIcons.SONG, SoundIcons.WAVE};

    private TuneUi() { }

    static int dp(Context c, float v) { return SoundSettings.dp(c, v); }

    static void again(SoundSettings.Host host, Runnable page) {
        View scroller = (View) host.content().getParent();
        int y = scroller.getScrollY();
        page.run();
        scroller.post(() -> scroller.scrollTo(0, y));
    }


    static String rulesSummary(Context c) {
        int blocked = Tune.blocked(c).size();
        SharedPreferences p = Tune.prefs(c);
        boolean rules = Tune.autoSkip(c) || p.getInt("artist_gap", 0) > 0 || p.getInt("recent_days", 0) > 0;
        if (blocked > 0) return blocked + " blocked";
        return rules ? "On" : "Off";
    }

    /** The Playback sources in the order the Playback chain tries them, built from the plugin host. */
    static List<PluginRoutes.SourceRow> sourceRows(Context c) {
        return PluginRoutes.INSTANCE.sourceRows(c, PluginRoutes.INSTANCE.playbackTier(c));
    }

    /** Index of [kind] in the shipped source list, or -1 for a source the shipped list does not name. */
    static int sourceIndex(String kind) {
        for (int i = 0; i < Tune.SOURCES.length; i++) if (Tune.SOURCES[i].equals(kind)) return i;
        return -1;
    }

    /** Icon for a sources row: the shipped icon for Monochrome and Direct, a cloud for other plugins. */
    static int sourceIcon(String kind) {
        int i = sourceIndex(kind);
        return i < 0 ? SoundIcons.CLOUD : SOURCE_ICONS[i];
    }

    /** Name for a sources row: the shipped name for Monochrome and Direct, the plugin's name otherwise. */
    static String sourceName(PluginRoutes.SourceRow row) {
        int i = sourceIndex(row.getKind());
        return i < 0 ? row.getDisplayName() : Tune.SOURCE_NAMES[i];
    }

    static String percent(float v) { return Math.round(v * 100) + "%"; }

    static void effects(Context c, SoundSettings.Host host, String parent) {
        host.open(EFFECTS, parent, () -> {
            LinearLayout content = host.content();
            boolean on = SoundFx.fxOn(c);
            float[] values = SoundFx.fxValues(c);
            String scene = SoundFx.sceneFor(values);
            int at = SoundFx.sceneIndex(scene);
            SoundSettings.switchRow(c, content, SoundIcons.SPARK, "Sound effects", on ? (at >= 0 ? scene : "Your own mix") : "", on, (b, checked) -> { SoundFx.setFx(c, checked, values); Controls.refreshButtons(); again(host, () -> effects(c, host, parent)); });
            SoundSettings.group(c, content, "Pick an effect");
            for (int i = 0; i < SoundFx.SCENES.length; i++) {
                final int pick = i;
                SoundSettings.radioRow(c, content, NowLayout.SCENE_ICONS[i], SoundFx.SCENES[i], SoundFx.SCENE_HINTS[i], on && at == i, true, () -> {
                    SoundFx.setFx(c, true, SoundFx.SCENE_VALUES[pick]); Controls.refreshButtons(); again(host, () -> effects(c, host, parent));
                });
            }
            Runnable save = () -> { SoundFx.setFx(c, true, values); Controls.refreshButtons(); };
            reverb(c, host, parent, content, values, save);
            SoundSettings.group(c, content, "More effects");
            knob(c, content, SoundIcons.MOON, "Night mode", values, SoundFx.COMPRESS, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.BALANCE, "Stereo width", values, SoundFx.WIDTH, -1f, 1f, 40, v -> v == 0 ? "Normal" : v < 0 ? "Narrower " + percent(-v) : "Wider " + percent(v), save);
            knob(c, content, SoundIcons.SPEAKER, "Speakers in a room", values, SoundFx.CROSSFEED, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.SPIN, "Circling speed", values, SoundFx.PAN, 0f, 0.5f, 25, v -> v == 0 ? "Off" : String.format(Locale.ROOT, "%.0f s per lap", 1 / v), save);
            knob(c, content, SoundIcons.MIC, "Vocal remover", values, SoundFx.VOCAL, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.BASS, "Extra bass", values, SoundFx.BASS, 0f, BassBoost.MAX_DB, Math.round(BassBoost.MAX_DB * 2), v -> v == 0 ? "Off" : String.format(Locale.ROOT, "+%.1f dB", v), save);
            knob(c, content, SoundIcons.WAVE, "Warmth", values, SoundFx.DRIVE, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.WATER, "Muffle", values, SoundFx.LOWPASS, 0f, 1f, 20, v -> v == 0 ? "Off" : Math.round(cutoff(v, false)) + " Hz", save, true, false);
            knob(c, content, SoundIcons.RADIO, "Thin out the bass", values, SoundFx.HIGHPASS, 0f, 1f, 20, v -> v == 0 ? "Off" : Math.round(cutoff(v, true)) + " Hz", save, false, true);
            SoundSettings.hint(c, content, "Effects that change speed take over from saved speeds.");
            SettingsKit.action(SettingsKit.group(content), null, "Turn effects off", SettingsKit.DANGER, () -> { SoundFx.setFx(c, false, SoundFx.SCENE_VALUES[0]); Controls.refreshButtons(); effects(c, host, parent); SoundSettings.toast(c, "Sound effects off"); });
        });
    }

    /**
     * The reverb part of the Sound effects page: four presets, then mix, decay, pre-delay,
     * damping and width (see {@link Reverb}). Damping and width start at "Auto", which is how
     * the reverb sounded before they could be set.
     */
    static void reverb(Context c, SoundSettings.Host host, String parent, LinearLayout content, float[] values, Runnable save) {
        SoundSettings.group(c, content, "Reverb");
        int at = Reverb.preset(values[SoundFx.REVERB], values[SoundFx.ROOM], values[SoundFx.PREDELAY], values[SoundFx.DAMPING], values[SoundFx.REVERB_WIDTH]);
        SoundSettings.chips(c, content, Reverb.PRESETS, at, i -> {
            float[] p = Reverb.VALUES[i];
            values[SoundFx.REVERB] = p[0]; values[SoundFx.ROOM] = p[1]; values[SoundFx.PREDELAY] = p[2];
            values[SoundFx.DAMPING] = p[3]; values[SoundFx.REVERB_WIDTH] = p[4];
            save.run();
            again(host, () -> effects(c, host, parent));
        }, null);
        knob(c, content, SoundIcons.HALL, "Reverb mix", values, SoundFx.REVERB, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
        knob(c, content, SoundIcons.HOME, "Decay", values, SoundFx.ROOM, 0f, 1f, 20, Reverb::decayText, save);
        knob(c, content, SoundIcons.TIMER, "Pre-delay", values, SoundFx.PREDELAY, 0f, Reverb.MAX_PREDELAY_MS, 40, v -> v == 0 ? "None" : Math.round(v) + " ms", save);
        autoKnob(c, content, SoundIcons.MOON, "Damping", values, SoundFx.DAMPING, Reverb.damping(values[SoundFx.ROOM], 0f) / 0.9f, save);
        autoKnob(c, content, SoundIcons.BALANCE, "Reverb width", values, SoundFx.REVERB_WIDTH, Reverb.AUTO_WIDTH, save);
    }

    /**
     * A 5 to 100 % slider for a value whose stored 0 means "automatic". While it is automatic the
     * slider sits at the automatic value and reads "Auto"; moving it stores the chosen value.
     */
    static void autoKnob(Context c, LinearLayout parent, int icon, String name, float[] values, int index, float auto, Runnable save) {
        int steps = 19;
        float start = values[index] > 0 ? values[index] : auto;
        int progress = Math.round((Math.max(0.05f, Math.min(1f, start)) - 0.05f) / 0.95f * steps);
        SoundSettings.slider(c, parent, icon, name, steps, progress, v -> values[index] == 0 ? "Auto" : percent(0.05f + 0.95f * v / steps), (v, user) -> {
            if (!user) return;
            values[index] = 0.05f + 0.95f * v / steps;
            save.run();
        }, null);
    }

    static float cutoff(float position, boolean high) {
        if (position <= 0) return 0;
        return high ? (float) (40 * Math.pow(20, position)) : (float) (12000 * Math.pow(0.03, position));
    }

    static float position(float hz, boolean high) {
        if (hz <= 0) return 0;
        double p = high ? Math.log(hz / 40.0) / Math.log(20) : Math.log(hz / 12000.0) / Math.log(0.03);
        return (float) Math.max(0.05, Math.min(1, p));
    }

    static void knob(Context c, LinearLayout parent, int icon, String name, float[] values, int index, float min, float max, int steps, Format format, Runnable save) {
        knob(c, parent, icon, name, values, index, min, max, steps, format, save, false, false);
    }

    interface Format { String text(float value); }

    static void knob(Context c, LinearLayout parent, int icon, String name, float[] values, int index, float min, float max, int steps, Format format, Runnable save, boolean low, boolean high) {
        boolean curve = low || high;
        float start = curve ? position(values[index], high) : values[index];
        int progress = Math.round((Math.max(min, Math.min(max, start)) - min) / (max - min) * steps);
        SoundSettings.slider(c, parent, icon, name, steps, progress, v -> format.text(min + (max - min) * v / steps), (v, user) -> {
            if (!user) return;
            float value = min + (max - min) * v / steps;
            values[index] = curve ? cutoff(value, high) : Math.abs(value) < 1e-4f ? 0f : value;
            if (index == SoundFx.REVERB && values[SoundFx.ROOM] == 0 && value > 0) values[SoundFx.ROOM] = 0.5f;
            save.run();
        }, null);
    }

    static void changeBlock(Context c, String track, String target, boolean blocked, Runnable refresh) {
        boolean artist = track == null;
        Runnable apply = () -> {
            if (artist) Tune.blockArtist(c, target, !blocked);
            else Tune.blockTrack(c, track, target, !blocked);
            SoundFx.Now now = SoundFx.now();
            if (!blocked && (artist ? target.equals(SoundFx.lead(now.artist)) : track.equals(now.track))) Tune.step(true);
            refresh.run();
        };
        if (blocked) { apply.run(); return; }
        String warning = artist ? "Spotishit will skip songs by this artist until you allow them again in Skip rules." : "Spotishit will skip this song until you allow it again in Skip rules.";
        SoundSettings.confirm(c, artist ? "Never play this artist?" : "Never play this song?", target + "\n\n" + Lang.view(warning), "Never play", apply);
    }

    static void rules(Context c, SoundSettings.Host host, String parent) {
        host.open(RULES, parent, () -> {
            LinearLayout content = host.content();
            SharedPreferences p = Tune.prefs(c);
            Runnable redo = () -> again(host, () -> rules(c, host, parent));
            SoundSettings.group(c, content, "Never play");
            int blocked = Tune.blocked(c).size();
            SoundSettings.navRow(c, content, SoundIcons.BLOCK, NEVER, blocked == 0 ? "None" : String.valueOf(blocked), () -> never(c, host));
            SoundFx.Now now = SoundFx.now();
            if (now.track != null) {
                boolean noSong = Tune.blockedTrack(c, now.track);
                String song = now.title + (now.artist.isEmpty() ? "" : " · " + now.artist);
                SoundSettings.navRow(c, content, SoundIcons.SONG, noSong ? "Allow this song again" : "Never play this song", now.title,
                        () -> changeBlock(c, now.track, song, noSong, redo));
                String lead = SoundFx.lead(now.artist);
                if (!lead.isEmpty()) {
                    boolean noArtist = Tune.blockedArtist(c, lead);
                    SoundSettings.navRow(c, content, SoundIcons.MIC, noArtist ? "Allow this artist again" : "Never play this artist", lead,
                            () -> changeBlock(c, null, lead, noArtist, redo));
                }
            }
            SoundSettings.group(c, content, "Songs you keep skipping");
            boolean auto = Tune.autoSkip(c);
            SoundSettings.switchRow(c, content, SoundIcons.NEXT, "Skip them for me", "After several early skips", auto, (b, on) -> { p.edit().putBoolean("auto_skip", on).apply(); b.post(redo); });
            if (auto) {
                int limit = Tune.skipLimit(c), at = 1;
                String[] names = new String[Tune.SKIP_COUNTS.length];
                for (int i = 0; i < names.length; i++) { names[i] = Tune.SKIP_COUNTS[i] + " skips"; if (Tune.SKIP_COUNTS[i] == limit) at = i; }
                SoundSettings.chips(c, content, names, at, i -> { p.edit().putInt("auto_skip_n", Tune.SKIP_COUNTS[i]).apply(); redo.run(); }, null);
                int count = Tune.skipped(c).size();
                SoundSettings.navRow(c, content, SoundIcons.PLAYLIST, SKIPPED, count == 0 ? "None" : String.valueOf(count), () -> skipped(c, host));
            }
            SoundSettings.group(c, content, "Same artist again after");
            int gap = p.getInt("artist_gap", 0), gapAt = 0;
            String[] gaps = new String[Tune.GAPS.length];
            for (int i = 0; i < gaps.length; i++) { gaps[i] = Tune.GAPS[i] == 0 ? "Off" : Tune.GAPS[i] + " songs"; if (Tune.GAPS[i] == gap) gapAt = i; }
            SoundSettings.chips(c, content, gaps, gapAt, i -> { p.edit().putInt("artist_gap", Tune.GAPS[i]).apply(); redo.run(); }, null);
            SoundSettings.group(c, content, "Leave out recent songs");
            int days = p.getInt("recent_days", 0), dayAt = 0;
            String[] dayNames = new String[Tune.DAYS.length];
            for (int i = 0; i < dayNames.length; i++) { dayNames[i] = Tune.DAYS[i] == 0 ? "Off" : Tune.DAYS[i] == 1 ? "Last day" : "Last " + Tune.DAYS[i] + " days"; if (Tune.DAYS[i] == days) dayAt = i; }
            SoundSettings.chips(c, content, dayNames, dayAt, i -> { p.edit().putInt("recent_days", Tune.DAYS[i]).apply(); redo.run(); }, null);
            SoundSettings.hint(c, content, "These two apply while shuffle is on.");
            int songs = Tune.count(c, "gain:") + Tune.count(c, "trim:") + Tune.count(c, "pin:");
            if (songs > 0) {
                SoundSettings.group(c, content, "Song settings");
                SoundSettings.navRow(c, content, SoundIcons.TRASH, "Clear all song settings", String.valueOf(songs), () ->
                        SoundSettings.confirm(c, "Clear all song settings?", "Every song goes back to its normal volume, full length and automatic source.", "Clear", () -> {
                            SharedPreferences.Editor e = p.edit();
                            for (String k : p.getAll().keySet()) if (k.startsWith("gain:") || k.startsWith("trim:") || k.startsWith("pin:")) e.remove(k);
                            e.apply(); SoundFx.touch(); rules(c, host, parent);
                        }));
            }
        });
    }

    static void never(Context c, SoundSettings.Host host) {
        host.open(NEVER, RULES, () -> {
            LinearLayout content = host.content();
            List<String[]> blocked = Tune.blocked(c);
            if (blocked.isEmpty()) {
                SoundSettings.status(c, content, SoundIcons.BLOCK, "Nothing blocked", "Block a song from This song in Now Playing");
                return;
            }
            SoundSettings.group(c, content, "Tap to allow again");
            for (String[] item : blocked) {
                boolean artist = item[2].equals("artist");
                SoundSettings.navRow(c, content, artist ? SoundIcons.MIC : SoundIcons.SONG, item[1].isEmpty() ? item[0].substring(5) : item[1], artist ? "Artist" : "Song", () -> {
                    Tune.prefs(c).edit().remove(item[0]).apply(); again(host, () -> never(c, host));
                });
            }
            SettingsKit.action(SettingsKit.group(content), null, "Allow everything again", SettingsKit.DANGER, () -> SoundSettings.confirm(c, "Allow everything again?", "Every blocked song and artist can play again.", "Allow", () -> {
                SharedPreferences.Editor e = Tune.prefs(c).edit();
                for (String[] item : blocked) e.remove(item[0]);
                e.apply(); never(c, host);
            }));
        });
    }

    static void skipped(Context c, SoundSettings.Host host) {
        host.open(SKIPPED, RULES, () -> {
            LinearLayout content = host.content();
            List<String[]> songs = Tune.skipped(c);
            if (songs.isEmpty()) {
                SoundSettings.status(c, content, SoundIcons.NEXT, "No songs yet", "Songs you skip early often show up here");
                return;
            }
            SoundSettings.group(c, content, "Tap to play again");
            for (String[] item : songs) {
                SoundSettings.navRow(c, content, SoundIcons.SONG, item[1], "", () -> { Tune.forgetSkips(c, item[0].substring(5)); again(host, () -> skipped(c, host)); });
            }
            SettingsKit.action(SettingsKit.group(content), null, "Forget all skips", SettingsKit.DANGER, () -> { Tune.forgetSkips(c, null); skipped(c, host); });
        });
    }

    static View iconButton(Context c, int kind, String description, boolean enabled, Runnable action) {
        ImageView view = SoundSettings.icon(c, kind, SettingsKit.TEXT, 20);
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setBackground(SettingsKit.pressRound(c));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        Lang.describe(view, description);
        view.setEnabled(enabled); view.setAlpha(enabled ? 1f : 0.25f); view.setFocusable(enabled); view.setClickable(enabled);
        if (enabled) view.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); action.run(); });
        return view;
    }

    /**
     * A row with move and hide buttons, placed in the current group like the other rows. Without an
     * [eye] action the hide button is left out and the row only moves.
     */
    static void orderRow(Context c, LinearLayout content, int icon, String title, String detail, int number, boolean off, boolean canUp, boolean canDown, Runnable up, Runnable down, Runnable eye) {
        LinearLayout row = SettingsKit.frame(c, SoundSettings.glyph(c, icon));
        row.setPaddingRelative(row.getPaddingStart(), dp(c, 4), dp(c, 4), dp(c, 4));
        if (row.getChildCount() > 0) row.getChildAt(0).setAlpha(off ? 0.4f : 1f);
        LinearLayout labels = SoundSettings.labels(c, title, detail, null);
        labels.setAlpha(off ? 0.5f : 1f);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(iconButton(c, SoundIcons.UP, "Move " + title + " up", canUp, up), new LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)));
        row.addView(iconButton(c, SoundIcons.DOWN, "Move " + title + " down", canDown, down), new LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)));
        if (eye != null) row.addView(iconButton(c, off ? SoundIcons.EYE_OFF : SoundIcons.EYE, (off ? "Show " : "Hide ") + title, true, eye), new LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)));
        Lang.describe(row, title + (eye == null ? "" : off ? ", hidden" : ", showing") + ", position " + number);
        SettingsKit.slot(content).add(row, true);
    }

    static void now(Context c, SoundSettings.Host host, String parent) {
        host.open(NOW, parent, () -> {
            LinearLayout content = host.content();
            List<String> order = NowLayout.order(c);
            List<String> cards = new ArrayList<>(order);
            cards.remove("sleep");
            Set<String> hidden = NowLayout.hiddenSet(c);
            SoundSettings.group(c, content, "Cards under the player");
            for (int i = 0; i < cards.size(); i++) {
                final int index = i;
                final String id = cards.get(i);
                int at = Controls.index(NowLayout.CARDS, id);
                boolean off = hidden.contains(id);
                orderRow(c, content, NowLayout.CARD_ICONS[at], NowLayout.CARD_NAMES[at], off ? "Hidden" : "", i + 1, off, i > 0, i < cards.size() - 1,
                        () -> { Collections.swap(order, order.indexOf(id), order.indexOf(cards.get(index - 1))); NowLayout.setOrder(c, order); again(host, () -> now(c, host, parent)); },
                        () -> { Collections.swap(order, order.indexOf(id), order.indexOf(cards.get(index + 1))); NowLayout.setOrder(c, order); again(host, () -> now(c, host, parent)); },
                        () -> { NowLayout.setHidden(c, id, !off); again(host, () -> now(c, host, parent)); });
            }
            SoundSettings.group(c, content, "Parts of the player");
            for (int i = 0; i < NowLayout.PARTS.length; i++) {
                final String id = NowLayout.PARTS[i];
                SoundSettings.switchRow(c, content, NowLayout.PART_ICONS[i], NowLayout.PART_NAMES[i], "", NowLayout.partOn(c, id), (b, on) -> NowLayout.setPartOn(c, id, on));
            }
            SettingsKit.action(SettingsKit.group(content), null, "Reset Now Playing layout", SettingsKit.DANGER, () ->
                    SoundSettings.confirm(c, "Reset Now Playing layout?", "Now Playing goes back to its usual parts in the usual order.", "Reset", () -> { NowLayout.reset(c); now(c, host, parent); }));
        });
    }

    static final String REPLAY = "Replay";

    /**
     * Replay: the artist genre lookups (only when the build carries a Last.fm application key) and
     * a way to remove the recorded months. [open] shows Replay itself, which also opens from the
     * profile sidebar.
     */
    static void replay(Context c, SoundSettings.Host host, String parent, Runnable open) {
        host.open(REPLAY, parent, () -> {
            LinearLayout content = host.content();
            Runnable redo = () -> again(host, () -> replay(c, host, parent, open));
            int months = com.music.spotui.replay.stats.ListeningStats.monthCount();
            SoundSettings.navRow(c, content, SoundIcons.PLAY, "Open Replay", months == 0 ? "" : months == 1 ? "1 month" : months + " months", open);
            if (com.music.spotui.replay.stats.ArtistFacts.genresSupported()) {
                SoundSettings.switchRow(c, content, SoundIcons.STAR, "Artist genres", "Sends artist names to Last.fm",
                        com.music.spotui.replay.stats.ArtistFacts.INSTANCE.getGenresEnabled(),
                        (b, value) -> { com.music.spotui.replay.stats.ArtistFacts.setGenresEnabled(c, value); b.post(redo); });
            }
            SoundSettings.hint(c, content, "A song counts after half of it, or four minutes, has played.");
            SettingsKit.action(SettingsKit.group(content), null, "Clear Replay history", SettingsKit.DANGER, () ->
                    SoundSettings.confirm(c, "Clear Replay history?", "Every song, artist and minute Replay counted on this phone is removed. Your listening history list is kept.", "Clear", () -> {
                        com.music.spotui.replay.stats.ListeningStats.clear();
                        redo.run();
                    }));
        });
    }

    static void choose(Context c, SoundSettings.Host host, String parent, String heading, String[] values, String[] names, int[] icons, int selected, SoundSettings.Pick pick) {
        host.open(CHOOSE, parent, () -> {
            LinearLayout content = host.content();
            SoundSettings.group(c, content, heading);
            for (int i = 0; i < names.length; i++) {
                if ("sleep".equals(values[i])) continue;
                final int index = i;
                SoundSettings.radioRow(c, content, icons[i], names[i], "", selected == i, true, () -> pick.pick(index));
            }
        });
    }

    static void gestures(Context c, SoundSettings.Host host, String parent) {
        host.open(GESTURES, parent, () -> {
            LinearLayout content = host.content();
            String[] groups = {"Now Playing cover", "Mini player", "Headset or earbud button"};
            int[] starts = {0, 4, 6, Controls.GESTURES.length};
            for (int g = 0; g < 3; g++) {
                SoundSettings.group(c, content, groups[g]);
                for (int i = starts[g]; i < starts[g + 1]; i++) {
                    final String gesture = Controls.GESTURES[i];
                    final String name = Controls.GESTURE_NAMES[i];
                    String action = Controls.action(c, gesture);
                    SoundSettings.navRow(c, content, GESTURE_ICONS[i], name, "sleep".equals(action) ? "Custom" : Controls.actionName(action), () ->
                            choose(c, host, GESTURES, name, Controls.ACTIONS, Controls.ACTION_NAMES, ACTION_ICONS, Controls.index(Controls.ACTIONS, action), at -> { Controls.setAction(c, gesture, Controls.ACTIONS[at]); gestures(c, host, parent); }));
                }
                if (g == 2) SoundSettings.hint(c, content, "Many earbuds send double and triple taps as Next and Previous.");
            }
            SoundSettings.group(c, content, "Notification and lock screen");
            String[] slotNames = {"Left button", "Right button"};
            for (int slot = 0; slot < 2; slot++) {
                final int which = slot;
                String value = Controls.button(c, slot);
                int at = Controls.index(Controls.BUTTONS, value);
                SoundSettings.navRow(c, content, "sleep".equals(value) ? SoundIcons.BELL : BUTTON_ICONS[at], slotNames[slot], "sleep".equals(value) ? "Custom" : Controls.BUTTON_NAMES[at], () ->
                        choose(c, host, GESTURES, slotNames[which], Controls.BUTTONS, Controls.BUTTON_NAMES, BUTTON_ICONS, at, pick -> { Controls.setButton(c, which, Controls.BUTTONS[pick]); gestures(c, host, parent); }));
            }
            SoundSettings.hint(c, content, "Shown next to Previous, Play and Next.");
            SettingsKit.action(SettingsKit.group(content), null, "Reset gestures and buttons", SettingsKit.DANGER, () -> { Controls.reset(c); gestures(c, host, parent); SoundSettings.toast(c, "Controls reset"); });
        });
    }

    static void navigation(Context c, SoundSettings.Host host, String parent) {
        host.open(NAVIGATION, parent, () -> {
            LinearLayout content = host.content();
            List<String> tabs = Controls.tabNames(c);
            SoundSettings.group(c, content, "Tabs in the bar");
            for (int i = 0; i < tabs.size(); i++) {
                final int index = i;
                final String id = tabs.get(i);
                int at = Controls.index(Controls.TABS, id);
                orderRow(c, content, TAB_ICONS[at], Controls.TAB_NAMES[at], "", i + 1, false, i > 0, i < tabs.size() - 1,
                        () -> { List<String> next = new ArrayList<>(tabs); Collections.swap(next, index, index - 1); Controls.setTabs(c, next); again(host, () -> navigation(c, host, parent)); },
                        () -> { List<String> next = new ArrayList<>(tabs); Collections.swap(next, index, index + 1); Controls.setTabs(c, next); again(host, () -> navigation(c, host, parent)); },
                        () -> {
                            if (tabs.size() <= 2) { SoundSettings.toast(c, "Keep at least 2 tabs"); return; }
                            List<String> next = new ArrayList<>(tabs); next.remove(id); Controls.setTabs(c, next); again(host, () -> navigation(c, host, parent));
                        });
            }
            List<String> spare = new ArrayList<>();
            for (String id : Controls.TABS) if (!tabs.contains(id)) spare.add(id);
            if (!spare.isEmpty()) {
                SoundSettings.group(c, content, "Add a tab");
                for (String id : spare) {
                    int at = Controls.index(Controls.TABS, id);
                    SoundSettings.navRow(c, content, TAB_ICONS[at], Controls.TAB_NAMES[at], tabs.size() >= 5 ? "Bar full" : "Add", () -> {
                        if (tabs.size() >= 5) { SoundSettings.toast(c, "The bar holds up to 5 tabs"); return; }
                        List<String> next = new ArrayList<>(tabs); next.add(id); Controls.setTabs(c, next); again(host, () -> navigation(c, host, parent));
                    });
                }
            }
            SoundSettings.group(c, content, "Open Spotishit on");
            String start = Controls.startTab(c);
            for (String id : tabs) {
                int at = Controls.index(Controls.TABS, id);
                SoundSettings.radioRow(c, content, TAB_ICONS[at], Controls.TAB_NAMES[at], "", start.equals(id), true, () -> {
                    Controls.prefs(c).edit().putString("start", id).apply(); again(host, () -> navigation(c, host, parent));
                });
            }
            SoundSettings.hint(c, content, "Tabs and the start page change after a restart.");
            SettingsKit.Group apply = SettingsKit.group(content);
            SettingsKit.action(apply, null, "Restart Spotishit now", SettingsKit.ACCENT, () -> SoundSettings.recreate(c));
            SettingsKit.action(apply, null, "Reset navigation", SettingsKit.DANGER, () -> { Controls.prefs(c).edit().remove("tabs").remove("start").apply(); navigation(c, host, parent); });
        });
    }

    /** The Automatic backup rows: a file chosen once, written again by a daily job. */
    static void autoBackup(Context c, SoundSettings.Host host, String parent, LinearLayout content) {
        SoundSettings.group(c, content, "Automatic backup");
        TextView status;
        if (!AutoBackup.enabled(c)) {
            status = SoundSettings.navRow(c, content, SoundIcons.CLOUD, "Back up automatically", "Off", () -> Backup.chooseAuto(c));
        } else {
            status = SoundSettings.navRow(c, content, SoundIcons.CLOUD, "Back up now", AutoBackup.status(c), () -> AutoBackup.runNow(c, true));
            SoundSettings.navRow(c, content, SoundIcons.SAVE, "Backup file", AutoBackup.place(c), () -> Backup.chooseAuto(c));
            SettingsKit.action(content, null, "Stop automatic backups", SettingsKit.DANGER, () -> SoundSettings.confirm(c, "Stop automatic backups?", "Spotishit stops updating the backup file. The file itself is not deleted.", "Stop", () -> AutoBackup.stop(c)));
        }
        SoundSettings.hint(c, content, "Saved once a day when something changed. Pick Google Drive in the file picker to keep it there.");
        AutoBackup.listen(() -> {
            if (!status.isAttachedToWindow()) return;
            again(host, () -> backup(c, host, parent));
        });
    }

    /** Lists what a backup holds, in a dialog, so the page itself stays short. */
    static void included(Context c) {
        StringBuilder list = new StringBuilder();
        for (String name : Backup.FILE_NAMES) list.append("• ").append(Lang.t(name)).append('\n');
        list.append("• ").append(Lang.t("Lyrics look")).append('\n').append("• ").append(Lang.t("Crossfade"));
        Lang.positive(Lang.title(new android.app.AlertDialog.Builder(c), "What is included"), "OK", null).setMessage(list).show();
    }

    static void backup(Context c, SoundSettings.Host host, String parent) {
        host.open(BACKUP, parent, () -> {
            LinearLayout content = host.content();
            autoBackup(c, host, parent, content);
            SoundSettings.group(c, content, "As a file");
            SoundSettings.navRow(c, content, SoundIcons.DOWNLOAD, "Save settings to a file", "", () -> Backup.open(c, true));
            SoundSettings.navRow(c, content, SoundIcons.UPLOAD, "Restore from a file", "", () -> SoundSettings.confirm(c, "Restore from a file?", "Your current settings are replaced by the ones in the backup.", "Choose file", () -> Backup.open(c, false)));
            SoundSettings.group(c, content, "As a code");
            SoundSettings.navRow(c, content, SoundIcons.COPY, "Copy settings as a code", "", () -> Backup.copy(c));
            SoundSettings.navRow(c, content, SoundIcons.PASTE, "Paste a settings code", "", () -> {
                String text = Backup.clipboard(c);
                String json;
                try { json = Backup.decode(text); new org.json.JSONObject(json).getJSONObject("files"); } catch (Throwable error) { SoundSettings.toast(c, "Copy a Spotishit settings code first"); return; }
                final String data = json;
                SoundSettings.confirm(c, "Use these settings?", "Your current settings are replaced by the ones in the code.", "Use them", () -> {
                    try { Backup.restore(c, data); SoundSettings.toast(c, "Settings restored"); SoundSettings.recreate(c); } catch (Throwable error) { SoundSettings.toast(c, "That code didn't work"); }
                });
            });
            SettingsKit.Group about = SettingsKit.group(content);
            SoundSettings.navRow(c, about, SoundIcons.INFO, "What is included", String.valueOf(Backup.FILE_NAMES.length + 2), () -> included(c));
            SoundSettings.hint(c, content, "Accounts, downloads and listening history are never included.");
        });
    }
}
