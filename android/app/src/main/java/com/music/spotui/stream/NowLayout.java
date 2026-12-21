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
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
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
import java.util.function.IntConsumer;

/** Order and visibility of the cards and parts shown on the Now Playing screen. */
public final class NowLayout {
    // The sleep timer lives in the queue (Timer button), so Now Playing has no sleep card and no
    // "Advanced options" button any more.
    static final String[] CARDS = {"lyrics", "speed", "song", "artist"};
    static final String[] CARD_NAMES = {"Lyrics", "Speed and pitch", "This song", "Artist and credits"};
    static final String[] CARD_HINTS = {"Synced lyrics for the song", "Playback speed, pitch and sound effects", "Volume, start, end and source for one song", "About the artist and who made the song"};
    static final int[] CARD_ICONS = {SoundIcons.LYRICS, SoundIcons.SPEED, SoundIcons.SONG, SoundIcons.MIC};
    // Parts are shown until the listener switches them off, except the opt-in parts in OPT_IN,
    // which stay off until switched on (stored in the "shown" list instead of "hidden").
    static final String[] PARTS = {"canvas", "lyricline", "source", "share", "meaning", "about", "credits"};
    static final String[] PART_NAMES = {"Moving cover video", "Lyrics under the cover", "Source and quality", "Share and devices buttons", "Song meaning button", "About the artist", "Credits"};
    static final String[] PART_HINTS = {"The looping video some songs show behind the player", "The line being sung, under the cover", "The coloured line under the artist naming where the song plays from", "The row under the playback buttons", "The light bulb that shows what the lyrics mean, from Genius", "Photo, monthly listeners and biography", "Writers, producers and performers"};
    static final int[] PART_ICONS = {SoundIcons.VIDEO, SoundIcons.LYRICS, SoundIcons.WAVE, SoundIcons.SHARE, SoundIcons.SPARK, SoundIcons.MIC, SoundIcons.PLAYLIST};
    /** Parts that are off until the listener switches them on. */
    static final Set<String> OPT_IN = new HashSet<>(java.util.Arrays.asList("lyricline"));
    static final int[] SCENE_ICONS = {SoundIcons.SNAIL, SoundIcons.ROCKET, SoundIcons.MOON, SoundIcons.SPIN, SoundIcons.ROCKET, SoundIcons.HALL, SoundIcons.BASS, SoundIcons.BALANCE,
            SoundIcons.MIC, SoundIcons.WAVE, SoundIcons.SPARK, SoundIcons.SNAIL, SoundIcons.DEVICE, SoundIcons.SPEAKER, SoundIcons.WATER, SoundIcons.RADIO, SoundIcons.HOLD, SoundIcons.VIDEO,
            SoundIcons.MIC, SoundIcons.UP, SoundIcons.DOWN, SoundIcons.HALL, SoundIcons.ALBUM, SoundIcons.RADIO};
    static final int[] SLEEP_MINUTES = {5, 15, 30, 45, 60, 90};
    static final int WHITE = 0xffffffff, DIM = 0xb3ffffff, GLASS = 0x33000000, CHIP = 0x24ffffff, INK = 0xff101418;
    static volatile int version;
    private static final WeakHashMap<View, State> STATES = new WeakHashMap<>();
    /** Card headers made by [fold], so [tapHeaderAt] can find the one under a finger. */
    private static final Set<View> HEADERS = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    /** Scrolls the Now Playing list down by a number of pixels; set by the player screen while it is shown. */
    private static volatile IntConsumer revealer;
    /** Space kept free under an opened card and above its header when the list scrolls to show it. */
    private static final float REVEAL_MARGIN_DP = 24f, REVEAL_TOP_DP = 96f;

    private NowLayout() { }

