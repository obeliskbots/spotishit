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

package com.music.spotui.lyrics;

import android.os.SystemClock;
import android.util.Log;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyWebPlayer;
import com.music.spotui.stream.ProviderBridge;
import java.lang.ref.WeakReference;
import org.json.JSONObject;
import org.mozilla.geckoview.MediaSession;
import org.mozilla.geckoview.WebExtension;

/**
 * The position of the song that the web player plays, precise enough for synced lyrics.
 *
 * <p>The page reports the position of its audio element while lyrics ask for it; {@link
 * SpicySlewClock} turns these reports into a steady clock. Without them the position comes from the
 * browser's media session, which is less precise.
 */
public final class SpicyStreamClock {
    private static final int LEASE_MS = 5000;
    private static final long LEASE_EVERY_MS = 2000;
    private static final long LOG_EVERY_MS = 2000;

    /** How much a report's length may differ from the song's, and how old a report may be. */
    private static final long TOLERANCE_MS = 1500;

    /**
     * The clock from the media session: the position at one moment, counted on from there while
     * playing.
     */
    private static WeakReference<MediaSession> session = new WeakReference<>(null);

    private static String track = "";
    private static long anchorPosition;
    private static long anchorAt;
    private static long lastPosition = -1;
    private static long duration;
    private static boolean running;
    private static boolean hasSample;

    /** The clock from the page's reports, and the page and song that it belongs to. */
    private static final SpicySlewClock pageClock = new SpicySlewClock();

    private static WeakReference<MediaSession> pageSession = new WeakReference<>(null);
    private static String pageTrack = "";
    private static String pageGeneration = "";
    private static long pageSequence = -1;
    private static long pageMedia = -1;

    /** When the page was last asked to report, and the connection it was asked through. */
    private static long leaseAt;

    private static WeakReference<WebExtension.Port> leasePort = new WeakReference<>(null);

    private static long loggedAt;

