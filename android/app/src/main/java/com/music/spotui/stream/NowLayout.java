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
import android.graphics.Rect;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import androidx.core.view.ViewCompat;
import com.music.spotui.cache.ThermalGuard;
import com.music.spotui.net.DataMode;
import com.music.spotui.power.PowerMode;
import com.music.spotui.ui.components.Haptics;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.IntConsumer;

/**
 * Order and visibility of the cards and parts shown on the Now Playing screen, and how its cards
 * open and close.
 *
 * <p>The sleep timer lives in the queue (Timer button), so there is no card for it.
 */
public final class NowLayout {
    static final String[] CARDS = {"lyrics", "speed", "song", "artist"};
    static final String[] CARD_NAMES = {
        "Lyrics", "Speed and pitch", "This song", "Artist and credits"
    };
    static final int[] CARD_ICONS = {
        SoundIcons.LYRICS, SoundIcons.SPEED, SoundIcons.SONG, SoundIcons.MIC
    };

    /**
     * The parts that can be switched. They are shown until the listener switches them off (saved in
     * the list "hidden"), except the parts in {@link #OPT_IN}.
     */
    static final String[] PARTS = {
        "canvas", "lyricline", "source", "share", "meaning", "about", "credits"
    };

    static final String[] PART_NAMES = {
        "Moving cover video",
        "Lyrics under the cover",
        "Source and quality",
        "Share and devices buttons",
        "Song meaning button",
        "About the artist",
        "Credits"
    };
    static final int[] PART_ICONS = {
        SoundIcons.VIDEO,
        SoundIcons.LYRICS,
        SoundIcons.WAVE,
        SoundIcons.SHARE,
        SoundIcons.SPARK,
        SoundIcons.MIC,
        SoundIcons.PLAYLIST
    };

    /** Parts that are off until the listener switches them on (saved in the list "shown"). */
    private static final Set<String> OPT_IN = Set.of("lyricline");

    /** Names of the saved lists: the order of the cards, and the parts that differ from normal. */
    private static final String ORDER = "order";

    private static final String HIDDEN = "hidden";
    private static final String SHOWN = "shown";

    /**
     * Space kept free under an opened card and above its header when the list scrolls to show it.
     */
    private static final float REVEAL_MARGIN_DP = 24f;

    private static final float REVEAL_TOP_DP = 96f;

    /** Counts the changes of the layout; a holder arranges itself again when it has moved on. */
    static volatile int version;

    private static final WeakHashMap<View, Cards> ARRANGED = new WeakHashMap<>();

    /** Card headers made by [fold], so [tapHeaderAt] can find the one under a finger. */
    private static final Set<View> HEADERS = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * Scrolls the Now Playing list down by a number of pixels; set by the player screen while it is
     * shown.
     */
    private static volatile IntConsumer revealer;

    private NowLayout() {}

