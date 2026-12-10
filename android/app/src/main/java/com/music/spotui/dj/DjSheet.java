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

package com.music.spotui.dj;

import android.app.Activity;
import android.app.Dialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Lets listeners choose a mix, control the DJ session, and see what's playing. */
final class DjSheet implements DjEngine.Listener {
    private static final String[] ASKS = {"Play my recents", "Something new for me", "Deep cuts from my faves", "Night drive mix"};
    private final Activity activity;
    private final DjEngine engine;
    private final DjKit k;
    private final Dialog dialog;
    private final List<TextView> vibeChips = new ArrayList<TextView>();
    private DjStageView stage;
    private TextView setTitle;
    private TextView caption;
    private TextView status;
    private TextView start;
    private TextView skipIntro;
    private TextView applyMix;
    private DjMood draftMood;
    private boolean edited;
    private String pendingPrompt;
    private int promptRequest;
    private String actionLabel = "";
    private LinearLayout liveBox;
    private ImageView nowCover;
    private TextView nowTitle;
    private TextView nowSub;
    private TextView nowWhy;
    private DjGlyphButton down;
    private DjGlyphButton up;
    private EditText ask;
    private LinearLayout comingUp;
    private TextView tuneSummary;
    private SeekBar energyBar;
    private SeekBar moodBar;
    private SeekBar familiarBar;
    private LinearLayout soundBox;
    private String nowKey = "";
    private String upKey = "";
    private DjTaste soundTaste;
    private String coverUrl = "";

    DjSheet(Activity activity) {
        this.activity = activity;
        this.engine = DjEngine.get(activity);
        this.k = new DjKit(activity);
        LinearLayout root = k.column();
        root.setPadding(k.dp(20), k.dp(6), k.dp(20), k.dp(24));
        TextView more = k.button("Settings", k.raised, k.text);
        more.setOnClickListener(v -> new DjSettingsPage(k, engine).show());
        LinearLayout footer = k.column();
        footer.setBackgroundColor(k.bg);
        footer.setPadding(k.dp(20), k.dp(8), k.dp(20), k.dp(12));
        start = k.button("Start DJ", DjKit.RED, 0xffffffff);
        start.setTextSize(16);
        start.setOnClickListener(v -> toggle());
        footer.addView(start, k.wide(0));
        this.dialog = k.page("Spotishit DJ", more, root, footer);
        build(root);
    }

    private void build(LinearLayout root) {
        stage = new DjStageView(activity);
        root.addView(stage);
        setTitle = k.title("", 30, k.text);
        setTitle.setGravity(Gravity.CENTER);
        setTitle.setAccessibilityHeading(true);
        root.addView(setTitle, k.wide(0));
        caption = k.plain("", 15, k.text);
        caption.setGravity(Gravity.CENTER);
        caption.setLineSpacing(k.dp(2), 1f);
        caption.setPadding(k.dp(10), k.dp(8), k.dp(10), 0);
        root.addView(caption, k.wide(0));
        status = k.plain("", 13, k.accent);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, k.dp(6), 0, 0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, k.wide(0));
        skipIntro = k.button("Skip DJ intro", k.raised, k.text);
        skipIntro.setVisibility(View.GONE);
        skipIntro.setOnClickListener(v -> engine.skipTalk());
        root.addView(skipIntro, k.wide(10));