    /** Asks the web player's page to report its position for the next 5 s, at most every 2 s. */
    public static void requestSampling() {
        try {
            WebExtension.Port port = SpotifyWebPlayer.bridgePort;
            long now = SystemClock.elapsedRealtime();
            if (port == null || port == leasePort.get() && now - leaseAt < LEASE_EVERY_MS) return;
            port.postMessage(
                    new JSONObject().put("type", "lyric-clock-lease").put("leaseMs", LEASE_MS));
            leaseAt = now;
            leasePort = new WeakReference<>(port);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Reads the position in a message of the page: in its state, or in a report that has nothing
     * else in it. Returns whether the message is such a report, so nobody else needs to see it.
     */
    public static synchronized boolean consume(JSONObject message) {
        String type = message.optString("type");
        boolean clockOnly = type.equals("lyric-clock");
        if (!clockOnly && !type.equals("state")) return false;
        try {
            MediaSession source = activeSession();
            String id = PlayingTrack.currentId();
            String generation = message.optString("generation");
            if (describesCurrentTrack(message, source, id, generation)
                    && followPage(source, id, generation, !clockOnly)) {
                offer(message.optJSONObject("lyricClock"));
            }
        } catch (Throwable ignored) {
        }
        return clockOnly;
    }

    private static boolean describesCurrentTrack(
            JSONObject message, MediaSession source, String id, String generation) {
        return source != null
                && !id.isEmpty()
                && id.equals(message.optString("currentId"))
                && message.optString("currentKind").equals("track")
                && id.equals(SpotifyWebPlayer.INSTANCE.getCurrentItemId())
                && SongPlayer.INSTANCE.webPlaybackActive()
                && message.optBoolean("freshPlaybackClock")
                && !message.optBoolean("adInterruption")
                && message.optString("crossfadePhase").isEmpty()
                && !generation.isEmpty()
                && SpotifyWebPlayer.INSTANCE.nativeMetadataMatchesExpected();
    }

    /**
     * Whether the page's clock belongs to this page and song. With {@code mayChange} it starts anew
     * for them.
     */
    private static boolean followPage(
            MediaSession source, String id, String generation, boolean mayChange) {
        if (generation.equals(pageGeneration)
                && source == pageSession.get()
                && id.equals(pageTrack)) {
            return true;
        }
        if (!mayChange) return false;
        pageClock.reset();
        pageSequence = -1;
        pageMedia = -1;
        pageGeneration = generation;
        pageSession = new WeakReference<>(source);
        pageTrack = id;
        return true;
    }

    /**
     * Gives a report to the page's clock when it is new, recent and about a song of the right
     * length.
     */
    private static void offer(JSONObject report) {
        if (report == null || !report.optString("source").equals("media-element")) return;
        long sequence = report.optLong("sequence", -1);
        long media = report.optLong("mediaSerial", -1);
        if (sequence <= pageSequence || media < 0) return;

        long length = Math.round(report.optDouble("durationMs"));
        long expectedLength = PlayingTrack.duration();
        long now = SystemClock.elapsedRealtime();
        long age = System.currentTimeMillis() - report.optLong("sampledAtEpochMs");
        double position = report.optDouble("positionMs", -1);
        double speed = report.optDouble("rate", 1);
        long seek = report.optLong("seekSerial", -1);
        if (age < -100
                || age > TOLERANCE_MS
                || expectedLength <= 0
                || Math.abs(length - expectedLength) > TOLERANCE_MS
                || length <= 0
                || !Double.isFinite(position)
                || position < 0
                || position > length + 1000
                || !Double.isFinite(speed)
                || speed <= 0
                || speed > 4
                || seek < 0) {
            return;
        }

        if (media != pageMedia) {
            pageClock.reset();
            pageMedia = media;
        }
        long sampledAt = now - Math.max(0, age);
        boolean playing = report.optBoolean("playing");
        if (pageClock.offer(sequence, seek, position, length, sampledAt, now, playing, speed)) {
            pageSequence = sequence;
        }
    }

    private static boolean pageClockReady() {
        return pageClock.valid()
                && activeSession() == pageSession.get()
                && PlayingTrack.currentId().equals(pageTrack);
    }

    /** How fast the position moves: 1 at the normal speed. */
    public static synchronized float rate() {
        return pageClockReady() ? (float) pageClock.rate(SystemClock.elapsedRealtime()) : 1;
    }

    /**
     * Whether the position moves when the player says {@code playing}: it stands still while the
     * page loads.
     */
    public static synchronized boolean clockPlaying(boolean playing) {
        return ProviderBridge.current().clockPlaying(playing)
                && (!pageClockReady() || pageClock.rate(SystemClock.elapsedRealtime()) > 0);
    }

    private static MediaSession activeSession() {
        return SpotifyWebPlayer.INSTANCE.getActiveMediaSession();
    }

    /** Takes a position that the browser's media session reports. */
    public static void sample(MediaSession source, long position, long length) {
        String id = PlayingTrack.currentId();
        if (source == null
                || source != activeSession()
                || length <= 0
                || id.isEmpty()
                || !SongPlayer.INSTANCE.webPlaybackActive()
                || !id.equals(SpotifyWebPlayer.INSTANCE.getCurrentItemId())) {
            return;
        }
        push(source, id, position, length, SystemClock.elapsedRealtime(), PlayingTrack.playing());
    }

    /** Sets the media session's clock. The same position again means that there is nothing new. */
    public static synchronized void push(
            MediaSession source, String id, long position, long length, long now, boolean playing) {
        if (position < 0 || length <= 0 || id.isEmpty() || source == null) return;
        boolean sameTrack = hasSample && source == session.get() && id.equals(track);
        if (sameTrack && position == lastPosition && length == duration) {
            read(source, id, now, playing);
            return;
        }
        session = new WeakReference<>(source);
        track = id;
        anchorPosition = Math.min(position, length);
        lastPosition = position;
        duration = length;
        anchorAt = now;
        running = playing;
        hasSample = true;
    }

    /** The position of the media session's clock, or -1 when it does not belong to this song. */
    public static synchronized long read(
            MediaSession source, String id, long now, boolean playing) {
        if (!hasSample || source == null || source != session.get() || !id.equals(track)) return -1;
        if (playing != running) {
            anchorPosition = positionAt(now);
            anchorAt = now;
            running = playing;
        }
        return positionAt(now);
    }

    private static long positionAt(long now) {
        long played = running ? Math.max(0, now - anchorAt) : 0;
        return Math.min(duration, anchorPosition + played);
    }

    /** The position of the current song in milliseconds, or -1 when it is not known. */
    public static long position() {
        try {
            long now = SystemClock.elapsedRealtime();
            boolean precise;
            long position;
            synchronized (SpicyStreamClock.class) {
                precise = pageClockReady();
                position = precise
                        ? Math.round(pageClock.position(now))
                        : read(activeSession(), PlayingTrack.currentId(), now, PlayingTrack.playing());
            }
            if (position >= 0 && now - loggedAt >= LOG_EVERY_MS) {
                loggedAt = now;
                log(position, precise);
            }
            return position;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void log(long position, boolean precise) {
        Log.i(
                "SpicyTiming",
                "stream-clock="
                        + (precise ? "audio-element-slew" : "gecko-media-fallback")
                        + " positionMs="
                        + position
                        + " rate="
                        + rate()
                        + " nativeSampleMs="
                        + lastPosition
                        + " publicMs="
                        + PlayingTrack.position());
    }

    /** Forgets both clocks, for example after a seek. */
    public static synchronized void invalidate() {
        hasSample = false;
        track = "";
        session.clear();
        lastPosition = -1;
        pageClock.reset();
    }
}
