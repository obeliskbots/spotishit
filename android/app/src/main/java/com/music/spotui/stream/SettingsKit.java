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
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import com.music.spotui.ui.components.Haptics;
import java.util.function.BooleanSupplier;

/**
 * The building blocks of the Settings screens: a fixed true-black palette that does not follow the
 * app theme, inset groups of rows with hairline dividers, rows that show their current value on the
 * right, switches, section headers and footers, check-mark choices and the page motion. The layout
 * follows the settings of BitChord (GPL-3.0, credited in NOTICE.md); the code is Spotishit's own.
 *
 * <p>Everything here is a plain framework view. Nothing animates while a page is still, so an idle
 * Settings page draws no frames, and black pixels cost no power on OLED screens.
 *
 * <p>Rows find their group by themselves: a row added to a page column joins the group that ends the
 * column, or starts a new one when a header, footer or other block came last ({@link #slot}). The
 * older page builders in {@link SoundSettings} and {@link PlaybackSettingsUi} use these helpers, so
 * every Settings page shares one look.
 */
public final class SettingsKit {
    private SettingsKit() { }

    /** Page background: true black. */
    public static final int BACKGROUND = 0xff000000;
    /** Fill of a group of rows. */
    public static final int GROUP = 0xff1c1c1e;
    /** A row while it is pressed, and raised controls inside a group. */
    public static final int PRESSED = 0xff2c2c2e;
    /** Hairline between rows. */
    public static final int LINE = 0xff38383a;
    /** Main text and icons. */
    public static final int TEXT = 0xffffffff;
    /** Values, headers, footers and descriptions. */
    public static final int MUTED = 0xff8e8e93;
    /** Chevrons and empty tracks. */
    public static final int FAINT = 0xff5a5a5f;
    /** Switches that are on, check marks and progress. */
    public static final int ACCENT = 0xff30d158;
    /** Actions that remove something. */
    public static final int DANGER = 0xffff453a;
    /** Track of a switch that is off. */
    static final int TRACK_OFF = 0xff39393d;

    /** Width of the gap between a group and the screen edge, in dp. */
    static final int INSET = 16;
    /** Size of a row icon, in dp. */
    static final int ICON = 22;
    /** Where a row's text starts when it has an icon, in dp; dividers are inset to match. */
    static final int TEXT_INSET = INSET + ICON + 14;
    /** Longest value shown on the right of a row; a longer one is shortened or kept for the tooltip. */
    static final int VALUE_LIMIT = 24;
    /** Longest description shown under a switch; a longer one is kept for the tooltip. */
    static final int NOTE_LIMIT = 52;

    static int dp(Context c, float value) { return Math.round(value * c.getResources().getDisplayMetrics().density); }

    /**
     * The Settings colour for a colour of the app's default palette. The page builders were written
     * against that palette (and passed it through the theme); in Settings the same names resolve to
     * the fixed black palette instead. Other colours are returned unchanged.
     */
    public static int map(int color) {
        switch (color) {
            case 0xff182225: return BACKGROUND;
            case 0xff202b2f: return GROUP;
            case 0xff2b363a: return PRESSED;
            case 0xff344044: case 0xff33424a: return LINE;
            case 0xffc8ecfa: case 0xffbeebff: return TEXT;
            case 0xffa6bcc6: case 0xff829aa5: return MUTED;
            case 0xff405158: return 0xff3a3a3c;
            case 0xffff5364: return ACCENT;
            default: return color;
        }
    }

    // ---- Drawables ------------------------------------------------------------------------------

