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
package com.music.spotui.connect

import android.app.Activity
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.widget.EditText
import android.widget.LinearLayout
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.cast.CastChannel
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.CastDiscovery
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.tvsync.label
import com.music.spotui.ui.components.Haptics
import com.music.spotui.ui.window.ThisDevice
import com.music.spotui.update.AppNotice
import kotlin.math.roundToInt

/** The way the music takes to an output without a cable; the sheet shows its [glyph] at the end of the row. */
internal enum class OutputRoute(val glyph: Int, val label: String) {
    BLUETOOTH(ConnectGlyphs.BLUETOOTH, "Bluetooth"),
    CAST(ConnectGlyphs.CAST, SpeakerCast.OUTPUT_TYPE),
    CONNECT(ConnectGlyphs.DEVICES, "Spotify Connect"),
}

/**
 * One output the listener can choose. A [restricted] one is listed but takes no commands, [playing]
 * marks the device of the account that plays now, and [hold] runs on a long press.
 */
internal class OutputChoice(
    val key: String,
    val glyph: Int,
    val name: String,
    val route: OutputRoute? = null,
    val restricted: Boolean = false,
    val playing: Boolean = false,
    val hold: (() -> Unit)? = null,
    val choose: () -> Unit,
)

/**
 * The outputs an open Connect sheet lists, and what choosing one does: this phone and what is
 * connected to it, paired Spotishit TVs, Cast speakers on this Wi-Fi and the account's Connect
 * devices. [close] closes the sheet.
 */
@Stable
internal class ConnectPicker(private val activity: Activity, private val close: () -> Unit) {
    /** What a chosen output answered, shown under its name: that it is being connected, or why it is not. */
    class Answer(val key: String, val text: String, val failed: Boolean)

    var answer by mutableStateOf<Answer?>(null)
        private set

    private var devices by mutableStateOf<List<ConnectDevice>>(emptyList())

    /** Whether the account's devices have been read once. */
    var searched by mutableStateOf(false)
        private set

    /** Counts the changes of [ConnectState], which is no Compose state. */
    private var changes by mutableIntStateOf(0)
    private var closed = false

    /** Called when the output, the song or its quality changed. */
    fun changed() {
        changes++
    }

    /** Called when the sheet went away: an answer that arrives later has no row to stand in. */
    fun leave() {
        closed = true
    }

    /** Lists the account's devices as they were [read]. */
    fun show(read: List<ConnectDevice>) {
        devices = read
        searched = true
    }

    /** The account's device that this phone follows because it plays there, without having been chosen here. */
    private fun followed(): ConnectDevice? =
        if (ConnectState.remote() == null && RemoteFollow.live) devices.firstOrNull { it.active } else null

    /** The output the music plays on now. */
    fun current(): ConnectState.Output {
        changes
        return followed()?.let { ConnectState.Output(ConnectState.REMOTE, it.name, it.deviceType) } ?: ConnectState.output()
    }

    /** The other outputs, with [speakers] as the Cast devices found so far. */
    fun choices(speakers: List<CastDevice>): List<OutputChoice> = buildList {
        val current = current()
        val chosen = ConnectState.remote()?.id ?: followed()?.deviceId
        if (current.kind != ConnectState.PHONE) add(OutputChoice(PHONE, ConnectGlyphs.PHONE, ThisDevice.name(), choose = ::playHere))
        val local = ConnectState.local()
        for (device in ConnectState.devices()) {
            if (current.kind != ConnectState.REMOTE && device.kind == local.kind) continue
            val name = if (device.kind == local.kind) local.name else device.name
            val route = OutputRoute.BLUETOOTH.takeIf { device.kind == ConnectState.BLUETOOTH }
            add(OutputChoice("local:${device.kind}:$name", ConnectGlyphs.forLocal(device.kind), name, route) { openOutputSwitcher() })
        }
        for (tv in TvSyncStore.pairedTvs(activity)) {
            val id = TvCast.OUTPUT_PREFIX + tv.pairId
            if (id != chosen) add(OutputChoice(id, ConnectGlyphs.TV, tv.label) { playOnTv(id, tv) })
        }
        for (speaker in speakers) {
            if (speaker.outputId == chosen) continue
            val glyph = if (speaker.video) ConnectGlyphs.TV else ConnectGlyphs.SPEAKER
            val hold = if (speaker.manual) ({ askToRemove(speaker) }) else null
            add(OutputChoice(speaker.outputId, glyph, speaker.name, OutputRoute.CAST, hold = hold) { playOnSpeaker(speaker) })
        }
        for (device in devices) {
            if (device.deviceId == chosen) continue
            add(
                OutputChoice(
                    key = DEVICE + device.deviceId,
                    glyph = ConnectGlyphs.forType(device.deviceType),
                    name = device.name,
                    route = OutputRoute.CONNECT,
                    restricted = device.restricted,
                    playing = device.active,
                ) { playOnDevice(DEVICE + device.deviceId, device) },
            )
        }
    }.distinctBy { it.key }

