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

import androidx.media3.session.CommandButton;
import com.music.spotui.R;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Framework component for playback buttons. */
public final class PlaybackButtons {
    static final String LIKE = "com.music.spotishit.LIKE";
    static final String SHUFFLE = "com.music.spotishit.SHUFFLE";
    static final String SMART = "com.music.spotishit.SMART_SHUFFLE";

    private PlaybackButtons() { }

    static String collectionLabel(boolean liked) { return liked ? "Remove from collection" : "Add to collection"; }

    static int shuffleIcon(boolean on, boolean smart) { return smart ? R.drawable.spotishit_np_smart_shuffle : on ? R.drawable.spotishit_np_shuffle_on : R.drawable.spotishit_np_shuffle; }

    static int rank(String action) { return SHUFFLE.equals(action) ? 0 : LIKE.equals(action) ? 1 : SMART.equals(action) ? 2 : 3; }

    private static String action(CommandButton button) {
        return button.sessionCommand == null ? "" : button.sessionCommand.customAction;
    }

    /**
     * The notification buttons [buttons] with Spotify's icons and labels: Shuffle, Like, Smart shuffle, then the rest.
     * What is on is read from the icons, because the names are in the listener's language.
     */
    public static List<CommandButton> spotify(List<CommandButton> buttons, boolean smartOn) {
        List<CommandButton> result = new ArrayList<>();
        for (CommandButton button : buttons) {
            switch (action(button)) {
                case LIKE:
                    boolean liked = button.icon == CommandButton.ICON_HEART_FILLED;
                    result.add(rebuild(button, Lang.t(collectionLabel(liked)), liked ? R.drawable.spotishit_np_added : R.drawable.spotishit_np_add));
                    break;
                case SHUFFLE: result.add(rebuild(button, Lang.t("Toggle shuffle"), shuffleIcon(button.icon == CommandButton.ICON_SHUFFLE_ON, smartOn))); break;
                case SMART: result.add(rebuild(button, button.displayName.toString(), R.drawable.spotishit_np_smart_shuffle)); break;
                default: result.add(button); break;
            }
        }
        result.sort(Comparator.comparingInt(button -> rank(action(button))));
        return result;
    }

    private static CommandButton rebuild(CommandButton button, String label, int icon) {
        return new CommandButton.Builder(button.icon)
                .setCustomIconResId(icon)
                .setDisplayName(label)
                .setSessionCommand(button.sessionCommand)
                .setExtras(button.extras)
                .setSlots(button.slots.toArray())
                .build();
    }
}
