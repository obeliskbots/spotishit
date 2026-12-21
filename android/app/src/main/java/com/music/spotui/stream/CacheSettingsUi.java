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

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.cache.CacheSettings;
import com.music.spotui.cache.PlaybackCache;
import com.music.spotui.cache.StorageBudget;
import com.music.spotui.update.AppNotice;
import java.util.ArrayList;
import java.util.List;

/**
 * The "Storage" group of Settings > Data and storage: a meter of everything the app stores (the
 * user data and cache Android shows for it) against the storage limit, with the largest groups
 * named, the limit itself (automatic by default, see CacheSettings), the playback cache switches
 * and an action that clears the cache. The limit is shared: the cached songs receive what the
 * other groups leave (see StorageBudget). Songs downloaded to the music folder are outside the
 * app's storage and are never counted or removed here.
 *
 * <p>The limit is chosen on its own Settings page ([#openLimit]): Automatic, a list of sizes, or a
 * size typed in megabytes or gigabytes.
 */
final class CacheSettingsUi {

    private CacheSettingsUi() { }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** The views that [refresh] fills in once the storage has been measured. */
    private static final class Meter {
        TextView used, limit;
        LinearLayout bar, legend;
        /** The reading the views show now. */
        Reading shown;
    }

    /** One group of the breakdown as drawn: its colour, glyph, short label and size. */
    private static final class Part {
        final int color;
        final String glyph, label;
        final long bytes;

        Part(int color, String glyph, String label, long bytes) {
            this.color = color;
            this.glyph = glyph;
            this.label = label;
            this.bytes = bytes;
        }
    }

    /** One measurement as the meter shows it. */
    private static final class Reading {
        long total, effective;
        final List<Part> parts = new ArrayList<>();

        /** Whether [other] would draw the same meter, so a new measurement changes nothing on screen. */
        boolean looksLike(Reading other) {
            if (other == null || !CacheSettings.INSTANCE.format(total).equals(CacheSettings.INSTANCE.format(other.total))
                    || !CacheSettings.INSTANCE.format(effective).equals(CacheSettings.INSTANCE.format(other.effective))
                    || parts.size() != other.parts.size()) return false;
            for (int i = 0; i < parts.size(); i++) {
                Part a = parts.get(i), b = other.parts.get(i);
                if (!a.label.equals(b.label) || !CacheSettings.INSTANCE.format(a.bytes).equals(CacheSettings.INSTANCE.format(b.bytes))) return false;
            }
            return true;
        }
    }

    /**
     * The last reading drawn in this process. The page opens on it and is measured again in the
     * background, so the meter does not start empty and the rows under it do not move.
     */
    private static volatile Reading lastReading;

    /** Groups drawn separately in the breakdown; smaller ones are summed as "Other". */
    private static final int SHOWN_PARTS = 6;

    static final String LIMIT_TITLE = "Storage limit";

    static void append(Context context, LinearLayout content, SoundSettings.Host host) {
        SettingsKit.header(content, "Storage");
        Meter meter = new Meter();
        SettingsKit.block(content, meter(context, meter));
        // The master switch of the cache (the old "Persistent Spotify cache" row). Off: nothing is
        // kept on disk and every song streams again when it plays.
        android.content.SharedPreferences prefs = context.getSharedPreferences("settings_prefs", 0);
        SettingsKit.switchRow(content, null, "Cache songs on this phone", "Off: songs stream every time",
                prefs.getBoolean("spotify_playback_cache_enabled", true),
                (button, checked) -> prefs.edit().putBoolean("spotify_playback_cache_enabled", checked).apply());
        // The limit's value is read now (preferences only), so the row does not change after it is drawn.
        meter.limit = SettingsKit.row(content, null, LIMIT_TITLE, limitValue(context), () -> openLimit(context, host, meter.used));
        SettingsKit.switchRow(content, null, "Smart caching", "Prepare the songs you are likely to play",
                CacheSettings.INSTANCE.smartPrefetch(context),
                (button, checked) -> CacheSettings.INSTANCE.setSmartPrefetch(context, checked));
        SettingsKit.switchRow(content, null, "Keep favourites whole on Wi-Fi", "",
                CacheSettings.INSTANCE.deepCacheFavorites(context),
                (button, checked) -> CacheSettings.INSTANCE.setDeepCacheFavorites(context, checked));
        SettingsKit.switchRow(content, null, "Whole songs on mobile data", "Off: only the first seconds",
                CacheSettings.INSTANCE.cellularFullTracks(context),
                (button, checked) -> CacheSettings.INSTANCE.setCellularFullTracks(context, checked));
        SettingsKit.group(content);
        SettingsKit.action(content, null, "Clear playback cache", SettingsKit.DANGER, () -> confirmClear(context, () -> refresh(context, meter, false)));
        refresh(context, meter, true);
    }

