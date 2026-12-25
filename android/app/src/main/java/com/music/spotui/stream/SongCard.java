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
import android.view.HapticFeedbackConstants;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import com.music.spotui.ui.components.Haptics;
import java.util.Locale;

/**
 * "This song": what is kept for the song that plays. Its volume, where it starts and ends, the
 * source it plays from, and whether it or its artist is never played.
 */
final class SongCard extends GlassCard {
    private static final String TAG = "spotishit_song_card";

    /** The slider has two steps for each decibel from -12 to 12. */
    private static final int VOLUME_STEPS = 48;

    private static final float LOWEST_DB = -12f;

    /** The shortest part of a song that stays between a chosen start and end. */
    private static final long SHORTEST_MS = 3000;

    private final TextView volume;
    private final SeekBar volumeBar;
    private final LinearLayout trims;
    private final TextView trimHint;
    private final LinearLayout sources;
    private final LinearLayout blocks;

    private String track;
    private String title = "";
    private String artist = "";

    /** What the card shows, so it is built again only when that changed. */
    private String shown;

    /** The volume that the card shows, in decibels. */
    private float gain;

    /** Whether the card itself moves the slider at the moment. */
    private boolean syncing;

    SongCard(Context context) {
        super(context, SoundIcons.SONG, "This song");
        setTag(TAG);
        volume = PlaybackSettingsUi.text(context, "", 14, 1, CardStyle.WHITE);
        addView(volumeLine(), CardStyle.below(context, 16));
        volumeBar = CardStyle.slider(context, VOLUME_STEPS, "Volume for this song");
        addView(volumeBar, new LayoutParams(-1, dp(44)));
        volumeBar.setOnSeekBarChangeListener(new CardStyle.Moved(this::setVolume));
        addCaption("Skip the intro or the ending", 10);
        trims = addRow(8);
        trimHint = PlaybackSettingsUi.text(context, trimHint(false), 12, 0, CardStyle.DIM);
        addView(trimHint, CardStyle.below(context, 8));
        addCaption("Play this song from", 16);
        sources = addRow(8);
        addCaption("Never play", 16);
        blocks = addRow(8);
        NowLayout.fold(this, head);
        sync();
    }

    private LinearLayout volumeLine() {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        TextView name =
                PlaybackSettingsUi.text(context, "Volume for this song", 13, 1, CardStyle.DIM);
        line.addView(name, new LayoutParams(0, -2, 1));
        line.addView(volume);
        return line;
    }

    @Override
    void sync() {
        PlayingSong now = PlayingSong.now();
        String state = now.track + "|" + savedState(now);
        if (state.equals(shown)) {
            // Settings can remove what was saved for all songs.
            if (savedGain() != gain) syncVolume();
            return;
        }
        shown = state;
        track = now.track;
        title = now.title;
        artist = now.artist;
        info.setText(track == null ? Lang.t("Play a song first") : songBy(Lang.view(Lang.name(artist))));
        setAlpha(track == null ? 0.6f : 1f);
        syncVolume();
        syncTrims();
        syncSources();
        syncBlocks();
    }

    /** What is kept for the song [now], in the form that {@link #shown} compares. */
    private String savedState(PlayingSong now) {
        if (now.track == null) return "";
        return String.join(
                "|",
                Tune.prefs(context).getString("trim:" + now.track, ""),
                Tune.pin(context, now.track),
                String.valueOf(Tune.blockedTrack(context, now.track)),
                String.valueOf(Tune.blockedArtist(context, now.artist)));
    }

    /** Builds the card again even when nothing that it compares has changed. */
    private void refresh() {
        shown = null;
        sync();
    }

    private String songBy(String name) {
        return title + (name.isEmpty() ? "" : " · " + name);
    }

    private String songName() {
        return songBy(artist);
    }

    // ---- Volume ----

    private float savedGain() {
        return track == null ? 0 : Tune.gain(context, track);
    }

    private void syncVolume() {
        syncing = true;
        volumeBar.setProgress(Math.round((savedGain() - LOWEST_DB) * 2));
        volumeBar.setEnabled(track != null);
        syncing = false;
        showVolume();
    }

