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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import kotlin.jvm.functions.Function1;

/** Framework component for speed card. */
public final class SpeedCard {
    static final String TAG = "spotishit_speed_card";
    static final int WHITE = 0xffffffff, DIM = 0xb3ffffff, GLASS = 0x33000000, CHIP = 0x24ffffff;
    static final String[] SCOPES = {"All music", "Playlist", "This song"};

    private SpeedCard() { }

    public static Object factory(Object original) {
        if (!(original instanceof Function1)) return original;
        @SuppressWarnings("unchecked") Function1<Object, Object> inner = (Function1<Object, Object>) original;
        return (Function1<Object, Object>) context -> {
            Object view = inner.invoke(context);
            try { attach(view); } catch (Throwable ignored) { }
            return view;
        };
    }

    public static Object update(Object original) {
        if (!(original instanceof Function1)) return original;
        @SuppressWarnings("unchecked") Function1<Object, Object> inner = (Function1<Object, Object>) original;
        return (Function1<Object, Object>) view -> {
            Object result = inner.invoke(view);
            try {
                if (view instanceof View) { View card = ((View) view).findViewWithTag(TAG); if (card instanceof Card) ((Card) card).check(); }
                if (view instanceof View) NowLayout.refresh((View) view);
            } catch (Throwable ignored) { }
            return result;
        };
    }

    static void attach(Object view) {
        if (!(view instanceof LinearLayout)) return;
        LinearLayout holder = (LinearLayout) view;
        if (!holder.getClass().getName().endsWith("PlaybackTrackInfo$Holder") || holder.getChildCount() < 2 || holder.findViewWithTag(TAG) != null) return;
        Context c = holder.getContext();
        Card card = new Card(c);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(c, 16), dp(c, 4), dp(c, 16), dp(c, 12));
        holder.addView(card, 1, p);
        try { NowLayout.arrange(holder); } catch (Throwable ignored) { }
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static GradientDrawable round(int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(radius); return d; }

    static int scopeFor(int saved, int preferred, boolean hasContext, boolean hasTrack) {
        int scope = saved > 0 ? saved : preferred;
        if (scope == 2 && !hasTrack) scope = hasContext ? 1 : 0;
        if (scope == 1 && !hasContext) scope = 0;
        return scope;
    }

    static String status(int scope, int saved, String contextName) {
        String where = scope == 2 ? "this song" : scope == 1 ? contextName : "all music";
        if (saved == scope && scope > 0) return "Remembered for " + where;
        if (scope == 0) return "Applies to all music";
        return "Changes are remembered for " + where;
    }

    static final class Card extends LinearLayout {
        private final Context c;
        private final TextView big, info, forget;
        private final SeekBar bar;
        private final TextView minus, plus;
        private final LinearLayout scopes, link;
        private final Runnable poll = this::poll;
        private String track, context, contextName = "this playlist";
        private int scope;
        /** The mode picked by hand for the song on screen, or -1 to follow what is saved. */
        private int picked = -1;
        private float speed = 1f, pitch = 1f;
        private boolean linked, syncing;
        private Object scene;

        Card(Context context) {
            super(context);
            c = context;
            setTag(TAG);
            setOrientation(VERTICAL);
            GradientDrawable bg = round(GLASS, dp(c, 25)); bg.setStroke(Math.max(1, dp(c, 1)), 0x1affffff);
            setBackground(bg);
            setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 16));