    /** The limit row's value: "Automatic · 5.2 GB", or the chosen size exactly. */
    private static String limitValue(Context context) {
        long limit = CacheSettings.INSTANCE.limitBytes(context);
        return CacheSettings.INSTANCE.isAutomatic(context)
                ? Lang.t("Automatic") + " · " + CacheSettings.INSTANCE.format(limit)
                : CacheSettings.formatLimit(limit);
    }

    /**
     * The meter: the space in use against the limit, a bar split into the groups' colours, and the
     * groups as a two-column grid of icons with their sizes. It is drawn from the last reading (or
     * the last sweep's) at once, and a fresh measurement replaces it only when it looks different.
     */
    private static View meter(Context context, Meter meter) {
        LinearLayout block = new LinearLayout(context);
        block.setOrientation(LinearLayout.VERTICAL);
        int side = SettingsKit.dp(context, SettingsKit.INSET);
        block.setPadding(side, SettingsKit.dp(context, 14), side, SettingsKit.dp(context, 16));
        meter.used = SettingsKit.text(context, "", 22, 2, SettingsKit.TEXT);
        block.addView(meter.used, new LinearLayout.LayoutParams(-1, -2));
        meter.bar = new LinearLayout(context);
        meter.bar.setBackground(SettingsKit.round(context, 0xff3a3a3c, 4));
        meter.bar.setClipToOutline(true);
        LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(-1, SettingsKit.dp(context, 8));
        barSize.topMargin = SettingsKit.dp(context, 12);
        block.addView(meter.bar, barSize);
        meter.legend = new LinearLayout(context);
        meter.legend.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams legendSize = new LinearLayout.LayoutParams(-1, -2);
        legendSize.topMargin = SettingsKit.dp(context, 4);
        block.addView(meter.legend, legendSize);
        Reading start = lastReading != null ? lastReading : fromLastSweep(context);
        if (start != null) {
            show(context, meter, start);
        } else {
            // Nothing measured yet in this process: the space of three rows is kept, so the page
            // does not grow when the first measurement arrives.
            meter.used.setText(" ");
            meter.legend.setMinimumHeight(SettingsKit.dp(context, 3 * 44));
        }
        return block;
    }

    /** A reading from the breakdown of the cache's last sweep, or null before the first sweep. */
    private static Reading fromLastSweep(Context context) {
        StorageBudget.Breakdown breakdown = StorageBudget.INSTANCE.getLast();
        if (breakdown == null) return null;
        return reading(breakdown, CacheSettings.INSTANCE.effectiveLimitBytes(context, breakdown.getTotal()));
    }

