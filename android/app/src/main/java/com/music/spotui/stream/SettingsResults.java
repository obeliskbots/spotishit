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
import android.graphics.drawable.Drawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The results of the search field of Settings: matching pages and settings from {@link
 * SettingsIndex}, ranked by {@link SettingsSearch}, in place of the rows of the home.
 */
final class SettingsResults {
    static final String SEARCH_LOG = "SettingsSearch";

    /** The most results shown for one query. */
    private static final int RESULT_LIMIT = 40;

    /**
     * The search index and the app language it was translated for, shared by every Settings screen.
     */
    private static volatile SettingsSearch.Index searchIndex;

    private static volatile String searchIndexTag;

    private final SettingsHome settings;
    private final Context context;
    private final LinearLayout content;
    private final EditText field;

    /**
     * Whether the search index is being built on a background thread. Read and written on the main
     * thread.
     */
    private boolean indexing;

    SettingsResults(SettingsHome settings, EditText field) {
        this.settings = settings;
        this.field = field;
        context = settings.context;
        content = settings.content;
    }

    /** The search index for the current app language, or null while it has not been built. */
    private static SettingsSearch.Index readyIndex() {
        SettingsSearch.Index index = searchIndex;
        return index != null && Lang.tag().equals(searchIndexTag) ? index : null;
    }

    /**
     * Builds the search index on a background thread, translating every title and page name once.
     * When it is ready, the results for the text typed so far are shown.
     */
    void prepare() {
        if (indexing || readyIndex() != null) return;
        indexing = true;
        String tag = Lang.tag();
        Thread worker = new Thread(() -> buildIndex(tag), "settings-search-index");
        worker.setDaemon(true);
        worker.start();
    }

    /** Builds the index for the language [tag] and hands it to the main thread. */
    private void buildIndex(String tag) {
        SettingsSearch.Index built = null;
        try {
            built = new SettingsSearch.Index(SettingsIndex.entries(), Lang::view);
        } catch (Throwable error) {
            Log.w(SEARCH_LOG, "Settings search index failed", error);
        }
        SettingsSearch.Index index = built;
        settings.root.post(() -> {
            indexing = false;
            if (index == null) return;
            searchIndex = index;
            searchIndexTag = tag;
            String query = settings.query();
            if (!query.isEmpty() && settings.homeShown()) show(query);
        });
    }

    /**
     * Replaces the home rows with the results for [query], or a short note when nothing matches.
     */
    void show(String query) {
        SettingsSearch.Index index = readyIndex();
        if (index == null) {
            prepare();
            return;
        }
        content.removeAllViews();
        SettingsSearch.Results results = index.search(query, RESULT_LIMIT);
        if (results.hits.isEmpty()) {
            emptyResults(query);
        } else {
            for (SettingsSearch.Hit hit : results.hits) resultRow(hit);
            if (results.total > results.hits.size())
                SettingsKit.footer(content, "Keep typing to narrow the list.");
        }
        settings.toTop();
    }

    /**
     * One search result: the icon of the section it belongs to, the name with the typed words in
     * the accent colour, and the pages that lead to it.
     */
    private void resultRow(SettingsSearch.Hit hit) {
        String section = hit.entry.root();
        LinearLayout row = SettingsKit.frame(context, sectionMark(section));
        LinearLayout labels = settings.column();
        TextView name = SettingsKit.text(context, "", 16, 0, SettingsKit.TEXT);
        name.setText(marked(hit));
        labels.addView(name);
        String where = hit.path.isEmpty() ? Lang.t("Settings") : hit.path;
        TextView path = SettingsKit.text(context, "", 13, 0, SettingsKit.MUTED);
        path.setText(where);
        path.setSingleLine(true);
        path.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = settings.dp(3);
        labels.addView(path, gap);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams chevron =
                new LinearLayout.LayoutParams(settings.dp(18), settings.dp(22));
        chevron.setMarginStart(settings.dp(4));
        row.addView(SettingsKit.chevron(context), chevron);
        SettingsKit.tappable(row, hit.title, () -> settings.openResult(hit.entry));
        row.setContentDescription(Lang.view(hit.title) + ", " + where);
        SettingsKit.slot(content).add(row, true);
    }

    /** The name of [hit] with the typed words in the accent colour. */
    private static SpannableString marked(SettingsSearch.Hit hit) {
        SpannableString text = new SpannableString(hit.title);
        for (int i = 0; i + 1 < hit.ranges.length; i += 2) {
            int start = Math.max(0, hit.ranges[i]);
            int end = Math.min(hit.title.length(), hit.ranges[i + 1]);
            if (start >= end) continue;
            ForegroundColorSpan accent = new ForegroundColorSpan(SettingsKit.ACCENT);
            text.setSpan(accent, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }

    /** The note shown when no setting matches [query], with a few words to try instead. */
    private void emptyResults(String query) {
        TextView heading = SettingsKit.text(context, "No settings found", 17, 1, SettingsKit.TEXT);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(settings.dp(24), settings.dp(36), settings.dp(24), settings.dp(6));
        content.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        TextView line = SettingsKit.text(context, "", 13, 0, SettingsKit.MUTED);
        line.setText(Lang.format("Nothing matches \"{}\".", query));
        line.setGravity(Gravity.CENTER);
        line.setPadding(settings.dp(24), 0, settings.dp(24), settings.dp(8));
        content.addView(line, new LinearLayout.LayoutParams(-1, -2));
        String[] words = SettingsIndex.SUGGESTIONS;
        LinearLayout chips =
                SettingsRows.chips(
                        context, content, words, -1, pick -> searchFor(words[pick]), null);
        if (chips.getParent() instanceof HorizontalScrollView scroller)
            scroller.setFillViewport(true);
        chips.setGravity(Gravity.CENTER);
    }

    /** Puts the suggested word [word] in the search field, in the app language. */
    private void searchFor(String word) {
        String shown = Lang.t(word);
        field.setText(shown);
        field.setSelection(shown.length());
    }

    /** The icon of the Settings section [name]. */
    private Drawable sectionMark(String name) {
        return settings.line(switch (name) {
            case "Appearance" -> "palette";
            case "Sound" -> "sound";
            case "Now Playing" -> "cards";
            case "Playback" -> "playback";
            case "Controls" -> "controls";
            case "Data and storage" -> "storage";
            case "Account" -> "account";
            case "Language" -> "language";
            case "Extensions" -> "extensions";
            case "Spotishit TV" -> "tv";
            default -> "about";
        });
    }
}
