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
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import com.music.spotui.ui.components.Haptics;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The source order of one quality on its Settings quality page ({@link QualityOrder}): numbered
 * rows that are dragged into place by their handle or after a long press, a short menu on a tap
 * (move to the top, use on this network, remove), and the installed sources that are not in use,
 * listed only after Show more. A source that is not in use joins the order with a tap; an order
 * holds any number of sources.
 *
 * <p>Every change is saved at once and the page is rebuilt through the runnable the page passes in.
 */
final class SourceOrganizer {
    private SourceOrganizer() { }

    /** Orders whose unused sources are listed (Show more was tapped), kept while the app runs. */
    private static final Set<String> OPEN = new HashSet<>();

    /**
     * Adds the order for [tier] to [content]. [network] is "wifi_quality" or "cell_quality" on the
     * playing pages, where a source can be switched off for that network, and null for downloads.
     */
    static void append(Context c, LinearLayout content, boolean downloads, String tier, String network, Runnable rebuild) {
        QualityOrder.Lineup lineup;
        try { lineup = QualityOrder.lineup(c, downloads, tier); } catch (Throwable error) { return; }
        if (lineup.rows.isEmpty()) return;
        boolean lossless = QualityOrder.losslessTier(tier);
        boolean wifi = "wifi_quality".equals(network);

        SettingsKit.header(content, "Order");
        SettingsKit.Group group = SettingsKit.group(content);
        OrderList list = new OrderList(c, lossless, ids -> {
            QualityOrder.reorder(c, downloads, tier, ids);
            rebuild.run();
        });
        group.addView(list, new LinearLayout.LayoutParams(-1, -2));
        for (int i = 0; i < lineup.rows.size(); i++) {
            QualityOrder.Row row = lineup.rows.get(i);
            boolean off = network != null && !QualityOrder.usedOn(c, wifi, row.kind);
            View view = sourceRow(c, i + 1, row, lossless && row.lossless, off, true);
            final int index = i;
            list.add(view, row.providerId, row.lossless, () -> menu(c, view, lineup, index, downloads, tier, network, rebuild));
        }

        if (!lineup.spare.isEmpty()) {
            String key = (downloads ? "d:" : "p:") + tier;
            boolean open = OPEN.contains(key);
            SettingsKit.Group more = SettingsKit.group(content);
            more.add(moreRow(c, open, lineup.spare.size(), () -> {
                if (!OPEN.remove(key)) OPEN.add(key);
                rebuild.run();
            }), false);
            if (open) {
                for (QualityOrder.Row row : lineup.spare) {
                    View view = sourceRow(c, 0, row, lossless && row.lossless, false, false);
                    SettingsKit.tappable(view, row.name, () -> {
                        QualityOrder.add(c, downloads, tier, row.providerId);
                        rebuild.run();
                    });
                    more.add(view, true);
                }
            }
        }
        if (network != null) fasterOrder(c, content, tier, rebuild);
    }

    /**
     * Under a playing order: a Faster order row when the start times measured on this phone suggest
     * one ({@link com.music.spotui.extensions.OrderRecommendations}). The suggestion is worked out
     * on a background thread and the row appears when it is ready; a tap offers Use and Not now.
     */
    private static void fasterOrder(Context c, LinearLayout content, String tier, Runnable rebuild) {
        LinearLayout slot = new LinearLayout(c);
        slot.setOrientation(LinearLayout.VERTICAL);
        content.addView(slot, new LinearLayout.LayoutParams(-1, -2));
        com.music.spotui.extensions.OrderRecommendations advisor = com.music.spotui.extensions.OrderRecommendations.INSTANCE;
        new Thread(() -> {
            com.music.spotui.extensions.OrderRecommendations.Recommendation advice;
            try {
                advice = advisor.recommend(tier);
                if (advice != null && advisor.isDismissed(c, advice)) advice = null;
            } catch (Throwable error) {
                advice = null;
            }
            if (advice == null) return;
            com.music.spotui.extensions.OrderRecommendations.Recommendation found = advice;
            slot.post(() -> {
                if (!slot.isAttachedToWindow() || slot.getChildCount() > 0) return;
                SettingsKit.Group group = SettingsKit.group(slot);
                ((LinearLayout.LayoutParams) group.getLayoutParams()).topMargin = SettingsKit.dp(c, 24);
                LinearLayout row = SettingsKit.frame(c, new SettingsGlyphs("spark", SettingsKit.ACCENT, SettingsKit.dp(c, SettingsKit.ICON)));
                TextView name = SettingsKit.text(c, "Faster order", 16, 0, SettingsKit.TEXT);
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                String saving = Lang.format("{} faster", advisor.seconds(found.getSavingMs()));
                row.addView(SettingsKit.text(c, saving, 15, 0, SettingsKit.ACCENT));
                SettingsKit.tappable(row, "Faster order", () -> {
                    List<Item> items = new ArrayList<>();
                    items.add(new Item("check", "Use", SettingsKit.ACCENT, () -> { advisor.apply(found); rebuild.run(); }));
                    items.add(new Item("close", "Not now", SettingsKit.TEXT, () -> { advisor.dismiss(c, found); rebuild.run(); }));
                    popup(c, row, null, items);
                });
                group.add(row, true);
            });
        }, "FasterOrder").start();
    }

