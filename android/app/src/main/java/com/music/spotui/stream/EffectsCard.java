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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The sound effects inside the speed card: one row of chips, or all of them below each other after
 * "Expand all".
 */
final class EffectsCard extends GlassCard {
    private static final String TAG = "spotishit_fx_card";

    /** The icon of each effect of {@link SoundScenes#NAMES}. */
    static final int[] SCENE_ICONS = {
        SoundIcons.SNAIL,
        SoundIcons.ROCKET,
        SoundIcons.MOON,
        SoundIcons.SPIN,
        SoundIcons.ROCKET,
        SoundIcons.HALL,
        SoundIcons.BASS,
        SoundIcons.BALANCE,
        SoundIcons.MIC,
        SoundIcons.WAVE,
        SoundIcons.SPARK,
        SoundIcons.SNAIL,
        SoundIcons.DEVICE,
        SoundIcons.SPEAKER,
        SoundIcons.WATER,
        SoundIcons.RADIO,
        SoundIcons.HOLD,
        SoundIcons.VIDEO,
        SoundIcons.MIC,
        SoundIcons.UP,
        SoundIcons.DOWN,
        SoundIcons.HALL,
        SoundIcons.ALBUM,
        SoundIcons.RADIO
    };

    /** Receives an effect chosen here, to be saved where the speed card points. */
    interface Target {
        void set(boolean on, float[] values);
    }

    private final Target target;
    private final LinearLayout row;
    private final FlowRow all;
    private final TextView expand;
    private boolean expanded;

    /** What the chips show, so they are built again only when that changed. */
    private String shown;

    EffectsCard(Context context, Target target) {
        super(context);
        this.target = target;
        setTag(TAG);
        setBackground(null);
        setPadding(0, dp(12), 0, 0);
        head.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        expand = CardStyle.chip(context, "Expand all", false, 40, this::toggle);
        expand.setMaxLines(1);
        head.addView(expand);
        row = addRow(8);
        all = new FlowRow(context, dp(8));
        addView(all, CardStyle.below(context, 8));
        all.setVisibility(GONE);
        sync();
    }

    private void toggle() {
        expanded = !expanded;
        String label = expanded ? "Show less" : "Expand all";
        Lang.setText(expand, label);
        Lang.describe(expand, label);
        refresh();
        NowLayout.relayout(this);
    }

    /** Builds the chips again even when the song and its effect are the same. */
    private void refresh() {
        shown = null;
        sync();
    }

    @Override
    void sync() {
        PlayingSong now = PlayingSong.now();
        SoundEffect current = SpeedsAndEffects.fxFor(context, now.track, now.context);
        boolean on = current.changesSound() || current.changesSpeed();
        String scene = on ? SoundScenes.nameOf(current.values) : "";
        String state = on + "|" + scene + "|" + now.track + "|" + now.context;
        if (state.equals(shown)) return;
        shown = state;
        ((View) row.getParent()).setVisibility(expanded ? GONE : VISIBLE);
        all.setVisibility(expanded ? VISIBLE : GONE);
        row.removeAllViews();
        all.removeAllViews();
        addEffects(on, SoundScenes.indexOf(scene), current.values.clone());
    }

    /**
     * Adds "Off", every effect and "Fine-tune". [chosen] is the effect in use, or below 0 when the
     * values match none of them.
     */
    private void addEffects(boolean on, int chosen, float[] values) {
        add(SoundIcons.CLOSE, "Off", !on, () -> choose(false, values));
        if (on && chosen < 0) add(SoundIcons.EQ, "Custom", true, () -> {});
        for (int i = 0; i < SoundScenes.NAMES.length; i++) {
            float[] scene = SoundScenes.VALUES[i];
            boolean selected = on && chosen == i;
            add(SCENE_ICONS[i], SoundScenes.NAMES[i], selected, () -> choose(true, scene));
        }
        // Each effect's own slider (echo, room size, vocal remover and the rest) is on the Sound
        // effects page, which opens from here rather than from Settings.
        add(SoundIcons.GEAR, "Fine-tune", false, () -> SettingsHome.openAt(TuneUi.EFFECTS));
    }

    private void choose(boolean on, float[] values) {
        target.set(on, values);
        refresh();
    }

    private void add(int icon, String label, boolean on, Runnable action) {
        TextView chip = chip(icon, label, on, action);
        if (expanded) {
            all.addView(chip, new ViewGroup.LayoutParams(-2, -2));
        } else {
            addTo(row, chip);
        }
    }
}
