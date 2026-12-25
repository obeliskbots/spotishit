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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** Unit tests for {@link SpicyNativeMotion}. */
public class SpicyNativeMotionTest {

    @Test
    public void cubicSplineMatchesEndpointsAndPeak() {
        SpicyNativeMotion.CubicSpline spline = new SpicyNativeMotion.CubicSpline(
                new double[] {0.0, 0.7, 1.0}, new double[] {0.95, 1.0505, 1.0});
        assertEquals(0.95, spline.at(0.0), 1e-6);
        assertEquals(1.0505, spline.at(0.7), 1e-6);
        assertEquals(1.0, spline.at(1.0), 1e-6);
        assertTrue(spline.at(0.35) > 0.95 && spline.at(0.35) < 1.0505);
    }

    @Test
    public void aTransitionStartsFromTheValueOnScreenAndEndsOnTime() {
        SpicyNativeMotion.Transition blur = new SpicyNativeMotion.Transition(400.0);
        assertEquals(5.0, blur.follow(5.0, 1000.0), 0.0);
        assertEquals(5.0, blur.follow(0.0, 2000.0), 1e-3);
        // "ease" has done 80 % of the way after half of the time.
        assertEquals(1.0, blur.follow(0.0, 2200.0), 0.05);
        double onScreen = blur.follow(0.0, 2100.0);
        assertEquals(onScreen, blur.follow(5.0, 2100.0), 1e-3);
        assertEquals(5.0, blur.follow(5.0, 2500.0), 0.0);
    }

    @Test
    public void springConvergesAndSleeps() {
        SpicyNativeMotion.Spring spring = new SpicyNativeMotion.Spring(0.0, 2.4, 1.0);
        spring.setGoal(100.0, false);
        assertFalse(spring.canSleep());
        double pos = 0.0;
        for (int i = 0; i < 120; i++) {
            pos = spring.step(1.0 / 60.0);
        }
        assertEquals(100.0, pos, 0.05);
        assertTrue(spring.canSleep());
    }

    @Test
    public void playbackClockInterpolatesAndRejectsStaleSamples() {
        SpicyNativeMotion.PlaybackClock clock = new SpicyNativeMotion.PlaybackClock();
        assertTrue(clock.sync(10_000, 120_000, true, false, false, 1.5, true, 5000L, 1000.0, true, 5100L));
        // 100ms age * 1.5 = 150ms ahead at receipt, plus 200ms elapsed * 1.5 = 300ms.
        assertEquals(10_450.0, clock.position(1200.0), 1e-6);
        // Stale sampledAt is rejected.
        assertFalse(clock.sync(1_000, 120_000, true, false, false, 1.0, true, 4900L, 1300.0, true, 5200L));
        // clockPlaying overrides playing when present.
        assertTrue(clock.sync(20_000, 120_000, true, true, false, 1.0, true, 6000L, 2000.0, true, 6100L));
        assertEquals(20_000.0, clock.position(2500.0), 1e-6);
    }

    @Test
    public void timelineInsertsGapAndMapsRomanizedSyllables() {
        SpicyNativeMotion.WordTiming w1 = new SpicyNativeMotion.WordTiming(0, 2, 0, 2, 5000L, 5400L);
        SpicyNativeMotion.WordTiming w2 = new SpicyNativeMotion.WordTiming(2, 4, 3, 6, 5400L, 6000L);
        SpicyNativeMotion.LineData first = new SpicyNativeMotion.LineData(
                "안녕", "an nye", 5000L, 6000L, false, Arrays.asList(w1, w2), Collections.<SpicyNativeMotion.LineData>emptyList());
        SpicyNativeMotion.LineData bg = new SpicyNativeMotion.LineData(
                "yeah", "yeah", 10200L, 11000L, false, Collections.<SpicyNativeMotion.WordTiming>emptyList(), Collections.<SpicyNativeMotion.LineData>emptyList());
        SpicyNativeMotion.LineData second = new SpicyNativeMotion.LineData(
                "세상", "se sang", 10000L, 11200L, true, Collections.<SpicyNativeMotion.WordTiming>emptyList(), Collections.singletonList(bg));

        List<SpicyNativeMotion.RowState> rows = SpicyNativeMotion.buildTimeline(
                Arrays.asList(second, first), "Syllable", 3000L, true, false);
        // Expected: gap (0..5000), first ("an nye"), gap (6000..10000), second ("se sang"), bg ("yeah").
        assertEquals(5, rows.size());
        assertEquals(SpicyNativeMotion.RowKind.GAP, rows.get(0).kind);
        assertEquals("an nye", rows.get(1).line.text);
        assertEquals(2, rows.get(1).animatedWords.size());
        assertEquals("an", rows.get(1).animatedWords.get(0).text);
        assertEquals("nye", rows.get(1).animatedWords.get(1).text);
        assertEquals(SpicyNativeMotion.RowKind.GAP, rows.get(2).kind);
        assertEquals(SpicyNativeMotion.RowKind.LEAD, rows.get(3).kind);
        assertTrue(rows.get(3).line.opposite);
        assertEquals(SpicyNativeMotion.RowKind.BACKGROUND, rows.get(4).kind);
        assertTrue(rows.get(4).line.opposite);
    }