    /** Makes [key] the listener's choice; an output that still connects does not become the output any more. */
    private fun choose(key: String) {
        chosen = key
        SpeakerCast.forgetStart()
        TvCast.forgetStart()
    }

    private fun connecting(key: String) {
        choose(key)
        answer = Answer(key, Lang.t("Connecting…"), failed = false)
    }

    /**
     * Says [text] under the output [key], or in a message when the sheet is closed already. It is empty,
     * and nothing is said, when another output was chosen meanwhile.
     */
    private fun refused(key: String, text: String) {
        if (text.isEmpty()) return
        if (closed) AppNotice.error(text) else answer = Answer(key, text, failed = true)
    }

    /** The Now Playing bar names the output that plays from now on. */
    private fun arrived() {
        if (!closed) close()
    }

    /** Brings the music back to this phone, or lets Android choose between the phone's own outputs. */
    private fun playHere() {
        followed()?.let { ConnectState.chooseRemote(it.deviceId, it.name, it.deviceType) }
        val remote = ConnectState.remote() ?: return openOutputSwitcher()
        choose(PHONE)
        close()
        when {
            remote.id.startsWith(TvCast.OUTPUT_PREFIX) -> TvCast.returnToPhone(true)
            remote.id.startsWith(SpeakerCast.OUTPUT_PREFIX) -> SpeakerCast.returnToPhone(true)
            else -> leaveDevice()
        }
    }

    /** Continues here what a Connect device plays, at its position. */
    private fun leaveDevice() {
        val trackId = currentTrackId()
        ConnectState.WORK.execute {
            val position = trackId?.let(ConnectManager::queryRemoteTrackPosition) ?: 0L
            ConnectState.clearRemote(true)
            ConnectState.MAIN.post {
                if (position > 1_500L) SongPlayer.seekTo(InsertedAds.toFileMs(position))
                if (!SongPlayer.isPlaying()) SongPlayer.play()
            }
        }
    }

    private fun playOnDevice(key: String, device: ConnectDevice) {
        val trackId = currentTrackId() ?: return refused(key, Lang.t("Pick a track to start"))
        connecting(key)
        val position = InsertedAds.toCatalogMs(SongPlayer.getCurrentPosition())
        val wasPlaying = SongPlayer.playsOrWaits()
        if (wasPlaying) SongPlayer.pause()
        val mark = ConnectState.accountMark()
        ConnectState.WORK.execute {
            val result = ConnectManager.transferToRemote(device.deviceId, trackId, position)
            ConnectState.MAIN.post {
                // A transfer answered after an account change chose a device of the previous
                // account; it does not become the output (M45).
                if (ConnectState.accountChanged(mark)) {
                    if (!closed) close()
                } else if (chosen != key) {
                    // Another output plays by now. One of the account's devices took the music from this one by itself.
                    if (result.isSuccess && chosen?.startsWith(DEVICE) != true) {
                        ConnectState.WORK.execute { ConnectManager.pauseRemote(device.deviceId) }
                    }
                } else if (result.isSuccess) {
                    ConnectState.chooseRemote(device.deviceId, device.name, device.deviceType)
                    arrived()
                } else {
                    if (wasPlaying) SongPlayer.play()
                    refused(key, Lang.t("Couldn't connect yet"))
                }
            }
        }
    }