    // ---- What the listener chose ----

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_now", 0);
    }

    static List<String> order(Context c) {
        List<String> natural = new ArrayList<>(Arrays.asList(CARDS));
        return HomeLayout.arrange(natural, HomeLayout.read(prefs(c), ORDER));
    }

    static void setOrder(Context c, List<String> order) {
        save(c, ORDER, order);
    }

    static Set<String> hiddenSet(Context c) {
        return new HashSet<>(HomeLayout.read(prefs(c), HIDDEN));
    }

    private static boolean hidden(Context c, String id) {
        return hiddenSet(c).contains(id);
    }

    static void setHidden(Context c, String id, boolean hide) {
        setListed(c, HIDDEN, id, hide);
    }

    /** Whether part [id] is on: opt-in parts when switched on, the others unless switched off. */
    static boolean partOn(Context c, String id) {
        if (OPT_IN.contains(id)) return HomeLayout.read(prefs(c), SHOWN).contains(id);
        return !hidden(c, id);
    }

    /** Switches part [id] on or off, in the list that matches its default. */
    static void setPartOn(Context c, String id, boolean on) {
        if (OPT_IN.contains(id)) {
            setListed(c, SHOWN, id, on);
        } else {
            setHidden(c, id, !on);
        }
    }

    /** Adds [id] to the saved list [name], or takes it out. */
    private static void setListed(Context c, String name, String id, boolean listed) {
        Set<String> ids = new HashSet<>(HomeLayout.read(prefs(c), name));
        if (listed) {
            ids.add(id);
        } else {
            ids.remove(id);
        }
        save(c, name, new ArrayList<>(ids));
    }

    private static void save(Context c, String name, List<String> ids) {
        SharedPreferences.Editor editor = prefs(c).edit();
        HomeLayout.write(editor, name, ids);
        editor.apply();
        version++;
    }

    static void reset(Context c) {
        prefs(c).edit().clear().apply();
        version++;
    }

    /** Whether the listener hid, moved or added a part of Now Playing. */
    static boolean custom(Context c) {
        SharedPreferences saved = prefs(c);
        return !hiddenSet(c).isEmpty()
                || !HomeLayout.read(saved, SHOWN).isEmpty()
                || !HomeLayout.read(saved, ORDER).isEmpty();
    }

    // ---- What Now Playing asks ----

    /**
     * The Canvas address to show, or null when Canvas is hidden, the phone is hot (see
     * ThermalGuard) or Data saver is on.
     */
    public static String canvas(String url) {
        try {
            Context c = SoundFx.context();
            if (url == null || c == null) return url;
            boolean still =
                    hidden(c, "canvas")
                            || ThermalGuard.coverOnly(c)
                            || PowerMode.saving(c)
                            || DataMode.saverNow(c);
            return still ? null : url;
        } catch (Throwable e) {
            return url;
        }
    }

    /** Whether the Share and devices buttons are hidden. */
    public static boolean hideShare() {
        try {
            Context c = SoundFx.context();
            return c != null && hidden(c, "share");
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Whether Now Playing shows the line being sung under the cover. Off until the listener
     * switches it on, from the Now Playing menu or Settings > Appearance > Now Playing layout.
     */
    public static boolean showsLyricLine() {
        try {
            Context c = SoundFx.context();
            return c != null && partOn(c, "lyricline");
        } catch (Throwable e) {
            return false;
        }
    }

    /** Switches the line under the cover on or off (the Now Playing menu row). */
    public static void setLyricLine(Context c, boolean on) {
        setPartOn(c, "lyricline", on);
    }

    /**
     * Whether Now Playing shows the coloured line under the artist that names the source and the
     * audio quality. On until the listener switches it off, from the Now Playing menu or Settings >
     * Appearance > Now Playing layout.
     */
    public static boolean showsSource() {
        try {
            Context c = SoundFx.context();
            return c == null || partOn(c, "source");
        } catch (Throwable e) {
            return true;
        }
    }

    /** Switches the source and quality line on or off (the Now Playing menu row). */
    public static void setSource(Context c, boolean on) {
        setPartOn(c, "source", on);
    }

    /** Whether the song meaning light bulb is hidden from the Now Playing button row. */
    public static boolean hideMeaning() {
        try {
            Context c = SoundFx.context();
            return c != null && hidden(c, "meaning");
        } catch (Throwable e) {
            return false;
        }
    }

    // ---- The cards ----

    /**
     * The cards of one holder. They are children of the holder that keys [ARRANGED], so they are
     * referenced weakly: a strong reference would keep the key reachable, and every Now Playing
     * holder ever arranged would stay in memory with its cards.
     */
    private static final class Cards {
        final WeakReference<View> lyrics;
        final WeakReference<View> speed;
        final WeakReference<View> song;
        final WeakReference<View> artist;

        /** The [version] that the holder shows. */
        int applied = -1;

        Cards(View lyrics, View speed, View song, View artist) {
            this.lyrics = new WeakReference<>(lyrics);
            this.speed = new WeakReference<>(speed);
            this.song = new WeakReference<>(song);
            this.artist = new WeakReference<>(artist);
        }

        View view(String id) {
            return switch (id) {
                case "lyrics" -> lyrics.get();
                case "speed" -> speed.get();
                case "song" -> song.get();
                default -> artist.get();
            };
        }
    }

    /**
     * Puts the cards in [holder] in the chosen order and hides the ones that are switched off. The
     * first time it also adds the "This song" card.
     */
    static void arrange(LinearLayout holder) {
        Cards cards = ARRANGED.get(holder);
        if (cards == null) {
            cards = complete(holder);
            if (cards == null) return;
            ARRANGED.put(holder, cards);
        }
        if (cards.applied == version) return;
        cards.applied = version;
        Context c = holder.getContext();
        Set<String> hidden = hiddenSet(c);
        int index = 0;
        for (String id : order(c)) {
            View card = cards.view(id);
            if (card == null || card.getParent() != holder) continue;
            if (holder.indexOfChild(card) != index) {
                holder.removeView(card);
                holder.addView(card, index);
            }
            card.setVisibility(hidden.contains(id) ? View.GONE : View.VISIBLE);
            index++;
        }
        arrangeArtist(cards.artist.get());
    }

    /**
     * Finds the cards in [holder] and adds the "This song" card before the one about the artist.
     * Null while the holder does not have its other cards yet.
     */
    private static Cards complete(LinearLayout holder) {
        if (holder.getChildCount() < 3) return null;
        View lyrics = holder.getChildAt(0);
        View speed = holder.findViewWithTag(SpeedCard.TAG);
        View artist = holder.getChildAt(holder.getChildCount() - 1);
        if (artist == speed || artist == lyrics) return null;
        Context c = holder.getContext();
        View song = new SongCard(c);
        LinearLayout.LayoutParams params = CardStyle.below(c, 0);
        params.setMargins(
                CardStyle.dp(c, 16), CardStyle.dp(c, 4), CardStyle.dp(c, 16), CardStyle.dp(c, 24));
        holder.addView(song, holder.indexOfChild(artist), params);
        if (artist instanceof ViewGroup parts) {
            parts.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    arrangeArtist(artist);
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {}
            });
        }
        return new Cards(lyrics, speed, song, artist);
    }

    /** Shows or hides "About the artist" and "Credits"; only the credits have a top padding. */
    private static void arrangeArtist(View artist) {
        if (!(artist instanceof ViewGroup parts)) return;
        Set<String> hidden = hiddenSet(artist.getContext());
        for (int i = 0; i < parts.getChildCount(); i++) {
            View part = parts.getChildAt(i);
            String id = part.getPaddingTop() > 0 ? "credits" : "about";
            part.setVisibility(hidden.contains(id) ? View.GONE : View.VISIBLE);
        }
    }

    /** Arranges [holder] again after a change, if it is one that was arranged before. */
    static void refresh(View holder) {
        if (holder instanceof LinearLayout && ARRANGED.containsKey(holder))
            arrange((LinearLayout) holder);
    }

    // ---- Opening and closing a card ----

    /** Closes [card] down to its header [head]; a tap on the header opens and closes the rest. */
    static void fold(LinearLayout card, LinearLayout head) {
        Context c = card.getContext();
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        while (card.getChildCount() > 1) {
            View child = card.getChildAt(1);
            card.removeViewAt(1);
            body.addView(child);
        }
        body.setVisibility(View.GONE);
        card.addView(body);
        int edge = CardStyle.dp(c, 9);
        card.setPadding(card.getPaddingLeft(), edge, card.getPaddingRight(), edge);
        ImageView arrow = SettingsRows.icon(c, SoundIcons.CHEVRON, CardStyle.WHITE, 18);
        arrow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        arrow.setRotation(90);
        LinearLayout.LayoutParams size =
                new LinearLayout.LayoutParams(CardStyle.dp(c, 22), CardStyle.dp(c, 32));
        size.setMarginStart(CardStyle.dp(c, 8));
        head.addView(arrow, size);
        head.setMinimumHeight(CardStyle.dp(c, 48));
        head.setFocusable(true);
        ViewCompat.setScreenReaderFocusable(head, true);
        ViewCompat.setStateDescription(head, Lang.view("Collapsed"));
        head.setOnClickListener(view -> {
            boolean expanded = body.getVisibility() != View.VISIBLE;
            Haptics.play(view, HapticFeedbackConstants.CLOCK_TICK);
            if (expanded) revealOnNextLayout(card);
            body.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.setRotation(expanded ? -90 : 90);
            ViewCompat.setStateDescription(head, Lang.view(expanded ? "Expanded" : "Collapsed"));
            relayout(card);
        });
        head.setOnTouchListener(new HeaderTap(ViewConfiguration.get(c).getScaledTouchSlop()));
        HEADERS.add(head);
    }

    /**
     * Opens or closes the card whose header lies under the point ([x], [y]) of [root], in pixels
     * from its top left corner, and returns whether there was one.
     *
     * <p>The Now Playing list gives a touch to itself while it is still moving after a scroll, so
     * the list stops and the card under the finger never receives the touch. The player screen
     * reports such a touch here when the finger lifts without moving (see InlineLyrics), so a tap
     * on a card header opens the card in that case as well. Touches elsewhere only stop the list,
     * as before.
     */
    public static boolean tapHeaderAt(View root, float x, float y) {
        if (root == null || !root.isAttachedToWindow()) return false;
        int[] corner = new int[2];
        root.getLocationOnScreen(corner);
        float screenX = corner[0] + x;
        float screenY = corner[1] + y;
        for (View head : new ArrayList<>(HEADERS)) {
            if (head == null || !head.isShown() || !isInside(head, root)) continue;
            head.getLocationOnScreen(corner);
            boolean across = screenX >= corner[0] && screenX < corner[0] + head.getWidth();
            boolean down = screenY >= corner[1] && screenY < corner[1] + head.getHeight();
            if (across && down) {
                head.performClick();
                return true;
            }
        }
        return false;
    }

    /** Whether [view] is [root] or one of its descendants. */
    private static boolean isInside(View view, View root) {
        Object step = view;
        while (step instanceof View inside) {
            if (inside == root) return true;
            step = inside.getParent();
        }
        return false;
    }

    /**
     * Recognises a tap on a card header by where the finger is on the screen.
     *
     * <p>The platform's click handling measures the finger against the header's current position,
     * so the tap is dropped when the header moves while the finger rests on it: the Now Playing
     * list still settling after a scroll, the reveal scroll of another card, or a card above
     * changing size. This listener compares screen positions instead, so a tap counts whenever the
     * finger itself stayed within the touch slop. A finger that travels further is a scroll and is
     * left to the list, which then sends a cancel. The click itself still goes through
     * performClick, so accessibility services, keyboard activation and the click sound behave as
     * before.
     */
    static final class HeaderTap implements View.OnTouchListener {
        private final float slop;
        private float downX;
        private float downY;
        private boolean tracking;

        HeaderTap(int slop) {
            this.slop = slop;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = event.getRawX();
                    downY = event.getRawY();
                    tracking = true;
                    view.setPressed(true);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (tracking && moved(event)) {
                        tracking = false;
                        view.setPressed(false);
                    }
                }
                case MotionEvent.ACTION_UP -> {
                    view.setPressed(false);
                    if (tracking && !moved(event)) view.performClick();
                    tracking = false;
                }
                case MotionEvent.ACTION_CANCEL -> {
                    tracking = false;
                    view.setPressed(false);
                }
                default -> {}
            }
            return true;
        }

        private boolean moved(MotionEvent event) {
            return movedBeyond(downX, downY, event.getRawX(), event.getRawY(), slop);
        }

        /**
         * Whether a finger that went down at (x0, y0) and is now at (x1, y1) has moved further than
         * [slop].
         */
        static boolean movedBeyond(float x0, float y0, float x1, float y1, float slop) {
            float dx = x1 - x0;
            float dy = y1 - y0;
            return dx * dx + dy * dy > slop * slop;
        }
    }

    /**
     * Asks every view from [view] up to the window for a new layout.
     *
     * <p>The Now Playing cards live in a Compose AndroidView. Compose measures that view again only
     * when a layout request reaches its host, and a request from a child travels upward only while
     * each parent is not already marked as needing layout. A parent left marked by an earlier
     * request that Compose had not yet acted on would stop the request, and an opened card would
     * keep its closed size until something else changed. Calling requestLayout on each ancestor
     * delivers the request to the host in every case.
     */
    static void relayout(View view) {
        Object step = view;
        while (step instanceof View inside) {
            inside.requestLayout();
            step = inside.getParent();
        }
    }

    /**
     * Sets the function that scrolls the Now Playing list; the player screen sets it while it is
     * shown.
     */
    public static void setRevealer(IntConsumer scroll) {
        revealer = scroll;
    }

    /** Removes [scroll] if it is still the current scroll function. */
    public static void clearRevealer(IntConsumer scroll) {
        if (revealer == scroll) revealer = null;
    }

    /**
     * After [card] next changes size, scrolls the Now Playing list so that the part that opened is
     * on screen. A card opened near the bottom of the screen would otherwise open out of sight and
     * look as if the tap did nothing. The list moves only as far as needed and never so far that
     * the card's header leaves the top of the screen.
     */
    static void revealOnNextLayout(View card) {
        if (revealer == null) return;
        View.OnLayoutChangeListener once = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(
                    View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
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
        Rect frame = new Rect();
        card.getWindowVisibleDisplayFrame(frame);
        int[] corner = new int[2];
        card.getLocationInWindow(corner);
        int top = corner[1];
        int hiddenBelow = top + card.getHeight() + CardStyle.dp(c, REVEAL_MARGIN_DP) - frame.bottom;
        int roomAbove = top - (frame.top + CardStyle.dp(c, REVEAL_TOP_DP));
        int by = Math.min(hiddenBelow, roomAbove);
        if (by > 0) scroll.accept(by);
    }
}
