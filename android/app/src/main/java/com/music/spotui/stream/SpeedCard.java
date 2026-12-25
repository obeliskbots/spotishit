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
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import com.music.spotui.ui.components.Haptics;
import java.util.Objects;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/**
 * The card "Speed and pitch" on the Now Playing page: speed, karaoke, sound effects, and what the
 * chosen speed is remembered for.
 */
public final class SpeedCard {
    static final String TAG = "spotishit_speed_card";

    /** What a speed is remembered for; the numbers are saved by {@link SoundFx}. */
    private static final int ALL_MUSIC = 0;

    private static final int PLAYLIST = 1;
    private static final int SONG = 2;
    private static final String[] SCOPES = {"All music", "Playlist", "This song"};

    /** The preference that holds the scope chosen last for music. */
    private static final String PREFERRED_SCOPE = "np_scope";

    private static final String PITCH_LINK = "pitch_link";

    private static final float SLOWEST = 0.5f;
    private static final float FASTEST = 2f;
    private static final float STEP = 0.05f;
    private static final int STEPS = 30;

    /** Speeds and pitches closer together than this are the same. */
    private static final float SAME = 0.001f;

    private static final long POLL_MS = 1000;

    private SpeedCard() {}

    /** Adds the speed card to the view that [original] builds. */
    public static Function1<Context, View> factory(Function1<Context, View> original) {
        return context -> {
            View view = original.invoke(context);
            if (view instanceof PlaybackTrackInfo.Holder holder) attach(holder);
            return view;
        };
    }

    /** Brings the speed card and the page's layout up to date after [original] updated the view. */
    public static Function1<View, Unit> update(Function1<View, Unit> original) {
        return view -> {
            original.invoke(view);
            if (view.findViewWithTag(TAG) instanceof Card card) card.check();
            NowLayout.refresh(view);
            return Unit.INSTANCE;
        };
    }

    private static void attach(PlaybackTrackInfo.Holder holder) {
        if (holder.getChildCount() < 2 || holder.findViewWithTag(TAG) != null) return;
        Context c = holder.getContext();
        LinearLayout.LayoutParams params = CardStyle.below(c, 0);
        params.setMargins(
                CardStyle.dp(c, 16), CardStyle.dp(c, 4), CardStyle.dp(c, 16), CardStyle.dp(c, 12));
        holder.addView(new Card(c), 1, params);
        NowLayout.arrange(holder);
    }

    /**
     * The scope to show: what is saved for the song or playlist, else [preferred], else the next
     * wider one that is playing.
     */
    static int scopeFor(int saved, int preferred, boolean hasContext, boolean hasTrack) {
        return usable(saved > 0 ? saved : preferred, hasContext, hasTrack);
    }

    /** [scope], or the next wider one while no song or playlist is playing. */
    private static int usable(int scope, boolean hasContext, boolean hasTrack) {
        if (scope == SONG && !hasTrack) scope = PLAYLIST;
        if (scope == PLAYLIST && !hasContext) scope = ALL_MUSIC;
        return scope;
    }

    /** The status line; [book] is true for a free audiobook, which keeps one speed per book. */
    static String status(int scope, int saved, String contextName, boolean podcast, boolean book) {
        if (!podcast) return status(scope, saved, contextName);
        if (scope != SONG) {
            return book ? "Applies to all podcasts and books" : "Applies to all podcasts";
        }
        String what = book ? "this book" : "this episode";
        return saved == SONG ? "Remembered for " + what : "Changes are remembered for " + what;
    }

    static String status(int scope, int saved, String contextName) {
        if (scope == ALL_MUSIC) return "Applies to all music";
        String where = scope == SONG ? "this song" : contextName;
        return saved == scope ? "Remembered for " + where : "Changes are remembered for " + where;
    }

    /** The card itself. It asks every second whether the song changed. */
    static final class Card extends LinearLayout {
        private final Context c;
        private final Runnable poll = this::poll;

        private final TextView info;
        private final TextView speedLabel;
        private final TextView slower;
        private final TextView faster;
        private final SeekBar bar;

        /** The chips under the speed bar; they wrap to a second line on narrow screens. */
        private final FlowRow options;

        private final LinearLayout scopes;
        private final TextView forget;

        // What is playing, as it was when the card was filled.
        private String track;
        private String context;
        private String contextName = "this playlist";

        /** True while a podcast episode is on screen: its speed is kept apart from music. */
        private boolean podcast;

        /** True while a free audiobook is on screen; it follows the podcast rules, per book. */
        private boolean book;

        /** The effect in use when the card was filled; another one fills it again. */
        private Object shownFx;

        /** What {@link #saved} was when the card was drawn. */
        private String shownSaved;