        liveBox = k.column();
        liveBox.addView(k.section("Now playing"));
        LinearLayout nowCard = k.card();
        LinearLayout nowRow = k.row();
        nowCover = k.cover(58, 10);
        nowRow.addView(nowCover);
        LinearLayout nowText = k.column();
        nowText.setPadding(k.dp(12), 0, 0, 0);
        nowTitle = k.bold("", 16, k.text);
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(TextUtils.TruncateAt.END);
        nowText.addView(nowTitle);
        nowSub = k.plain("", 13, k.muted);
        nowSub.setSingleLine(true);
        nowSub.setEllipsize(TextUtils.TruncateAt.END);
        nowText.addView(nowSub);
        nowRow.addView(nowText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nowCard.addView(nowRow);
        nowWhy = k.plain("", 13, k.accent);
        nowWhy.setPadding(0, k.dp(10), 0, 0);
        nowCard.addView(nowWhy);
        LinearLayout controls = k.row();
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, k.dp(16), 0, 0);
        down = new DjGlyphButton(activity, DjGlyphButton.DOWN, k.raised);
        down.setOnClickListener(v -> engine.thumb(false));
        DjGlyphButton ring = new DjGlyphButton(activity, DjGlyphButton.RING, k.raised);
        ring.setOnClickListener(v -> engine.switchItUp());
        up = new DjGlyphButton(activity, DjGlyphButton.UP, k.raised);
        up.setOnClickListener(v -> engine.thumb(true));
        controls.addView(labelled(down, "Less like this"));
        controls.addView(labelled(ring, "Switch it up"));
        controls.addView(labelled(up, "More like this"));
        nowCard.addView(controls);
        liveBox.addView(nowCard);
        liveBox.setVisibility(View.GONE);
        root.addView(liveBox, k.wide(0));
        buildTuner(root);

