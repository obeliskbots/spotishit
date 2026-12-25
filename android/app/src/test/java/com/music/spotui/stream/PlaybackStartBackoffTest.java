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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.ExoPlayer;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Checks that restarting playback restores only the time left on a recorded cooldown. */
public class PlaybackStartBackoffTest {
    @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void firstCacheWriterCleansOrphansWithoutDeletingOtherActiveWrites() throws Exception {
        File orphan = temporaryFolder.newFile("old-recording.part");
        File completed = temporaryFolder.newFile("completed.wav");
        File dir = temporaryFolder.getRoot();

        File eagerAsset = PlaybackStart.DirectPcmTap.createCachePart(dir, "eager-", ".mp4.part");
        File liveCapture = PlaybackStart.DirectPcmTap.createCachePart(dir, "playback-", ".part");
        File eagerCopy = PlaybackStart.DirectPcmTap.createCachePart(dir, "eager-", ".part");

        assertFalse(orphan.exists());
        assertTrue(completed.isFile());
        assertTrue(eagerAsset.isFile());
        assertTrue(liveCapture.isFile());
        assertTrue(eagerCopy.isFile());
    }

    @Test
    public void accountMoveKeepsTheFailedTrackMarkerThroughFallback() {
        PlaybackStart.resetBackoff();
        String query = "spotify:track:test-account-move";
        try {
            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 429");
            PlaybackStart.clearBackoffAfterAccountMove(null);
            assertFalse(PlaybackStart.isInBackoff());
            assertTrue(PlaybackStart.isRateLimitOrLicenseFailure(null, query));
            assertFalse(PlaybackStart.isRateLimitOrLicenseFailure(null, "another-track"));
        } finally {
            PlaybackStart.resetBackoffOnSuccess(null, query);
        }
    }

    @Test
    public void directCacheRequiresTheWholeRecording() {
        assertTrue(com.music.spotui.data.preferences.DownloadCacheKt.isCompleteDirectCacheDuration(180_000L, 179_980L));
        assertFalse(com.music.spotui.data.preferences.DownloadCacheKt.isCompleteDirectCacheDuration(180_000L, 153_000L));
        assertFalse(com.music.spotui.data.preferences.DownloadCacheKt.isCompleteDirectCacheDuration(0L, 180_000L));
    }

    @Test
    public void onlyAnActiveHttpRateLimitMayDeferAPlaybackRequest() {
        PlaybackStart.resetBackoff();
        String query = "spotify:track:test-cooldown";
        try {
            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 403");
            assertFalse(PlaybackStart.isHttpRateLimited());
            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 429");
            assertTrue(PlaybackStart.isHttpRateLimited());
        } finally {
            PlaybackStart.resetBackoffOnSuccess(null, query);
        }
        assertFalse(PlaybackStart.isHttpRateLimited());
    }

    @Test
    public void licenseCooldownHonorsServerHintAndUsesConservativeDefault() {
        PlaybackStart.resetBackoff();
        String query = "spotify:track:test-license-retry";
        try {
            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 429");
            assertTrue(PlaybackStart.backoffRemainingMs() > 55_000L);
            PlaybackStart.noteLicenseRetryAfter(null, 90_000L);
            assertTrue(PlaybackStart.backoffRemainingMs() > 85_000L);
            assertEquals(70_000L, PlaybackStart.remainingSavedBackoffMs(1, 190_000L, 120_000L, 90_000L));
        } finally {
            PlaybackStart.resetBackoffOnSuccess(null, query);
        }
    }

    @Test
    public void restoresUnspentCooldownWithoutExtendingIt() {
        assertEquals(11_000L, PlaybackStart.remainingSavedBackoffMs(1, 115_000L, 104_000L));
        assertEquals(0L, PlaybackStart.remainingSavedBackoffMs(1, 115_000L, 115_000L));
        assertEquals(0L, PlaybackStart.remainingSavedBackoffMs(1, 115_000L, 130_000L));
    }

    @Test
    public void missingOrInconsistentDeadlineDoesNotStartACooldown() {
        assertEquals(0L, PlaybackStart.remainingSavedBackoffMs(0, 0L, 100_000L));
        assertEquals(0L, PlaybackStart.remainingSavedBackoffMs(1, 115_000L, 90_000L));
    }