    // ---- Rows -----------------------------------------------------------------------------------

    /**
     * One source: its place in the order ([number], 0 for a source not in use), icon, name, and
     * either the drag handle ([inOrder]) or an add mark. A lossless source at a Lossless order has
     * a green icon; a source switched off for the current network is dimmed and marked Off.
     */
    private static LinearLayout sourceRow(Context c, int number, QualityOrder.Row row, boolean losslessMark, boolean off, boolean inOrder) {
        LinearLayout view = new Divided(c);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setMinimumHeight(SettingsKit.dp(c, 52));
        view.setPaddingRelative(SettingsKit.dp(c, SettingsKit.INSET), 0, SettingsKit.dp(c, 4), 0);
        if (inOrder) {
            TextView place = SettingsKit.text(c, String.valueOf(number), 15, 1, SettingsKit.MUTED);
            place.setGravity(Gravity.CENTER);
            place.setTag("place");
            place.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(SettingsKit.dp(c, 18), -2);
            size.setMarginEnd(SettingsKit.dp(c, 10));
            view.addView(place, size);
        }
        // The extension's own icon, as the store shows it; a green dot on it marks a lossless source.
        int iconPx = SettingsKit.dp(c, 30);
        android.widget.FrameLayout badge = new android.widget.FrameLayout(c);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ImageView icon = new ImageView(c);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        com.music.spotui.extensions.ExtensionIcons.into(icon, row.providerId, row.name, iconPx);
        badge.addView(icon, new android.widget.FrameLayout.LayoutParams(iconPx, iconPx));
        if (losslessMark) {
            View dot = new View(c);
            android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
            fill.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            fill.setColor(SettingsKit.ACCENT);
            fill.setStroke(SettingsKit.dp(c, 2), SettingsKit.GROUP);
            dot.setBackground(fill);
            int dotPx = SettingsKit.dp(c, 11);
            android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(dotPx, dotPx, Gravity.BOTTOM | Gravity.END);
            at.setMargins(0, 0, -SettingsKit.dp(c, 3), -SettingsKit.dp(c, 3));
            badge.addView(dot, at);
            badge.setClipChildren(false);
            view.setClipChildren(false);
        }
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(iconPx, iconPx);
        iconSize.setMarginEnd(SettingsKit.dp(c, 14));
        view.addView(badge, iconSize);
        TextView name = SettingsKit.text(c, row.name, 16, 0, SettingsKit.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setTag("name");
        view.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        if (off) {
            TextView pill = SettingsKit.text(c, Lang.t("Off"), 11.5f, 1, SettingsKit.MUTED);
            pill.setBackground(SettingsKit.round(c, SettingsKit.PRESSED, 8));
            pill.setPadding(SettingsKit.dp(c, 7), SettingsKit.dp(c, 2), SettingsKit.dp(c, 7), SettingsKit.dp(c, 2));
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
            gap.setMarginStart(SettingsKit.dp(c, 8));
            view.addView(pill, gap);
        }
        ImageView end = new ImageView(c);
        end.setScaleType(ImageView.ScaleType.CENTER);
        end.setImageDrawable(new SettingsGlyphs(inOrder ? "handle" : "plus", inOrder ? SettingsKit.FAINT : SettingsKit.ACCENT, SettingsKit.dp(c, 20)));
        end.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.addView(end, new LinearLayout.LayoutParams(SettingsKit.dp(c, 44), SettingsKit.dp(c, 44)));
        if (off) {
            badge.setAlpha(0.45f);
            name.setAlpha(0.45f);
        }
        String spoken = inOrder ? number + ". " + Lang.view(row.name) : Lang.view(row.name);
        if (losslessMark) spoken += ", " + Lang.view("Lossless");
        if (off) spoken += ", " + Lang.view("Off");
        view.setContentDescription(spoken);
        return view;
    }

    /** The Show more row: the number of unused sources and an arrow that points down, or up when [open]. */
    private static View moreRow(Context c, boolean open, int count, Runnable toggle) {
        LinearLayout row = SettingsKit.frame(c, null);
        TextView name = SettingsKit.text(c, open ? "Show less" : "Show more", 16, 0, SettingsKit.ACCENT);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = SettingsKit.text(c, String.valueOf(count), 15, 0, SettingsKit.MUTED);
        row.addView(value);
        ImageView arrow = SettingsKit.chevron(c);
        // Turned from pointing right, also where the layout runs from right to left.
        arrow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        arrow.setRotation(open ? -90f : 90f);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(SettingsKit.dp(c, 18), SettingsKit.dp(c, 22));
        size.setMarginStart(SettingsKit.dp(c, 8));
        row.addView(arrow, size);
        SettingsKit.tappable(row, open ? "Show less" : "Show more", toggle);
        return row;
    }

    /** A row that draws its own hairline at the bottom, from where its name starts, unless it is the last one. */
    private static final class Divided extends LinearLayout {
        private final Paint line = new Paint();
        boolean last;

        Divided(Context c) {
            super(c);
            line.setColor(SettingsKit.LINE);
            line.setStrokeWidth(Math.max(1, getResources().getDisplayMetrics().densityDpi / 320));
            setWillNotDraw(false);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (last || getParent() instanceof SettingsKit.Group) return;
            View name = findViewWithTag("name");
            float start = name == null ? 0 : name.getLeft();
            float y = getHeight() - line.getStrokeWidth() / 2f;
            canvas.drawLine(start, y, getWidth(), y, line);
        }
    }

    // ---- Menus ----------------------------------------------------------------------------------

    /** The menu of the source at [index]: move it to the top, use it on this network, or remove it. */
    private static void menu(Context c, View anchor, QualityOrder.Lineup lineup, int index, boolean downloads,
            String tier, String network, Runnable rebuild) {
        QualityOrder.Row row = lineup.rows.get(index);
        int top = 0;
        if (lineup.getLosslessFirst() && !row.lossless) {
            while (top < lineup.rows.size() && lineup.rows.get(top).lossless) top++;
        }
        final int first = top;
        List<Item> items = new ArrayList<>();
        if (index > first) {
            items.add(new Item("up", "Move to top", SettingsKit.TEXT, () -> {
                QualityOrder.move(c, downloads, tier, index, first);
                rebuild.run();
            }));
        }
        if (network != null) {
            boolean wifi = "wifi_quality".equals(network);
            boolean used = QualityOrder.usedOn(c, wifi, row.kind);
            String label = wifi ? (used ? "Skip on Wi-Fi" : "Use on Wi-Fi") : (used ? "Skip on mobile data" : "Use on mobile data");
            items.add(new Item(wifi ? "wifi" : "cell", label, SettingsKit.TEXT, () -> {
                QualityOrder.setUsedOn(c, wifi, row.kind, !used);
                rebuild.run();
            }));
        }
        if (!row.locked) {
            items.add(new Item("trash", "Remove", SettingsKit.DANGER, () -> {
                QualityOrder.remove(c, downloads, tier, row.providerId);
                rebuild.run();
            }));
        }
        if (items.isEmpty()) {
            Haptics.play(anchor, HapticFeedbackConstants.CLOCK_TICK);
            return;
        }
        popup(c, anchor, null, items);
    }

    /** One menu entry: an optional icon, a label in [color] and what a tap does. */
    private static final class Item {
        final String icon, label;
        final int color;
        final Runnable action;

        Item(String icon, String label, int color, Runnable action) {
            this.icon = icon; this.label = label; this.color = color; this.action = action;
        }
    }

    /** A small rounded menu at the end of [anchor], with an optional [title] above the entries. */
    private static void popup(Context c, View anchor, String title, List<Item> items) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(SettingsKit.round(c, SettingsKit.PRESSED, 14));
        box.setClipToOutline(true);
        box.setElevation(SettingsKit.dp(c, 12));
        box.setPadding(0, SettingsKit.dp(c, 4), 0, SettingsKit.dp(c, 4));
        PopupWindow window = new PopupWindow(box, SettingsKit.dp(c, 230), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        if (title != null) {
            TextView head = SettingsKit.text(c, title, 13, 0, SettingsKit.MUTED);
            head.setPadding(SettingsKit.dp(c, 16), SettingsKit.dp(c, 8), SettingsKit.dp(c, 16), SettingsKit.dp(c, 4));
            box.addView(head);
        }
        for (Item item : items) {
            LinearLayout line = new LinearLayout(c);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setMinimumHeight(SettingsKit.dp(c, 46));
            line.setPadding(SettingsKit.dp(c, 16), 0, SettingsKit.dp(c, 16), 0);
            if (item.icon != null) {
                ImageView icon = new ImageView(c);
                icon.setImageDrawable(new SettingsGlyphs(item.icon, item.color, SettingsKit.dp(c, 19)));
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(SettingsKit.dp(c, 20), SettingsKit.dp(c, 20));
                size.setMarginEnd(SettingsKit.dp(c, 12));
                line.addView(icon, size);
            }
            TextView label = SettingsKit.text(c, item.label, 16, 0, item.color);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            line.setBackground(SettingsKit.press());
            line.setClickable(true);
            line.setFocusable(true);
            Lang.describe(line, item.label);
            line.setOnClickListener(view -> { window.dismiss(); item.action.run(); });
            box.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
        window.setOutsideTouchable(true);
        window.setElevation(SettingsKit.dp(c, 12));
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        window.setAnimationStyle(com.music.spotui.ui.motion.WindowMotion.zoom(c));
        int x = anchor.getWidth() - SettingsKit.dp(c, 230) - SettingsKit.dp(c, 8);
        window.showAsDropDown(anchor, x, -SettingsKit.dp(c, 6));
    }

    // ---- Dragging -------------------------------------------------------------------------------

    /**
     * The rows of an order. A row moves under the finger once it is held on its handle, or pressed
     * for a moment anywhere else; the rows it passes slide out of its way and the numbers follow.
     * At a Lossless order a source stays among its own kind (lossless sources first), as the host
     * asks them. Dropping it saves the new sequence through [onDrop].
     */
    private static final class OrderList extends LinearLayout {
        private final List<View> rows = new ArrayList<>();
        private final List<String> ids = new ArrayList<>();
        private final List<Boolean> lossless = new ArrayList<>();
        private final boolean split;
        private final Consumer<List<String>> onDrop;
        private final int slop;
        private View dragging;
        private int from, target, lo, hi;
        private float startY;

        OrderList(Context c, boolean split, Consumer<List<String>> onDrop) {
            super(c);
            setOrientation(VERTICAL);
            this.split = split;
            this.onDrop = onDrop;
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        /** Adds [row] for the source [id]; a tap on it runs [tap]. */
        void add(View row, String id, boolean isLossless, Runnable tap) {
            if (!rows.isEmpty() && rows.get(rows.size() - 1) instanceof Divided) ((Divided) rows.get(rows.size() - 1)).last = false;
            if (row instanceof Divided) ((Divided) row).last = true;
            rows.add(row);
            ids.add(id);
            lossless.add(isLossless);
            row.setBackground(SettingsKit.press());
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(view -> tap.run());
            row.setOnTouchListener(new Touch(row));
            addView(row, new LayoutParams(-1, -2));
        }

        private final class Touch implements OnTouchListener {
            private final View row;
            private float downX, downY;
            private boolean moved;
            private final Runnable hold;

            Touch(View row) {
                this.row = row;
                hold = () -> { row.setPressed(false); start(row, downY); };
            }

            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX(); downY = event.getRawY(); moved = false;
                        if (event.getX() >= view.getWidth() - SettingsKit.dp(getContext(), 52)) {
                            start(view, downY);
                            return true;
                        }
                        view.setPressed(true);
                        view.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (dragging == view) { move(event.getRawY()); return true; }
                        if (Math.abs(event.getRawY() - downY) > slop || Math.abs(event.getX() - downX) > slop) {
                            moved = true;
                            view.removeCallbacks(hold);
                            view.setPressed(false);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        view.removeCallbacks(hold);
                        if (dragging == view) { drop(); return true; }
                        view.setPressed(false);
                        if (!moved) view.performClick();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        view.removeCallbacks(hold);
                        view.setPressed(false);
                        if (dragging == view) drop();
                        return true;
                    default:
                        return false;
                }
            }
        }

        private void start(View row, float y) {
            if (dragging != null) return;
            dragging = row;
            from = target = rows.indexOf(row);
            startY = y;
            lo = 0; hi = rows.size() - 1;
            if (split) {
                boolean kind = lossless.get(from);
                while (lo < from && lossless.get(lo) != kind) lo++;
                while (hi > from && lossless.get(hi) != kind) hi--;
            }
            requestDisallowInterceptTouchEvent(true);
            row.setTranslationZ(SettingsKit.dp(getContext(), 6));
            row.setBackgroundColor(SettingsKit.PRESSED);
            if (SettingsKit.animations()) row.animate().scaleX(1.02f).scaleY(1.02f).setDuration(120).start();
            Haptics.play(row, HapticFeedbackConstants.LONG_PRESS);
        }

        private void move(float y) {
            View row = dragging;
            float dy = y - startY;
            float min = rows.get(lo).getTop() - row.getTop();
            float max = rows.get(hi).getBottom() - row.getBottom();
            dy = Math.max(min, Math.min(max, dy));
            row.setTranslationY(dy);
            float centre = row.getTop() + dy + row.getHeight() / 2f;
            // A row takes a neighbour's place once its centre has passed 40 % of that row. The held
            // row is clamped to its range, so at the first and last place its centre reaches exactly
            // the middle of the end row; a 50 % threshold would never let it take that place.
            int next = from;
            for (int i = from + 1; i <= hi; i++) {
                View other = rows.get(i);
                if (centre > other.getTop() + other.getHeight() * 0.4f) next = i;
            }
            for (int i = from - 1; i >= lo; i--) {
                View other = rows.get(i);
                if (centre < other.getTop() + other.getHeight() * 0.6f) next = i;
            }
            if (next == target) return;
            target = next;
            Haptics.play(row, HapticFeedbackConstants.CLOCK_TICK);
            int height = row.getHeight();
            for (int i = lo; i <= hi; i++) {
                if (i == from) continue;
                float shift = from < i && i <= target ? -height : target <= i && i < from ? height : 0;
                View other = rows.get(i);
                if (other.getTranslationY() == shift) continue;
                if (SettingsKit.animations()) other.animate().translationY(shift).setDuration(150).start();
                else other.setTranslationY(shift);
            }
            List<Integer> shown = sequence();
            for (int place = 0; place < shown.size(); place++) {
                View number = rows.get(shown.get(place)).findViewWithTag("place");
                if (number instanceof TextView) ((TextView) number).setText(String.valueOf(place + 1));
            }
        }

        /** The positions of the rows in the order they are shown while a row is held at [target]. */
        private List<Integer> sequence() {
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) if (i != from) order.add(i);
            order.add(target, from);
            return order;
        }

        private void drop() {
            View row = dragging;
            dragging = null;
            row.setTranslationZ(0f);
            row.setBackground(SettingsKit.press());
            row.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            if (target == from) {
                row.animate().translationY(0f).setDuration(150).start();
                return;
            }
            float settle = rows.get(target).getTop() - row.getTop();
            List<String> order = new ArrayList<>();
            for (int index : sequence()) order.add(ids.get(index));
            Runnable save = () -> onDrop.accept(order);
            if (SettingsKit.animations()) row.animate().translationY(settle).setDuration(140).withEndAction(save).start();
            else save.run();
        }
    }
}
