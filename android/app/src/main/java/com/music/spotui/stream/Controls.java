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

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.widget.Toast;
import androidx.compose.foundation.gestures.DragGestureDetectorKt;
import androidx.compose.foundation.gestures.PressGestureScope;
import androidx.compose.foundation.gestures.TapGestureDetectorKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.geometry.Offset;
import androidx.compose.ui.input.pointer.PointerInputChange;
import androidx.compose.ui.input.pointer.PointerInputEventHandler;
import androidx.compose.ui.input.pointer.SuspendingPointerInputFilterKt;
import androidx.media3.session.CommandButton;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionCommands;
import androidx.media3.session.SessionError;
import androidx.media3.session.SessionResult;
import com.music.spotui.R;
import com.music.spotui.extensions.ExtensionOverlays;
import com.music.spotui.podcast.PodcastExtras;
import com.music.spotui.ui.components.Haptics;
import com.music.spotui.ui.navigation.Routes;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;
import kotlin.jvm.functions.Function3;
import org.json.JSONArray;

/**
 * What the listener's gestures and buttons do: swipes and taps on the cover and the mini player,
 * the buttons of a headset, the two free buttons of the notification, and the tabs of the bottom
 * bar. {@link TuneUi} shows the settings for them.
 */
public final class Controls {
    /** Stands before an action's id in the name of its media session command. */
    private static final String PREFIX = "com.music.spotishit.DO_";

    private static final String NONE = "none";
    private static final String NEXT = "next";
    private static final String PREVIOUS = "previous";
    private static final String SLEEP = "sleep";
    private static final String EFFECTS = "effects";
    private static final String BACK_10 = "back10";
    private static final String FORWARD_10 = "forward10";
    private static final String LIKE = "like";
    private static final String SHUFFLE = "shuffle";

    /**
     * Previous by a swipe, which goes to the song before and never starts the current one again.
     */
    private static final String PREVIOUS_SONG = "previous_song";

    /** What a gesture can do, by id; {@link #ACTION_NAMES} has the same order. */
    static final String[] ACTIONS = {
        NONE,
        "toggle",
        NEXT,
        PREVIOUS,
        "restart",
        BACK_10,
        FORWARD_10,
        LIKE,
        SHUFFLE,
        SLEEP,
        EFFECTS
    };

    static final String[] ACTION_NAMES = {
        "Do nothing",
        "Play or pause",
        "Next song",
        "Previous song",
        "Restart song",
        "Back 10 seconds",
        "Forward 10 seconds",
        "Like or unlike",
        "Shuffle on or off",
        "Sleep timer on or off",
        "Sound effects on or off"
    };

    /** The gestures; the names and the actions they have at first stand in the same order. */
    static final String[] GESTURES = {
        "art_left",
        "art_right",
        "art_double",
        "art_hold",
        "mini_left",
        "mini_right",
        "head_1",
        "head_2",
        "head_3",
        "head_next",
        "head_previous"
    };

    static final String[] GESTURE_NAMES = {
        "Swipe left on the cover",
        "Swipe right on the cover",
        "Double tap the cover",
        "Press and hold the cover",
        "Swipe left on the mini player",
        "Swipe right on the mini player",
        "Press once",
        "Press twice",
        "Press three times",
        "Next button",
        "Previous button"
    };

    private static final String[] GESTURE_DEFAULTS = {
        NEXT, PREVIOUS, LIKE, NONE, NEXT, PREVIOUS, "toggle", NEXT, PREVIOUS, NEXT, PREVIOUS
    };

    /** What the two free buttons of the notification can be. */
    static final String[] BUTTONS = {
        SHUFFLE, LIKE, "smart", SLEEP, EFFECTS, BACK_10, FORWARD_10, NONE
    };

    static final String[] BUTTON_NAMES = {
        "Shuffle",
        "Like",
        "Smart shuffle",
        "Sleep timer",
        "Sound effects",
        "Back 10 seconds",
        "Forward 10 seconds",
        "Nothing"
    };

