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

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Set;

/** Points out one row of a page of Settings: scrolls it into view and pulses a highlight. */
final class RowPointer {
    /** How long the row of a search result is pointed out. */
    private static final int FLASH_MS = 1600;

    private RowPointer() {}

    /**
     * Scrolls the row whose heading is one of [names] into view and pulses a highlight over it.
     * Nothing happens when the page does not show that row at the moment.
     */
    static void point(ScrollView scroll, LinearLayout content, Set<String> names) {
        TextView label = findText(content, names);
        if (label == null) return;
        View row = rowOf(label, content);
        int top = offsetIn(row, content) + content.getTop();
        int above = Math.max(0, (scroll.getHeight() - row.getHeight()) / 3);
        int y = Math.max(0, top - above);
        if (SettingsKit.animations()) {
            scroll.smoothScrollTo(0, y);
        } else {
            scroll.scrollTo(0, y);
        }
        flash(row);
    }

    /** The first visible text view under [view] whose text is one of [names]. */
    private static TextView findText(View view, Set<String> names) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView label && !(view instanceof EditText)) {
            CharSequence text = label.getText();
            if (text != null && names.contains(text.toString().trim())) return label;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), names);
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * The row that holds [label]: the nearest tappable view above it, or the block that sits
     * directly in the page or its group when there is none (a slider or a section header).
     */
    private static View rowOf(View label, LinearLayout content) {
        View view = label;
        while (true) {
            if (view != label && view.isClickable()) return view;
            if (!(view.getParent() instanceof View parent)) return view;
            if (parent == content || parent instanceof SettingsKit.Group) return view;
            view = parent;
        }
    }

    /** The distance from the top of [ancestor] to the top of [view]. */
    private static int offsetIn(View view, View ancestor) {
        int y = 0;
        View step = view;
        while (step != null && step != ancestor) {
            y += step.getTop();
            step = step.getParent() instanceof View parent ? parent : null;
        }
        return y;
    }

    /** Pulses a soft highlight over [row] twice, then removes it. */
    private static void flash(View row) {
        GradientDrawable glow = new GradientDrawable();
        glow.setColor(0x26ffffff);
        Drawable before = row.getForeground();
        Runnable restore = () -> {
            if (row.getForeground() == glow) row.setForeground(before);
        };
        row.setForeground(glow);
        if (!SettingsKit.animations()) {
            row.postDelayed(restore, FLASH_MS);
            return;
        }
        glow.setAlpha(0);
        ValueAnimator pulse = ValueAnimator.ofInt(0, 255, 60, 255, 0);
        pulse.setDuration(FLASH_MS);
        pulse.setStartDelay(280);
        pulse.addUpdateListener(animation -> {
            glow.setAlpha((Integer) animation.getAnimatedValue());
            row.invalidate();
        });
        pulse.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                restore.run();
            }
        });
        pulse.start();
    }
}
