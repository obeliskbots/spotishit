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
package com.music.spotui.stream

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import com.music.spotui.auto.CarDevice
import com.music.spotui.connect.ConnectManager
import com.music.spotui.playcount.PlayCountMirror
import com.music.spotui.playcount.PlayCountSettings

/**
 * Builds the Spotify Sync settings section and Connect toggle inside Settings > Account.
 */
object ConnectSettingsUi {
    @JvmStatic
    fun summary(context: Context): String =
        if (ConnectManager.isConnectEnabled(context)) {
            Lang.t("Spotify Connect is on")
        } else {
            Lang.t("Spotify Connect is off")
        }

    @JvmStatic
    fun append(context: Context, column: LinearLayout) {
        ConnectManager.init(context)
        PlaybackSettingsUi.section(context, column, Lang.t("Spotify Connect"))
        val card = PlaybackSettingsUi.card(context)
        val status = PlaybackSettingsUi.status(context)
        card.addView(status)
        PlaybackSettingsUi.divider(context, card)
        val toggle: Switch = PlaybackSettingsUi.toggle(
            context,
            card,
            Lang.t("Spotify Connect"),
            Lang.t(if (CarDevice.isCar(context)) "Show this car in Spotify Connect" else "Show this phone in Spotify Connect"),
            ConnectManager.isConnectEnabled(context),
        ) { _, checked ->
            ConnectManager.setConnectEnabled(context, checked)
        }
        toggle.isChecked = ConnectManager.isConnectEnabled(context)
        PlaybackSettingsUi.divider(context, card)
        val countStatus = PlaybackSettingsUi.status(context)
        val countToggle: Switch = PlaybackSettingsUi.toggle(
            context,
            card,
            Lang.t("Count plays on Spotify"),
            Lang.t("Songs you play are also played silently by Spotify's Web Player, so they show in your Spotify history and stats. Uses a little extra data and memory."),
            PlayCountSettings.enabled(context),
        ) { _, checked ->
            PlayCountSettings.setEnabled(context, checked)
        }
        countToggle.isChecked = PlayCountSettings.enabled(context)
        card.addView(countStatus)
        PlaybackSettingsUi.divider(context, card)
        val adsToggle: Switch = PlaybackSettingsUi.toggle(
            context,
            card,
            Lang.t("Leave out advertisements"),
            Lang.t("The Web Player used for counting skips advertisements between songs and declines advertising and tracking hosts. An advertisement it still gets is ended quickly, muted, so it moves on to your song."),
            PlayCountSettings.leaveOutAds(context),
        ) { _, checked ->
            PlayCountSettings.setLeaveOutAds(context, checked)
        }
        adsToggle.isChecked = PlayCountSettings.leaveOutAds(context)

        val handler = Handler(Looper.getMainLooper())
        val refresh = object : Runnable {
            override fun run() {
                val current = ConnectManager.queryStatus()
                status.text = current.statusText
                PlaybackSettingsUi.dot(context, status, current.ready)
                countStatus.text = PlayCountMirror.statusText(context)
                if (card.isAttachedToWindow) {
                    handler.postDelayed(this, 1000L)
                }
            }
        }
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                handler.removeCallbacks(refresh)
                handler.post(refresh)
            }

            override fun onViewDetachedFromWindow(view: View) {
                handler.removeCallbacks(refresh)
            }
        })
        refresh.run()
        PlaybackSettingsUi.add(context, column, card)
    }
}
