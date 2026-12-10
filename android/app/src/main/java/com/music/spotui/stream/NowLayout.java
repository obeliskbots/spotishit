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
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

/** Order and visibility of the cards and parts shown on the Now Playing screen. */
public final class NowLayout {
    // The sleep timer lives in the queue (Timer button), so Now Playing has no sleep card and no
    // "Advanced options" button any more.
    static final String[] CARDS = {"lyrics", "speed", "song", "artist"};
    static final String[] CARD_NAMES = {"Lyrics", "Speed and pitch", "This song", "Artist and credits"};
    static final String[] CARD_HINTS = {"Synced lyrics for the song", "Playback speed, pitch and sound effects", "Volume, start, end and source for one song", "About the artist and who made the song"};
    static final int[] CARD_ICONS = {SoundIcons.LYRICS, SoundIcons.SPEED, SoundIcons.SONG, SoundIcons.MIC};
    static final String[] PARTS = {"canvas", "share", "about", "credits"};
    static final String[] PART_NAMES = {"Moving cover video", "Share and devices buttons", "About the artist", "Credits"};
    static final String[] PART_HINTS = {"The looping video some songs show behind the player", "The row under the playback buttons", "Photo, monthly listeners and biography", "Writers, producers and performers"};
    static final int[] PART_ICONS = {SoundIcons.VIDEO, SoundIcons.SHARE, SoundIcons.MIC, SoundIcons.PLAYLIST};
    static final int[] SCENE_ICONS = {SoundIcons.SNAIL, SoundIcons.ROCKET, SoundIcons.MOON, SoundIcons.SPIN, SoundIcons.ROCKET, SoundIcons.HALL, SoundIcons.BASS, SoundIcons.BALANCE,
            SoundIcons.MIC, SoundIcons.WAVE, SoundIcons.SPARK, SoundIcons.SNAIL, SoundIcons.DEVICE, SoundIcons.SPEAKER, SoundIcons.WATER, SoundIcons.RADIO, SoundIcons.HOLD, SoundIcons.VIDEO,
            SoundIcons.MIC, SoundIcons.UP, SoundIcons.DOWN, SoundIcons.HALL, SoundIcons.ALBUM, SoundIcons.RADIO};
    static final int[] SLEEP_MINUTES = {5, 15, 30, 45, 60, 90};
    static final int WHITE = 0xffffffff, DIM = 0xb3ffffff, GLASS = 0x33000000, CHIP = 0x24ffffff, INK = 0xff101418;
    static volatile int version;
    private static final WeakHashMap<View, State> STATES = new WeakHashMap<>();

    private NowLayout() { }

    private static final class State {
        View lyrics, speed, song, artist;
        int applied = -1;
        View view(String id) {
            switch (id) {
                case "lyrics": return lyrics;
                case "speed": return speed;
                case "song": return song;
                default: return artist;
            }
        }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_now", 0); }

    static List<String> order(Context c) {
        List<String> natural = new ArrayList<>(java.util.Arrays.asList(CARDS));
        return HomeLayout.arrange(natural, HomeLayout.read(prefs(c), "order"));
    }

    static Set<String> hiddenSet(Context c) { return new HashSet<>(HomeLayout.read(prefs(c), "hidden")); }
    static boolean hidden(Context c, String id) { return hiddenSet(c).contains(id); }

    static void setHidden(Context c, String id, boolean hide) {
        Set<String> set = hiddenSet(c);
        if (hide) set.add(id); else set.remove(id);
        SharedPreferences.Editor e = prefs(c).edit(); HomeLayout.write(e, "hidden", new ArrayList<>(set)); e.apply(); version++;
    }

    static void setOrder(Context c, List<String> order) {
        SharedPreferences.Editor e = prefs(c).edit(); HomeLayout.write(e, "order", order); e.apply(); version++;
    }

    static void reset(Context c) { prefs(c).edit().clear().apply(); version++; }

    static boolean shows(String id, Set<String> hidden) { return !hidden.contains(id); }

