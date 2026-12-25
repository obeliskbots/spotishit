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
package com.music.spotui.video

import com.metrolist.innertube.models.YouTubeClient
import com.metrolist.music.utils.YTPlayerUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The request headers and range sizes for the media addresses that YouTube gives out. */
class YouTubeStreamRequestTest {

    @Test
    fun requestsRepeatTheClientNamedInTheAddress() {
        val fallback = YouTubeClient.ANDROID_VR_NO_AUTH
        val vision = YTPlayerUtils.streamHeadersFor("https://r1.example.invalid/videoplayback?c=VISIONOS&cver=0.1", fallback)
        assertEquals(YouTubeClient.VISIONOS.userAgent, vision["User-Agent"])
        assertFalse(vision.containsKey("Origin"))
        val web = YTPlayerUtils.streamHeadersFor("https://r1.example.invalid/videoplayback?c=WEB&cver=2", fallback)
        assertEquals(YouTubeClient.WEB.userAgent, web["User-Agent"])
        assertEquals("https://www.youtube.com", web["Origin"])
        assertEquals("https://www.youtube.com/", web["Referer"])
        val music = YTPlayerUtils.streamHeadersFor("https://r1.example.invalid/videoplayback?c=WEB_REMIX", fallback)
        assertEquals("https://music.youtube.com", music["Origin"])
        val vr = YTPlayerUtils.streamHeadersFor(
            "https://r1.example.invalid/videoplayback?c=ANDROID_VR&cver=${YouTubeClient.ANDROID_VR_1_43_32.clientVersion}",
            fallback,
        )
        assertEquals(YouTubeClient.ANDROID_VR_1_43_32.userAgent, vr["User-Agent"])
        val unknown = YTPlayerUtils.streamHeadersFor("https://r1.example.invalid/videoplayback?c=OTHER", fallback)
        assertEquals(fallback.userAgent, unknown["User-Agent"])
    }

    @Test
    fun narrowRangesForTheClientsThatNeedThem() {
        assertEquals(YTPlayerUtils.NARROW_STREAM_RANGE_BYTES, YTPlayerUtils.streamRangeBytesFor("https://x.invalid/v?c=ANDROID_VR"))
        assertEquals(YTPlayerUtils.NARROW_STREAM_RANGE_BYTES, YTPlayerUtils.streamRangeBytesFor("https://x.invalid/v?c=TVHTML5_SIMPLY_EMBEDDED_PLAYER"))
        assertEquals(YTPlayerUtils.STREAM_RANGE_BYTES, YTPlayerUtils.streamRangeBytesFor("https://x.invalid/v?c=VISIONOS"))
        assertEquals(4_096L, YTPlayerUtils.streamLength("https://x.invalid/v?clen=4096", null))
        assertNull(YTPlayerUtils.streamLength("https://x.invalid/v", null))
    }
}
