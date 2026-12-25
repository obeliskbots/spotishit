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

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer

/**
 * Lets the player of a video without sound sleep until its decoder has a picture or the next picture
 * is due. By default it looks for one every 10 milliseconds, which for the usual 24 pictures a second
 * is four times for each.
 *
 * The player can only sleep when the decoder reports by itself. Media3 has decoders do so from
 * Android 12 on; before that it has to be asked for.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal fun ExoPlayer.Builder.wokenByPictures(context: Context): ExoPlayer.Builder =
    setRenderersFactory(
        DefaultRenderersFactory(context)
            .forceEnableMediaCodecAsynchronousQueueing()
            .setEnableMediaCodecVideoRendererDurationToProgressUs(true),
    ).experimentalSetDynamicSchedulingEnabled(true)