        private int scope;

        /** The scope picked by hand for the song on screen, or -1 to follow what is saved. */
        private int picked = -1;

        private float speed = 1f;
        private float pitch = 1f;

        /** True while the pitch rises and falls with the speed. */
        private boolean linked;

        Card(Context context) {
            super(context);
            c = context;
            setTag(TAG);
            CardStyle.panel(this);

            info = PlaybackSettingsUi.text(c, "", 13, 0, CardStyle.DIM);
            speedLabel = PlaybackSettingsUi.text(c, "1.00×", 26, 2, CardStyle.WHITE);
            LinearLayout head = CardStyle.head(c, SoundIcons.SPEED, "Speed and pitch", info, speedLabel);
            addView(head);

            slower = roundButton(SoundIcons.MINUS, "Slower");
            faster = roundButton(SoundIcons.PLUS, "Faster");
            bar = CardStyle.slider(c, STEPS, "Playback speed");
            addSpeedRow();

            options = new FlowRow(c, dp(8));
            addView(options, CardStyle.below(c, 10));

            // AI karaoke sits with speed and pitch, as another way to listen to the song that is
            // playing.
            addView(new KaraokeRow(c), new LinearLayout.LayoutParams(-1, -2));
            addView(new EffectsCard(c, this::storeFx));

            TextView remember =
                    PlaybackSettingsUi.text(c, "Remember for", 13, 1, CardStyle.DIM);
            addView(remember, CardStyle.below(c, 16));
            scopes = new LinearLayout(c);
            scopes.setBackground(CardStyle.round(CardStyle.CHIP, dp(22)));
            scopes.setPadding(dp(3), dp(3), dp(3), dp(3));
            addView(scopes, CardStyle.below(c, 8));

            forget = PlaybackSettingsUi.text(c, "", 13, 1, CardStyle.WHITE);
            forget.setPadding(0, dp(12), 0, dp(2));
            forget.setMinHeight(dp(40));
            forget.setGravity(Gravity.CENTER_VERTICAL);
            forget.setVisibility(GONE);
            addView(forget);

            NowLayout.fold(this, head);
            bind();
        }

        private int dp(float value) {
            return CardStyle.dp(c, value);
        }

        private void addSpeedRow() {
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(slower, new LinearLayout.LayoutParams(dp(44), dp(44)));
            row.addView(bar, new LinearLayout.LayoutParams(0, dp(44), 1));
            row.addView(faster, new LinearLayout.LayoutParams(dp(44), dp(44)));
            addView(row, CardStyle.below(c, 14));
            slower.setOnClickListener(view -> setSpeed(SoundValues.clampSpeed(speed - STEP)));
            faster.setOnClickListener(view -> setSpeed(SoundValues.clampSpeed(speed + STEP)));
            bar.setOnSeekBarChangeListener(new CardStyle.Moved(this::slide));
        }

        private void slide(int position) {
            float next = SoundValues.clampSpeed(SLOWEST + position * STEP);
            if (same(next, 1f)) Haptics.play(bar, HapticFeedbackConstants.CLOCK_TICK);
            setSpeed(next);
        }

        private TextView roundButton(int icon, String description) {
            TextView button = new TextView(c);
            GradientDrawable disc = new GradientDrawable();
            disc.setShape(GradientDrawable.OVAL);
            disc.setColor(CardStyle.CHIP);
            button.setBackground(CardStyle.pressable(disc));
            SoundIcons glyph = new SoundIcons(icon, CardStyle.WHITE, dp(22));
            glyph.setBounds(0, 0, dp(22), dp(22));
            button.setCompoundDrawablesRelative(glyph, null, null, null);
            button.setPaddingRelative(dp(11), 0, 0, 0);
            button.setGravity(Gravity.CENTER_VERTICAL);
            Lang.describe(button, description);
            button.setFocusable(true);
            button.setClickable(true);
            return button;
        }

        private SharedPreferences prefs() {
            return SoundFx.prefs(c);
        }

        // ---- Following what is playing ----

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            bind();
            removeCallbacks(poll);
            postDelayed(poll, POLL_MS);
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(poll);
            super.onDetachedFromWindow();
        }

        private void poll() {
            if (!isAttachedToWindow()) return;
            check();
            postDelayed(poll, POLL_MS);
        }

        /**
         * Fills the card again when the song, its playlist or its effect is another one, or when
         * its speed was changed elsewhere, such as on the page "Speed and pitch".
         */
        void check() {
            if (playingChanged() || shownFx != SoundFx.fx || !saved().equals(shownSaved)) bind();
        }

