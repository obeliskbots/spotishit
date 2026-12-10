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
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.widget.Toast;
import androidx.compose.foundation.gestures.DragGestureDetectorKt;
import androidx.compose.foundation.gestures.TapGestureDetectorKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.input.pointer.PointerInputEventHandler;
import androidx.compose.ui.input.pointer.PointerInputScope;
import androidx.compose.ui.input.pointer.SuspendingPointerInputFilterKt;
import java.lang.reflect.Field;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;
import kotlin.jvm.functions.Function3;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;

/** Framework component for controls. */
public final class Controls {
    static final String PREFIX = "com.music.spotishit.DO_";
    static final String[] ACTIONS = {"none", "toggle", "next", "previous", "restart", "back10", "forward10", "like", "shuffle", "sleep", "effects"};
    static final String[] ACTION_NAMES = {"Do nothing", "Play or pause", "Next song", "Previous song", "Restart song", "Back 10 seconds", "Forward 10 seconds", "Like or unlike", "Shuffle on or off", "Sleep timer on or off", "Sound effects on or off"};
    static final String[] GESTURES = {"art_left", "art_right", "art_double", "art_hold", "mini_left", "mini_right", "head_1", "head_2", "head_3", "head_next", "head_previous"};
    static final String[] GESTURE_NAMES = {"Swipe left on the cover", "Swipe right on the cover", "Double tap the cover", "Press and hold the cover", "Swipe left on the mini player", "Swipe right on the mini player", "Press once", "Press twice", "Press three times", "Next button", "Previous button"};
    static final String[] GESTURE_DEFAULTS = {"next", "previous", "like", "none", "next", "previous", "toggle", "next", "previous", "next", "previous"};
    static final String[] BUTTONS = {"shuffle", "like", "smart", "sleep", "effects", "back10", "forward10", "none"};
    static final String[] BUTTON_NAMES = {"Shuffle", "Like", "Smart shuffle", "Sleep timer", "Sound effects", "Back 10 seconds", "Forward 10 seconds", "Nothing"};
    static final String[] TABS = {"home", "search", "library", "liked", "downloads", "history", "settings"};
    static final String[] TAB_NAMES = {"Home", "Search", "Library", "Liked Songs", "Downloads", "History", "Settings"};
    static final String[] TAB_TYPES = {"Home", "Search", "Library", "Liked", "Downloads", "History", "Settings"};
    static final String[] TAB_ICONS = {null, null, null, "spotishit_tab_liked", "spotishit_tab_downloads", "spotishit_tab_history", "spotishit_tab_settings"};
    private static Handler main;
    private static int presses;
    private static final Runnable FIRE = Controls::fire;
    private static final Swipe ART = new Swipe("art"), MINI = new Swipe("mini");

    private Controls() { }

    private static synchronized Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_controls", 0); }

    static int index(String[] list, String value) { for (int i = 0; i < list.length; i++) if (list[i].equals(value)) return i; return -1; }

    static String action(Context c, String gesture) {
        int at = index(GESTURES, gesture);
        String saved = prefs(c).getString("g_" + gesture, at < 0 ? "none" : GESTURE_DEFAULTS[at]);
        return index(ACTIONS, saved) < 0 ? "none" : saved;
    }

    static String actionName(String action) { int at = index(ACTIONS, action); return ACTION_NAMES[at < 0 ? 0 : at]; }

    static void setAction(Context c, String gesture, String action) { prefs(c).edit().putString("g_" + gesture, action).apply(); }

    static boolean changed(Context c) {
        SharedPreferences p = prefs(c);
        for (String k : p.getAll().keySet()) if (k.startsWith("g_") || k.startsWith("notif_")) return true;
        return false;
    }

