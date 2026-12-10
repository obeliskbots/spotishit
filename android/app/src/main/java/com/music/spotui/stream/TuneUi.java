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
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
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
    static final String EFFECTS = "Sound effects", SLEEP = "Sleep timer", RULES = "Skip rules", NEVER = "Never play list", SKIPPED = "Skipped automatically", SOURCES = "Playback sources",
            NOW = "Now Playing layout", LYRICS = "Lyrics", GESTURES = "Gestures and buttons", NAVIGATION = "Navigation", BACKUP = "Backup and restore", CHOOSE = "Choose an action";
    static final int[] ACTION_ICONS = {SoundIcons.CLOSE, SoundIcons.PLAY, SoundIcons.NEXT, SoundIcons.PREVIOUS, SoundIcons.RESET, SoundIcons.REWIND, SoundIcons.FORWARD, SoundIcons.HEART, SoundIcons.SHUFFLE, SoundIcons.MOON, SoundIcons.SPARK};
    static final int[] GESTURE_ICONS = {SoundIcons.LEFT, SoundIcons.RIGHT, SoundIcons.TAP, SoundIcons.HOLD, SoundIcons.LEFT, SoundIcons.RIGHT, SoundIcons.HEADPHONES, SoundIcons.HEADPHONES, SoundIcons.HEADPHONES, SoundIcons.NEXT, SoundIcons.PREVIOUS};
    static final int[] BUTTON_ICONS = {SoundIcons.SHUFFLE, SoundIcons.HEART, SoundIcons.SPARK, SoundIcons.MOON, SoundIcons.WAVE, SoundIcons.REWIND, SoundIcons.FORWARD, SoundIcons.CLOSE};
    static final int[] TAB_ICONS = {SoundIcons.HOME, SoundIcons.SEARCH, SoundIcons.LIBRARY, SoundIcons.HEART, SoundIcons.DOWNLOAD, SoundIcons.HISTORY, SoundIcons.GEAR};
    static final int[] SOURCE_ICONS = {SoundIcons.SOUND, SoundIcons.SONG, SoundIcons.WAVE};
    static final String[] SIZE_NAMES = {"Small", "Normal", "Large", "Extra large", "Huge"};
    static final int[] SIZE_VALUES = {75, 100, 120, 140, 165};
    static final String[] ALIGN_NAMES = {"Left", "Centre", "Right"};
    static final String[] SPACING_NAMES = {"Tight", "Normal", "Roomy"};
    static final String[] DIM_NAMES = {"Faint", "Normal", "Bright"};

    private TuneUi() { }

    static int dp(Context c, float v) { return SoundSettings.dp(c, v); }

    static void again(SoundSettings.Host host, Runnable page) {
        View scroller = (View) host.content().getParent();
        int y = scroller.getScrollY();
        page.run();
        scroller.post(() -> scroller.scrollTo(0, y));
    }

    static String effectsSummary(Context c) { return SoundFx.fxOn(c) ? "On · " + SoundFx.fxScene(c) : "Slowed + reverb, Nightcore, Night mode and more"; }

    static String sleepSummary(Context c) {
        return Tune.sleepMode == Tune.SLEEP_TIMER ? "Music stops in " + Tune.clock(Tune.sleepLeft()) : Tune.sleepMode == Tune.SLEEP_SONG ? "Music stops when this song ends" : "Stop the music after a while";
    }

    static String rulesSummary(Context c) {
        int blocked = Tune.blocked(c).size();
        SharedPreferences p = Tune.prefs(c);
        boolean rules = Tune.autoSkip(c) || p.getInt("artist_gap", 0) > 0 || p.getInt("recent_days", 0) > 0;
        if (blocked == 0 && !rules) return "Never play list and smarter shuffle";
        return (blocked > 0 ? blocked + " never played" : "Never play list") + (rules ? " · Rules on" : "");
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

    /** Hint for a sources row: the shipped hint for Monochrome and Direct, a plugin hint otherwise. */
    static String sourceHint(PluginRoutes.SourceRow row) {
        int i = sourceIndex(row.getKind());
        if (i >= 0) return Tune.SOURCE_HINTS[i];
        return row.getKind().startsWith("orpheon.") ? "Orpheon extension" : "Source from an installed plugin";
    }

    /** Summary for the Providers row: the Playback sources in order, then the Web player. */
    static String providersSummary(Context c) {
        StringBuilder names = new StringBuilder();
        for (PluginRoutes.SourceRow row : sourceRows(c)) {
            if (names.length() > 0) names.append(" · ");
            names.append(sourceName(row));
        }
        if (names.length() > 0) names.append(" · ");
        return names.append("Web player").toString();
    }

    static String sourcesSummary(Context c) {
        int off = 0;
        for (PluginRoutes.SourceRow row : sourceRows(c)) {
            if (!Tune.sourceEnabled(c, true, row.getKind())) off++;
            if (!Tune.sourceEnabled(c, false, row.getKind())) off++;
        }
        return off == 0 ? "Choose where your music comes from" : off + " turned off";
    }

    static String lyricsSummary(Context c) {
        SharedPreferences p = c.getSharedPreferences("settings_prefs", 0);
        return sizeName(p.getInt("spicy_lyrics_size", 100)) + " text · " + ALIGN_NAMES[Math.max(0, Math.min(2, p.getInt("spicy_lyrics_align", 0)))];
    }

    static String sizeName(int value) { for (int i = 0; i < SIZE_VALUES.length; i++) if (SIZE_VALUES[i] == value) return SIZE_NAMES[i]; return value + "%"; }

    static String navigationSummary(Context c) {
        List<String> tabs = Controls.tabNames(c);
        List<String> names = new ArrayList<>();
        for (String t : tabs) names.add(Controls.TAB_NAMES[Controls.index(Controls.TABS, t)]);
        return android.text.TextUtils.join(" · ", names);
    }

    static String percent(float v) { return Math.round(v * 100) + "%"; }

    static void effects(Context c, SoundSettings.Host host, String parent) {
        host.open(EFFECTS, parent, () -> {
            LinearLayout content = host.content();
            boolean on = SoundFx.fxOn(c);
            float[] values = SoundFx.fxValues(c);
            String scene = SoundFx.sceneFor(values);
            int at = SoundFx.sceneIndex(scene);
            SoundSettings.hero(c, content, SoundIcons.SPARK, on ? "Playing with " + scene : "Change the whole feel", on ? (at >= 0 ? SoundFx.SCENE_HINTS[at] : "Your own mix of effects") : "Pick an effect below. One tap turns it on, and you hear it right away.");
            SoundSettings.switchRow(c, content, SoundIcons.SPARK, "Sound effects", on ? "On" : "Off", on, (b, checked) -> { SoundFx.setFx(c, checked, values); Controls.refreshButtons(); again(host, () -> effects(c, host, parent)); });
            SoundSettings.group(c, content, "Pick an effect");
            for (int i = 0; i < SoundFx.SCENES.length; i++) {
                final int pick = i;
                SoundSettings.radioRow(c, content, NowLayout.SCENE_ICONS[i], SoundFx.SCENES[i], SoundFx.SCENE_HINTS[i], on && at == i, true, () -> {
                    SoundFx.setFx(c, true, SoundFx.SCENE_VALUES[pick]); Controls.refreshButtons(); again(host, () -> effects(c, host, parent));
                });
            }
            SoundSettings.group(c, content, "Make your own");
            SoundSettings.hint(c, content, "Move any slider to build your own effect. It starts from the effect you picked.");
            Runnable save = () -> { SoundFx.setFx(c, true, values); Controls.refreshButtons(); };
            knob(c, content, SoundIcons.HALL, "Echo", values, SoundFx.REVERB, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.HOME, "Room size", values, SoundFx.ROOM, 0f, 1f, 20, v -> percent(v), save);
            knob(c, content, SoundIcons.MOON, "Night mode", values, SoundFx.COMPRESS, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.BALANCE, "Stereo width", values, SoundFx.WIDTH, -1f, 1f, 40, v -> v == 0 ? "Normal" : v < 0 ? "Narrower " + percent(-v) : "Wider " + percent(v), save);
            knob(c, content, SoundIcons.SPEAKER, "Speakers in a room", values, SoundFx.CROSSFEED, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.SPIN, "Circling speed", values, SoundFx.PAN, 0f, 0.5f, 25, v -> v == 0 ? "Off" : String.format(Locale.ROOT, "%.0f s per lap", 1 / v), save);
            knob(c, content, SoundIcons.MIC, "Vocal remover", values, SoundFx.VOCAL, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.BASS, "Extra bass", values, SoundFx.BASS, 0f, 12f, 24, v -> v == 0 ? "Off" : String.format(Locale.ROOT, "+%.1f dB", v), save);
            knob(c, content, SoundIcons.WAVE, "Warmth", values, SoundFx.DRIVE, 0f, 1f, 20, v -> v == 0 ? "Off" : percent(v), save);
            knob(c, content, SoundIcons.WATER, "Muffle", values, SoundFx.LOWPASS, 0f, 1f, 20, v -> v == 0 ? "Off" : Math.round(cutoff(v, false)) + " Hz", save, true, false);
            knob(c, content, SoundIcons.RADIO, "Thin out the bass", values, SoundFx.HIGHPASS, 0f, 1f, 20, v -> v == 0 ? "Off" : Math.round(cutoff(v, true)) + " Hz", save, false, true);
            SoundSettings.group(c, content, "Start fresh");
            SoundSettings.navRow(c, content, SoundIcons.RESET, "Turn effects off", "Back to the normal sound", () -> { SoundFx.setFx(c, false, SoundFx.SCENE_VALUES[0]); Controls.refreshButtons(); effects(c, host, parent); SoundSettings.toast(c, "Sound effects off"); });
            SoundSettings.hint(c, content, "Effects that change speed take over from your saved speeds while they are on. The Web player is not affected.");
        });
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

    static void sleep(Context c, SoundSettings.Host host, String parent) {
        host.open(SLEEP, parent, () -> {
            LinearLayout content = host.content();
            int mode = Tune.sleepMode;
            TextView[] hero = SoundSettings.hero(c, content, SoundIcons.MOON, mode == Tune.SLEEP_OFF ? "Fall asleep to music" : "Sleep timer is on", sleepSummary(c));
            if (mode != Tune.SLEEP_OFF) {
                View card = (View) hero[0].getParent().getParent().getParent();
                card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    final Runnable tick = new Runnable() { public void run() {
                        if (!card.isAttachedToWindow()) return;
                        if (Tune.sleepMode == Tune.SLEEP_OFF) { sleep(c, host, parent); return; }
                        Lang.setText(hero[1], sleepSummary(c)); card.postDelayed(this, 1000);
                    }};
                    public void onViewAttachedToWindow(View v) { card.postDelayed(tick, 1000); }
                    public void onViewDetachedFromWindow(View v) { card.removeCallbacks(tick); }
                });
                SoundSettings.navRow(c, content, SoundIcons.CLOSE, "Turn off the sleep timer", "Keep the music playing", () -> { Tune.sleep(c, Tune.SLEEP_OFF, 0); Controls.refreshButtons(); sleep(c, host, parent); });
                if (mode == Tune.SLEEP_TIMER) SoundSettings.navRow(c, content, SoundIcons.PLUS, "Add 5 minutes", "Listen a little longer", () -> { Tune.sleepAdd(5); again(host, () -> sleep(c, host, parent)); });
            }
            SoundSettings.group(c, content, "Stop the music after");
            for (int minutes : new int[] {5, 10, 15, 30, 45, 60, 90, 120}) {
                final int pick = minutes;
                SoundSettings.navRow(c, content, SoundIcons.TIMER, minutes + " minutes", "", () -> { Tune.sleep(c, Tune.SLEEP_TIMER, pick); Controls.refreshButtons(); sleep(c, host, parent); SoundSettings.toast(c, "Sleep timer: " + pick + " minutes"); });
            }
            SoundSettings.navRow(c, content, SoundIcons.SONG, "The end of this song", "Stops when the current song finishes", () -> { Tune.sleep(c, Tune.SLEEP_SONG, 0); Controls.refreshButtons(); sleep(c, host, parent); SoundSettings.toast(c, "Music stops when this song ends"); });
            SoundSettings.group(c, content, "Fade out");
            int fade = Tune.fadeSeconds(c), at = 2;
            String[] names = new String[Tune.FADES.length];
            for (int i = 0; i < names.length; i++) { names[i] = Tune.FADES[i] == 0 ? "No fade" : Tune.FADES[i] + " seconds"; if (Tune.FADES[i] == fade) at = i; }
            SoundSettings.chips(c, content, names, at, i -> { Tune.prefs(c).edit().putInt("sleep_fade", Tune.FADES[i]).apply(); again(host, () -> sleep(c, host, parent)); }, null);
            SoundSettings.hint(c, content, "The music gets quieter before it stops, so it doesn't wake you. You can also start the timer from the Sleep timer card in Now Playing.");
        });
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
            SoundSettings.hero(c, content, SoundIcons.BLOCK, "Hear less of what you skip", "Block songs and artists, skip songs you never finish, and make shuffle feel fresher.");
            SoundSettings.group(c, content, "Never play");
            int blocked = Tune.blocked(c).size();
            SoundSettings.navRow(c, content, SoundIcons.BLOCK, NEVER, blocked == 0 ? "Nothing blocked yet" : blocked + (blocked == 1 ? " song or artist" : " songs and artists"), () -> never(c, host));
            SoundFx.Now now = SoundFx.now();
            if (now.track != null) {
                boolean noSong = Tune.blockedTrack(c, now.track);
                String song = now.title + (now.artist.isEmpty() ? "" : " · " + now.artist);
                SoundSettings.navRow(c, content, SoundIcons.SONG, noSong ? "Allow this song again" : "Never play this song", song,
                        () -> changeBlock(c, now.track, song, noSong, () -> again(host, () -> rules(c, host, parent))));
                String lead = SoundFx.lead(now.artist);
                if (!lead.isEmpty()) {
                    boolean noArtist = Tune.blockedArtist(c, lead);
                    SoundSettings.navRow(c, content, SoundIcons.MIC, noArtist ? "Allow this artist again" : "Never play this artist", lead,
                            () -> changeBlock(c, null, lead, noArtist, () -> again(host, () -> rules(c, host, parent))));
                }
            }
            SoundSettings.group(c, content, "Songs you keep skipping");
            boolean auto = Tune.autoSkip(c);
            SoundSettings.switchRow(c, content, SoundIcons.NEXT, "Skip them for me", "When you skip a song early several times, Spotishit skips it by itself", auto, (b, on) -> { p.edit().putBoolean("auto_skip", on).apply(); again(host, () -> rules(c, host, parent)); });
            if (auto) {
                int limit = Tune.skipLimit(c), at = 1;
                String[] names = new String[Tune.SKIP_COUNTS.length];
                for (int i = 0; i < names.length; i++) { names[i] = "After " + Tune.SKIP_COUNTS[i] + " skips"; if (Tune.SKIP_COUNTS[i] == limit) at = i; }
                SoundSettings.chips(c, content, names, at, i -> { p.edit().putInt("auto_skip_n", Tune.SKIP_COUNTS[i]).apply(); again(host, () -> rules(c, host, parent)); }, null);
                int count = Tune.skipped(c).size();
                SoundSettings.navRow(c, content, SoundIcons.PLAYLIST, SKIPPED, count == 0 ? "No songs yet" : count + (count == 1 ? " song" : " songs") + " · Tap to review", () -> skipped(c, host));
            }
            SoundSettings.group(c, content, "Fresher shuffle");
            TextView gapLabel = SoundSettings.label(c, "Wait before playing the same artist again", 14, 0, SoundSettings.text()); gapLabel.setPadding(dp(c, 20), dp(c, 4), dp(c, 20), dp(c, 6)); content.addView(gapLabel);
            int gap = p.getInt("artist_gap", 0), gapAt = 0;
            String[] gaps = new String[Tune.GAPS.length];
            for (int i = 0; i < gaps.length; i++) { gaps[i] = Tune.GAPS[i] == 0 ? "Off" : Tune.GAPS[i] + " songs"; if (Tune.GAPS[i] == gap) gapAt = i; }
            SoundSettings.chips(c, content, gaps, gapAt, i -> { p.edit().putInt("artist_gap", Tune.GAPS[i]).apply(); again(host, () -> rules(c, host, parent)); }, null);
            TextView dayLabel = SoundSettings.label(c, "Leave out songs you heard recently", 14, 0, SoundSettings.text()); dayLabel.setPadding(dp(c, 20), dp(c, 10), dp(c, 20), dp(c, 6)); content.addView(dayLabel);
            int days = p.getInt("recent_days", 0), dayAt = 0;
            String[] dayNames = new String[Tune.DAYS.length];
            for (int i = 0; i < dayNames.length; i++) { dayNames[i] = Tune.DAYS[i] == 0 ? "Off" : Tune.DAYS[i] == 1 ? "Last day" : "Last " + Tune.DAYS[i] + " days"; if (Tune.DAYS[i] == days) dayAt = i; }
            SoundSettings.chips(c, content, dayNames, dayAt, i -> { p.edit().putInt("recent_days", Tune.DAYS[i]).apply(); again(host, () -> rules(c, host, parent)); }, null);
            SoundSettings.hint(c, content, "Fresher shuffle only applies while shuffle is on. Blocked songs and artists are always skipped.");
            int songs = Tune.count(c, "gain:") + Tune.count(c, "trim:") + Tune.count(c, "pin:");
            if (songs > 0) {
                SoundSettings.group(c, content, "Song settings");
                SoundSettings.navRow(c, content, SoundIcons.TRASH, "Clear all song settings", songs + " saved volume, start, end or source choices", () ->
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
                SoundSettings.hero(c, content, SoundIcons.BLOCK, "Nothing blocked yet", "Open Now Playing, scroll to the This song card and tap a button under Never play.");
                return;
            }
            SoundSettings.hint(c, content, "Tap a song or artist to allow it again.");
            for (String[] item : blocked) {
                boolean artist = item[2].equals("artist");
                SoundSettings.navRow(c, content, artist ? SoundIcons.MIC : SoundIcons.SONG, item[1].isEmpty() ? item[0].substring(5) : item[1], artist ? "Artist · Tap to allow again" : "Song · Tap to allow again", () -> {
                    Tune.prefs(c).edit().remove(item[0]).apply(); again(host, () -> never(c, host));
                });
            }
            SoundSettings.navRow(c, content, SoundIcons.TRASH, "Allow everything again", "Empties the Never play list", () -> SoundSettings.confirm(c, "Allow everything again?", "Every blocked song and artist can play again.", "Allow", () -> {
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
                SoundSettings.hero(c, content, SoundIcons.NEXT, "No songs yet", "Songs you skip early enough times show up here.");
                return;
            }
            SoundSettings.hint(c, content, "These songs are skipped for you. Tap one to let it play again.");
            for (String[] item : songs) {
                SoundSettings.navRow(c, content, SoundIcons.SONG, item[1], "Tap to play it again", () -> { Tune.forgetSkips(c, item[0].substring(5)); again(host, () -> skipped(c, host)); });
            }
            SoundSettings.navRow(c, content, SoundIcons.TRASH, "Forget all skips", "Every song gets a fresh start", () -> { Tune.forgetSkips(c, null); skipped(c, host); });
        });
    }

    static void sources(Context c, SoundSettings.Host host, String parent) {
        host.open(SOURCES, parent, () -> {
            LinearLayout content = host.content();
            SharedPreferences p = Tune.prefs(c);
            boolean wifi = Tune.wifi(c);
            List<PluginRoutes.SourceRow> rows = sourceRows(c);
            SoundSettings.hero(c, content, wifi ? SoundIcons.WIFI : SoundIcons.CELL, wifi ? "You are on Wi-Fi" : "You are on mobile data", "Spotishit plays through the Playback order set under Plugins, then the Web player. Turn a source off to skip it.");
            for (int net = 0; net < 2; net++) {
                final boolean onWifi = net == 0;
                SoundSettings.group(c, content, onWifi ? "On Wi-Fi" : "On mobile data");
                for (PluginRoutes.SourceRow row : rows) {
                    final String key = Tune.sourceKey(onWifi, row.getKind());
                    SoundSettings.switchRow(c, content, sourceIcon(row.getKind()), sourceName(row), sourceHint(row), Tune.sourceEnabled(c, onWifi, row.getKind()), (b, on) -> p.edit().putBoolean(key, on).apply());
                }
            }
            SoundSettings.navRow(c, content, SoundIcons.CLOUD, "Playback and download order", "Install, approve and order source plugins", () -> PluginsActivity.open(c, PluginsActivity.ROUTE_ORDER));
            SoundSettings.group(c, content, "One song at a time");
            int pins = Tune.count(c, "pin:");
            SoundSettings.hint(c, content, "To choose the source for a single song, open Now Playing and use Play this song from on the This song card." + (pins > 0 ? " " + pins + (pins == 1 ? " song has" : " songs have") + " their own source." : ""));
            SoundSettings.navRow(c, content, SoundIcons.RESET, "Use every source", "Turns all sources back on", () -> {
                SharedPreferences.Editor e = p.edit();
                for (PluginRoutes.SourceRow row : rows) e.remove(Tune.sourceKey(true, row.getKind())).remove(Tune.sourceKey(false, row.getKind()));
                e.apply(); sources(c, host, parent);
            });
            SoundSettings.hint(c, content, "Changes apply to the next song. Each source plays only at the Media quality tiers its plugin offers.");
        });
    }

    static View iconButton(Context c, int kind, String description, boolean enabled, Runnable action) {
        ImageView view = SoundSettings.icon(c, kind, SoundSettings.text(), 22);
        GradientDrawable mask = new GradientDrawable(); mask.setShape(GradientDrawable.OVAL); mask.setColor(-1);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff), null, mask));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        Lang.describe(view, description);
        view.setEnabled(enabled); view.setAlpha(enabled ? 1f : 0.25f); view.setFocusable(enabled); view.setClickable(enabled);
        if (enabled) view.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); action.run(); });
        return view;
    }

    static void orderRow(Context c, LinearLayout content, int icon, String title, String detail, int number, boolean off, boolean canUp, boolean canDown, Runnable up, Runnable down, Runnable eye) {
        LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 12), dp(c, 6), dp(c, 8), dp(c, 6)); row.setMinimumHeight(dp(c, 64));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(c, 28), dp(c, 28)); ip.leftMargin = dp(c, 8); ip.rightMargin = dp(c, 14);
        ImageView mark = SoundSettings.icon(c, icon, off ? SoundSettings.muted() : SoundSettings.brand(), 24);
        row.addView(mark, ip);
        LinearLayout labels = SoundSettings.labels(c, title, detail, null);
        labels.setAlpha(off ? 0.55f : 1f);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44));
        row.addView(iconButton(c, SoundIcons.UP, "Move " + title + " up", canUp, up), size);
        row.addView(iconButton(c, SoundIcons.DOWN, "Move " + title + " down", canDown, down), new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
        row.addView(iconButton(c, off ? SoundIcons.EYE_OFF : SoundIcons.EYE, (off ? "Show " : "Hide ") + title, true, eye), new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
        Lang.describe(row, title + (off ? ", hidden" : ", showing") + ", position " + number);
        content.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    static void now(Context c, SoundSettings.Host host, String parent) {
        host.open(NOW, parent, () -> {
            LinearLayout content = host.content();
            SoundSettings.hero(c, content, SoundIcons.CARDS, "Make Now Playing yours", "Reorder or hide parts of Now Playing");
            SoundSettings.group(c, content, "Cards under the player");
            List<String> order = NowLayout.order(c);
            List<String> cards = new ArrayList<>(order);
            cards.remove("sleep");
            Set<String> hidden = NowLayout.hiddenSet(c);
            int showing = 0;
            for (String id : cards) if (!hidden.contains(id)) showing++;
            SoundSettings.hint(c, content, showing + " of " + cards.size() + " cards on. Use the arrows to move a card, and the eye to hide it.");
            for (int i = 0; i < cards.size(); i++) {
                final int index = i;
                final String id = cards.get(i);
                int at = Controls.index(NowLayout.CARDS, id);
                boolean off = hidden.contains(id);
                orderRow(c, content, NowLayout.CARD_ICONS[at], NowLayout.CARD_NAMES[at], off ? "Hidden" : NowLayout.CARD_HINTS[at], i + 1, off, i > 0, i < cards.size() - 1,
                        () -> { Collections.swap(order, order.indexOf(id), order.indexOf(cards.get(index - 1))); NowLayout.setOrder(c, order); again(host, () -> now(c, host, parent)); },
                        () -> { Collections.swap(order, order.indexOf(id), order.indexOf(cards.get(index + 1))); NowLayout.setOrder(c, order); again(host, () -> now(c, host, parent)); },
                        () -> { NowLayout.setHidden(c, id, !off); again(host, () -> now(c, host, parent)); });
            }
            SoundSettings.group(c, content, "Parts of the player");
            for (int i = 0; i < NowLayout.PARTS.length; i++) {
                final String id = NowLayout.PARTS[i];
                SoundSettings.switchRow(c, content, NowLayout.PART_ICONS[i], NowLayout.PART_NAMES[i], NowLayout.PART_HINTS[i], !hidden.contains(id), (b, on) -> NowLayout.setHidden(c, id, !on));
            }
            SoundSettings.group(c, content, "Start fresh");
            SoundSettings.navRow(c, content, SoundIcons.RESET, "Reset Now Playing layout", "Every card and part showing, in the usual order", () ->
                    SoundSettings.confirm(c, "Reset Now Playing layout?", "Now Playing goes back to showing everything in the usual order.", "Reset", () -> { NowLayout.reset(c); now(c, host, parent); }));
        });
    }

    static void lyrics(Context c, SoundSettings.Host host, String parent) {
        host.open(LYRICS, parent, () -> {
            LinearLayout content = host.content();
            SharedPreferences p = c.getSharedPreferences("settings_prefs", 0);
            int size = p.getInt("spicy_lyrics_size", 100), align = Math.max(0, Math.min(2, p.getInt("spicy_lyrics_align", 0))), spacing = Math.max(0, Math.min(2, p.getInt("spicy_lyrics_spacing", 1))), dim = Math.max(0, Math.min(2, p.getInt("spicy_lyrics_dim", 1)));
            boolean bold = p.getBoolean("spicy_lyrics_bold", true), blur = p.getBoolean("spicy_lyrics_blur", true);
            LinearLayout preview = SoundSettings.card(c, content);
            preview.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xff3a2456, 0xff16202b}));
            ((GradientDrawable) preview.getBackground()).setCornerRadius(dp(c, 20));
            String[] lines = {"This is how your lyrics look", "The line that is playing", "And the lines that come next"};
            float[] alphas = {0.3f, 0.51f, 0.75f};
            for (int i = 0; i < 3; i++) {
                TextView line = SoundSettings.label(c, lines[i], 15, bold ? 2 : 0, 0xffffffff);
                line.setTextSize(22f * size / 100f);
                line.setGravity(align == 1 ? Gravity.CENTER_HORIZONTAL : align == 2 ? Gravity.END : Gravity.START);
                line.setAlpha(i == 1 ? 1f : alphas[dim]);
                if (i != 1 && blur && Build.VERSION.SDK_INT >= 31) line.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(dp(c, 1), dp(c, 1), android.graphics.Shader.TileMode.CLAMP));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = i == 0 ? 0 : dp(c, spacing == 0 ? 6 : spacing == 1 ? 14 : 24);
                preview.addView(line, lp);
            }
            Runnable redo = () -> again(host, () -> lyrics(c, host, parent));
            SoundSettings.group(c, content, "Text size");
            int sizeAt = 1;
            for (int i = 0; i < SIZE_VALUES.length; i++) if (SIZE_VALUES[i] == size) sizeAt = i;
            SoundSettings.chips(c, content, SIZE_NAMES, sizeAt, i -> { p.edit().putInt("spicy_lyrics_size", SIZE_VALUES[i]).apply(); redo.run(); }, null);
            SoundSettings.group(c, content, "Line up the text");
            int[] alignIcons = {SoundIcons.ALIGN_LEFT, SoundIcons.ALIGN_CENTER, SoundIcons.ALIGN_RIGHT};
            String[] alignHints = {"Starts at the left edge", "In the middle of the screen", "Ends at the right edge"};
            for (int i = 0; i < 3; i++) {
                final int pick = i;
                SoundSettings.radioRow(c, content, alignIcons[i], ALIGN_NAMES[i], alignHints[i], align == i, true, () -> { p.edit().putInt("spicy_lyrics_align", pick).apply(); redo.run(); });
            }
            SoundSettings.group(c, content, "Space between lines");
            SoundSettings.chips(c, content, SPACING_NAMES, spacing, i -> { p.edit().putInt("spicy_lyrics_spacing", i).apply(); redo.run(); }, null);
            SoundSettings.group(c, content, "Lines that aren't playing");
            SoundSettings.chips(c, content, DIM_NAMES, dim, i -> { p.edit().putInt("spicy_lyrics_dim", i).apply(); redo.run(); }, null);
            SoundSettings.switchRow(c, content, SoundIcons.WATER, "Soft blur", "Slightly blur the lines that aren't playing", blur, (b, on) -> { p.edit().putBoolean("spicy_lyrics_blur", on).apply(); b.post(redo); });
            SoundSettings.group(c, content, "Style");
            SoundSettings.switchRow(c, content, SoundIcons.TEXT_SIZE, "Bold lyrics", "Thick letters that are easy to read from far away", bold, (b, on) -> { p.edit().putBoolean("spicy_lyrics_bold", on).apply(); b.post(redo); });
            SoundSettings.switchRow(c, content, SoundIcons.ALL, "Romanized lyrics", "Show Japanese, Korean, Chinese and other scripts in Latin letters when available", p.getBoolean("spicy_lyrics_romanized", false), (b, on) -> p.edit().putBoolean("spicy_lyrics_romanized", on).apply());
            SoundSettings.switchRow(c, content, SoundIcons.DOWN, "Smooth scrolling", "Lyrics glide to the next line", p.getBoolean("spicy_lyrics_smooth_scroll", true), (b, on) -> p.edit().putBoolean("spicy_lyrics_smooth_scroll", on).apply());
            SoundSettings.group(c, content, "Timing");
            int offset = Math.max(-2000, Math.min(2000, p.getInt("spicy_lyrics_offset", 0)));
            SoundSettings.slider(c, content, SoundIcons.TIMER, "Lyrics timing", 80, (offset + 2000) / 50, v -> { int ms = v * 50 - 2000; return ms == 0 ? "On time" : ms > 0 ? String.format(Locale.ROOT, "%.2f s later", ms / 1000f) : String.format(Locale.ROOT, "%.2f s earlier", -ms / 1000f); }, (v, user) -> {
                if (user) p.edit().putInt("spicy_lyrics_offset", v * 50 - 2000).apply();
            }, null);
            SoundSettings.hint(c, content, "If the words light up too early or too late, slide until they match the singing.");
            SoundSettings.group(c, content, "Start fresh");
            SoundSettings.navRow(c, content, SoundIcons.RESET, "Reset lyrics look", "Normal size, left aligned, bold", () -> {
                p.edit().remove("spicy_lyrics_size").remove("spicy_lyrics_align").remove("spicy_lyrics_spacing").remove("spicy_lyrics_dim").remove("spicy_lyrics_bold").remove("spicy_lyrics_blur").remove("spicy_lyrics_offset").apply();
                lyrics(c, host, parent);
            });
            SoundSettings.hint(c, content, "Changes show the next time you open a song's lyrics.");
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
            SoundSettings.hero(c, content, SoundIcons.SWIPE, "Control music your way", "Tap any row to choose what it does.");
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
                if (g == 2) SoundSettings.hint(c, content, "Many Bluetooth earbuds turn a double or triple tap into Next or Previous by themselves. Use the Next button and Previous button rows to change those.");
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
            SoundSettings.hint(c, content, "These are the two extra buttons next to Previous, Play and Next in the media notification.");
            SoundSettings.group(c, content, "Start fresh");
            SoundSettings.navRow(c, content, SoundIcons.RESET, "Reset gestures and buttons", "Back to the usual controls", () -> { Controls.reset(c); gestures(c, host, parent); SoundSettings.toast(c, "Controls reset"); });
            SoundSettings.hint(c, content, "Swipe changes show the next time you open Now Playing.");
        });
    }

    static void navigation(Context c, SoundSettings.Host host, String parent) {
        host.open(NAVIGATION, parent, () -> {
            LinearLayout content = host.content();
            List<String> tabs = Controls.tabNames(c);
            SoundSettings.hero(c, content, SoundIcons.TABS, "Your bottom bar", "Pick 2 to 5 tabs and put them in the order you like.");
            SoundSettings.group(c, content, "Tabs in the bar");
            for (int i = 0; i < tabs.size(); i++) {
                final int index = i;
                final String id = tabs.get(i);
                int at = Controls.index(Controls.TABS, id);
                orderRow(c, content, TAB_ICONS[at], Controls.TAB_NAMES[at], "Tab " + (i + 1), i + 1, false, i > 0, i < tabs.size() - 1,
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
                    SoundSettings.navRow(c, content, TAB_ICONS[at], Controls.TAB_NAMES[at], tabs.size() >= 5 ? "The bar is full. Hide a tab first." : "Tap to add it to the bar", () -> {
                        if (tabs.size() >= 5) { SoundSettings.toast(c, "The bar holds up to 5 tabs"); return; }
                        List<String> next = new ArrayList<>(tabs); next.add(id); Controls.setTabs(c, next); again(host, () -> navigation(c, host, parent));
                    });
                }
            }
            SoundSettings.group(c, content, "Open Spotishit on");
            String start = Controls.startTab(c);
            for (String id : tabs) {
                int at = Controls.index(Controls.TABS, id);
                SoundSettings.radioRow(c, content, TAB_ICONS[at], Controls.TAB_NAMES[at], id.equals("home") ? "The usual start page" : "Start here every time", start.equals(id), true, () -> {
                    Controls.prefs(c).edit().putString("start", id).apply(); again(host, () -> navigation(c, host, parent));
                });
            }
            SoundSettings.group(c, content, "Apply");
            SoundSettings.navRow(c, content, SoundIcons.RESET, "Restart Spotishit now", "Tabs and the start page change after a restart", () -> SoundSettings.recreate(c));
            SoundSettings.navRow(c, content, SoundIcons.TRASH, "Reset navigation", "Home, Search and Library, starting on Home", () -> { Controls.prefs(c).edit().remove("tabs").remove("start").apply(); navigation(c, host, parent); });
        });
    }

    static void backup(Context c, SoundSettings.Host host, String parent) {
        host.open(BACKUP, parent, () -> {
            LinearLayout content = host.content();
            SoundSettings.hero(c, content, SoundIcons.BACKUP, "Keep your setup safe", "Save every Spotishit setting, or copy it to another phone.");
            SoundSettings.group(c, content, "As a file");
            SoundSettings.navRow(c, content, SoundIcons.DOWNLOAD, "Save settings to a file", "Choose where to keep the backup", () -> Backup.open(c, true));
            SoundSettings.navRow(c, content, SoundIcons.UPLOAD, "Restore from a file", "Pick a backup you saved earlier", () -> SoundSettings.confirm(c, "Restore from a file?", "Your current settings are replaced by the ones in the backup.", "Choose file", () -> Backup.open(c, false)));
            SoundSettings.group(c, content, "As a code");
            SoundSettings.navRow(c, content, SoundIcons.COPY, "Copy settings as a code", "Paste it in a message to share your setup", () -> Backup.copy(c));
            SoundSettings.navRow(c, content, SoundIcons.PASTE, "Paste a settings code", "Uses the code you copied", () -> {
                String text = Backup.clipboard(c);
                String json;
                try { json = Backup.decode(text); new org.json.JSONObject(json).getJSONObject("files"); } catch (Throwable error) { SoundSettings.toast(c, "Copy a Spotishit settings code first"); return; }
                final String data = json;
                SoundSettings.confirm(c, "Use these settings?", "Your current settings are replaced by the ones in the code.", "Use them", () -> {
                    try { Backup.restore(c, data); SoundSettings.toast(c, "Settings restored"); SoundSettings.recreate(c); } catch (Throwable error) { SoundSettings.toast(c, "That code didn't work"); }
                });
            });
            SoundSettings.group(c, content, "What is included");
            for (int i = 0; i < Backup.FILE_NAMES.length; i++) {
                TextView line = SoundSettings.label(c, Backup.FILE_NAMES[i], 14, 0, SoundSettings.text());
                line.setPadding(dp(c, 20), dp(c, 6), dp(c, 20), dp(c, 6)); content.addView(line);
            }
            TextView extra = SoundSettings.label(c, "Lyrics look and crossfade", 14, 0, SoundSettings.text());
            extra.setPadding(dp(c, 20), dp(c, 6), dp(c, 20), dp(c, 6)); content.addView(extra);
            SoundSettings.hint(c, content, "Your accounts, downloads and listening history are never included.");
        });
    }
}