        /** Everything saved that the card shows, as one text. */
        private String saved() {
            float[] saved = SpeedsAndEffects.speedFor(c, track, context);
            return String.join(
                    "|",
                    String.valueOf(SpeedsAndEffects.speedScope(c, track, context)),
                    String.valueOf(saved[0]),
                    String.valueOf(saved[1]),
                    String.valueOf(prefs().getInt(PREFERRED_SCOPE, SONG)),
                    String.valueOf(prefs().getBoolean(PITCH_LINK, false)));
        }

        private boolean playingChanged() {
            PlayingSong now = PlayingSong.now();
            return !Objects.equals(now.track, track) || !Objects.equals(contextOf(now), context);
        }

        /**
         * The playlist or album whose speed can be set, or null. An episode has none: its speed is
         * for all podcasts or for itself.
         */
        private static String contextOf(PlayingSong now) {
            return SongTag.isSpoken(now.track) ? null : now.context;
        }

        /** Takes over what is playing and what is saved for it, then shows it. */
        private void bind() {
            PlayingSong now = PlayingSong.now();
            if (!Objects.equals(now.track, track)) picked = -1;
            track = now.track;
            podcast = SongTag.isSpoken(track);
            book = track != null && track.startsWith(SongTag.AUDIOBOOK);
            context = contextOf(now);
            contextName = nameOf(now.contextKind);
            shownFx = SoundFx.fx;
            scope = currentScope();
            float[] saved = SpeedsAndEffects.speedFor(c, track, context);
            speed = saved[0];
            pitch = saved[1];
            linked = isLinked();
            render();
        }

        /** "This album" as it stands inside a sentence: "this album". */
        private static String nameOf(String contextKind) {
            if (contextKind == null) return "this playlist";
            return contextKind.startsWith("This ") ? "t" + contextKind.substring(1) : contextKind;
        }

        private int currentScope() {
            int saved = SpeedsAndEffects.speedScope(c, track, context);
            if (podcast) {
                if (picked < 0) return saved;
                return picked == SONG ? SONG : ALL_MUSIC;
            }
            int preferred = prefs().getInt(PREFERRED_SCOPE, SONG);
            if (preferred == ALL_MUSIC) return ALL_MUSIC;
            if (picked > 0) return playable(picked);
            return scopeFor(saved, preferred, context != null, track != null);
        }

        /** Whether speed and pitch move together: what the values say, else the saved switch. */
        private boolean isLinked() {
            if (!same(pitch, 1f) && !same(pitch, speed)) return false;
            if (!same(speed, 1f) && same(speed, pitch)) return true;
            return prefs().getBoolean(PITCH_LINK, false);
        }

        private static boolean same(float a, float b) {
            return Math.abs(a - b) < SAME;
        }

        private int playable(int wanted) {
            return usable(wanted, context != null, track != null);
        }

        // ---- Changes made here ----

        private void setSpeed(float next) {
            speed = next;
            if (linked) pitch = speed;
            store();
        }

        private void switchPitchLink() {
            linked = !linked;
            pitch = linked ? speed : 1f;
            prefs().edit().putBoolean(PITCH_LINK, linked).apply();
            store();
        }

        /**
         * Saves the current speed under the highlighted scope. The song or playlist the card was
         * bound to is re-checked first, and the scope is never allowed to point at a song or
         * context that is not playing, so a change cannot fall through to the all-music value while
         * "This song" or "Playlist" is highlighted.
         */
        private void store() {
            if (playingChanged()) {
                float chosenSpeed = speed;
                float chosenPitch = pitch;
                bind();
                speed = chosenSpeed;
                pitch = chosenPitch;
            }
            scope = playable(scope);
            SpeedsAndEffects.setSpeed(c, scope, track, context, speed, pitch);
            render();
        }

        /** Saves an effect chosen in the effects row for the highlighted scope. */
        private void storeFx(boolean on, float[] values) {
            if (playingChanged()) bind();
            SpeedsAndEffects.setFxAt(c, playable(scope), track, context, on, values);
            bind();
        }

        /**
         * Changes what the speed is remembered for. Every saved choice stays: "All music" plays
         * everything with the setting for all songs, and picking a song or playlist again brings
         * back what was saved for them.
         */
        private void pickScope(int wanted) {
            picked = wanted;
            // The scope for music is not changed while an episode is on screen.
            if (!podcast) prefs().edit().putInt(PREFERRED_SCOPE, wanted).apply();
            SoundFx.poke();
            bind();
        }

        private void forgetSpeed(int saved) {
            SpeedsAndEffects.clearSpeed(c, saved, track, context);
            bind();
        }

        // ---- What is shown ----