    private void setVolume(int position) {
        if (syncing || track == null) return;
        if (position == VOLUME_STEPS / 2)
            Haptics.play(volumeBar, HapticFeedbackConstants.CLOCK_TICK);
        Tune.setGain(context, track, position / 2f + LOWEST_DB);
        showVolume();
    }

    private void showVolume() {
        gain = savedGain();
        String text = gain == 0 ? "Normal" : String.format(Locale.ROOT, "%+.1f dB", gain);
        Lang.setText(volume, text);
    }

    // ---- Start and end ----

    private void syncTrims() {
        long[] trim = Tune.trim(context, track);
        boolean starts = trim[0] > 0;
        boolean ends = trim[1] > 0;
        String start = starts ? "Starts at " + Tune.clock(trim[0]) : "Start here";
        String end = ends ? "Ends at " + Tune.clock(trim[1]) : "End here";
        trims.removeAllViews();
        addTo(trims, chip(SoundIcons.CUT, start, starts, this::changeStart));
        addTo(trims, chip(SoundIcons.FLAG, end, ends, this::changeEnd));
        Lang.setText(trimHint, trimHint(starts || ends));
    }

    private static String trimHint(boolean trimmed) {
        return trimmed
                ? "Tap a highlighted button to remove it."
                : "Move the song to the right moment, then tap a button.";
    }

    /** Removes the start that is set, or lets the song start where it plays now. */
    private void changeStart() {
        if (track == null) return;
        long[] trim = Tune.trim(context, track);
        long position = Tune.position();
        if (trim[0] > 0) {
            Tune.setTrim(context, track, 0, trim[1]);
        } else if (position > 1000) {
            long end = trim[1] > position + SHORTEST_MS ? trim[1] : 0;
            Tune.setTrim(context, track, position, end);
        } else {
            SettingsRows.toast(context, "Play to the start point first");
        }
        refresh();
    }

    /** Removes the end that is set, or lets the song end where it plays now. */
    private void changeEnd() {
        if (track == null) return;
        long[] trim = Tune.trim(context, track);
        long position = Tune.position();
        if (trim[1] > 0) {
            Tune.setTrim(context, track, trim[0], 0);
        } else if (position > trim[0] + SHORTEST_MS) {
            Tune.setTrim(context, track, trim[0], position);
        } else {
            SettingsRows.toast(context, "Play to the end point first");
        }
        refresh();
    }

    // ---- Source ----

    private void syncSources() {
        sources.removeAllViews();
        String pin = track == null ? "" : Tune.pin(context, track);
        addTo(sources, chip(SoundIcons.SPARK, "Automatic", pin.isEmpty(), () -> {
            Tune.setPin(context, track, "");
            refresh();
        }));
        // The same rows as the Playback sources page: Direct, then each installed stream plugin in
        // the Playback order.
        for (PluginRoutes.SourceRow row : TuneUi.sourceRows(context)) {
            String kind = row.getKind();
            addSource(TuneUi.sourceIcon(kind), TuneUi.sourceName(row), kind, pin);
        }
        addSource(SoundIcons.ALL, "Web player", Tune.WEB, pin);
    }

    /** A chip that lets the song play from [kind]; [pin] is the source that is chosen now. */
    private void addSource(int icon, String name, String kind, String pin) {
        addTo(sources, chip(icon, name, pin.equals(kind), () -> {
            Tune.setPin(context, track, kind);
            SettingsRows.toast(context, "Used from the next play");
            refresh();
        }));
    }

    // ---- Never play ----

    private void syncBlocks() {
        blocks.removeAllViews();
        if (track != null) {
            boolean blocked = Tune.blockedTrack(context, track);
            String label = blocked ? "Allow this song again" : "This song";
            addBlock(label, blocked, track, songName());
        }
        String lead = SongTag.lead(artist);
        if (!lead.isEmpty()) {
            addBlock(Lang.name(lead), Tune.blockedArtist(context, lead), null, lead);
        }
    }

    /** A chip that blocks or allows the song [id], or the artist [name] when [id] is null. */
    private void addBlock(String label, boolean blocked, String id, String name) {
        Runnable change = () -> TuneUi.changeBlock(context, id, name, blocked, this::refresh);
        addTo(blocks, chip(SoundIcons.BLOCK, label, blocked, change));
    }
}
