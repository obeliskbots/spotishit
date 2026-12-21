/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/ui/replay/year/ReplayYearShareSheet.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.ui.year

import com.music.spotui.replay.compat.*

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import com.music.spotui.replay.compat.trs
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.spotui.R
import com.music.spotui.replay.ui.ReplayShareButtons
import kotlinx.coroutines.delay

/**
 * Sharing a card of the year story: the card itself, as it stood when it had
 * finished playing, not one of the ordinary Replay's posters.
 *
 * The card is laid out at full story size and drawn into a layer that the
 * preview shows scaled down, and once its artwork has had a moment to arrive
 * that layer is read back as the picture. So what is sent is what was seen,
 * at the phone's own resolution, with nothing drawn twice by hand.
 */
@Composable
fun ReplayYearShareSheet(year: ReplayYear, slide: YearSlide, onDismiss: () -> Unit) {
    val layer = rememberGraphicsLayer()
    var picture by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(year, slide) {
        // The covers on the card come from the image cache, but a frame or
        // two late; read back too soon and they are blank tiles.
        delay(SETTLE_MS)
        picture = runCatching {
            layer.toImageBitmap().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        }.getOrNull()
    }

    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
    ) {
        Text(
            text = trs(R.string.rp_share_my_replay),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.W800,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Text(
            text = trs(R.string.rp_replay_share_card_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        BoxWithConstraints(
            Modifier
                .fillMaxWidth(0.42f)
                .align(Alignment.CenterHorizontally)
                .aspectRatio(CARD_WIDTH / CARD_HEIGHT)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val captured = picture
            if (captured != null) {
                Image(
                    bitmap = captured.asImageBitmap(),
                    contentDescription = trs(R.string.rp_your_replay),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // The card at full size, shrunk to the preview; the layer it is
                // recorded into sits inside the shrinking, so it keeps every pixel.
                val scale = maxWidth / CARD_WIDTH.dp
                YearCardStill(
                    year = year,
                    slide = slide,
                    modifier = Modifier
                        .requiredSize(CARD_WIDTH.dp, CARD_HEIGHT.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .drawWithContent {
                            layer.record { this@drawWithContent.drawContent() }
                            drawLayer(layer)
                        }
                        .clipToBounds(),
                )
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }

        Spacer(Modifier.height(22.dp))

        ReplayShareButtons(
            poster = picture,
            saveLabel = "${year.year}-${slide.name.lowercase()}",
            cacheFileName = "replay-year.png",
            onDismiss = onDismiss,
        )
    }
}

/** The card's size as the picture is drawn, in dp: a phone's width, at the story's 9:16. */
private const val CARD_WIDTH = 405f
private const val CARD_HEIGHT = 720f

private const val SETTLE_MS = 1_200L