    static boolean custom(Context c) { return !prefs(c).getAll().isEmpty() && (!hiddenSet(c).isEmpty() || !HomeLayout.read(prefs(c), "order").isEmpty()); }

    public static String canvas(String url) {
        try { Context c = SoundFx.context(); return url != null && c != null && hidden(c, "canvas") ? null : url; } catch (Throwable e) { return url; }
    }

    public static boolean hideShare() {
        try { Context c = SoundFx.context(); return c != null && hidden(c, "share"); } catch (Throwable e) { return false; }
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static void arrange(LinearLayout holder) {
        Context c = holder.getContext();
        State s = STATES.get(holder);
        if (s == null) {
            if (holder.getChildCount() < 3) return;
            s = new State();
            s.lyrics = holder.getChildAt(0);
            s.speed = holder.findViewWithTag(SpeedCard.TAG);
            s.artist = holder.getChildAt(holder.getChildCount() - 1);
            if (s.artist == s.speed || s.artist == s.lyrics) return;
            s.song = new SongCard(c);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(dp(c, 16), dp(c, 4), dp(c, 16), dp(c, 24));
            holder.addView(s.song, holder.indexOfChild(s.artist), p);
            if (s.artist instanceof ViewGroup) {
                final View group = s.artist;
                ((ViewGroup) group).setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    public void onChildViewAdded(View parent, View child) { parts(group); }
                    public void onChildViewRemoved(View parent, View child) { }
                });
            }
            STATES.put(holder, s);
        }
        if (s.applied == version) return;
        s.applied = version;
        Set<String> hidden = hiddenSet(c);
        int index = 0;
        for (String id : order(c)) {
            View view = s.view(id);
            if (view == null || view.getParent() != holder) continue;
            if (holder.indexOfChild(view) != index) { holder.removeView(view); holder.addView(view, index); }
            view.setVisibility(shows(id, hidden) ? View.VISIBLE : View.GONE);
            index++;
        }
        parts(s.artist);
    }

    private static void parts(View group) {
        if (!(group instanceof ViewGroup)) return;
        Set<String> hidden = hiddenSet(group.getContext());
        ViewGroup cards = (ViewGroup) group;
        for (int i = 0; i < cards.getChildCount(); i++) {
            View card = cards.getChildAt(i);
            boolean credits = card.getPaddingTop() > 0;
            card.setVisibility(hidden.contains(credits ? "credits" : "about") ? View.GONE : View.VISIBLE);
        }
    }

    static void refresh(View holder) { if (holder instanceof LinearLayout && STATES.containsKey(holder)) arrange((LinearLayout) holder); }

    static GradientDrawable round(int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(radius); return d; }

