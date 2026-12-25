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

import android.app.Application;
import android.view.View;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Checks how one player goes on from the Canvas of a song to that of the next one. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class PlaybackVideoFollowTest {
    private static final String FIRST = "https://example.com/first.mp4";
    private static final String NEXT = "https://example.com/next.mp4";

    private final List<Player.Listener> listeners = new ArrayList<>();
    private final View view = new View(RuntimeEnvironment.getApplication());
    private String url = FIRST;

    private final Player player = (Player) Proxy.newProxyInstance(
            Player.class.getClassLoader(), new Class<?>[] {Player.class}, (self, method, args) -> {
                switch (method.getName()) {
                    case "addListener": listeners.add((Player.Listener) args[0]); return null;
                    case "removeListener": listeners.remove(args[0]); return null;
                    case "getCurrentMediaItem": return MediaItem.fromUri(url);
                    case "getPlaybackState": return Player.STATE_READY;
                    case "hashCode": return System.identityHashCode(self);
                    case "equals": return self == args[0];
                    default: throw new IllegalStateException(method.getName());
                }
            });

    @Test
    public void theLastPictureStaysUntilTheNextVideoHasOne() {
        PlaybackVideo.bind(view, player);
        listeners.get(0).onRenderedFirstFrame();
        assertTrue(PlaybackVideo.visible(FIRST, null));

        url = NEXT;
        PlaybackVideo.follow(player);
        assertEquals("one listener", 1, listeners.size());
        assertEquals("the view still shows a picture", 1f, view.getAlpha(), 0f);
        assertFalse("which is not that of the next video", PlaybackVideo.visible(NEXT, null));
        assertFalse(PlaybackVideo.visible(FIRST, null));

        nextLoaded();
        listeners.get(0).onRenderedFirstFrame();
        assertTrue(PlaybackVideo.visible(NEXT, null));
        PlaybackVideo.unbind(player);
        assertEquals(0f, view.getAlpha(), 0f);
    }

    private void nextLoaded() {
        listeners.get(0).onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    }

    /** The player reports a frame in a message of its own, which can wait behind the song change. */
    @Test
    public void aFrameOfTheVideoBeforeIsNotThatOfTheNext() {
        PlaybackVideo.bind(view, player);
        url = NEXT;
        PlaybackVideo.follow(player);
        listeners.get(0).onRenderedFirstFrame();
        assertFalse("the first video drew it", PlaybackVideo.visible(NEXT, null));
        nextLoaded();
        assertFalse(PlaybackVideo.visible(NEXT, null));
        listeners.get(0).onRenderedFirstFrame();
        assertTrue(PlaybackVideo.visible(NEXT, null));
        PlaybackVideo.unbind(player);
    }

    @Test
    public void aPlayerThatIsReadyHasDrawnItsOwnVideo() {
        PlaybackVideo.bind(view, player);
        url = NEXT;
        PlaybackVideo.follow(player);
        listeners.get(0).onRenderedFirstFrame();
        listeners.get(0).onPlaybackStateChanged(Player.STATE_READY);
        assertTrue(PlaybackVideo.visible(NEXT, null));
        PlaybackVideo.unbind(player);
    }

    @Test
    public void aVideoThatFailsTakesTheOldPictureAway() {
        PlaybackVideo.bind(view, player);
        listeners.get(0).onRenderedFirstFrame();
        url = NEXT;
        PlaybackVideo.follow(player);
        listeners.get(0).onPlayerError(new PlaybackException("gone", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED));
        assertEquals(0f, view.getAlpha(), 0f);
        PlaybackVideo.unbind(player);
    }

    @Test
    public void aLostSurfaceTakesTheOldPictureWithIt() {
        PlaybackVideo.bind(view, player);
        listeners.get(0).onRenderedFirstFrame();
        url = NEXT;
        PlaybackVideo.follow(player);
        listeners.get(0).onSurfaceSizeChanged(0, 0);
        assertEquals("an empty surface is not shown", 0f, view.getAlpha(), 0f);
        nextLoaded();
        listeners.get(0).onRenderedFirstFrame();
        assertEquals("the next video is", 1f, view.getAlpha(), 0f);
        PlaybackVideo.unbind(player);
    }

    @Test
    public void aPlayerWithoutAViewIsLeftAlone() {
        PlaybackVideo.follow(player);
        assertEquals(0, listeners.size());
        assertFalse(PlaybackVideo.visible(FIRST, null));
    }
}