    private static final String HOME = "home";

    /** The pages that can be a tab of the bottom bar. */
    static final String[] TABS = {
        HOME, "search", "library", "liked", "downloads", "history", "settings"
    };

    static final String[] TAB_NAMES = {
        "Home", "Search", "Library", "Liked Songs", "Downloads", "History", "Settings"
    };

    private static final Routes[] TAB_ROUTES = {
        Routes.Home.INSTANCE,
        Routes.Search.INSTANCE,
        Routes.Library.INSTANCE,
        Routes.Liked.INSTANCE,
        Routes.Downloads.INSTANCE,
        Routes.History.INSTANCE,
        Routes.Settings.INSTANCE
    };
    private static final List<String> USUAL_TABS = List.of(HOME, "search", "library");
    private static final String TABS_CHOSEN = "tabs";
    private static final String START_TAB = "start";
    private static final int MOST_TABS = 5;
    private static final int FEWEST_TABS = 2;

    // The settings are named by a prefix and the gesture or the place of the button.
    private static final String GESTURE_KEY = "g_";
    private static final String BUTTON_KEY = "notif_";

    /** How long after a press of the headset button another one counts with it. */
    private static final int PRESS_PAUSE_MS = 420;

    private static final int MOST_PRESSES = 3;

    /** How far a finger has to move for a swipe, in dp. */
    private static final float SWIPE_DP = 64;

    private static final int JUMP_MS = 10000;

    private static final Swipe ART = new Swipe("art");
    private static final Swipe MINI = new Swipe("mini");
    private static final Runnable COUNTED = Controls::pressesCounted;
    private static Handler main;
    private static int presses;

    private Controls() {}