        private void render() {
            shownSaved = saved();
            int saved = SpeedsAndEffects.speedScope(c, track, context);
            renderSpeed(saved);
            renderOptions();
            renderScopes();
            renderForget(saved);
        }

        private void renderSpeed(int saved) {
            String speedText = SpeedPage.speedText(speed);
            Lang.setText(speedLabel, speedText);
            bar.setProgress(Math.round((speed - SLOWEST) / STEP));
            ViewCompat.setStateDescription(bar, speedText);
            enable(slower, speed > SLOWEST);
            enable(faster, speed < FASTEST);
            String sound = Lang.view(SpeedPage.pitchText(speed, pitch));
            Lang.setText(
                    info,
                    sound.substring(0, 1).toUpperCase()
                            + sound.substring(1)
                            + " · "
                            + status(scope, saved, contextName, podcast, book));
        }

        private static void enable(View button, boolean enabled) {
            button.setAlpha(enabled ? 1f : 0.35f);
            button.setEnabled(enabled);
        }

        private void renderOptions() {
            options.removeAllViews();
            addOption(
                    SoundIcons.PITCH,
                    linked ? "Pitch follows speed: on" : "Pitch follows speed: off",
                    linked,
                    this::switchPitchLink);
            // The full Speed and pitch page (separate pitch, steps, presets) is not listed in
            // Settings; it opens from here.
            addOption(
                    SoundIcons.GEAR,
                    "More options",
                    false,
                    () -> SettingsHome.openAt(SoundSettings.SPEED));
        }

        private void addOption(int icon, String label, boolean on, Runnable action) {
            TextView chip = CardStyle.chip(c, label, on, 38, action);
            CardStyle.addIcon(chip, icon, on);
            options.addView(chip, new ViewGroup.LayoutParams(-2, -2));
        }

        private void renderScopes() {
            scopes.removeAllViews();
            boolean[] playing = {true, context != null, track != null};
            String[] labels = scopeLabels();
            for (int i = 0; i < labels.length; i++) {
                View segment = segment(i, labels[i], playing[i]);
                scopes.addView(segment, new LinearLayout.LayoutParams(0, -2, 1));
            }
        }

        private String[] scopeLabels() {
            if (!podcast) return new String[] {SCOPES[ALL_MUSIC], shortName(), SCOPES[SONG]};
            if (book) return new String[] {"All spoken", SCOPES[PLAYLIST], "This book"};
            return new String[] {"All podcasts", SCOPES[PLAYLIST], "This episode"};
        }

        private String shortName() {
            if (context == null) return SCOPES[PLAYLIST];
            if (context.startsWith("collection:")) return "Liked Songs";
            if (context.startsWith("album:")) return "Album";
            if (context.startsWith("artist:")) return "Artist";
            return "Playlist";
        }

        /** One part of the switch between the scopes; [playing] is false when it has no use now. */
        private TextView segment(int which, String label, boolean playing) {
            boolean on = scope == which;
            TextView segment = PlaybackSettingsUi.text(
                    c, label, 13, on ? 1 : 0, on ? CardStyle.INK : CardStyle.WHITE);
            segment.setGravity(Gravity.CENTER);
            segment.setMinHeight(dp(38));
            segment.setMaxLines(1);
            segment.setEllipsize(TextUtils.TruncateAt.END);
            segment.setPadding(dp(6), 0, dp(6), 0);
            segment.setBackground(on ? CardStyle.round(CardStyle.WHITE, dp(19)) : null);
            segment.setAlpha(playing ? 1f : 0.4f);
            segment.setFocusable(true);
            segment.setClickable(true);
            String state = (on ? ", selected" : "") + (playing ? "" : ", unavailable");
            Lang.describe(segment, "Remember for " + label + state);
            segment.setOnClickListener(view -> {
                if (!playing) {
                    SettingsRows.toast(c, whyUnavailable(which));
                    return;
                }
                Haptics.play(view, HapticFeedbackConstants.CLOCK_TICK);
                pickScope(which);
            });
            return segment;
        }

        private String whyUnavailable(int which) {
            if (podcast) return "Not available for podcasts";
            return which == SONG ? "Play a song first" : "Play a playlist first";
        }

        private void renderForget(int saved) {
            if (saved <= 0) {
                forget.setVisibility(GONE);
                return;
            }
            forget.setVisibility(VISIBLE);
            Lang.setText(forget, forgetLabel(saved));
            Lang.describe(forget, forget.getText());
            forget.setOnClickListener(view -> forgetSpeed(saved));
        }

        private String forgetLabel(int saved) {
            if (podcast) return book ? "Forget this book's speed" : "Forget this episode's speed";
            if (saved == SONG) return "Forget this song's speed";
            return "Forget the speed for " + contextName;
        }
    }
}