            LinearLayout head = new LinearLayout(c); head.setGravity(Gravity.CENTER_VERTICAL);
            ImageView mark = new ImageView(c); mark.setImageDrawable(new SoundIcons(SoundIcons.SPEED, WHITE, dp(c, 24))); mark.setScaleType(ImageView.ScaleType.CENTER);
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(c, 28), dp(c, 28)); mp.rightMargin = dp(c, 12);
            head.addView(mark, mp);
            LinearLayout titles = new LinearLayout(c); titles.setOrientation(VERTICAL);
            TextView title = PlaybackSettingsUi.text(c, "Speed and pitch", 18, 2, WHITE);
            titles.addView(title);
            info = PlaybackSettingsUi.text(c, "", 13, 0, DIM);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2); ip.topMargin = dp(c, 4); titles.addView(info, ip);
            head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
            big = PlaybackSettingsUi.text(c, "1.00×", 26, 2, WHITE);
            head.addView(big);
            addView(head);

            LinearLayout row = new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL);
            minus = circle(SoundIcons.MINUS, "Slower");
            plus = circle(SoundIcons.PLUS, "Faster");
            bar = new SeekBar(c); bar.setMax(30); Lang.describe(bar, "Playback speed");
            bar.setProgressTintList(ColorStateList.valueOf(WHITE)); bar.setThumbTintList(ColorStateList.valueOf(WHITE));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x4dffffff));
            row.addView(minus, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
            row.addView(bar, new LinearLayout.LayoutParams(0, dp(c, 44), 1));
            row.addView(plus, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2); rp.topMargin = dp(c, 14); addView(row, rp);

            link = new LinearLayout(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(c, 10); addView(link, lp);

            addView(new NowLayout.FxCard(c, this::storeFx));

            TextView save = PlaybackSettingsUi.text(c, "Remember for", 13, 1, DIM);
            LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(-1, -2); svp.topMargin = dp(c, 16); addView(save, svp);
            scopes = new LinearLayout(c);
            GradientDrawable track = round(CHIP, dp(c, 22)); scopes.setBackground(track); scopes.setPadding(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
            LinearLayout.LayoutParams scp = new LinearLayout.LayoutParams(-1, -2); scp.topMargin = dp(c, 8); addView(scopes, scp);

            forget = PlaybackSettingsUi.text(c, "", 13, 1, WHITE);
            forget.setPadding(0, dp(c, 12), 0, dp(c, 2)); forget.setMinHeight(dp(c, 40)); forget.setGravity(Gravity.CENTER_VERTICAL);
            forget.setVisibility(GONE); addView(forget);

            NowLayout.fold(this, head);

            minus.setOnClickListener(v -> { set(SoundFx.clampSpeed(speed - 0.05f)); });
            plus.setOnClickListener(v -> { set(SoundFx.clampSpeed(speed + 0.05f)); });
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int v, boolean user) {
                    if (syncing || !user) return;
                    float next = SoundFx.clampSpeed(0.5f + v * 0.05f);
                    if (Math.abs(next - 1f) < 0.001f) s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    set(next);
                }
                public void onStartTrackingTouch(SeekBar s) { }
                public void onStopTrackingTouch(SeekBar s) { }
            });
            bind();
        }

        private TextView circle(int kind, String description) {
            TextView view = new TextView(c);
            GradientDrawable bg = new GradientDrawable(); bg.setShape(GradientDrawable.OVAL); bg.setColor(CHIP);
            view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), bg, null));
            SoundIcons glyph = new SoundIcons(kind, WHITE, dp(c, 22)); glyph.setBounds(0, 0, dp(c, 22), dp(c, 22));
            view.setCompoundDrawables(glyph, null, null, null); view.setPadding(dp(c, 11), 0, 0, 0); view.setGravity(Gravity.CENTER_VERTICAL);
            Lang.describe(view, description); view.setFocusable(true); view.setClickable(true);
            return view;
        }

        private TextView chip(String label, boolean on, Runnable action) {
            TextView chip = PlaybackSettingsUi.text(c, label, 14, on ? 1 : 0, on ? 0xff101418 : WHITE);
            chip.setGravity(Gravity.CENTER); chip.setMinHeight(dp(c, 38)); chip.setPadding(dp(c, 14), 0, dp(c, 14), 0);
            chip.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), round(on ? WHITE : CHIP, dp(c, 19)), null));
            chip.setFocusable(true); chip.setClickable(true); Lang.describe(chip, label + (on ? ", selected" : ""));
            chip.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); action.run(); });
            return chip;
        }

        private SharedPreferences prefs() { return SoundFx.prefs(c); }

        void check() {
            SoundFx.Now now = SoundFx.now();
            if (!same(now.track, track) || !same(now.context, context) || scene != SoundFx.fx) bind();
        }

        private static boolean same(String a, String b) { return a == null ? b == null : a.equals(b); }

        private int usable(int at) {
            if (at == 2 && track == null) at = context != null ? 1 : 0;
            if (at == 1 && context == null) at = 0;
            return at;
        }

        /** Saves an effect chosen in the effects row for the highlighted mode. */
        private void storeFx(boolean on, float[] values) {
            SoundFx.Now now = SoundFx.now();
            if (!same(now.track, track) || !same(now.context, context)) bind();
            SoundFx.setFxAt(c, usable(scope), track, context, on, values);
            bind();
        }

        private void poll() {
            if (!isAttachedToWindow()) return;
            check();
            postDelayed(poll, 1000);
        }

        protected void onAttachedToWindow() { super.onAttachedToWindow(); bind(); removeCallbacks(poll); postDelayed(poll, 1000); }
        protected void onDetachedFromWindow() { removeCallbacks(poll); super.onDetachedFromWindow(); }

        private void bind() {
            SoundFx.Now now = SoundFx.now();
            if (!same(now.track, track)) picked = -1;
            track = now.track; context = now.context;
            scene = SoundFx.fx;
            contextName = now.contextKind == null ? "this playlist" : now.contextKind.startsWith("This ") ? "t" + now.contextKind.substring(1) : now.contextKind;
            int saved = SoundFx.speedScope(c, track, context);
            int mode = prefs().getInt("np_scope", 2);
            scope = mode == 0 ? 0 : picked > 0 ? usable(picked) : scopeFor(saved, mode, context != null, track != null);
            float[] v = SoundFx.speedFor(c, track, context);
            speed = v[0]; pitch = v[1];
            linked = prefs().getBoolean("pitch_link", false);
            if (Math.abs(speed - 1) > 0.001f && Math.abs(speed - pitch) < 0.001f) linked = true;
            if (Math.abs(pitch - 1) > 0.001f && Math.abs(pitch - speed) > 0.001f) linked = false;
            render();
        }

        private void set(float next) {
            speed = next;
            if (linked) pitch = speed;
            store();
        }

        /**
         * Saves the current speed under the highlighted scope. The song or playlist the
         * card was bound to is re-checked first, and the scope is never allowed to point
         * at a song or context that is not playing, so a change cannot fall through to
         * the all-music value while "This song" or "Playlist" is highlighted.
         */
        private void store() {
            SoundFx.Now now = SoundFx.now();
            if (!same(now.track, track) || !same(now.context, context)) {
                float chosenSpeed = speed, chosenPitch = pitch;
                bind();
                speed = chosenSpeed;
                pitch = chosenPitch;
            }
            scope = usable(scope);
            SoundFx.setSpeed(c, scope, track, context, speed, pitch);
            render();
        }

        private void render() {
            syncing = true;
            Lang.setText(big, SoundSettings.speedText(speed));
            bar.setProgress(Math.round((speed - 0.5f) / 0.05f));
            androidx.core.view.ViewCompat.setStateDescription(bar, SoundSettings.speedText(speed));
            minus.setAlpha(speed > 0.5f ? 1f : 0.35f); minus.setEnabled(speed > 0.5f);
            plus.setAlpha(speed < 2f ? 1f : 0.35f); plus.setEnabled(speed < 2f);
            int saved = SoundFx.speedScope(c, track, context);
            Lang.setText(info, SoundSettings.pitchText(speed, pitch).substring(0, 1).toUpperCase() + SoundSettings.pitchText(speed, pitch).substring(1) + " · " + status(scope, saved, contextName));

            link.removeAllViews();
            TextView follow = chip(linked ? "Pitch follows speed: on" : "Pitch follows speed: off", linked, () -> {
                linked = !linked; pitch = linked ? speed : 1f; prefs().edit().putBoolean("pitch_link", linked).apply(); store();
            });
            SoundIcons glyph = new SoundIcons(SoundIcons.PITCH, linked ? 0xff101418 : WHITE, dp(c, 18)); glyph.setBounds(0, 0, dp(c, 18), dp(c, 18));
            follow.setCompoundDrawables(glyph, null, null, null); follow.setCompoundDrawablePadding(dp(c, 8));
            link.addView(follow, new LinearLayout.LayoutParams(-2, -2));

            scopes.removeAllViews();
            boolean[] enabled = {true, context != null, track != null};
            String[] labels = {SCOPES[0], context == null ? SCOPES[1] : shortName(), SCOPES[2]};
            for (int i = 0; i < 3; i++) {
                final int pick = i;
                boolean on = scope == i;
                TextView seg = PlaybackSettingsUi.text(c, labels[i], 13, on ? 1 : 0, on ? 0xff101418 : WHITE);
                seg.setGravity(Gravity.CENTER); seg.setMinHeight(dp(c, 38)); seg.setMaxLines(1); seg.setEllipsize(android.text.TextUtils.TruncateAt.END);
                seg.setPadding(dp(c, 6), 0, dp(c, 6), 0);
                seg.setBackground(on ? round(WHITE, dp(c, 19)) : null);
                seg.setAlpha(enabled[i] ? 1f : 0.4f);
                seg.setFocusable(true); seg.setClickable(true);
                Lang.describe(seg, "Remember for " + labels[i] + (on ? ", selected" : "") + (enabled[i] ? "" : ", unavailable"));
                seg.setOnClickListener(v -> {
                    if (!enabled[pick]) { SoundSettings.toast(c, pick == 2 ? "Play a song first" : "Play a playlist, album or Liked Songs first"); return; }
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    // Changing the mode keeps every saved choice: "All music" plays everything
                    // with the all-songs setting, and picking a song or playlist again brings
                    // back what was saved for them.
                    picked = pick;
                    prefs().edit().putInt("np_scope", pick).apply();
                    SoundFx.poke();
                    bind();
                });
                scopes.addView(seg, new LinearLayout.LayoutParams(0, -2, 1));
            }

            if (saved > 0) {
                forget.setVisibility(VISIBLE);
                Lang.setText(forget, saved == 2 ? "Forget this song's speed" : "Forget the speed for " + contextName);
                Lang.describe(forget, forget.getText());
                forget.setOnClickListener(v -> {
                    SoundFx.clearSpeed(c, saved, track, context);
                    SoundSettings.toast(c, saved == 2 ? "This song uses your usual speed again" : "Back to your usual speed");
                    bind();
                });
            } else forget.setVisibility(GONE);
            syncing = false;
        }

        private String shortName() {
            if (context == null) return SCOPES[1];
            if (context.startsWith("collection:")) return "Liked Songs";
            if (context.startsWith("album:")) return "Album";
            if (context.startsWith("artist:")) return "Artist";
            return "Playlist";
        }
    }
}