    @Test
    public void http429BackoffScalesMonotonicallyAndSuppressesExtensionPrefetch() {
        PlaybackStart.resetBackoff();
        String query = "spotify:track:test-429-scale";
        try {
            assertFalse(PlaybackStart.shouldSuppressExtensionPrefetch(null));
            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 429");
            long level1 = PlaybackStart.backoffRemainingMs();
            assertTrue("level 1 >= 55s", level1 >= 55_000L && level1 <= 65_000L);
            assertTrue(PlaybackStart.shouldSuppressExtensionPrefetch(null));

            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 429");
            long level2 = PlaybackStart.backoffRemainingMs();
            assertTrue("level 2 >= 115s", level2 >= 115_000L && level2 <= 125_000L);
            assertTrue("backoff grows strictly between level 1 and level 2", level2 > level1 + 40_000L);
        } finally {
            PlaybackStart.resetBackoffOnSuccess(null, query);
        }
        assertFalse(PlaybackStart.shouldSuppressExtensionPrefetch(null));
    }

    @Test
    public void auditCountersTrackNamedEvents() {
        long first = PlaybackStart.auditEvent("unit_test_event");
        long second = PlaybackStart.auditEvent("unit_test_event");
        assertEquals(first + 1L, second);
    }

    @Test
    public void directRateLimitDetectionMatchesTooManyRequestsAndObserved429() {
        PlaybackStart.resetBackoff();
        String query = "spotify:track:test-429-observed";
        try {
            PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "Too Many Requests from license endpoint");
            assertTrue(PlaybackStart.isHttpRateLimited());
            assertTrue(PlaybackStart.backoffRemainingSeconds() >= 55);

            PlaybackStart.resetBackoff();
            PlaybackStart.noteHttp429Observed(null, query, 75_000L);
            assertTrue(PlaybackStart.isHttpRateLimited());
            assertTrue(PlaybackStart.backoffRemainingMs() > 70_000L);
            assertTrue(PlaybackStart.backoffRemainingSeconds() >= 71);
        } finally {
            PlaybackStart.resetBackoffOnSuccess(null, query);
        }
        assertFalse(PlaybackStart.isHttpRateLimited());
        assertEquals(0, PlaybackStart.backoffRemainingSeconds());
    }

    @Test
    public void canonicalSessionKeyMatchesAcrossLikedSongsAndPlaylistQueries() {
        String bare = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1";
        String liked = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1|hymn for the weekend - sped up + reverb pearl";
        assertEquals(bare, PlaybackStart.canonicalSessionKey(bare));
        assertEquals(bare, PlaybackStart.canonicalSessionKey(liked));
        assertEquals("episode:123", PlaybackStart.canonicalSessionKey("episode:123"));
        assertEquals("", PlaybackStart.canonicalSessionKey(null));
    }

    @Test
    public void directPcmTapCommitReplacesExistingAndPreservesTarget() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("direct-pcm-commit").toFile();
        try {
            java.io.File source = new java.io.File(dir, "101-playback.part");
            java.io.File target = new java.io.File(dir, "101.wav");
            byte[] payload = new byte[70 * 1024];
            for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i & 0xff);
            java.nio.file.Files.write(source.toPath(), payload);
            java.nio.file.Files.write(target.toPath(), new byte[] {1, 2, 3, 4});

            assertTrue(PlaybackStart.DirectPcmTap.commitCapturedWav(source, target));
            assertTrue(target.isFile());
            assertEquals(payload.length, target.length());
            assertFalse(source.exists());
        } finally {
            java.io.File[] children = dir.listFiles();
            if (children != null) {
                for (java.io.File child : children) child.delete();
            }
            dir.delete();
        }
    }

    @Test
    public void directPcmTapBackgroundCaptureModeSurvivesForegroundSeek() {
        PlaybackStart.DirectPcmTap tap = new PlaybackStart.DirectPcmTap();
        assertFalse(tap.isBackgroundCapturing());
        tap.startBackgroundCapture(null, "spotify:track:3CkpdgZL2Phyvc3m1oNaOV", null);
        assertTrue(tap.isBackgroundCapturing());
        PlaybackStart.DirectPcmTap.notifySeek();
        assertTrue(tap.isBackgroundCapturing());
        tap.abortBackgroundCapture();
        assertFalse(tap.isBackgroundCapturing());
    }

    @Test
    public void leavingDirectPlaybackPublishesOnlyACompleteCapture() throws Exception {
        File directory = Files.createTempDirectory("direct-capture-stop").toFile();
        String query = "spotify:track:3CkpdgZL2Phyvc3m1oNaOV";
        ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(
                ExoPlayer.class.getClassLoader(), new Class<?>[] {ExoPlayer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
        try {
            for (int durationMs : new int[] {1_500, 1_000}) {
                PlaybackStart.DirectPcmTap tap = new PlaybackStart.DirectPcmTap();
                PlaybackStart.DirectPcmTap.attach(player, tap);
                tap.startBackgroundCapture(null, query, null);
                tap.onConfigure(new AudioProcessor.AudioFormat(44_100, 2, 2));
                File part = new File(directory, "audio.part");
                File complete = new File(directory, "audio.wav");
                FileOutputStream output = new FileOutputStream(part);
                output.write(new byte[44 + 176_400]);
                setCaptureField(tap, "activeQuery", query);
                setCaptureField(tap, "activeSong", new CaptureTrack(durationMs));
                setCaptureField(tap, "tempFile", part);
                setCaptureField(tap, "finalFile", complete);
                setCaptureField(tap, "outputStream", output);
                setCaptureField(tap, "pcmBytesWritten", 176_400L);

                tap.adoptStandbyCapture(query, 42L);
                PlaybackStart.DirectPcmTap.onTrackStopping(player, null, query);

                assertFalse(part.exists());
                assertEquals(durationMs == 1_000, complete.exists());
            }
        } finally {
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
    }

    @Test
    public void crossfadeOutgoingCaptureStaysOpenWhenIncompleteAndCommitsWhenComplete() throws Exception {
        File directory = Files.createTempDirectory("direct-capture-crossfade").toFile();
        String query = "spotify:track:3CkpdgZL2Phyvc3m1oNaOV";
        try {
            PlaybackStart.DirectPcmTap tap = new PlaybackStart.DirectPcmTap();
            tap.onConfigure(new AudioProcessor.AudioFormat(44_100, 2, 2));
            File part = new File(directory, "audio.part");
            File complete = new File(directory, "audio.wav");
            FileOutputStream output = new FileOutputStream(part);
            output.write(new byte[44 + 176_400]);
            setCaptureField(tap, "activeQuery", query);
            setCaptureField(tap, "activeSong", new CaptureTrack(1_500));
            setCaptureField(tap, "tempFile", part);
            setCaptureField(tap, "finalFile", complete);
            setCaptureField(tap, "outputStream", output);
            setCaptureField(tap, "pcmBytesWritten", 176_400L);

            assertFalse(tap.finishForegroundCaptureIfComplete(null, query));
            assertTrue(tap.canContinueCapture(query));
            assertTrue(part.exists());
            assertFalse(complete.exists());

            setCaptureField(tap, "activeSong", new CaptureTrack(1_000));
            tap.finishForegroundCaptureIfComplete(null, query);
            assertFalse(tap.canContinueCapture(query));
            assertFalse(part.exists());
            assertTrue(complete.exists());
        } finally {
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
    }

    private static void setCaptureField(PlaybackStart.DirectPcmTap tap, String name, Object value) throws Exception {
        Field field = PlaybackStart.DirectPcmTap.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(tap, value);
    }

    public static final class CaptureTrack {
        private final int durationMs;

        CaptureTrack(int durationMs) { this.durationMs = durationMs; }

        public int getDurationMs() { return durationMs; }
    }

    @Test
    public void singleTrackHttp403DoesNotTriggerGlobalBackoffForOtherTracks() {
        PlaybackStart.resetBackoff();
        String refusedTrack = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1";
        String otherTrack = "spotify:track:0Wms5IftbzNzmrAyXx4A33";
        try {
            PlaybackStart.noteRateLimitOrLicenseFailure(null, refusedTrack, "license rejected: HTTP 403");
            assertFalse(PlaybackStart.isInBackoff());
            assertFalse(PlaybackStart.shouldSuppressExtensionPrefetch(null));
            assertTrue(PlaybackStart.isInBackoff(null, refusedTrack));
            assertFalse(PlaybackStart.isInBackoff(null, otherTrack));

            // Three distinct tracks failing in a cluster escalates to a short global backoff.
            PlaybackStart.noteRateLimitOrLicenseFailure(null, "spotify:track:1111111111111111111111", "license rejected: HTTP 403");
            assertFalse(PlaybackStart.isInBackoff());
            PlaybackStart.noteRateLimitOrLicenseFailure(null, "spotify:track:2222222222222222222222", "license rejected: HTTP 403");
            assertTrue(PlaybackStart.isInBackoff());
            assertTrue(PlaybackStart.isInBackoff(null, otherTrack));
        } finally {
            PlaybackStart.resetBackoff();
        }
    }

    @Test
    public void playbackVideoStateStaysVisibleAcrossTransientBufferingAfterFirstFrame() {
        PlaybackVideoState state = new PlaybackVideoState();
        assertFalse(state.visible(false));
        state.state(2); // STATE_BUFFERING before first frame
        assertFalse(state.visible(false));
        state.state(3); // STATE_READY before first frame
        assertFalse(state.visible(false));
        state.firstFrame(0L);
        assertTrue(state.visible(false));
        state.state(2); // transient STATE_BUFFERING on loop seam must NOT hide video
        assertTrue(state.visible(false));
        state.state(3); // back to STATE_READY
        assertTrue(state.visible(false));
        state.state(1); // STATE_IDLE clears visibility
        assertFalse(state.visible(false));
        state.firstFrame(0L);
        assertTrue(state.visible(false));
        state.error(0L);
        assertFalse(state.visible(false));
    }

    @Test
    public void directCacheTranscoderParsesValidPcmWavHeaderAndRejectsInvalid() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("direct-wav-header").toFile();
        try {
            java.io.File wav = new java.io.File(dir, "sample.wav");
            byte[] data = new byte[44 + 8192];
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            bb.put(0, (byte) 'R').put(1, (byte) 'I').put(2, (byte) 'F').put(3, (byte) 'F');
            bb.putInt(4, 36 + 8192);
            bb.put(8, (byte) 'W').put(9, (byte) 'A').put(10, (byte) 'V').put(11, (byte) 'E');
            bb.put(12, (byte) 'f').put(13, (byte) 'm').put(14, (byte) 't').put(15, (byte) ' ');
            bb.putInt(16, 16);
            bb.putShort(20, (short) 1); // PCM
            bb.putShort(22, (short) 2); // stereo
            bb.putInt(24, 44100);
            bb.putInt(28, 44100 * 4);
            bb.putShort(32, (short) 4);
            bb.putShort(34, (short) 16);
            bb.put(36, (byte) 'd').put(37, (byte) 'a').put(38, (byte) 't').put(39, (byte) 'a');
            bb.putInt(40, 8192);
            java.nio.file.Files.write(wav.toPath(), data);

            DirectCacheTranscoder.WavHeader h = DirectCacheTranscoder.readWavHeader(wav);
            org.junit.Assert.assertNotNull(h);
            assertEquals(2, h.channels);
            assertEquals(44100, h.sampleRate);
            assertEquals(16, h.bitsPerSample);
            assertEquals(44L, h.dataOffset);
            assertEquals(8192L, h.dataBytes);

            java.io.File bad = new java.io.File(dir, "bad.wav");
            java.nio.file.Files.write(bad.toPath(), new byte[] {1, 2, 3, 4, 5});
            org.junit.Assert.assertNull(DirectCacheTranscoder.readWavHeader(bad));
        } finally {
            java.io.File[] children = dir.listFiles();
            if (children != null) {
                for (java.io.File child : children) child.delete();
            }
            dir.delete();
        }
    }
}