    @Test
    public void motionControllerTracksFocusManualHoldAndHorizontalPan() {
        SpicyNativeMotion.WordTiming w1 = new SpicyNativeMotion.WordTiming(0, 5, -1, -1, 1000L, 1500L);
        SpicyNativeMotion.WordTiming w2 = new SpicyNativeMotion.WordTiming(6, 11, -1, -1, 1500L, 2200L);
        SpicyNativeMotion.LineData line1 = new SpicyNativeMotion.LineData(
                "Hello world", "", 1000L, 2500L, false, Arrays.asList(w1, w2), Collections.<SpicyNativeMotion.LineData>emptyList());
        SpicyNativeMotion.LineData line2 = new SpicyNativeMotion.LineData(
                "Next line", "", 3000L, 5000L, false, Collections.<SpicyNativeMotion.WordTiming>emptyList(), Collections.<SpicyNativeMotion.LineData>emptyList());

        SpicyNativeMotion.MotionController controller = new SpicyNativeMotion.MotionController();
        SpicyNativeMotion.Config cfg = new SpicyNativeMotion.Config();
        cfg.horizontal = true;
        cfg.smoothScroll = false;
        cfg.blur = true;
        controller.configure(cfg);
        controller.setLyrics(Arrays.asList(line1, line2), "Syllable");

        List<SpicyNativeMotion.RowState> rows = controller.rows();
        rows.get(0).top = 40f;
        rows.get(0).height = 60f;
        rows.get(0).windowWidth = 100f;
        rows.get(0).panLimit = 120f;
        rows.get(0).animatedWords.get(0).trackLeft = 0f;
        rows.get(0).animatedWords.get(0).layoutWidth = 40f;
        rows.get(0).animatedWords.get(1).trackLeft = 140f;
        rows.get(0).animatedWords.get(1).layoutWidth = 60f;
        rows.get(1).top = 140f;
        rows.get(1).height = 60f;

        SpicyNativeMotion.MotionResult activeFirst = controller.update(
                1800.0, 0.016, 100.0, 0.0, 400.0, 500.0, -1.0, 1.0);
        assertEquals(0, activeFirst.focusIndex);
        assertTrue(rows.get(0).active);
        assertFalse(rows.get(1).active);
        assertTrue(rows.get(1).blurPx > 0f);
        assertTrue(rows.get(0).panPosition > 0f);

        // Manual scroll suppresses blur and auto-scroll until timeout + focus intersection.
        controller.holdFollowing(200.0);
        SpicyNativeMotion.MotionResult reading = controller.update(
                3500.0, 0.016, 300.0, 50.0, 400.0, 500.0, -1.0, 1.0);
        assertTrue(reading.reading);
        assertFalse(reading.following);
        assertEquals(0f, rows.get(0).blurPx, 1e-6);
        assertTrue("the blur fades", rows.get(1).blurPx > 0f);
        controller.update(3510.0, 0.016, 800.0, 50.0, 400.0, 500.0, -1.0, 1.0);
        assertEquals(0f, rows.get(1).blurPx, 1e-6);

        // After manual timeout (200 + 750 = 950) with focusRow intersecting viewport, following resumes.
        SpicyNativeMotion.MotionResult resumed = controller.update(
                3550.0, 0.016, 1000.0, 50.0, 400.0, 500.0, -1.0, 1.0);
        assertFalse(resumed.reading);
        assertTrue(resumed.following);
        assertEquals(1, resumed.focusIndex);
    }

    @Test
    public void theSungLineIsShownWhereTheLayoutPutsIt() {
        SpicyNativeMotion.MotionController controller = new SpicyNativeMotion.MotionController();
        List<SpicyNativeMotion.WordTiming> noWords = Collections.emptyList();
        List<SpicyNativeMotion.LineData> noLines = Collections.emptyList();
        controller.setLyrics(Arrays.asList(
                new SpicyNativeMotion.LineData("One", "", 0L, 1000L, false, noWords, noLines),
                new SpicyNativeMotion.LineData("Two", "", 1000L, 9000L, false, noWords, noLines)), "Line");

        // A paused song: the position stays the same from before the first layout on.
        assertEquals(0f, scrollAt(controller, 100.0, 0f), 0f);
        controller.rows().get(1).top = 600f;
        controller.layoutChanged();
        float scroll = scrollAt(controller, 116.0, 0f);
        assertEquals("the first layout is shown at once", 440f, scroll, 0f);

        controller.rows().get(1).top = 700f;
        controller.layoutChanged();
        scroll = scrollAt(controller, 132.0, scroll);
        assertTrue("a later one is scrolled to", scroll < 500f);
        for (int frame = 0; frame < 120; frame++) scroll = scrollAt(controller, 148.0 + frame * 16.0, scroll);
        assertEquals(540f, scroll, 0.5f);
    }

    private static float scrollAt(SpicyNativeMotion.MotionController controller, double nowMs, float scroll) {
        return controller.update(2000.0, 0.016, nowMs, scroll, 400.0, 900.0, -1.0, 1.0).scrollPosition;
    }

    @Test
    public void parseCreditsNormalizesProviderWritersAndContributors() {
        SpicyNativeMotion.CreditsData credits = SpicyNativeMotion.normalizeCredits(
                "spl",
                "",
                "",
                Arrays.asList("Alice", "Bob", "Alice"),
                "@maker1", "u1", "",
                "uploader2", "u2", "",
                false,
                1700000000000L);
        assertEquals("Spicy Lyrics", credits.provider);
        assertEquals(Arrays.asList("Alice", "Bob"), credits.writers);
        assertTrue(credits.community);
        assertTrue(credits.savedOffline);
        assertEquals(2, credits.contributors.size());
        assertEquals("Made by", credits.contributors.get(0).label);
        assertEquals("maker1", credits.contributors.get(0).username);
        assertEquals("Uploaded by", credits.contributors.get(1).label);
        assertEquals("uploader2", credits.contributors.get(1).username);
    }
}