    /** Moves the queue and the position to a paired Spotishit TV, which this phone then controls. */
    private fun playOnTv(key: String, tv: PairedTv) {
        connecting(key)
        if (SpeakerCast.active) {
            // The speaker's position carries over to the TV through the phone's player.
            val position = SpeakerCast.positionMs()
            SpeakerCast.returnToPhone(false)
            if (position != null) SongPlayer.seekTo(position)
        }
        TvCast.start(activity, tv) { ok, message -> if (ok) arrived() else refused(key, message) }
    }

    /** Plays the current song on a Cast speaker, which this phone then controls. */
    private fun playOnSpeaker(speaker: CastDevice) {
        connecting(speaker.outputId)
        val remote = ConnectState.remote()
        if (remote != null && !remote.id.startsWith(SpeakerCast.OUTPUT_PREFIX)) ConnectState.clearRemote(true)
        SpeakerCast.start(activity, speaker) { ok, message -> if (ok) arrived() else refused(speaker.outputId, message) }
    }

    private fun askToRemove(speaker: CastDevice) {
        AppAlert.builder(activity)
            .setTitle(Lang.t("Remove this speaker?"))
            .setMessage(speaker.name + " · " + speaker.host)
            .setNegativeButton(Lang.t("Cancel"), null)
            .setPositiveButton(Lang.t("Remove")) { _, _ -> CastDiscovery.removeManual(activity, speaker.id) }
            .show()
    }

    /** Asks for a speaker's name and network address, for networks where speakers are not announced. */
    fun addSpeaker() {
        fun field(hint: String) = EditText(activity).apply {
            Haptics.follow(this)
            setHint(Lang.t(hint))
            isSingleLine = true
        }
        val name = field("Name, for example Kitchen")
        val address = field("Address, for example 192.168.1.20")
        address.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val density = activity.resources.displayMetrics.density
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * density).roundToInt(), (8 * density).roundToInt(), (22 * density).roundToInt(), 0)
            addView(name)
            addView(address)
        }
        val dialog = AppAlert.builder(activity)
            .setTitle(Lang.t("Add a speaker"))
            .setView(form)
            .setNegativeButton(Lang.t("Cancel"), null)
            .setPositiveButton(Lang.t("Add"), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val typed = SpeakerAddress.read(address.text.toString())
                if (typed == null) {
                    address.error = Lang.t("Enter the speaker's address")
                } else {
                    CastDiscovery.addManual(activity, name.text.toString(), typed.host, typed.port)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    /** Opens Android's own list of the phone's outputs, or the Bluetooth settings where there is none. */
    private fun openOutputSwitcher() {
        if (Build.VERSION.SDK_INT >= 34) {
            val shown = runCatching { MediaRouter2.getInstance(activity).showSystemOutputSwitcher() }
                .onFailure { Log.w(ConnectState.TAG, "output switcher unavailable ${it.javaClass.simpleName}") }
            if (shown.getOrDefault(false)) return close()
        }
        openBluetooth()
    }

    fun openBluetooth() {
        close()
        runCatching { activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            .onFailure { AppNotice.error(Lang.t("Bluetooth settings unavailable")) }
    }

    /** What is selected here, as Connect names it: a song's id or an episode's; null for anything else. */
    private fun currentTrackId(): String? {
        val state = SongPlayer.currentState() ?: return null
        val song = state.queue.value.firstOrNull { it.id == state.songId.value } ?: return null
        return song.connectId.takeIf { TrackUri.itemUri(it) != null }
    }

    private companion object {
        const val PHONE = "phone"

        /** What the key of one of the account's Connect devices begins with. */
        const val DEVICE = "connect:"

        /** The key of the output chosen last, in this sheet or an earlier one. Main thread. */
        var chosen: String? = null
    }
}

/** The network address of a speaker as the listener typed it: a name or number, and a port if given. */
internal data class SpeakerAddress(val host: String, val port: Int) {
    companion object {
        private val HOST = Regex("[A-Za-z0-9._-]+")

        /** Reads [typed], or null when it is no address. */
        fun read(typed: String): SpeakerAddress? {
            val parts = typed.trim().split(':')
            val port = when (parts.size) {
                1 -> CastChannel.DEFAULT_PORT
                2 -> parts[1].toIntOrNull()
                else -> null
            }
            return if (port != null && port in 1..65_535 && HOST.matches(parts[0])) SpeakerAddress(parts[0], port) else null
        }
    }
}