    static void reset(Context c) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) if (k.startsWith("g_") || k.startsWith("notif_")) e.remove(k);
        e.apply(); refreshButtons();
    }

    static void toast(Context c, String text) { try { Lang.toast(c, text, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { } }

    static void run(Context c, String action) {
        if (c == null || action == null) return;
        Runnable work = () -> {
            try {
                Object service = Tune.service();
                switch (action) {
                    case "toggle": Tune.toggle(); break;
                    case "next": if (!Tune.step(true)) toast(c, "Play something first"); break;
                    case "previous": if (!Tune.step(false)) toast(c, "Play something first"); break;
                    case "restart": Tune.seek(0); break;
                    case "back10": Tune.seek(Tune.position() - 10000); break;
                    case "forward10": { long dur = Tune.duration(), pos = Tune.position(); if (pos >= 0) Tune.seek(dur > 0 ? Math.min(dur - 1000, pos + 10000) : pos + 10000); break; }
                    case "like": if (service != null) Tune.invoke(service, "handleSystemLike"); break;
                    case "shuffle": if (service != null) Tune.invoke(service, "handleSystemShuffle", Boolean.FALSE); break;
                    case "sleep":
                        if (Tune.sleepMode != Tune.SLEEP_OFF) { Tune.sleep(c, Tune.SLEEP_OFF, 0); toast(c, "Sleep timer off"); }
                        else {
                            int last = Tune.prefs(c).getInt("sleep_last", 30);
                            if (last < 0) { Tune.sleep(c, Tune.SLEEP_SONG, 0); toast(c, "Music stops when this song ends"); }
                            else { Tune.sleep(c, Tune.SLEEP_TIMER, last); toast(c, "Sleep timer: " + last + " minutes"); }
                        }
                        break;
                    case "effects": {
                        boolean on = !SoundFx.fxOn(c);
                        SoundFx.setFx(c, on, SoundFx.fxValues(c));
                        toast(c, on ? "Sound effects on" : "Sound effects off");
                        break;
                    }
                    default: break;
                }
                if (action.equals("sleep") || action.equals("effects")) refreshButtons();
            } catch (Throwable ignored) { }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) work.run(); else main().post(work);
    }

    static void refreshButtons() {
        try { Object service = Tune.service(); if (service != null) Tune.invoke(service, "refreshSystemMediaButtons"); } catch (Throwable ignored) { }
    }

    private static void fire() {
        int count = Math.min(3, presses);
        presses = 0;
        Context c = SoundFx.context();
        if (c != null && count > 0) run(c, action(c, "head_" + count));
    }

    public static boolean mediaButton(Intent intent) {
        try {
            Context c = SoundFx.context();
            if (c == null || intent == null || Tune.service() == null) return false;
            KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (event == null) return false;
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_HEADSETHOOK || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    presses++;
                    main().removeCallbacks(FIRE);
                    main().postDelayed(FIRE, presses >= 3 ? 0 : 420);
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                boolean next = code == KeyEvent.KEYCODE_MEDIA_NEXT;
                String action = action(c, next ? "head_next" : "head_previous");
                if (action.equals(next ? "next" : "previous")) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) run(c, action);
                return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static final class Swipe {
        final String kind;
        float total;
        Object horizontal, taps;
        String tapKey = "";
        Swipe(String kind) { this.kind = kind; }

        Object horizontal() throws Exception {
            if (horizontal != null) return horizontal;
            Object start = PlaybackReflect.function("Function1", (self, method, args) -> { total = 0; return PlaybackReflect.unit(); });
            Object end = PlaybackReflect.function("Function0", (self, method, args) -> { finish(); return PlaybackReflect.unit(); });
            Object cancel = PlaybackReflect.function("Function0", (self, method, args) -> { total = 0; return PlaybackReflect.unit(); });
            Object move = PlaybackReflect.function("Function2", (self, method, args) -> { total += ((Number) args[1]).floatValue(); return PlaybackReflect.unit(); });
            horizontal = new PointerInputEventHandler() {
                @Override public Object invoke(PointerInputScope scope, Continuation<? super Unit> continuation) {
                    return DragGestureDetectorKt.detectHorizontalDragGestures(scope, (Function1) start, (Function0) end, (Function0) cancel, (Function2) move, continuation);
                }
            };
            return horizontal;
        }

        Object taps() throws Exception {
            if (taps != null) return taps;
            Object twice = PlaybackReflect.function("Function1", (self, method, args) -> { act("double"); return PlaybackReflect.unit(); });
            Object hold = PlaybackReflect.function("Function1", (self, method, args) -> { act("hold"); return PlaybackReflect.unit(); });
            Object press = PlaybackReflect.function("Function3", (self, method, args) -> PlaybackReflect.unit());
            taps = new PointerInputEventHandler() {
                @Override public Object invoke(PointerInputScope scope, Continuation<? super Unit> continuation) {
                    return TapGestureDetectorKt.detectTapGestures(scope, (Function1) twice, (Function1) hold, (Function3) press, null, continuation);
                }
            };
            return taps;
        }

        void finish() {
            Context c = SoundFx.context();
            float distance = total; total = 0;
            if (c == null) return;
            float threshold = 64f * c.getResources().getDisplayMetrics().density;
            if (Math.abs(distance) >= threshold) act(distance < 0 ? "left" : "right");
        }

        void act(String gesture) {
            Context c = SoundFx.context();
            if (c == null) return;
            String action = action(c, kind + "_" + gesture);
            if (action.equals("none")) return;
            try { PlaybackSwipe.feedback(); } catch (Throwable ignored) { }
            run(c, action);
        }
    }

    private static Object attach(Object modifier, Swipe swipe, boolean tappable) {
        try {
            Context c = SoundFx.context();
            if (c == null || modifier == null) return modifier;
            Object out = modifier;
            boolean left = !action(c, swipe.kind + "_left").equals("none"), right = !action(c, swipe.kind + "_right").equals("none");
            if (left || right) out = SuspendingPointerInputFilterKt.pointerInput((Modifier) out, "spotishit-swipe-" + swipe.kind, (PointerInputEventHandler) swipe.horizontal());
            if (tappable && (!action(c, swipe.kind + "_double").equals("none") || !action(c, swipe.kind + "_hold").equals("none")))
                out = SuspendingPointerInputFilterKt.pointerInput((Modifier) out, "spotishit-tap-" + swipe.kind, (PointerInputEventHandler) swipe.taps());
            return out;
        } catch (Throwable error) {
            return modifier;
        }
    }

    public static Object artwork(Object modifier) { return attach(modifier, ART, true); }
    public static Object mini(Object modifier) { return attach(modifier, MINI, false); }

    static String button(Context c, int slot) {
        String saved = prefs(c).getString("notif_" + slot, slot == 0 ? "shuffle" : "like");
        return index(BUTTONS, saved) < 0 ? "none" : saved;
    }

    static void setButton(Context c, int slot, String value) {
        SharedPreferences.Editor e = prefs(c).edit().putString("notif_" + slot, value);
        if (!value.equals("none") && button(c, 1 - slot).equals(value)) e.putString("notif_" + (1 - slot), button(c, slot));
        e.apply(); refreshButtons();
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getField(name);
        return field.get(target);
    }

    private static String custom(Object button) throws Exception {
        Object command = field(button, "sessionCommand");
        return command == null ? "" : String.valueOf(field(command, "customAction"));
    }

    private static Object build(int icon, int custom, String name, Object command, Bundle extras, int... slots) throws Exception {
        androidx.media3.session.CommandButton.Builder builder =
                new androidx.media3.session.CommandButton.Builder(icon)
                        .setDisplayName(name)
                        .setSessionCommand((androidx.media3.session.SessionCommand) command)
                        .setSlots(slots);
        if (custom != 0) builder.setCustomIconResId(custom);
        if (extras != null) builder.setExtras(extras);
        return builder.build();
    }

    private static Object placed(Object button, int... slots) throws Exception {
        return build((Integer) field(button, "icon"), (Integer) field(button, "iconResId"), String.valueOf(field(button, "displayName")), field(button, "sessionCommand"), (Bundle) field(button, "extras"), slots);
    }

    private static Object created(Context c, String id) throws Exception {
        Object command = new androidx.media3.session.SessionCommand(PREFIX + id, Bundle.EMPTY);
        if (id.equals("back10")) return build(0xe059, 0, "Back 10 seconds", command, null, 6);
        if (id.equals("forward10")) return build(0xe056, 0, "Forward 10 seconds", command, null, 6);
        boolean sleep = id.equals("sleep");
        String icon = sleep ? (Tune.sleepMode != Tune.SLEEP_OFF ? "spotishit_np_sleep_on" : "spotishit_np_sleep") : SoundFx.fxOn(c) ? "spotishit_np_fx_on" : "spotishit_np_fx";
        int res = c.getResources().getIdentifier(icon, "drawable", c.getPackageName());
        if (res == 0) return null;
        return build(0, res, sleep ? "Sleep timer" : "Sound effects", command, null, 6);
    }

    public static List<?> buttons(List<?> buttons, Context c) {
        if (buttons == null || c == null) return buttons;
        try {
            String first = button(c, 0), second = button(c, 1);
            if (first.equals("shuffle") && second.equals("like")) return buttons;
            List<Object> pool = new ArrayList<>(buttons), out = new ArrayList<>();
            int[][] slots = {{4, 6}, {5, 6}};
            String[] picks = {first, second};
            for (int i = 0; i < 2; i++) {
                String id = picks[i];
                if (id.equals("none")) continue;
                String wanted = id.equals("like") ? PlaybackButtons.LIKE : id.equals("shuffle") ? PlaybackButtons.SHUFFLE : id.equals("smart") ? PlaybackButtons.SMART : null;
                Object found = null;
                if (wanted != null) { for (Object b : pool) if (wanted.equals(custom(b))) { found = b; break; } if (found != null) pool.remove(found); }
                else found = created(c, id);
                if (found != null) out.add(placed(found, slots[i]));
            }
            for (Object rest : pool) out.add(placed(rest, 6));
            return out;
        } catch (Throwable error) {
            return buttons;
        }
    }

    public static void commands(Object builder) {
        try {
            Class<?> type = Class.forName("androidx.media3.session.SessionCommand");
            for (String id : new String[] {"sleep", "effects", "back10", "forward10"})
                builder.getClass().getMethod("add", type).invoke(builder, new androidx.media3.session.SessionCommand(PREFIX + id, Bundle.EMPTY));
        } catch (Throwable ignored) { }
    }

    public static int command(String action) {
        if (action == null || !action.startsWith(PREFIX)) return -6;
        Context c = SoundFx.context();
        if (c == null) return -6;
        run(c, action.substring(PREFIX.length()));
        return 0;
    }

    static List<String> clean(List<String> saved) {
        List<String> out = new ArrayList<>();
        for (String s : saved) if (index(TABS, s) >= 0 && !out.contains(s) && out.size() < 5) out.add(s);
        if (out.size() < 2) return new ArrayList<>(Arrays.asList("home", "search", "library"));
        return out;
    }

    static List<String> tabNames(Context c) {
        List<String> saved = new ArrayList<>();
        try { JSONArray a = new JSONArray(prefs(c).getString("tabs", "[\"home\",\"search\",\"library\"]")); for (int i = 0; i < a.length(); i++) saved.add(a.getString(i)); } catch (Exception ignored) { }
        return clean(saved);
    }

    static void setTabs(Context c, List<String> tabs) { prefs(c).edit().putString("tabs", new JSONArray(clean(tabs)).toString()).apply(); }

    static String startTab(Context c) {
        String saved = prefs(c).getString("start", "home");
        return tabNames(c).contains(saved) ? saved : "home";
    }

    private static Object route(Context c, String name) throws Exception {
        int at = index(TABS, name);
        Object route = Class.forName("com.music.spotui.ui.navigation.Routes$" + TAB_TYPES[at]).getField("INSTANCE").get(null);
        if (TAB_ICONS[at] != null) {
            int res = c.getResources().getIdentifier(TAB_ICONS[at], "drawable", c.getPackageName());
            Field icon = Class.forName("com.music.spotui.ui.navigation.Routes").getDeclaredField("icon");
            icon.setAccessible(true);
            if (res != 0 && icon.getInt(route) != res) icon.setInt(route, res);
            if (res == 0) return null;
        }
        return route;
    }

    public static List<?> tabs(List<?> original) {
        try {
            Context c = SoundFx.context();
            if (c == null) return original;
            List<String> names = tabNames(c);
            if (names.equals(Arrays.asList("home", "search", "library"))) return original;
            List<Object> out = new ArrayList<>();
            for (String name : names) { Object route = route(c, name); if (route != null) out.add(route); }
            return out.size() < 2 ? original : out;
        } catch (Throwable error) {
            return original;
        }
    }

    public static String start(String route) {
        try {
            Context c = SoundFx.context();
            if (c == null || !"home".equals(route)) return route;
            String start = startTab(c);
            if (start.equals("home")) return route;
            Object target = route(c, start);
            return target == null ? route : String.valueOf(SoundFx.call(target, "getRoute"));
        } catch (Throwable error) {
            return route;
        }
    }
}
