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

package com.music.spotui.ui.screens

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NowLayout
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.accentOnDark
import com.music.spotui.ui.theme.ZiroAccent

/** The current audio output route name for the Connect indicator (BT name if
 *  connected, else Headphones / This device). Uses AudioDeviceInfo.productName
 *  which needs no Bluetooth permission. */
internal fun currentAudioRoute(context: Context): String {
    return try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val bt = outs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                // Hearing aid, Bluetooth LE headset and LE speaker; named on newer Android only.
                it.type == 23 || it.type == 26 || it.type == 27
        }
        if (bt != null) return bt.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
        val wired = outs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
        }
        Lang.t(if (wired != null) "Headphones" else "This device")
    } catch (e: Exception) {
        Lang.t("This device")
    }
}

/** [currentAudioRoute], read again whenever an output is connected or removed. */
@Composable
internal fun rememberAudioRoute(context: Context): String {
    var route by remember { mutableStateOf(currentAudioRoute(context)) }
    DisposableEffect(context) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        val callback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
                route = currentAudioRoute(context)
            }

            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) {
                route = currentAudioRoute(context)
            }
        }
        audio?.registerAudioDeviceCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose { audio?.unregisterAudioDeviceCallback(callback) }
    }
    return route
}

/** The bottom line of Now Playing: the output device, the song meaning, Share and the queue. */
@Composable
fun PlayerConnectRow(
    navController: NavController,
    context: Context,
    currentTrack: SongsModel?,
    modifier: Modifier = Modifier,
) {
    // The layout option takes away the device and Share. The queue has no other button here, so it stays.
    val withoutShare = NowLayout.hideShare()
    // A paired TV that is the output is named here, as a Connect device is in the official app.
    val tvOutput by com.music.spotui.tvsync.TvCast.activeName.collectAsState()
    val localRoute = rememberAudioRoute(context)
    val routeName = tvOutput?.let { Lang.format("Playing on {}", it) } ?: localRoute
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 25.dp, vertical = 4.dp),
    ) {
        // Device / Spotify Connect indicator in the accent colour. Tapping it opens the
        // device picker, where a paired TV or this phone can be chosen.
        if (withoutShare) Spacer(Modifier) else Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp).clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { com.music.spotui.connect.ConnectSheet.show() },
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_devices),
                tint = accentOnDark(ZiroAccent),
                modifier = Modifier.size(18.dp),
                contentDescription = "Device",
            )
            Text(
                text = routeName,
                color = accentOnDark(ZiroAccent),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .widthIn(max = 170.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Song meaning from Genius (the light bulb); hidden in Settings > Now Playing layout.
            if (currentTrack != null && !com.music.spotui.stream.NowLayout.hideMeaning() && com.music.spotui.meaning.SongMeanings.canExplain(currentTrack)) {
                Icon(
                    imageVector = com.music.spotui.meaning.MeaningIcon,
                    tint = Color.White,
                    modifier = Modifier
                        .size(22.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            com.music.spotui.meaning.SongMeanings.open(
                                currentTrack.title,
                                currentTrack.singer,
                                currentTrack.spotifyTrackId.orEmpty(),
                                currentTrack.album.orEmpty(),
                                currentTrack.durationMs.toLong(),
                            )
                        },
                    contentDescription = "Song meaning",
                )
                Spacer(modifier = Modifier.width(28.dp))
            }
            if (!withoutShare) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_share),
                    tint = Color.White,
                    modifier = Modifier
                        .size(20.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            val link = currentTrack?.spotifyTrackId
                                ?.takeIf { it.isNotBlank() }
                                ?.let { "https://open.spotify.com/track/$it" }
                                ?: com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentTrack?.url)
                                    ?.let { com.music.spotui.podcast.EpisodePages.link(it) }
                                ?: "${currentTrack?.title ?: ""} ${currentTrack?.singer ?: ""}".trim()
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, link)
                            }
                            context.startActivity(Intent.createChooser(send, "Share"))
                        },
                    contentDescription = "Share",
                )
                Spacer(modifier = Modifier.width(28.dp))
            }
            Icon(
                imageVector = MenuGlyphs.Queue,
                tint = Color.White,
                modifier = Modifier
                    .size(21.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { QueueSheetState.open() },
                contentDescription = "Queue",
            )
        }
    }
}