    private static Reading reading(StorageBudget.Breakdown breakdown, long effective) {
        Reading reading = new Reading();
        reading.total = breakdown.getTotal();
        reading.effective = effective;
        List<StorageBudget.Group> groups = new ArrayList<>();
        for (StorageBudget.Group group : StorageBudget.Group.values()) {
            if (breakdown.get(group) >= CacheSettings.MB) groups.add(group);
        }
        groups.sort((a, b) -> Long.compare(breakdown.get(b), breakdown.get(a)));
        long other = 0L;
        for (int i = 0; i < groups.size(); i++) {
            StorageBudget.Group group = groups.get(i);
            if (i < SHOWN_PARTS) reading.parts.add(part(group, breakdown.get(group)));
            else other += breakdown.get(group);
        }
        if (other >= CacheSettings.MB) reading.parts.add(new Part(0xff8e8e93, "plus", "Other", other));
        return reading;
    }

    /** How a group is drawn: its colour, its glyph (see SettingsGlyphs) and a short label. */
    private static Part part(StorageBudget.Group group, long bytes) {
        switch (group) {
            case SONGS: return new Part(0xff30d158, "song", "Songs", bytes);
            case IMAGES: return new Part(0xff64d2ff, "album", "Covers", bytes);
            case WEB: return new Part(0xff0a84ff, "cloud", "Web player", bytes);
            case EXTENSION_CACHE: return new Part(0xffbf5af2, "cards", "Extension cache", bytes);
            case VIDEO: return new Part(0xffff9f0a, "tv", "Videos", bytes);
            case TEMPORARY: return new Part(0xff8e8e93, "clock", "Temporary", bytes);
            case DOWNLOADS: return new Part(0xff40c8e0, "download", "Downloads", bytes);
            case ADD_ONS: return new Part(0xffff375f, "extensions", "Add-ons", bytes);
            default: return new Part(0xffaeaeb2, "gear", "App data", bytes);
        }
    }