    /** A rounded rectangle of [color]. */
    static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radiusDp));
        return shape;
    }

    /**
     * The pressed look of a row: the row turns a shade lighter while a finger is on it and fades back
     * when it lifts. It has no ripple, so nothing spreads or lingers after a tap.
     */
    static Drawable press() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed}, new ColorDrawable(PRESSED));
        states.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(PRESSED));
        states.addState(new int[0], new ColorDrawable(0));
        states.setExitFadeDuration(160);
        return states;
    }

    /** The pressed look of a round icon button: a soft disc behind the icon. */
    static Drawable pressRound(Context c) {
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(0x2effffff);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed}, disc);
        states.addState(new int[] {android.R.attr.state_focused}, disc);
        states.addState(new int[0], new ColorDrawable(0));
        states.setExitFadeDuration(160);
        return states;
    }

    /** The pressed look of a control with its own [shape]: the shape, lightened while pressed. */
    static Drawable pressShape(Context c, int color, float radiusDp) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed}, round(c, blend(color, 0xffffffff, 0.14f), radiusDp));
        states.addState(new int[0], round(c, color, radiusDp));
        states.setExitFadeDuration(160);
        return states;
    }

    static int blend(int from, int to, float amount) {
        float keep = 1f - amount;
        int r = Math.round(((from >> 16) & 0xff) * keep + ((to >> 16) & 0xff) * amount);
        int g = Math.round(((from >> 8) & 0xff) * keep + ((to >> 8) & 0xff) * amount);
        int b = Math.round((from & 0xff) * keep + (to & 0xff) * amount);
        return (from & 0xff000000) | (r << 16) | (g << 8) | b;
    }

    // ---- Text -----------------------------------------------------------------------------------

    /** A text view in the app font. [weight] is 0 regular, 1 bold, 2 extra bold. */
    static TextView text(Context c, CharSequence value, float sp, int weight, int color) {
        TextView view = new TextView(c);
        style(view, sp, weight, color);
        Lang.setText(view, value == null ? "" : value);
        return view;
    }

    static void style(TextView view, float sp, int weight, int color) {
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(PlaybackSettingsUi.font(view.getContext(), weight));
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(view.getContext(), 2), 1f);
    }

    /** The large title at the top of a page. */
    static TextView pageTitle(Context c, String name) {
        TextView title = new PageTitle(c);
        title.setPadding(dp(c, INSET + 4), dp(c, 6), dp(c, INSET + 4), dp(c, 14));
        Lang.setText(title, name);
        return title;
    }

    /** A section header: small capitals above a group. Ends the group before it. */
    static TextView header(LinearLayout parent, String label) {
        Context c = parent.getContext();
        Header view = new Header(c);
        style(view, 12.5f, 1, MUTED);
        view.setLetterSpacing(0.04f);
        // Capitals are drawn by the view, so the text itself stays the label (search finds it by name).
        view.setAllCaps(true);
        Lang.setText(view, label);
        view.setPadding(dp(c, INSET + 16), dp(c, 26), dp(c, INSET + 16), dp(c, 8));
        androidx.core.view.ViewCompat.setAccessibilityHeading(view, true);
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }

    /** A short note under a group. Ends the group before it. */
    static TextView footer(LinearLayout parent, String message) {
        Context c = parent.getContext();
        Footer view = new Footer(c);
        style(view, 13, 0, MUTED);
        Lang.setText(view, message);
        view.setPadding(dp(c, INSET + 16), dp(c, 8), dp(c, INSET + 16), dp(c, 2));
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }

    /** A section header. A plain class so a group can tell it apart from rows. */
    static final class Header extends TextView { Header(Context c) { super(c); } }
    /** A footer under a group. */
    static final class Footer extends TextView { Footer(Context c) { super(c); } }

    /**
     * The current value of a row, on its right. A long value is shortened to its first part before
     * " · ", or left out; the full text stays available as the row's tooltip (long press) and its
     * spoken description. Later updates through setText follow the same rule.
     */
    static final class Value extends TextView {
        Value(Context c) { super(c); setVisibility(GONE); }

        @Override public void setText(CharSequence text, BufferType type) {
            String full = text == null ? "" : text.toString().trim();
            String shown = brief(full, VALUE_LIMIT);
            super.setText(shown, type);
            setVisibility(shown.isEmpty() ? GONE : VISIBLE);
            tooltip(this, full, shown);
        }
    }

    /**
     * The description under a switch or choice. A description longer than {@link #NOTE_LIMIT}
     * characters is not shown; the row keeps it as its tooltip and spoken description.
     */
    static final class Note extends TextView {
        Note(Context c) { super(c); setVisibility(GONE); }

        @Override public void setText(CharSequence text, BufferType type) {
            String full = text == null ? "" : text.toString().trim();
            String shown = full.length() <= NOTE_LIMIT ? full : "";
            super.setText(shown, type);
            setVisibility(shown.isEmpty() ? GONE : VISIBLE);
            tooltip(this, full, shown);
        }
    }

    /** Sets the tooltip of the row that holds [view] to [full] when the row shows less than that. */
    private static void tooltip(View view, String full, String shown) {
        View row = view;
        for (int i = 0; i < 3 && row != null && !(row.isClickable()); i++) {
            row = row.getParent() instanceof View ? (View) row.getParent() : null;
        }
        if (row == null) return;
        boolean cut = !full.isEmpty() && !full.equals(shown);
        row.setTooltipText(cut ? full : null);
        // Android vibrates when a long press shows it.
        if (cut) Haptics.follow(row);
    }

    /** [value] when it is at most [limit] characters, else its first part before " · ", else "". */
    static String brief(String value, int limit) {
        if (value.length() <= limit) return value;
        int dot = value.indexOf(" · ");
        if (dot > 0 && dot <= limit) return value.substring(0, dot);
        return "";
    }

    // ---- Groups ---------------------------------------------------------------------------------

    /** One rounded card of rows. Rows added through {@link #add} get a hairline between them. */
    static final class Group extends LinearLayout {
        Group(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setBackground(round(c, GROUP, 14));
            setClipToOutline(true);
        }

        /** Adds [row] under a hairline that starts where text starts ([icon] rows start later). */
        void add(View row, boolean icon) {
            if (getChildCount() > 0) {
                View line = new View(getContext());
                line.setBackgroundColor(LINE);
                line.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                LayoutParams size = new LayoutParams(-1, Math.max(1, getResources().getDisplayMetrics().densityDpi / 320));
                size.setMarginStart(dp(getContext(), icon ? TEXT_INSET : INSET));
                addView(line, size);
            }
            addView(row, new LayoutParams(-1, -2));
        }
    }

    /**
     * The group the next row of [parent] goes into: [parent] itself when it is a group, the group
     * that ends [parent], or a new group added to the end of [parent].
     */
    static Group slot(LinearLayout parent) {
        if (parent instanceof Group) return (Group) parent;
        int count = parent.getChildCount();
        View last = count == 0 ? null : parent.getChildAt(count - 1);
        if (last instanceof Group) return (Group) last;
        Group group = new Group(parent.getContext());
        parent.addView(group, groupSpacing(parent.getContext(), last));
        return group;
    }

    /** A new group of [parent], even when the last child is a group. */
    static Group group(LinearLayout parent) {
        int count = parent.getChildCount();
        View last = count == 0 ? null : parent.getChildAt(count - 1);
        Group group = new Group(parent.getContext());
        parent.addView(group, groupSpacing(parent.getContext(), last));
        return group;
    }

    /** Space above a group: none under a header, a gap under anything else. */
    static LinearLayout.LayoutParams groupSpacing(Context c, View above) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        int top = above == null || above instanceof Header ? 0 : above instanceof TextView && !(above instanceof Footer) ? 4 : 24;
        size.setMargins(dp(c, INSET), dp(c, top), dp(c, INSET), 0);
        return size;
    }

    // ---- Rows -----------------------------------------------------------------------------------

    /** A row's horizontal frame: icon, then whatever the caller adds. */
    static LinearLayout frame(Context c, Drawable icon) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 50));
        row.setPaddingRelative(dp(c, INSET), dp(c, 11), dp(c, 12), dp(c, 11));
        if (icon != null) {
            ImageView image = new ImageView(c);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImageDrawable(icon);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(c, ICON), dp(c, ICON));
            size.setMarginEnd(dp(c, 14));
            row.addView(image, size);
        }
        return row;
    }

    /** The chevron at the end of a row that opens a page. */
    static ImageView chevron(Context c) {
        ImageView image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER);
        try { image.setImageDrawable(new SettingsGlyphs("chevron", FAINT, dp(c, 14))); } catch (Throwable ignored) { }
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    /** Makes [row] a tappable row that runs [action]. */
    static void tappable(View row, String description, Runnable action) {
        row.setBackground(press());
        row.setFocusable(true);
        row.setClickable(true);
        Lang.describe(row, description);
        row.setOnClickListener(view -> action.run());
    }

    /**
     * A row with an optional [icon], a [title], the current [value] on the right and a chevron. It
     * goes into the group that ends [parent]. Returns the value view, which later updates may change.
     */
    static TextView row(LinearLayout parent, Drawable icon, String title, String value, Runnable action) {
        return row(parent, icon, title, value, true, action);
    }

    static TextView row(LinearLayout parent, Drawable icon, String title, String value, boolean chevron, Runnable action) {
        Context c = parent.getContext();
        LinearLayout row = frame(c, icon);
        TextView name = text(c, title, 16, 0, TEXT);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        atStart(name);
        Value shown = new Value(c);
        style(shown, 15, 0, MUTED);
        shown.setSingleLine(true);
        shown.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(new TitleAndValue(c, name, name, shown, dp(c, 10), 0.3f), new LinearLayout.LayoutParams(0, -2, 1));
        if (chevron) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(c, 18), dp(c, 22));
            size.setMarginStart(dp(c, 4));
            row.addView(chevron(c), size);
        }
        tappable(row, title, action);
        slot(parent).add(row, icon != null);
        Lang.setText(shown, value == null ? "" : value);
        String spoken = value == null || value.isEmpty() ? Lang.view(title) : Lang.view(title) + ", " + Lang.view(value);
        row.setContentDescription(spoken);
        return shown;
    }

    /** A row whose title is an action in [color], such as Clear or Reset. */
    static TextView action(LinearLayout parent, Drawable icon, String title, int color, Runnable action) {
        Context c = parent.getContext();
        LinearLayout row = frame(c, icon);
        TextView name = text(c, title, 16, 0, color);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        atStart(name);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        tappable(row, title, action);
        slot(parent).add(row, icon != null);
        return name;
    }

    /** A row that copies something: {@code copy} returns whether it did, and the title then says so. */
    static void copyRow(LinearLayout parent, Drawable icon, String title, BooleanSupplier copy) {
        TextView[] name = new TextView[1];
        name[0] = action(parent, icon, title, TEXT, () -> { if (copy.getAsBoolean()) CopiedLabel.show(name[0], title); });
    }

    /** Keeps [view]'s text at the row's start when it is written in the other direction than the row, such as a language's own name. */
    private static void atStart(TextView view) {
        view.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
    }

    /** The title and a short description of a switch or choice row, stacked. Returns [title, note]. */
    static TextView[] labels(LinearLayout row, String title, String detail) {
        Context c = row.getContext();
        LinearLayout column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(c, title, 16, 0, TEXT);
        atStart(name);
        column.addView(name);
        Note note = new Note(c);
        style(note, 13, 0, MUTED);
        atStart(note);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = dp(c, 3);
        column.addView(note, gap);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        return new TextView[] {name, note};
    }

    /**
     * A row with a switch. It goes into the group that ends [parent]; tapping anywhere on the row
     * flips the switch. A long [detail] is kept as the tooltip instead of being shown.
     */
    static Switch switchRow(LinearLayout parent, Drawable icon, String title, String detail, boolean checked,
            CompoundButton.OnCheckedChangeListener listener) {
        Context c = parent.getContext();
        LinearLayout row = frame(c, icon);
        TextView[] label = labels(row, title, detail);
        Switch control = new Switch(c);
        styleSwitch(control);
        control.setChecked(checked);
        control.setOnCheckedChangeListener(listener);
        Lang.describe(control, title);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.setMarginStart(dp(c, 12));
        row.addView(control, gap);
        row.setBackground(press());
        row.setClickable(true);
        row.setOnClickListener(view -> { if (control.isEnabled()) control.toggle(); });
        slot(parent).add(row, icon != null);
        Lang.setText(label[1], detail == null ? "" : detail);
        return control;
    }

    /** The line under the title of the {@link #switchRow} that [control] belongs to. */
    static TextView detail(Switch control) {
        ViewGroup row = (ViewGroup) control.getParent();
        ViewGroup labels = (ViewGroup) row.getChildAt(row.indexOfChild(control) - 1);
        return (TextView) labels.getChildAt(1);
    }

    /**
     * Gives [control] the Settings switch: a rounded track that is green when on and grey when off,
     * with a white knob. The framework switch still moves the knob and reports changes.
     */
    static void styleSwitch(Switch control) {
        Context c = control.getContext();
        int[][] states = {{-android.R.attr.state_enabled}, {android.R.attr.state_checked}, {}};
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(dp(c, 16));
        track.setSize(dp(c, 50), dp(c, 30));
        track.setColor(new ColorStateList(states, new int[] {TRACK_OFF, ACCENT, TRACK_OFF}));
        GradientDrawable knob = new GradientDrawable();
        knob.setShape(GradientDrawable.OVAL);
        knob.setColor(0xffffffff);
        knob.setSize(dp(c, 26), dp(c, 26));
        InsetDrawable thumb = new InsetDrawable(knob, dp(c, 2));
        control.setThumbDrawable(thumb);
        control.setTrackDrawable(track);
        control.setThumbTintList(null);
        control.setTrackTintList(null);
        control.setShowText(false);
        control.setSplitTrack(false);
        control.setSwitchMinWidth(dp(c, 50));
        control.setBackground(null);
        control.setText("");
        control.setSwitchPadding(0);
    }

    /**
     * A choice in a list of options: the title, an optional short description and a check mark when
     * [selected]. It goes into the group that ends [parent].
     */
    static View choice(LinearLayout parent, Drawable icon, String title, String detail, boolean selected, boolean enabled, Runnable action) {
        Context c = parent.getContext();
        LinearLayout row = frame(c, icon);
        TextView[] label = labels(row, title, detail);
        ImageView mark = new ImageView(c);
        mark.setScaleType(ImageView.ScaleType.CENTER);
        if (selected) mark.setImageDrawable(new SettingsGlyphs("check", ACCENT, dp(c, 20)));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(c, 24), dp(c, 24));
        size.setMarginStart(dp(c, 12));
        row.addView(mark, size);
        tappable(row, title, action);
        row.setAlpha(enabled ? 1f : 0.45f);
        slot(parent).add(row, icon != null);
        Lang.setText(label[1], detail == null ? "" : detail);
        row.setContentDescription(Lang.view(title) + (selected ? ", " + Lang.view("selected") : ""));
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.RadioButton");
                info.setCheckable(true);
                info.setChecked(selected);
            }
        });
        return row;
    }

    /** Adds a block that is not a row (a slider, a picker) into the group that ends [parent]. */
    static void block(LinearLayout parent, View block) {
        slot(parent).add(block, false);
    }

    /** A plain button for a page: white with black text when [primary], else a raised grey one. */
    static android.widget.Button button(Context c, String label, boolean primary, Runnable click) {
        android.widget.Button view = new android.widget.Button(c);
        Lang.setText(view, label);
        view.setAllCaps(false);
        view.setTextSize(15);
        view.setTypeface(PlaybackSettingsUi.font(c, 1));
        view.setTextColor(primary ? 0xff000000 : TEXT);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(c, 46));
        view.setMinimumHeight(dp(c, 46));
        view.setStateListAnimator(null);
        view.setBackgroundTintList(null);
        view.setBackground(pressShape(c, primary ? 0xffffffff : PRESSED, 12));
        view.setOnClickListener(value -> click.run());
        return view;
    }

    /**
     * A search field: a rounded field with a magnifier, the text and a clear button that shows while
     * there is text. {@code changed} runs after every change of the text.
     */
    static final class SearchField extends LinearLayout {
        /** Height of the field, in dp. */
        static final int HEIGHT = 40;
        final EditText field;

        SearchField(Context c, String hint, Runnable changed) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(round(c, GROUP, 12));
            ImageView glass = new ImageView(c);
            glass.setScaleType(ImageView.ScaleType.CENTER);
            glass.setImageDrawable(new SettingsGlyphs("search", MUTED, dp(c, 18)));
            glass.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams glassSize = new LayoutParams(dp(c, 20), dp(c, 20));
            glassSize.setMarginStart(dp(c, 10));
            addView(glass, glassSize);
            field = new EditText(c);
            Haptics.follow(field);
            field.setBackground(null);
            field.setSingleLine(true);
            field.setIncludeFontPadding(false);
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_FILTER);
            field.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            field.setTextSize(16);
            field.setTypeface(PlaybackSettingsUi.font(c, 0));
            field.setTextColor(TEXT);
            field.setHintTextColor(MUTED);
            field.setHighlightColor(0x55ffffff);
            GradientDrawable caret = new GradientDrawable();
            caret.setColor(ACCENT);
            caret.setSize(dp(c, 2), dp(c, 20));
            if (Build.VERSION.SDK_INT >= 29) field.setTextCursorDrawable(caret);
            field.setPaddingRelative(dp(c, 8), 0, dp(c, 4), 0);
            field.setEllipsize(TextUtils.TruncateAt.END);
            Lang.setHint(field, hint);
            Lang.describe(field, hint);
            field.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_SEARCH) return false;
                hideKeyboard();
                return true;
            });
            addView(field, new LayoutParams(0, -1, 1));
            ImageView clear = new ImageView(c);
            clear.setScaleType(ImageView.ScaleType.CENTER);
            clear.setImageDrawable(new SettingsGlyphs("close", MUTED, dp(c, 16)));
            clear.setBackground(pressRound(c));
            Lang.describe(clear, "Clear search");
            clear.setFocusable(true);
            clear.setVisibility(View.GONE);
            clear.setOnClickListener(view -> field.setText(""));
            LayoutParams clearSize = new LayoutParams(dp(c, 36), dp(c, 36));
            clearSize.setMarginEnd(dp(c, 2));
            addView(clear, clearSize);
            field.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                public void onTextChanged(CharSequence s, int start, int before, int count) { }
                public void afterTextChanged(Editable s) {
                    clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                    changed.run();
                }
            });
            setOnClickListener(view -> {
                field.requestFocus();
                keyboard().showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
            });
        }

        /** The text without surrounding spaces. */
        String query() { return field.getText().toString().trim(); }

        void hideKeyboard() {
            keyboard().hideSoftInputFromWindow(field.getWindowToken(), 0);
            field.clearFocus();
        }

        private InputMethodManager keyboard() { return getContext().getSystemService(InputMethodManager.class); }
    }

    // ---- Motion ---------------------------------------------------------------------------------

    /** Whether the system draws animations (Developer options and Remove animations can turn them off). */
    static boolean animations() { return android.animation.ValueAnimator.areAnimatorsEnabled(); }

    /**
     * Slides a new page in: [direction] 1 comes from the right (a page opened), -1 from the left (Back).
     * Pages, studios and Settings itself use the same 200 ms motion.
     */
    static void enter(View page, int direction) {
        page.animate().cancel();
        if (!animations() || direction == 0) {
            page.setAlpha(1f); page.setTranslationX(0f); page.forceHasOverlappingRendering(true);
            return;
        }
        // The fade applies the page's alpha to each child as it is drawn. A full-screen page drawn
        // at partial alpha would otherwise be rendered into an offscreen surface first (a hardware
        // layer or one per frame), and that surface stays in the renderer's resource cache until
        // the app goes to the background. The slide itself needs no offscreen surface.
        page.forceHasOverlappingRendering(false);
        page.setAlpha(0f);
        page.setTranslationX(direction * dp(page.getContext(), 28));
        page.animate().alpha(1f).translationX(0f).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2f))
                .withEndAction(() -> page.forceHasOverlappingRendering(true)).start();
    }

    /** Gives a full-screen studio window opened from Settings the same motion as Settings pages. */
    static void motion(android.view.Window window) {
        if (window != null) window.setWindowAnimations(com.music.spotui.R.style.SettingsMotion);
    }

    /** Removes [view] from its parent, if it has one. */
    static void detach(View view) {
        if (view != null && view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    }
}