        LinearLayout askBox = k.column();
        askBox.addView(k.section("Ask your DJ"));
        LinearLayout composer = k.row();
        composer.setBackground(k.stroke(k.raised, k.outline, 28));
        composer.setPadding(k.dp(16), k.dp(4), k.dp(6), k.dp(4));
        ask = new EditText(activity);
        com.music.spotui.stream.Lang.setHint(ask, "Try ‘a night drive mix’");
        ask.setMinimumHeight(k.dp(48));
        ask.setHintTextColor(k.muted);
        ask.setTextColor(k.text);
        ask.setTextSize(15);
        ask.setBackground(null);
        ask.setSingleLine(true);
        ask.setImeOptions(EditorInfo.IME_ACTION_SEND);
        ask.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                send(ask.getText().toString());
                return true;
            }
            return false;
        });
        composer.addView(ask, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView go = k.button("Send", k.accent, DjKit.INK);
        com.music.spotui.stream.Lang.describe(go, "Send to DJ");
        go.setOnClickListener(v -> send(ask.getText().toString()));
        composer.addView(go);
        askBox.addView(composer);
        HorizontalScrollView asks = new HorizontalScrollView(activity);
        asks.setHorizontalScrollBarEnabled(false);
        LinearLayout askRow = k.row();
        askRow.setPadding(0, k.dp(10), 0, 0);
        for (String a : ASKS) {
            TextView chip = k.button(a, k.raised, k.text);
            chip.setOnClickListener(v -> send(a));
            askRow.addView(chip, k.gap(8));
        }
        asks.addView(askRow);
        askBox.addView(asks);
        root.addView(askBox, k.wide(0));
        TextView playlist = k.button("Make a playlist with AI", k.raised, k.text);
        playlist.setOnClickListener(v -> {
            dialog.dismiss();
            com.music.spotui.ui.create.CreateFlow.openAi();
        });
        root.addView(playlist, k.wide(12));

        LinearLayout comingBox = k.column();
        comingBox.addView(k.section("Coming up"));
        comingUp = k.column();
        comingBox.addView(comingUp);
        root.addView(comingBox, k.wide(0));

        soundBox = k.column();
        root.addView(disclosure("Your sound", soundBox), k.wide(20));
        root.addView(soundBox, k.wide(12));

        draftMood = engine.mood.copy();
        syncSliders(draftMood);
        dialog.setOnShowListener(d -> {
            engine.listen(this, true);
            engine.warm();
            refresh();
        });
        dialog.setOnDismissListener(d -> {
            promptRequest++;
            engine.listen(this, false);
        });
    }

    private void buildTuner(LinearLayout root) {
        LinearLayout tune = k.card();
        TextView heading = k.title("Choose a vibe", 22, k.text);
        heading.setAccessibilityHeading(true);
        tune.addView(heading);
        tuneSummary = k.plain("", 13, k.muted);
        tune.addView(tuneSummary, k.wide(5));
        LinearLayout row = null;
        for (int i = 0; i < DjMood.PRESETS.length; i++) {
            if (i % 3 == 0) {
                row = k.row();
                row.setGravity(Gravity.TOP);
                tune.addView(row, k.wide(8));
            }
            String name = DjMood.PRESETS[i];
            TextView chip = k.chip(name, false);
            chip.setOnClickListener(v -> {
                draftMood = DjMood.preset(name);
                syncSliders(draftMood);
                mixEdited();
            });
            vibeChips.add(chip);
            row.addView(chip, weight(i % 3 != 2));
        }

        LinearLayout details = k.column();
        tune.addView(disclosure("Fine-tune mix", details), k.wide(12));
        energyBar = slider(details, "Energy", "Calm", "High energy", DjFeatures.ENERGY);
        moodBar = slider(details, "Mood", "Dark", "Bright", DjFeatures.VALENCE);
        familiarBar = slider(details, "Familiarity", "Favorites", "New finds", -1);
        tune.addView(details, k.wide(0));

        applyMix = k.button("Apply mix", DjKit.RED, 0xffffffff);
        applyMix.setVisibility(View.GONE);
        applyMix.setOnClickListener(v -> {
            if (!engine.active || !edited || pendingPrompt != null) {
                return;
            }
            edited = false;
            engine.remix(draftMood.copy(), "");
            refresh();
        });
        tune.addView(applyMix, k.wide(12));
        root.addView(tune, k.wide(18));
    }

    private TextView disclosure(String label, LinearLayout details) {
        TextView control = k.button(label, k.raised, k.text);
        details.setVisibility(View.GONE);
        k.disclosureState(control, label, false);
        control.setOnClickListener(v -> {
            boolean open = details.getVisibility() != View.VISIBLE;
            if (open) {
                k.reveal(details);
                if (details == soundBox) {
                    renderSound();
                }
            } else {
                details.setVisibility(View.GONE);
            }
            k.disclosureState(control, label, open);
        });
        return control;
    }

    private void toggle() {
        if (pendingPrompt != null) {
            promptRequest++;
            pendingPrompt = null;
        } else if (engine.active || engine.starting) {
            engine.stop();
        } else {
            edited = false;
            engine.start(draftMood.copy());
        }
        refresh();
    }

    private void mixEdited() {
        edited = !draftMood.line().equals(engine.mood.line());
        if (!engine.active && !engine.starting && pendingPrompt == null) {
            engine.mood = draftMood.copy();
            engine.settings.put("mood", draftMood.line());
            edited = false;
        }
        renderTuner();
    }

    private void renderTuner() {
        com.music.spotui.stream.Lang.setText(tuneSummary, vibeLine());
        for (int i = 0; i < vibeChips.size(); i++) {
            TextView chip = vibeChips.get(i);
            boolean selected = DjMood.PRESETS[i].equals(draftMood.name);
            if (chip.isSelected() != selected) {
                k.select(chip, selected);
            }
        }
        applyMix.setVisibility(engine.active && edited && pendingPrompt == null ? View.VISIBLE : View.GONE);
    }

    private View labelled(View button, String name) {
        LinearLayout box = k.column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(button);
        TextView t = k.plain(name, 11, k.muted);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, k.dp(6), 0, 0);
        box.addView(t);
        box.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return box;
    }

    private SeekBar slider(LinearLayout parent, String name, String left, String right, int dimension) {
        TextView label = k.bold(name, 15, k.text);
        parent.addView(label, k.wide(14));
        SeekBar bar = k.slider();
        bar.setId(View.generateViewId());
        label.setLabelFor(bar.getId());
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    if (dimension < 0) {
                        draftMood.familiarity = 1f - progress / 100f;
                    } else {
                        draftMood.override(dimension, progress / 100f, 0.9f);
                    }
                    mixEdited();
                }
            }

            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        parent.addView(bar);
        LinearLayout ends = k.row();
        ends.addView(k.plain(left, 12, k.muted), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ends.addView(k.plain(right, 12, k.muted));
        parent.addView(ends);
        return bar;
    }

    private void syncSliders(DjMood m) {
        energyBar.setProgress(Math.round(m.weight[DjFeatures.ENERGY] > 0.1f ? m.target[DjFeatures.ENERGY] * 100 : 50));
        moodBar.setProgress(Math.round(m.weight[DjFeatures.VALENCE] > 0.1f ? m.target[DjFeatures.VALENCE] * 100 : 50));
        familiarBar.setProgress(Math.round((1 - m.familiarity) * 100));
    }

    private String vibeLine() {
        List<String> parts = new ArrayList<String>();
        parts.add(draftMood.name);
        int energy = energyBar.getProgress();
        int mood = moodBar.getProgress();
        int fresh = familiarBar.getProgress();
        if (draftMood.weight[DjFeatures.ENERGY] > 0.1f) {
            parts.add(energy < 35 ? "Calm" : energy > 65 ? "High energy" : "Medium energy");
        }
        if (draftMood.weight[DjFeatures.VALENCE] > 0.1f) {
            parts.add(mood < 35 ? "Darker mood" : mood > 65 ? "Brighter mood" : "Balanced mood");
        }
        parts.add(fresh < 25 ? "Mostly favorites" : fresh > 75 ? "Mostly new" : "Familiar and new");
        return TextUtils.join("  ·  ", parts);
    }

    private void send(String raw) {
        final String prompt = raw == null ? "" : raw.trim();
        if (prompt.length() == 0 || engine.starting || pendingPrompt != null) {
            return;
        }
        ask.setText("");
        ask.clearFocus();
        InputMethodManager ime = (InputMethodManager) activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
        if (ime != null) {
            ime.hideSoftInputFromWindow(ask.getWindowToken(), 0);
        }
        pendingPrompt = prompt;
        final int request = ++promptRequest;
        final DjMood base = DjMood.preset("For you");
        base.familiarity = draftMood.familiarity;
        refresh();
        engine.runAi(() -> {
            DjMood m;
            DjLlm llm = new DjLlm(engine.settings);
            try {
                m = llm.usable() ? llm.interpret(prompt, base) : DjMood.fromPrompt(prompt, base);
            } catch (Throwable error) {
                m = DjMood.fromPrompt(prompt, base);
            }
            final DjMood result = m;
            activity.runOnUiThread(() -> {
                if (request != promptRequest) {
                    return;
                }
                pendingPrompt = null;
                edited = false;
                if (engine.active) {
                    engine.remix(result, "Okay, " + result.name.toLowerCase(Locale.ROOT) + ". Let's go.");
                } else {
                    engine.start(result);
                }
                refresh();
            });
        });
    }

    void show() {
        dialog.show();
    }

    @Override
    public void changed() {
        if (dialog.isShowing()) {
            refresh();
        }
    }

    private void refresh() {
        boolean live = engine.active || engine.starting;
        DjMood m = engine.mood;
        DjEngine.Planned now = engine.current();
        if (!edited && !draftMood.line().equals(m.line())) {
            draftMood = m.copy();
            syncSliders(draftMood);
        }
        stage.set(live, engine.talking);
        com.music.spotui.stream.Lang.setText(setTitle, engine.active && now != null
                ? DjPlanner.laneName(now.pick.lane, m) : engine.starting ? "Getting your mix ready" : "Music for your mood");
        String spoken = engine.caption;
        String headline = pendingPrompt == null
                ? (live ? spoken : "Pick a vibe or ask for a mix.")
                : "“" + pendingPrompt + "”";
        com.music.spotui.stream.Lang.setText(caption, headline);
        caption.setVisibility(headline.isEmpty() ? View.GONE : View.VISIBLE);

        String progress = pendingPrompt != null ? "Finding tracks for your request…"
                : engine.starting ? engine.status
                : !engine.active && (engine.status.startsWith("Not enough") || engine.status.startsWith("DJ couldn't"))
                        ? engine.status : "";
        if (!TextUtils.equals(status.getTag() instanceof String ? (String) status.getTag() : "", progress)) {
            status.setTag(progress);
            com.music.spotui.stream.Lang.setText(status, progress);
        }
        status.setVisibility(progress.isEmpty() ? View.GONE : View.VISIBLE);
        skipIntro.setVisibility(engine.talking ? View.VISIBLE : View.GONE);

        String nextAction = pendingPrompt != null ? "Cancel request" : engine.starting ? "Cancel start"
                : engine.active ? "Stop DJ" : "Start DJ";
        if (!nextAction.equals(actionLabel)) {
            actionLabel = nextAction;
            com.music.spotui.stream.Lang.setText(start, actionLabel);
            k.action(start, k.round(live || pendingPrompt != null ? k.raised : DjKit.RED, 24));
        }
        if (engine.active && now != null) {
            if (liveBox.getVisibility() != View.VISIBLE) {
                k.reveal(liveBox);
            }
        } else {
            liveBox.setVisibility(View.GONE);
        }
        if (now != null) {
            String key = now.pick.track.sid;
            if (!key.equals(nowKey)) {
                nowKey = key;
                com.music.spotui.stream.Lang.setText(nowTitle, now.pick.track.title);
                com.music.spotui.stream.Lang.setText(nowSub, now.pick.track.artist);
                com.music.spotui.stream.Lang.setText(nowWhy, now.pick.reason);
                if (!now.pick.track.cover.equals(coverUrl)) {
                    coverUrl = now.pick.track.cover;
                    nowCover.setImageDrawable(null);
                    k.load(nowCover, coverUrl);
                }
            }
            int thumb = engine.currentThumb();
            down.setOn(thumb < 0);
            up.setOn(thumb > 0);
        }
        renderTuner();
        renderComingUp(now);
        if (soundBox.getVisibility() == View.VISIBLE) {
            renderSound();
        }
    }

    private void renderComingUp(DjEngine.Planned now) {
        List<DjEngine.Planned> items = engine.upcoming(8);
        StringBuilder sig = new StringBuilder(String.valueOf(engine.active));
        for (DjEngine.Planned p : items) {
            sig.append(p.pick.track.sid).append(p == now ? '*' : ',');
        }
        if (sig.toString().equals(upKey)) {
            return;
        }
        upKey = sig.toString();
        comingUp.removeAllViews();
        int shown = 0;
        LinearLayout card = k.card();
        for (DjEngine.Planned p : items) {
            if (shown >= 5) {
                break;
            }
            if (p == now) {
                continue;
            }
            LinearLayout row = k.row();
            row.setPadding(0, shown == 0 ? 0 : k.dp(12), 0, 0);
            ImageView art = k.cover(44, 8);
            k.load(art, p.pick.track.cover);
            row.addView(art);
            LinearLayout text = k.column();
            text.setPadding(k.dp(12), 0, 0, 0);
            TextView name = k.bold(p.pick.track.title, 14, k.text);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(name);
            TextView why = k.plain(p.pick.track.leadDisplay() + "  ·  " + p.pick.reason, 12, k.muted);
            why.setSingleLine(true);
            why.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(why);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            card.addView(row);
            shown++;
        }
        if (shown == 0) {
            card.addView(k.plain(engine.active ? "Lining up the next songs…" : "Your next songs show up here once the DJ starts.", 13, k.muted));
        }
        comingUp.addView(card);
    }

    private void renderSound() {
        DjTaste t = engine.lastTaste();
        if (t == null || t == soundTaste) {
            if (t == null && soundBox.getChildCount() == 0) {
                soundBox.addView(k.plain("Reading your listening history…", 13, k.muted));
            }
            return;
        }
        soundTaste = t;
        soundBox.removeAllViews();
        LinearLayout grid1 = k.row();
        LinearLayout grid2 = k.row();
        grid1.addView(tile(String.valueOf(t.totalPlays), "plays analysed"), weight(true));
        grid1.addView(tile(String.valueOf(t.totalMs / 3600000L), "hours listened"), weight(false));
        grid2.addView(tile(String.valueOf(t.liked.size()), "liked songs"), weight(true));
        grid2.addView(tile(String.valueOf(engine.pool.size()), "songs in the crate"), weight(false));
        soundBox.addView(grid1);
        soundBox.addView(grid2, k.wide(8));

        List<DjTaste.Stat> lately = t.topArtists(true, 10);
        if (!lately.isEmpty()) {
            soundBox.addView(k.bold("Lately you're into", 14, k.text), k.wide(20));
            HorizontalScrollView scroll = new HorizontalScrollView(activity);
            scroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = k.row();
            for (DjTaste.Stat a : lately) {
                chips.addView(k.chip(a.display.length() > 0 ? a.display : a.key, false), k.gap(8));
            }
            scroll.addView(chips);
            soundBox.addView(scroll, k.wide(8));
        }
        List<DjTaste.Stat> repeat = t.topTracks(true, 4);
        if (!repeat.isEmpty()) {
            LinearLayout card = k.card();
            card.addView(k.bold("On repeat", 14, k.text));
            for (DjTaste.Stat s : repeat) {
                DjTrack track = engine.catalog.get(s.key);
                LinearLayout row = k.row();
                row.setPadding(0, k.dp(10), 0, 0);
                ImageView art = k.cover(40, 6);
                if (track != null) {
                    k.load(art, track.cover);
                }
                row.addView(art);
                LinearLayout text = k.column();
                text.setPadding(k.dp(12), 0, 0, 0);
                TextView name = k.bold(track != null ? track.title : s.display, 14, k.text);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                text.addView(name);
                text.addView(k.plain((track != null ? track.leadDisplay() + "  ·  " : "") + s.recentCompletes + " full plays in 2 weeks", 12, k.muted));
                row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                card.addView(row);
            }
            soundBox.addView(card, k.wide(16));
        }
        DjFeatures sound = t.centroidShort.conf > 0.2f ? t.centroidShort : t.centroidLong;
        if (sound.conf > 0.2f) {
            LinearLayout card = k.card();
            card.addView(k.bold("Your vibe right now", 14, k.text));
            card.addView(k.meter("Energy", sound.v[DjFeatures.ENERGY], "laid back", "high energy"), k.wide(12));
            card.addView(k.meter("Mood", sound.v[DjFeatures.VALENCE], "dark", "bright"), k.wide(12));
            card.addView(k.meter("Danceability", sound.v[DjFeatures.DANCE], "low", "high"), k.wide(12));
            List<String> tags = t.topTags(6);
            if (!tags.isEmpty()) {
                TextView styles = k.plain("Styles: " + String.join(", ", tags), 12, k.muted);
                styles.setPadding(0, k.dp(12), 0, 0);
                card.addView(styles);
            }
            soundBox.addView(card, k.wide(16));
        }
        LinearLayout habits = k.card();
        habits.addView(k.bold("Habits", 14, k.text));
        habits.addView(k.plain("You listen most in the " + DjTaste.PART_NAMES[t.activePart()] + ". You explore new artists "
                + (t.exploreRate > 0.35 ? "a lot" : t.exploreRate > 0.15 ? "sometimes" : "rarely") + ".", 13, k.text), k.wide(6));
        List<DjTaste.Stat> skipped = t.skipProne(4);
        if (!skipped.isEmpty()) {
            habits.addView(k.plain("You usually skip " + DjTaste.names(skipped) + ".", 13, k.muted), k.wide(6));
        }
        if (!t.loved.isEmpty() || !t.banned.isEmpty()) {
            habits.addView(k.plain(t.loved.size() + " thumbs up · " + t.banned.size() + " thumbs down", 12, k.muted), k.wide(6));
        }
        soundBox.addView(habits, k.wide(16));
    }

    private LinearLayout.LayoutParams weight(boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (first) {
            lp.rightMargin = k.dp(8);
        }
        return lp;
    }

    private View tile(String value, String name) {
        LinearLayout box = k.card();
        box.addView(k.title(value, 26, k.text));
        TextView label = k.plain(name, 12, k.muted);
        label.setPadding(0, k.dp(4), 0, 0);
        box.addView(label);
        return box;
    }
}