    private static synchronized Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_controls", 0);
    }

    /** The place of {@code value} in {@code list}, or -1. */
    static int index(String[] list, String value) {
        for (int i = 0; i < list.length; i++) {
            if (list[i].equals(value)) return i;
        }
        return -1;
    }

    // ---- Actions of the gestures ----

    /** The id of the action that a gesture has. */
    static String action(Context c, String gesture) {
        int at = index(GESTURES, gesture);
        String first = at < 0 ? NONE : GESTURE_DEFAULTS[at];
        String saved = prefs(c).getString(GESTURE_KEY + gesture, first);
        return index(ACTIONS, saved) < 0 ? NONE : saved;
    }

    static String actionName(String action) {
        return ACTION_NAMES[Math.max(0, index(ACTIONS, action))];
    }

    static void setAction(Context c, String gesture, String action) {
        prefs(c).edit().putString(GESTURE_KEY + gesture, action).apply();
    }

    /** Gives every gesture and notification button what it had at first. */
    static void reset(Context c) {
        SharedPreferences prefs = prefs(c);
        SharedPreferences.Editor edit = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(GESTURE_KEY) || key.startsWith(BUTTON_KEY)) edit.remove(key);
        }
        edit.apply();
        refreshButtons();
    }

    static void toast(Context c, String text) {
        try {
            Lang.toast(c, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // The action itself is done.
        }
    }

    /** Does what the action with the id {@code action} stands for, on the main thread. */
    static void run(Context c, String action) {
        if (c == null || action == null) return;
        Runnable work = () -> {
            try {
                perform(c, action);
                if (action.equals(SLEEP) || action.equals(EFFECTS)) refreshButtons();
            } catch (Throwable ignored) {
                // A button that cannot act now must not end the app.
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) work.run();
        else main().post(work);
    }

    private static void perform(Context c, String action) {
        PlaybackCommands service = Tune.service();
        switch (action) {
            case "toggle" -> Tune.toggle();
            case NEXT -> sayWhenNothingPlays(c, Tune.step(true));
            case PREVIOUS -> sayWhenNothingPlays(c, Tune.step(false));
            case PREVIOUS_SONG -> sayWhenNothingPlays(c, Tune.previousSong());
            case "restart" -> Tune.seek(0);
            case BACK_10 -> Tune.seek(Tune.position() - JUMP_MS);
            case FORWARD_10 -> jumpForward();
            case LIKE -> {
                sayWhenNothingPlays(c, service != null);
                if (service != null) service.handleSystemLike();
            }
            case SHUFFLE -> {
                sayWhenNothingPlays(c, service != null);
                if (service != null) service.handleSystemShuffle(false);
            }
            case SLEEP -> switchSleepTimer(c);
            case EFFECTS -> {
                boolean on = !SpeedsAndEffects.fxOn(c);
                SpeedsAndEffects.setFx(c, on, SpeedsAndEffects.fxValues(c));
                toast(c, on ? "Sound effects on" : "Sound effects off");
            }
            default -> {}
        }
    }

    private static void sayWhenNothingPlays(Context c, boolean done) {
        if (!done) toast(c, "Play something first");
    }

    private static void jumpForward() {
        long duration = Tune.duration();
        long position = Tune.position();
        if (position < 0) return;
        long goal = position + JUMP_MS;
        long target = duration > 0 ? Math.max(0L, Math.min(duration - 1000, goal)) : goal;
        Tune.seek(Math.max(position, target));
    }

    /** Ends the sleep timer, or starts it as it was used last. */
    private static void switchSleepTimer(Context c) {
        if (Tune.sleepMode != Tune.SLEEP_OFF) {
            Tune.sleep(c, Tune.SLEEP_OFF, 0);
            toast(c, "Sleep timer off");
            return;
        }
        int minutes = Tune.prefs(c).getInt("sleep_last", 30);
        if (minutes < 0) {
            Tune.sleep(c, Tune.SLEEP_SONG, 0);
            toast(c, "Music stops when this song ends");
        } else {
            Tune.sleep(c, Tune.SLEEP_TIMER, minutes);
            toast(c, "Sleep timer: " + minutes + " minutes");
        }
    }

    // ---- Buttons of a headset, a car or a watch ----

    /** Runs when no further press followed: does what one, two or three presses stand for. */
    private static void pressesCounted() {
        int count = Math.min(MOST_PRESSES, presses);
        presses = 0;
        Context c = SoundFx.context();
        if (c == null || count <= 0) return;
        String action = action(c, "head_" + count);
        // While a podcast episode plays, presses set to next or previous skip within it.
        boolean changesSong = action.equals(NEXT) || action.equals(PREVIOUS);
        if (changesSong && PodcastExtras.skipsInstead(c)) {
            PodcastExtras.skip(c, action.equals(NEXT));
        } else {
            run(c, action);
        }
    }

    /**
     * Takes a media button when the listener gave it another meaning. Returns false to leave it to
     * the media session. {@code SongPlayer} reads this method's name on the call stack to tell
     * what started a song, so it has to keep it.
     */
    public static boolean mediaButton(Intent intent) {
        try {
            Context c = SoundFx.context();
            if (c == null || intent == null || Tune.service() == null) return false;
            KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (event == null) return false;
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_HEADSETHOOK || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                if (isPress(event)) countPress();
                return true;
            }
            // Headset, Bluetooth and car buttons skip within a podcast episode when that option is
            // on.
            boolean forward = isForward(code);
            if ((forward || isBackward(code)) && PodcastExtras.skipsInstead(c)) {
                if (isPress(event)) PodcastExtras.skip(c, forward);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                String action = action(c, forward ? "head_next" : "head_previous");
                if (action.equals(forward ? NEXT : PREVIOUS)) return false;
                if (isPress(event)) run(c, action);
                return true;
            }
        } catch (Throwable ignored) {
            // The media session handles the button as usual.
        }
        return false;
    }

    /** Whether the button goes down, and not because it is held. */
    private static boolean isPress(KeyEvent event) {
        return event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
    }

    private static void countPress() {
        presses++;
        main().removeCallbacks(COUNTED);
        main().postDelayed(COUNTED, presses >= MOST_PRESSES ? 0 : PRESS_PAUSE_MS);
    }

    private static boolean isForward(int code) {
        return code == KeyEvent.KEYCODE_MEDIA_NEXT
                || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || code == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD;
    }

    private static boolean isBackward(int code) {
        return code == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || code == KeyEvent.KEYCODE_MEDIA_REWIND
                || code == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD;
    }

    // ---- Swipes and taps on the cover and the mini player ----

    /** The cover, with every gesture the listener gave an action. */
    public static Modifier artwork(Modifier modifier) {
        return attach(modifier, ART, true);
    }

    /** The mini player, with the swipes the listener gave an action. */
    public static Modifier mini(Modifier modifier) {
        return attach(modifier, MINI, false);
    }

    private static Modifier attach(Modifier modifier, Swipe swipe, boolean tappable) {
        Context c = SoundFx.context();
        if (c == null) return modifier;
        Modifier out = modifier;
        if (swipe.used(c, "left") || swipe.used(c, "right")) {
            out = SuspendingPointerInputFilterKt.pointerInput(
                    out, "spotishit-swipe-" + swipe.kind, swipe.horizontal());
        }
        if (tappable && (swipe.used(c, "double") || swipe.used(c, "hold"))) {
            out = SuspendingPointerInputFilterKt.pointerInput(
                    out, "spotishit-tap-" + swipe.kind, swipe.taps());
        }
        return out;
    }

    /** The gestures on one part of the player. Compose gets the same handlers every time. */
    private static final class Swipe {
        /** The first part of the names of its gestures, such as "art" of "art_left". */
        final String kind;

        private float distance;
        private PointerInputEventHandler horizontal;
        private PointerInputEventHandler taps;

        Swipe(String kind) {
            this.kind = kind;
        }

        boolean used(Context c, String gesture) {
            return !action(c, kind + "_" + gesture).equals(NONE);
        }

        PointerInputEventHandler horizontal() {
            if (horizontal == null) {
                Function1<Offset, Unit> start = at -> begin();
                Function0<Unit> end = this::finish;
                Function0<Unit> cancel = this::begin;
                Function2<PointerInputChange, Float, Unit> move = (change, amount) -> {
                    distance += amount;
                    return Unit.INSTANCE;
                };
                horizontal = (scope, continuation) ->
                        DragGestureDetectorKt.detectHorizontalDragGestures(
                                scope, start, end, cancel, move, continuation);
            }
            return horizontal;
        }

        PointerInputEventHandler taps() {
            if (taps == null) {
                Function1<Offset, Unit> twice = at -> act("double");
                Function1<Offset, Unit> hold = at -> act("hold");
                Function3<PressGestureScope, Offset, Continuation<? super Unit>, Object> press =
                        (scope, at, continuation) -> Unit.INSTANCE;
                taps = (scope, continuation) ->
                        TapGestureDetectorKt.detectTapGestures(
                                scope, twice, hold, press, null, continuation);
            }
            return taps;
        }

        private Unit begin() {
            distance = 0;
            return Unit.INSTANCE;
        }

        private Unit finish() {
            Context c = SoundFx.context();
            float moved = distance;
            begin();
            if (c == null) return Unit.INSTANCE;
            float enough = SWIPE_DP * c.getResources().getDisplayMetrics().density;
            if (Math.abs(moved) >= enough) act(moved < 0 ? "left" : "right");
            return Unit.INSTANCE;
        }

        private Unit act(String gesture) {
            Context c = SoundFx.context();
            if (c == null || !used(c, gesture)) return Unit.INSTANCE;
            String action = action(c, kind + "_" + gesture);
            Haptics.buzz(c);
            boolean swiped = gesture.equals("left") || gesture.equals("right");
            run(c, swiped && action.equals(PREVIOUS) ? PREVIOUS_SONG : action);
            return Unit.INSTANCE;
        }
    }

    // ---- The buttons of the notification ----

    /** Asks the service to build its notification buttons again. */
    static void refreshButtons() {
        PlaybackCommands service = Tune.service();
        if (service != null) service.refreshSystemMediaButtons();
    }

    /** What the first (0) or the second (1) free button is. */
    static String button(Context c, int slot) {
        String saved = prefs(c).getString(BUTTON_KEY + slot, slot == 0 ? SHUFFLE : LIKE);
        return index(BUTTONS, saved) < 0 ? NONE : saved;
    }

    /** Sets a free button; when the other one is the same, that one takes the place of this. */
    static void setButton(Context c, int slot, String value) {
        int other = 1 - slot;
        SharedPreferences.Editor edit = prefs(c).edit().putString(BUTTON_KEY + slot, value);
        if (!value.equals(NONE) && button(c, other).equals(value)) {
            edit.putString(BUTTON_KEY + other, button(c, slot));
        }
        edit.apply();
        refreshButtons();
    }

    @SuppressLint("WrongConstant")
    private static CommandButton build(
            int icon,
            int customIcon,
            CharSequence name,
            SessionCommand command,
            Bundle extras,
            int... slots) {
        CommandButton.Builder builder =
                new CommandButton.Builder(icon).setDisplayName(name).setSlots(slots);
        if (command != null) builder.setSessionCommand(command);
        if (customIcon != 0) builder.setCustomIconResId(customIcon);
        if (extras != null) builder.setExtras(extras);
        return builder.build();
    }

    /** A copy of {@code button} for other places. */
    private static CommandButton placed(CommandButton button, int... slots) {
        return build(
                button.icon,
                button.iconResId,
                button.displayName,
                button.sessionCommand,
                button.extras,
                slots);
    }

    /** A button that the player itself does not have. */
    private static CommandButton created(Context c, String id) {
        return switch (id) {
            case BACK_10 -> created(
                    id, CommandButton.ICON_SKIP_BACK_10, 0, Lang.t("Back 10 seconds"));
            case FORWARD_10 -> created(
                    id, CommandButton.ICON_SKIP_FORWARD_10, 0, Lang.t("Forward 10 seconds"));
            case SLEEP -> created(
                    id,
                    CommandButton.ICON_UNDEFINED,
                    Tune.sleepMode != Tune.SLEEP_OFF
                            ? R.drawable.spotishit_np_sleep_on
                            : R.drawable.spotishit_np_sleep,
                    Lang.t("Sleep timer"));
            default -> created(
                    id,
                    CommandButton.ICON_UNDEFINED,
                    SpeedsAndEffects.fxOn(c) ? R.drawable.spotishit_np_fx_on : R.drawable.spotishit_np_fx,
                    Lang.t("Sound effects"));
        };
    }

    private static CommandButton created(String id, int icon, int customIcon, String name) {
        SessionCommand command = new SessionCommand(PREFIX + id, Bundle.EMPTY);
        return build(icon, customIcon, name, command, null, CommandButton.SLOT_OVERFLOW);
    }

    /** The notification buttons [buttons] with the two the listener chose in front. */
    public static List<CommandButton> buttons(List<CommandButton> buttons, Context c) {
        String first = button(c, 0);
        String second = button(c, 1);
        if (first.equals(SHUFFLE) && second.equals(LIKE)) return buttons;
        List<CommandButton> rest = new ArrayList<>(buttons);
        List<CommandButton> out = new ArrayList<>();
        place(c, first, CommandButton.SLOT_BACK_SECONDARY, rest, out);
        place(c, second, CommandButton.SLOT_FORWARD_SECONDARY, rest, out);
        for (CommandButton button : rest) {
            out.add(placed(button, CommandButton.SLOT_OVERFLOW));
        }
        return out;
    }

    /** Moves the button with the id {@code id} from {@code rest}, or a new one, to a slot. */
    private static void place(
            Context c, String id, int slot, List<CommandButton> rest, List<CommandButton> out) {
        if (id.equals(NONE)) return;
        String command = switch (id) {
            case LIKE -> PlaybackButtons.LIKE;
            case SHUFFLE -> PlaybackButtons.SHUFFLE;
            case "smart" -> PlaybackButtons.SMART;
            default -> null;
        };
        CommandButton button = command == null ? created(c, id) : withCommand(rest, command);
        if (button == null) return;
        rest.remove(button);
        out.add(placed(button, slot, CommandButton.SLOT_OVERFLOW));
    }

    private static CommandButton withCommand(List<CommandButton> buttons, String command) {
        for (CommandButton button : buttons) {
            SessionCommand own = button.sessionCommand;
            if (own != null && command.equals(own.customAction)) return button;
        }
        return null;
    }

    /** Adds the commands of the buttons that the player itself does not have. */
    public static void commands(SessionCommands.Builder builder) {
        for (String id : List.of(SLEEP, EFFECTS, BACK_10, FORWARD_10)) {
            builder.add(new SessionCommand(PREFIX + id, Bundle.EMPTY));
        }
    }

    /** Runs a command of {@link #commands}; the result is a code of Media3's SessionResult. */
    public static int command(String action) {
        Context c = SoundFx.context();
        if (action == null || !action.startsWith(PREFIX) || c == null) {
            return SessionError.ERROR_NOT_SUPPORTED;
        }
        run(c, action.substring(PREFIX.length()));
        return SessionResult.RESULT_SUCCESS;
    }

    // ---- The tabs of the bottom bar ----

    /** Two to five different tabs, or the usual three when fewer remain. */
    private static List<String> clean(List<String> saved) {
        List<String> out = new ArrayList<>();
        for (String tab : saved) {
            boolean known = index(TABS, tab) >= 0 && !out.contains(tab);
            if (known && out.size() < MOST_TABS) out.add(tab);
        }
        return out.size() < FEWEST_TABS ? new ArrayList<>(USUAL_TABS) : out;
    }

    /**
     * The ids of the tabs in the bar, in their order: those the listener chose, or the usual three.
     * An extension with a look of its own may arrange the usual three, but not what was chosen.
     */
    static List<String> tabNames(Context c) {
        if (!prefs(c).contains(TABS_CHOSEN)) {
            List<String> arranged = ExtensionOverlays.navTabOrder();
            return arranged.size() == USUAL_TABS.size() ? clean(arranged) : clean(USUAL_TABS);
        }
        List<String> saved = new ArrayList<>();
        try {
            JSONArray tabs = new JSONArray(prefs(c).getString(TABS_CHOSEN, "[]"));
            for (int i = 0; i < tabs.length(); i++) {
                saved.add(tabs.getString(i));
            }
        } catch (Exception ignored) {
            // What was read so far counts.
        }
        return clean(saved);
    }

    static void setTabs(Context c, List<String> tabs) {
        prefs(c).edit().putString(TABS_CHOSEN, new JSONArray(clean(tabs)).toString()).apply();
        Restyle.changed();
    }

    /** Puts back the usual tabs and opens the app with Home again. */
    static void resetTabs(Context c) {
        prefs(c).edit().remove(TABS_CHOSEN).remove(START_TAB).apply();
        Restyle.changed();
    }

    static void setStartTab(Context c, String tab) {
        prefs(c).edit().putString(START_TAB, tab).apply();
    }

    /** The id of the tab that the app opens with. */
    static String startTab(Context c) {
        String saved = prefs(c).getString(START_TAB, HOME);
        return tabNames(c).contains(saved) ? saved : HOME;
    }

    private static Routes route(String name) {
        return TAB_ROUTES[index(TABS, name)];
    }

    /** The tabs of the bar in their order, or [original] while they are the usual three. */
    public static List<Routes> tabs(List<Routes> original) {
        Context c = SoundFx.context();
        if (c == null) return original;
        List<String> names = tabNames(c);
        if (names.equals(USUAL_TABS)) return original;
        List<Routes> out = new ArrayList<>();
        for (String name : names) {
            out.add(route(name));
        }
        return out;
    }

    /** The route of the tab the app opens with, in place of Home's [route]. */
    public static String start(String route) {
        Context c = SoundFx.context();
        return c == null || !HOME.equals(route) ? route : route(startTab(c)).getRoute();
    }
}