    /** Draws [reading] into the meter's views. */
    private static void show(Context context, Meter meter, Reading reading) {
        meter.shown = reading;
        meter.used.setText(CacheSettings.INSTANCE.format(reading.total) + " " + Lang.t("of") + " " + CacheSettings.INSTANCE.format(reading.effective));
        meter.bar.removeAllViews();
        for (Part part : reading.parts) {
            View segment = new View(context);
            segment.setBackgroundColor(part.color);
            meter.bar.addView(segment, new LinearLayout.LayoutParams(0, -1, (float) part.bytes));
        }
        long room = reading.effective - reading.total;
        if (room > 0L) meter.bar.addView(new View(context), new LinearLayout.LayoutParams(0, -1, (float) room));
        meter.legend.removeAllViews();
        meter.legend.setMinimumHeight(0);
        for (int i = 0; i < reading.parts.size(); i += 2) {
            LinearLayout row = new LinearLayout(context);
            row.addView(cell(context, reading.parts.get(i)), new LinearLayout.LayoutParams(0, -2, 1));
            View second = i + 1 < reading.parts.size() ? cell(context, reading.parts.get(i + 1)) : new View(context);
            row.addView(second, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams rowSize = new LinearLayout.LayoutParams(-1, -2);
            rowSize.topMargin = SettingsKit.dp(context, 10);
            meter.legend.addView(row, rowSize);
        }
    }

    /** One group: its glyph on a tinted square in the group's colour, the size, and the label under it. */
    private static View cell(Context context, Part part) {
        LinearLayout cell = new LinearLayout(context);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView icon = new android.widget.ImageView(context);
        icon.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        icon.setImageDrawable(new SettingsGlyphs(part.glyph, part.color, SettingsKit.dp(context, 17)));
        icon.setBackground(SettingsKit.round(context, (part.color & 0x00ffffff) | 0x2e000000, 9));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size = SettingsKit.dp(context, 32);
        cell.addView(icon, new LinearLayout.LayoutParams(size, size));
        LinearLayout text = new LinearLayout(context);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView amount = SettingsKit.text(context, CacheSettings.INSTANCE.format(part.bytes), 14, 1, SettingsKit.TEXT);
        amount.setSingleLine(true);
        TextView label = SettingsKit.text(context, Lang.t(part.label), 12, 0, SettingsKit.MUTED);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.addView(amount);
        text.addView(label);
        LinearLayout.LayoutParams textSize = new LinearLayout.LayoutParams(0, -2, 1);
        textSize.setMarginStart(SettingsKit.dp(context, 10));
        textSize.setMarginEnd(SettingsKit.dp(context, 6));
        cell.addView(text, textSize);
        cell.setContentDescription(Lang.t(part.label) + ", " + CacheSettings.INSTANCE.format(part.bytes));
        return cell;
    }

    /**
     * Measures the storage and updates the meter and the limit row where they changed. With
     * [settle], a total found above the limit (for example after songs were cached since the last
     * sweep) asks the cache to make room at once and measures again once it has had time to.
     */
    private static void refresh(Context context, Meter meter, boolean settle) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            PlaybackCache.Usage used = PlaybackCache.INSTANCE.usage(app);
            StorageBudget.Breakdown breakdown = StorageBudget.INSTANCE.measure(app, used.getTotalBytes());
            long total = breakdown.getTotal();
            long effective = CacheSettings.INSTANCE.effectiveLimitBytes(app, total);
            Reading reading = reading(breakdown, effective);
            String value = limitValue(app);
            MAIN.post(() -> {
                lastReading = reading;
                if (!meter.used.isAttachedToWindow() && meter.used.getParent() == null) return;
                if (!reading.looksLike(meter.shown)) show(context, meter, reading);
                if (!value.contentEquals(meter.limit.getText())) Lang.setText(meter.limit, value);
                View row = (View) meter.limit.getParent();
                if (row != null) row.setContentDescription(Lang.t("Storage limit") + ", " + value);
                if (settle && total > effective) {
                    PlaybackCache.INSTANCE.onLimitChanged(app);
                    MAIN.postDelayed(() -> refresh(context, meter, false), 2_500L);
                }
            });
        }, "spotishit-cache-usage").start();
    }

    /** What the Storage limit page shows, measured once off the main thread when it opens. */
    private static final class LimitFacts {
        /** Everything the app stores now, and the part of it that is cached songs. */
        long used, songs;
        /** The largest limit the phone has room for now. */
        long max;
        /** What the automatic limit would be now. */
        long suggested;
        /** What everything other than the cached songs would take under a given limit. */
        java.util.function.LongUnaryOperator outsideAt;
    }

    /**
     * Opens the Storage limit page once the storage has been measured. [anchor] is a view of the
     * Data and storage page; when it is no longer shown by then, the listener has moved on and the
     * page is not opened.
     */
    private static void openLimit(Context context, SoundSettings.Host host, View anchor) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            LimitFacts facts = new LimitFacts();
            facts.songs = PlaybackCache.INSTANCE.usage(app).getTotalBytes();
            StorageBudget.Breakdown breakdown = StorageBudget.INSTANCE.measure(app, facts.songs);
            facts.used = breakdown.getTotal();
            long outside = Math.max(0L, facts.used - facts.songs);
            facts.max = CacheSettings.INSTANCE.maxSelectableBytes(app, facts.used);
            facts.suggested = outside + CacheSettings.INSTANCE.automaticLimitBytes(CacheSettings.INSTANCE.volume(app), facts.songs);
            long songs = facts.songs;
            facts.outsideAt = limit -> StorageBudget.INSTANCE.outsideAt(breakdown, songs, limit);
            MAIN.post(() -> {
                if (!anchor.isAttachedToWindow()) return;
                host.open(LIMIT_TITLE, "Data and storage", () -> limitPage(context, host, facts));
            });
        }, "spotishit-cache-limit").start();
    }

    /**
     * The Storage limit page: the limit in force, large; Automatic; the sizes that fit on the phone
     * (and the current one if it is not among them); and a field for any other size, read in
     * megabytes or gigabytes. A choice applies at once and the page is drawn again with its check.
     */
    private static void limitPage(Context context, SoundSettings.Host host, LimitFacts facts) {
        LinearLayout content = host.content();
        // Drawn again through the host, which clears the page first, as the other Settings pages do.
        Runnable redo = () -> TuneUi.again(host, () -> host.open(LIMIT_TITLE, "Data and storage", () -> limitPage(context, host, facts)));
        boolean automatic = CacheSettings.INSTANCE.isAutomatic(context);
        long current = CacheSettings.INSTANCE.limitBytes(context);

        SettingsKit.block(content, limitHero(context, automatic ? CacheSettings.INSTANCE.format(facts.suggested) : CacheSettings.formatLimit(current), automatic, facts.used));

        SettingsKit.group(content);
        SettingsKit.choice(content, null, "Automatic", CacheSettings.INSTANCE.format(facts.suggested) + " " + Lang.t("now"), automatic, true, () -> {
            CacheSettings.INSTANCE.useAutomaticLimit(context);
            AppNotice.show(context, Lang.t("Storage limit set to Automatic"));
            redo.run();
        });

        SettingsKit.header(content, "Size");
        List<Long> sizes = new ArrayList<>();
        for (long bytes : CacheSettings.INSTANCE.getCHOICES_BYTES()) if (bytes <= facts.max) sizes.add(bytes);
        boolean custom = !automatic && !sizes.contains(current);
        if (custom) sizes.add(current);
        java.util.Collections.sort(sizes);
        for (long bytes : sizes) {
            String detail = "";
            if (custom && bytes == current) detail = Lang.t("Custom");
            if (bytes > facts.max) detail = (detail.isEmpty() ? "" : detail + " · ") + Lang.t("more than fits now");
            else if (bytes <= facts.outsideAt.applyAsLong(bytes)) detail = (detail.isEmpty() ? "" : detail + " · ") + Lang.t("no room for cached songs");
            SettingsKit.choice(content, null, CacheSettings.formatLimit(bytes), detail, !automatic && bytes == current, true,
                    () -> apply(context, bytes, facts, redo));
        }

        SettingsKit.header(content, "Custom size");
        boolean startInGb = automatic || current >= CacheSettings.GB;
        boolean[] gigabytes = {startInGb};
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int side = SettingsKit.dp(context, SettingsKit.INSET);
        row.setPadding(side, SettingsKit.dp(context, 12), side, SettingsKit.dp(context, 12));
        EditText field = sizeField(context);
        if (custom) field.setText(number(current, startInGb));
        row.addView(field, new LinearLayout.LayoutParams(0, SettingsKit.dp(context, 46), 1));
        LinearLayout units = unitToggle(context, gigabytes);
        LinearLayout.LayoutParams unitsSize = new LinearLayout.LayoutParams(-2, SettingsKit.dp(context, 46));
        unitsSize.setMarginStart(SettingsKit.dp(context, 8));
        row.addView(units, unitsSize);
        // The footer under the field shows the accepted range, and explains a size that cannot be used.
        String range = Lang.t("At least 250 MB") + " · " + Lang.t("{} fits now").replace("{}", CacheSettings.INSTANCE.format(facts.max));
        TextView[] note = new TextView[1];
        Runnable set = () -> {
            long bytes = CacheSettings.parseLimit(field.getText().toString(), gigabytes[0]);
            String problem = bytes < 0L ? "Type a size, such as 750 MB or 1.5 GB"
                    : bytes < CacheSettings.MIN_LIMIT_BYTES ? "At least 250 MB"
                    : bytes > CacheSettings.MAX_LIMIT_BYTES ? "At most 4,000 GB" : null;
            if (problem != null) {
                if (note[0] != null) {
                    Lang.setText(note[0], problem);
                    note[0].setTextColor(SettingsKit.DANGER);
                }
                AppNotice.show(context, Lang.t(problem), com.music.spotui.update.AppNoticeKind.WARNING);
                return;
            }
            hideKeyboard(field);
            apply(context, bytes, facts, redo);
        };
        android.widget.Button button = SettingsKit.button(context, "Set", true, set);
        button.setPadding(SettingsKit.dp(context, 18), 0, SettingsKit.dp(context, 18), 0);
        LinearLayout.LayoutParams buttonSize = new LinearLayout.LayoutParams(-2, SettingsKit.dp(context, 46));
        buttonSize.setMarginStart(SettingsKit.dp(context, 8));
        row.addView(button, buttonSize);
        field.setOnEditorActionListener((view, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER;
            if (action != EditorInfo.IME_ACTION_DONE && !enter) return false;
            if (enter && event.getAction() != android.view.KeyEvent.ACTION_DOWN) return true;
            set.run();
            return true;
        });
        SettingsKit.block(content, row);
        note[0] = SettingsKit.footer(content, range);
        // The field is near the end of the page. Once the keyboard has opened and the page has
        // shrunk above it, the page scrolls so the field and the note under it stay in view.
        field.setOnFocusChangeListener((view, focused) -> {
            if (!focused) return;
            Runnable reveal = () -> {
                TextView shown = note[0];
                if (shown != null && shown.isAttachedToWindow()) {
                    shown.requestRectangleOnScreen(new android.graphics.Rect(0, 0, shown.getWidth(), shown.getHeight() + SettingsKit.dp(context, 12)), false);
                }
            };
            view.postDelayed(reveal, 200L);
            view.postDelayed(reveal, 450L);
        });
        field.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(android.text.Editable s) {
                if (note[0].getCurrentTextColor() != SettingsKit.DANGER) return;
                Lang.setText(note[0], range);
                note[0].setTextColor(SettingsKit.MUTED);
            }
        });
    }

    /** Saves [bytes] as the limit, says so, and draws the page again with its check. */
    private static void apply(Context context, long bytes, LimitFacts facts, Runnable redo) {
        CacheSettings.INSTANCE.setLimitBytes(context, bytes);
        String text = Lang.t("Storage limit set to {}").replace("{}", CacheSettings.formatLimit(bytes));
        if (bytes > facts.max) text += " · " + Lang.t("{} fits now").replace("{}", CacheSettings.INSTANCE.format(facts.max));
        AppNotice.show(context, text);
        redo.run();
    }

    /** The limit in force ([limit], already formatted), large, with the space in use under it. */
    private static View limitHero(Context context, String limit, boolean automatic, long used) {
        LinearLayout block = new LinearLayout(context);
        block.setOrientation(LinearLayout.VERTICAL);
        int side = SettingsKit.dp(context, SettingsKit.INSET);
        block.setPadding(side, SettingsKit.dp(context, 16), side, SettingsKit.dp(context, 16));
        TextView value = SettingsKit.text(context, limit, 34, 2, SettingsKit.TEXT);
        block.addView(value, new LinearLayout.LayoutParams(-1, -2));
        String line = (automatic ? Lang.t("Automatic") + " · " : "") + CacheSettings.INSTANCE.format(used) + " " + Lang.t("in use");
        TextView detail = SettingsKit.text(context, line, 14, 0, SettingsKit.MUTED);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = SettingsKit.dp(context, 4);
        block.addView(detail, gap);
        block.setContentDescription(Lang.t("Storage limit") + ", " + limit + ", " + line);
        return block;
    }

    /** The field a size is typed into: digits and one decimal separator, a point or a comma. */
    private static EditText sizeField(Context context) {
        EditText field = new EditText(context);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field.setKeyListener(DigitsKeyListener.getInstance("0123456789.,"));
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setTextSize(17);
        field.setTypeface(PlaybackSettingsUi.font(context, 1));
        field.setTextColor(SettingsKit.TEXT);
        field.setHintTextColor(SettingsKit.FAINT);
        field.setHighlightColor(0x55ffffff);
        field.setIncludeFontPadding(false);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setBackground(SettingsKit.round(context, SettingsKit.PRESSED, 12));
        int pad = SettingsKit.dp(context, 14);
        field.setPadding(pad, 0, pad, 0);
        android.graphics.drawable.GradientDrawable caret = new android.graphics.drawable.GradientDrawable();
        caret.setColor(SettingsKit.ACCENT);
        caret.setSize(SettingsKit.dp(context, 2), SettingsKit.dp(context, 20));
        field.setTextCursorDrawable(caret);
        Lang.setHint(field, "Size");
        Lang.describe(field, "Custom size");
        return field;
    }

    /**
     * Two segments, MB and GB, for the unit of the typed size. [gigabytes] holds the choice; the
     * selected segment is white with dark text, as the page's main button is.
     */
    private static LinearLayout unitToggle(Context context, boolean[] gigabytes) {
        LinearLayout box = new LinearLayout(context);
        box.setBackground(SettingsKit.round(context, SettingsKit.PRESSED, 12));
        int inner = SettingsKit.dp(context, 3);
        box.setPadding(inner, inner, inner, inner);
        TextView mb = segment(context, "MB");
        TextView gb = segment(context, "GB");
        Runnable paint = () -> {
            paintSegment(context, mb, !gigabytes[0]);
            paintSegment(context, gb, gigabytes[0]);
        };
        mb.setOnClickListener(v -> { gigabytes[0] = false; paint.run(); });
        gb.setOnClickListener(v -> { gigabytes[0] = true; paint.run(); });
        int width = SettingsKit.dp(context, 46);
        box.addView(mb, new LinearLayout.LayoutParams(width, -1));
        box.addView(gb, new LinearLayout.LayoutParams(width, -1));
        paint.run();
        return box;
    }

    private static TextView segment(Context context, String label) {
        TextView view = SettingsKit.text(context, label, 14, 1, SettingsKit.TEXT);
        view.setGravity(Gravity.CENTER);
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    private static void paintSegment(Context context, TextView view, boolean selected) {
        view.setBackground(selected ? SettingsKit.round(context, 0xffffffff, 9) : null);
        view.setTextColor(selected ? 0xff000000 : SettingsKit.MUTED);
        view.setSelected(selected);
        view.setContentDescription(view.getText() + (selected ? ", " + Lang.t("selected") : ""));
    }

    /** [bytes] as the number typed for it: gigabytes with up to two decimals, or whole megabytes. */
    private static String number(long bytes, boolean gigabytes) {
        String text = CacheSettings.formatLimit(bytes);
        boolean inGb = text.endsWith(" GB");
        if (inGb == gigabytes) return text.substring(0, text.length() - 3);
        if (gigabytes) {
            return java.math.BigDecimal.valueOf(bytes).divide(java.math.BigDecimal.valueOf(CacheSettings.GB))
                    .setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(Math.round((double) bytes / CacheSettings.MB));
    }

    private static void hideKeyboard(View view) {
        InputMethodManager input = (InputMethodManager) view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (input != null) input.hideSoftInputFromWindow(view.getWindowToken(), 0);
        view.clearFocus();
    }
    private static void confirmClear(Context context, Runnable done) {
        CheckBox history = new CheckBox(context);
        history.setText(Lang.t("Also forget what the cache learned about my listening"));
        int pad = PlaybackSetupUi.dp(context, 20);
        history.setPadding(pad / 2, pad / 2, pad, 0);
        AlertDialog.Builder dialog = new AlertDialog.Builder(context);
        Lang.title(dialog, "Clear playback cache?");
        Lang.message(dialog, "Cached songs are removed and will stream again when played. Downloaded songs are kept.");
        dialog.setView(history);
        Lang.positive(dialog, "Clear", (d, which) -> {
            Context app = context.getApplicationContext();
            boolean forget = history.isChecked();
            new Thread(() -> {
                PlaybackCache.INSTANCE.clear(app, forget);
                MAIN.post(done);
            }, "spotishit-cache-clear").start();
        });
        dialog.setNegativeButton(Lang.t("Cancel"), null);
        dialog.show();
    }
}