    static void fold(LinearLayout card, LinearLayout head) {
        Context c = card.getContext();
        LinearLayout body = new LinearLayout(c); body.setOrientation(LinearLayout.VERTICAL);
        while (card.getChildCount() > 1) {
            View child = card.getChildAt(1);
            card.removeViewAt(1);
            body.addView(child);
        }
        body.setVisibility(View.GONE);
        card.addView(body);
        card.setPadding(card.getPaddingLeft(), dp(c, 9), card.getPaddingRight(), dp(c, 9));
        ImageView arrow = SoundSettings.icon(c, SoundIcons.CHEVRON, WHITE, 18);
        arrow.setRotation(90);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(c, 22), dp(c, 32)); size.setMarginStart(dp(c, 8));
        head.addView(arrow, size);
        head.setMinimumHeight(dp(c, 48)); head.setFocusable(true); head.setScreenReaderFocusable(true);
        androidx.core.view.ViewCompat.setStateDescription(head, Lang.view("Collapsed"));
        head.setOnClickListener(v -> {
            boolean expanded = body.getVisibility() != View.VISIBLE;
            body.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.setRotation(expanded ? -90 : 90);
            androidx.core.view.ViewCompat.setStateDescription(head, Lang.view(expanded ? "Expanded" : "Collapsed"));
        });
    }

    static TextView chip(Context c, int icon, String label, boolean on, Runnable action) {
        TextView chip = PlaybackSettingsUi.text(c, label, 14, on ? 1 : 0, on ? INK : WHITE);
        chip.setGravity(Gravity.CENTER); chip.setMinHeight(dp(c, 40)); chip.setPadding(dp(c, 14), 0, dp(c, 14), 0); chip.setMaxLines(1);
        chip.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), round(on ? WHITE : CHIP, dp(c, 20)), null));
        if (icon >= 0) {
            SoundIcons glyph = new SoundIcons(icon, on ? INK : WHITE, dp(c, 18)); glyph.setBounds(0, 0, dp(c, 18), dp(c, 18));
            chip.setCompoundDrawables(glyph, null, null, null); chip.setCompoundDrawablePadding(dp(c, 8));
        }
        chip.setFocusable(true); chip.setClickable(true); Lang.describe(chip, label + (on ? ", selected" : ""));
        chip.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); action.run(); });
        return chip;
    }

    static class Glass extends LinearLayout {
        final Context c;
        final TextView info;
        final LinearLayout head;
        private final Runnable poll = this::poll;
        private final Runnable changed = () -> post(this::sync);

        Glass(Context context, int icon, String title) {
            super(context);
            c = context;
            setOrientation(VERTICAL);
            GradientDrawable bg = round(GLASS, dp(c, 25)); bg.setStroke(Math.max(1, dp(c, 1)), 0x1affffff);
            setBackground(bg);
            setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 16));
            head = new LinearLayout(c); head.setGravity(Gravity.CENTER_VERTICAL);
            addView(head);
            if (title == null) { info = null; return; }
            ImageView mark = new ImageView(c); mark.setImageDrawable(new SoundIcons(icon, WHITE, dp(c, 24))); mark.setScaleType(ImageView.ScaleType.CENTER);
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(c, 28), dp(c, 28)); mp.rightMargin = dp(c, 12);
            head.addView(mark, mp);
            LinearLayout titles = new LinearLayout(c); titles.setOrientation(VERTICAL);
            titles.addView(PlaybackSettingsUi.text(c, title, 18, 2, WHITE));
            info = PlaybackSettingsUi.text(c, "", 13, 0, DIM);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2); ip.topMargin = dp(c, 4); titles.addView(info, ip);
            head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        }

        LinearLayout row(int top) {
            LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
            HorizontalScrollView scroll = new HorizontalScrollView(c); scroll.setHorizontalScrollBarEnabled(false); scroll.addView(row);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(c, top); addView(scroll, p);
            return row;
        }

        TextView caption(String text, int top) {
            TextView view = PlaybackSettingsUi.text(c, text, 13, 1, DIM);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(c, top); addView(view, p);
            return view;
        }

        void add(LinearLayout row, View chip) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2); p.rightMargin = dp(c, 8); row.addView(chip, p);
        }

        void sync() { }

        private void poll() {
            if (!isAttachedToWindow()) return;
            if (getVisibility() == VISIBLE) sync();
            postDelayed(poll, 1000);
        }

        protected void onAttachedToWindow() { super.onAttachedToWindow(); SoundFx.listen(changed); sync(); removeCallbacks(poll); postDelayed(poll, 1000); }
        protected void onDetachedFromWindow() { SoundFx.unlisten(changed); removeCallbacks(poll); super.onDetachedFromWindow(); }
    }

    /** Receives an effect chosen in [FxCard], to be saved where the speed card points. */
    interface FxTarget { void set(boolean on, float[] values); }

    static final class FxCard extends Glass {
        private final FxTarget target;
        private final LinearLayout chips;
        private final LookStudio.FlowRow all;
        private final TextView expand;
        private boolean expanded;
        private String shown;

        FxCard(Context context, FxTarget target) {
            super(context, -1, null);
            this.target = target;
            setTag("spotishit_fx_card");
            setBackground(null); setPadding(0, dp(c, 12), 0, 0);
            head.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            expand = chip(c, -1, "Expand all", false, () -> {
                expanded = !expanded;
                String label = expanded ? "Show less" : "Expand all";
                expandLabel(label);
                shown = null;
                sync();
            });
            head.addView(expand);
            chips = row(8);
            all = new LookStudio.FlowRow(c, dp(c, 8));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(c, 8); addView(all, p);
            all.setVisibility(GONE);
            sync();
        }

        private void expandLabel(String label) {
            Lang.setText(expand, label);
            Lang.describe(expand, label);
        }

        private void effect(View view) {
            if (expanded) all.addView(view, new ViewGroup.LayoutParams(-2, -2));
            else add(chips, view);
        }

        void sync() {
            SoundFx.Now now = SoundFx.now();
            SoundFx.Fx current = SoundFx.fxFor(c, now.track, now.context);
            boolean on = current.sound() || current.speed();
            String scene = on ? SoundFx.sceneFor(current.v) : "";
            String state = on + "|" + scene + "|" + now.track + "|" + now.context;
            if (state.equals(shown)) return;
            shown = state;
            int at = SoundFx.sceneIndex(scene);
            ((View) chips.getParent()).setVisibility(expanded ? GONE : VISIBLE);
            all.setVisibility(expanded ? VISIBLE : GONE);
            chips.removeAllViews();
            all.removeAllViews();
            final float[] values = current.v.clone();
            effect(chip(c, SoundIcons.CLOSE, "Off", !on, () -> { target.set(false, values); shown = null; sync(); }));
            if (on && at < 0) effect(chip(c, SoundIcons.EQ, "Custom", true, () -> { }));
            for (int i = 0; i < SoundFx.SCENES.length; i++) {
                final int pick = i;
                effect(chip(c, SCENE_ICONS[i], SoundFx.SCENES[i], on && at == i, () -> { target.set(true, SoundFx.SCENE_VALUES[pick]); shown = null; sync(); }));
            }
        }
    }

    static final class SongCard extends Glass {
        private final TextView volume, trimHint;
        private final SeekBar bar;
        private final LinearLayout trims, sources, blocks;
        private String track, title = "", artist = "", shown;
        private boolean syncing;

        SongCard(Context context) {
            super(context, SoundIcons.SONG, "This song");
            setTag("spotishit_song_card");
            LinearLayout line = new LinearLayout(c); line.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(PlaybackSettingsUi.text(c, "Volume for this song", 13, 1, DIM), new LinearLayout.LayoutParams(0, -2, 1));
            volume = PlaybackSettingsUi.text(c, "", 14, 1, WHITE); line.addView(volume);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(c, 16); addView(line, lp);
            bar = new SeekBar(c); bar.setMax(48); Lang.describe(bar, "Volume for this song");
            bar.setProgressTintList(ColorStateList.valueOf(WHITE)); bar.setThumbTintList(ColorStateList.valueOf(WHITE)); bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x4dffffff));
            addView(bar, new LinearLayout.LayoutParams(-1, dp(c, 44)));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int v, boolean user) {
                    if (syncing || !user || track == null) return;
                    if (v == 24) s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    Tune.setGain(c, track, v / 2f - 12f); label();
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            caption("Skip the intro or the ending", 10);
            trims = row(8);
            trimHint = PlaybackSettingsUi.text(c, "Move the song to the right moment, then tap a button.", 12, 0, DIM);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2); hp.topMargin = dp(c, 8); addView(trimHint, hp);
            caption("Play this song from", 16);
            sources = row(8);
            caption("Never play", 16);
            blocks = row(8);
            fold(this, head);
            sync();
        }

        private void label() {
            float db = track == null ? 0 : Tune.gain(c, track);
            Lang.setText(volume, db == 0 ? "Normal" : String.format(Locale.ROOT, "%+.1f dB", db));
        }

        void sync() {
            SoundFx.Now now = SoundFx.now();
            String state = now.track + "|" + (now.track == null ? "" : Tune.prefs(c).getString("trim:" + now.track, "") + "|" + Tune.pin(c, now.track) + "|" + Tune.blockedTrack(c, now.track) + "|" + Tune.blockedArtist(c, now.artist));
            if (state.equals(shown)) return;
            shown = state; track = now.track; title = now.title; artist = now.artist;
            Lang.setText(info, track == null ? "Play a song first" : title + (artist.isEmpty() ? "" : " · " + artist));
            setAlpha(track == null ? 0.6f : 1f);
            syncing = true; bar.setProgress(Math.round((Tune.gain(c, track == null ? "" : track) + 12f) * 2)); bar.setEnabled(track != null); syncing = false;
            label();
            long[] trim = Tune.trim(c, track);
            trims.removeAllViews();
            add(trims, chip(c, SoundIcons.CUT, trim[0] > 0 ? "Starts at " + Tune.clock(trim[0]) : "Start here", trim[0] > 0, () -> {
                if (track == null) return;
                long[] old = Tune.trim(c, track); long pos = Tune.position();
                if (old[0] > 0) Tune.setTrim(c, track, 0, old[1]);
                else if (pos > 1000) Tune.setTrim(c, track, pos, old[1] > pos + 3000 ? old[1] : 0);
                else SoundSettings.toast(c, "Play the song up to where it should start, then tap again");
                shown = null; sync();
            }));
            add(trims, chip(c, SoundIcons.FLAG, trim[1] > 0 ? "Ends at " + Tune.clock(trim[1]) : "End here", trim[1] > 0, () -> {
                if (track == null) return;
                long[] old = Tune.trim(c, track); long pos = Tune.position();
                if (old[1] > 0) Tune.setTrim(c, track, old[0], 0);
                else if (pos > old[0] + 3000) Tune.setTrim(c, track, old[0], pos);
                else SoundSettings.toast(c, "Play the song up to where it should end, then tap again");
                shown = null; sync();
            }));
            Lang.setText(trimHint, trim[0] > 0 || trim[1] > 0 ? "Tap a highlighted button to remove it." : "Move the song to the right moment, then tap a button.");
            sources.removeAllViews();
            String pin = track == null ? "" : Tune.pin(c, track);
            add(sources, chip(c, SoundIcons.SPARK, "Automatic", pin.isEmpty(), () -> { Tune.setPin(c, track, ""); shown = null; sync(); }));
            // The same rows as the Playback sources page: Direct, then each installed stream plugin in the Playback order.
            for (PluginRoutes.SourceRow row : TuneUi.sourceRows(c)) {
                final String kind = row.getKind();
                add(sources, chip(c, TuneUi.sourceIcon(kind), TuneUi.sourceName(row), pin.equals(kind), () -> { Tune.setPin(c, track, kind); SoundSettings.toast(c, "Used the next time this song starts"); shown = null; sync(); }));
            }
            add(sources, chip(c, SoundIcons.ALL, "Web player", pin.equals(Tune.WEB), () -> { Tune.setPin(c, track, Tune.WEB); SoundSettings.toast(c, "Used the next time this song starts"); shown = null; sync(); }));
            blocks.removeAllViews();
            boolean noSong = track != null && Tune.blockedTrack(c, track);
            if (now.track != null) add(blocks, chip(c, SoundIcons.BLOCK, noSong ? "Allow this song again" : "This song", noSong, () ->
                    TuneUi.changeBlock(c, now.track, now.title + (now.artist.isEmpty() ? "" : " · " + now.artist), noSong, () -> { shown = null; sync(); })));
            final String lead = SoundFx.lead(artist);
            if (!lead.isEmpty()) {
                boolean noArtist = Tune.blockedArtist(c, lead);
                add(blocks, chip(c, SoundIcons.BLOCK, lead, noArtist, () ->
                        TuneUi.changeBlock(c, null, lead, noArtist, () -> { shown = null; sync(); })));
            }
        }
    }
}