    /**
     * The cards of one holder. They are children of the holder that keys [STATES], so they are
     * referenced weakly: a strong reference would keep the key reachable, and every Now Playing
     * holder ever arranged would stay in memory with its cards.
     */
    private static final class State {
        final java.lang.ref.WeakReference<View> lyrics, speed, song, artist;
        int applied = -1;
        State(View lyrics, View speed, View song, View artist) {
            this.lyrics = new java.lang.ref.WeakReference<>(lyrics);
            this.speed = new java.lang.ref.WeakReference<>(speed);
            this.song = new java.lang.ref.WeakReference<>(song);
            this.artist = new java.lang.ref.WeakReference<>(artist);
        }
        View view(String id) {
            switch (id) {
                case "lyrics": return lyrics.get();
                case "speed": return speed.get();
                case "song": return song.get();
                default: return artist.get();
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

    static Set<String> shownSet(Context c) { return new HashSet<>(HomeLayout.read(prefs(c), "shown")); }

    /** Whether part [id] is on: opt-in parts when switched on, the others unless switched off. */
    static boolean partOn(Context c, String id) {
        return OPT_IN.contains(id) ? shownSet(c).contains(id) : !hidden(c, id);
    }

    /** Switches part [id] on or off, in the list that matches its default. */
    static void setPartOn(Context c, String id, boolean on) {
        if (!OPT_IN.contains(id)) { setHidden(c, id, !on); return; }
        Set<String> set = shownSet(c);
        if (on) set.add(id); else set.remove(id);
        SharedPreferences.Editor e = prefs(c).edit(); HomeLayout.write(e, "shown", new ArrayList<>(set)); e.apply(); version++;
    }

    static void setOrder(Context c, List<String> order) {
        SharedPreferences.Editor e = prefs(c).edit(); HomeLayout.write(e, "order", order); e.apply(); version++;
    }

    static void reset(Context c) { prefs(c).edit().clear().apply(); version++; }

    static boolean shows(String id, Set<String> hidden) { return !hidden.contains(id); }

    static boolean custom(Context c) { return !prefs(c).getAll().isEmpty() && (!hiddenSet(c).isEmpty() || !HomeLayout.read(prefs(c), "order").isEmpty()); }

    /** The Canvas address to show, or null when Canvas is hidden or the phone is hot (see ThermalGuard). */
    public static String canvas(String url) {
        try { Context c = SoundFx.context(); return url != null && c != null && (hidden(c, "canvas") || com.music.spotui.cache.ThermalGuard.coverOnly(c) || com.music.spotui.power.PowerMode.saving(c)) ? null : url; } catch (Throwable e) { return url; }
    }

    public static boolean hideShare() {
        try { Context c = SoundFx.context(); return c != null && hidden(c, "share"); } catch (Throwable e) { return false; }
    }

    /**
     * Whether Now Playing shows the line being sung under the cover. Off until the listener
     * switches it on, from the Now Playing menu or Settings > Appearance > Now Playing layout.
     */
    public static boolean showsLyricLine() {
        try { Context c = SoundFx.context(); return c != null && partOn(c, "lyricline"); } catch (Throwable e) { return false; }
    }

    /** Switches the line under the cover on or off (the Now Playing menu row). */
    public static void setLyricLine(Context c, boolean on) { setPartOn(c, "lyricline", on); }

    /**
     * Whether Now Playing shows the coloured line under the artist that names the source and the
     * audio quality. On until the listener switches it off, from the Now Playing menu or Settings
     * > Appearance > Now Playing layout.
     */
    public static boolean showsSource() {
        try { Context c = SoundFx.context(); return c == null || partOn(c, "source"); } catch (Throwable e) { return true; }
    }

    /** Switches the source and quality line on or off (the Now Playing menu row). */
    public static void setSource(Context c, boolean on) { setPartOn(c, "source", on); }

    /** Whether the song meaning light bulb is hidden from the Now Playing button row. */
    public static boolean hideMeaning() {
        try { Context c = SoundFx.context(); return c != null && hidden(c, "meaning"); } catch (Throwable e) { return false; }
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static void arrange(LinearLayout holder) {
        Context c = holder.getContext();
        State s = STATES.get(holder);
        if (s == null) {
            if (holder.getChildCount() < 3) return;
            View lyrics = holder.getChildAt(0);
            View speed = holder.findViewWithTag(SpeedCard.TAG);
            View artist = holder.getChildAt(holder.getChildCount() - 1);
            if (artist == speed || artist == lyrics) return;
            View song = new SongCard(c);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(dp(c, 16), dp(c, 4), dp(c, 16), dp(c, 24));
            holder.addView(song, holder.indexOfChild(artist), p);
            s = new State(lyrics, speed, song, artist);
            if (artist instanceof ViewGroup) {
                final View group = artist;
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
        parts(s.artist.get());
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
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (expanded) revealOnNextLayout(card);
            body.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.setRotation(expanded ? -90 : 90);
            androidx.core.view.ViewCompat.setStateDescription(head, Lang.view(expanded ? "Expanded" : "Collapsed"));
            relayout(card);
        });
        head.setOnTouchListener(new HeaderTap(ViewConfiguration.get(c).getScaledTouchSlop()));
        HEADERS.add(head);
    }

    /**
     * Opens or closes the card whose header lies under the point ([x], [y]) of [root], in pixels
     * from its top left corner, and returns whether there was one.
     *
     * The Now Playing list gives a touch to itself while it is still moving after a scroll, so the
     * list stops and the card under the finger never receives the touch. The player screen reports
     * such a touch here when the finger lifts without moving (see InlineLyrics), so a tap on a card
     * header opens the card in that case as well. Touches elsewhere only stop the list, as before.
     */
    public static boolean tapHeaderAt(View root, float x, float y) {
        if (root == null || !root.isAttachedToWindow()) return false;
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        float screenX = at[0] + x, screenY = at[1] + y;
        for (View head : new ArrayList<>(HEADERS)) {
            if (head == null || !head.isShown() || !isInside(head, root)) continue;
            head.getLocationOnScreen(at);
            if (screenX >= at[0] && screenX < at[0] + head.getWidth() && screenY >= at[1] && screenY < at[1] + head.getHeight()) {
                head.performClick();
                return true;
            }
        }
        return false;
    }

    /** Whether [view] is [root] or one of its descendants. */
    private static boolean isInside(View view, View root) {
        for (Object at = view; at instanceof View; at = ((View) at).getParent()) {
            if (at == root) return true;
        }
        return false;
    }

    /**
     * Recognises a tap on a card header by where the finger is on the screen.
     *
     * The platform's click handling measures the finger against the header's current position, so
     * the tap is dropped when the header moves while the finger rests on it: the Now Playing list
     * still settling after a scroll, the reveal scroll of another card, or a card above changing
     * size. This listener compares screen positions instead, so a tap counts whenever the finger
     * itself stayed within the touch slop. A finger that travels further is a scroll and is left to
     * the list, which then sends a cancel. The click itself still goes through performClick, so
     * accessibility services, keyboard activation and the click sound behave as before.
     */
    static final class HeaderTap implements View.OnTouchListener {
        private final float slop;
        private float downX, downY;
        private boolean tracking;

        HeaderTap(int slop) { this.slop = slop; }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX(); downY = e.getRawY(); tracking = true;
                    v.setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (tracking && movedBeyond(downX, downY, e.getRawX(), e.getRawY(), slop)) { tracking = false; v.setPressed(false); }
                    return true;
                case MotionEvent.ACTION_UP:
                    v.setPressed(false);
                    if (tracking && !movedBeyond(downX, downY, e.getRawX(), e.getRawY(), slop)) v.performClick();
                    tracking = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    tracking = false; v.setPressed(false);
                    return true;
                default:
                    return true;
            }
        }

        /** Whether a finger that went down at (x0, y0) and is now at (x1, y1) has moved further than [slop]. */
        static boolean movedBeyond(float x0, float y0, float x1, float y1, float slop) {
            float dx = x1 - x0, dy = y1 - y0;
            return dx * dx + dy * dy > slop * slop;
        }
    }

    /**
     * Asks every view from [view] up to the window for a new layout.
     *
     * The Now Playing cards live in a Compose AndroidView. Compose measures that view again only
     * when a layout request reaches its host, and a request from a child travels upward only
     * while each parent is not already marked as needing layout. A parent left marked by an
     * earlier request that Compose had not yet acted on would stop the request, and an opened
     * card would keep its closed size until something else changed. Calling requestLayout on each
     * ancestor delivers the request to the host in every case.
     */
    static void relayout(View view) {
        for (Object at = view; at instanceof View; at = ((View) at).getParent()) {
            ((View) at).requestLayout();
        }
    }

    /** Sets the function that scrolls the Now Playing list; the player screen sets it while it is shown. */
    public static void setRevealer(IntConsumer scroll) { revealer = scroll; }

    /** Removes [scroll] if it is still the current scroll function. */
    public static void clearRevealer(IntConsumer scroll) { if (revealer == scroll) revealer = null; }

    /**
     * After [card] next changes size, scrolls the Now Playing list so that the part that opened is
     * on screen. A card opened near the bottom of the screen would otherwise open out of sight and
     * look as if the tap did nothing. The list moves only as far as needed and never so far that
     * the card's header leaves the top of the screen.
     */
    static void revealOnNextLayout(View card) {
        if (revealer == null) return;
        View.OnLayoutChangeListener once = new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (b - t == ob - ot) return;
                v.removeOnLayoutChangeListener(this);
                v.post(() -> reveal(v));
            }
        };
        card.addOnLayoutChangeListener(once);
        // A card that cannot grow (for example one that is already open) leaves no listener behind.
        card.postDelayed(() -> card.removeOnLayoutChangeListener(once), 1_000L);
    }

    private static void reveal(View card) {
        IntConsumer scroll = revealer;
        if (scroll == null || !card.isAttachedToWindow()) return;
        Context c = card.getContext();
        android.graphics.Rect frame = new android.graphics.Rect();
        card.getWindowVisibleDisplayFrame(frame);
        int[] at = new int[2];
        card.getLocationInWindow(at);
        int hiddenBelow = at[1] + card.getHeight() + dp(c, REVEAL_MARGIN_DP) - frame.bottom;
        int roomAbove = at[1] - (frame.top + dp(c, REVEAL_TOP_DP));
        int by = Math.min(hiddenBelow, roomAbove);
        if (by > 0) scroll.accept(by);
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
        private final FlowRow all;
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
                relayout(this);
            });
            head.addView(expand);
            chips = row(8);
            all = new FlowRow(c, dp(c, 8));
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
            // Each effect's own slider (echo, room size, vocal remover and the rest) is on the Sound effects page,
            // which opens from here rather than from Settings.
            effect(chip(c, SoundIcons.GEAR, "Fine-tune", false, () -> SettingsHome.openAt(TuneUi.EFFECTS)));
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
