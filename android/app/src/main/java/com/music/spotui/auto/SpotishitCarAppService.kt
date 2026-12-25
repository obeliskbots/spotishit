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

package com.music.spotui.auto

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.annotation.OptIn
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Spotishit's Android Auto screens drawn with the car's templates (the Car App Library): tabs,
 * lists with covers, the player, the queue and lyrics, in the listener's colours.
 *
 * Hosts that support templated media apps (car API level 8 and later) open this service; older
 * hosts use the media library of PlaybackService directly. Both show the same library tree and
 * play through the same session, so voice requests ("play my road trip playlist on Spotishit")
 * keep going to the session either way.
 */
@UnstableApi
class SpotishitCarAppService : CarAppService() {

    /**
     * Only Android Auto and the in-car template hosts may open the screens. Builds that can be
     * debugged also accept the Desktop Head Unit and test hosts.
     */
    override fun createHostValidator(): HostValidator {
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable) return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        return HostValidator.Builder(applicationContext)
            .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
            // The certificate current Android Auto releases are signed with, which the library's
            // list does not name yet (read from Android Auto 18.1 on 2026-12-15).
            .addAllowedHost(ANDROID_AUTO, ANDROID_AUTO_CERT_SHA256)
            .build()
    }

    /** The car may draw these screens in the listener's colours rather than its own theme. */
    @OptIn(ExperimentalCarApi::class)
    override fun getCarAppThemeSource(): Int = THEME_SOURCE_APP

    override fun onCreateSession(sessionInfo: SessionInfo): Session = SpotishitCarSession()

    private companion object {
        const val ANDROID_AUTO = "com.google.android.projection.gearhead"
        const val ANDROID_AUTO_CERT_SHA256 = "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295"
    }
}

/**
 * One car session: connects to the playback session, hands its token to the car host (which the
 * player template needs) and starts on the tabs. When the car asks for the player (a tap on its
 * mini player or media card), the player opens above the tabs.
 */
@UnstableApi
class SpotishitCarSession : Session() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var link: CarLink? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
                link?.release()
                link = null
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val link = CarLink(carContext).also { this.link = it }
        scope.launch {
            link.registerWithCar(carContext, "start")
            Log.i(TAG, "Car screens ready (car API ${carContext.carAppApiLevel})")
            // The player template needs the token, so a car that asked for the player at start
            // gets it once the token is in place.
            if (intent.action in PLAYER_ACTIONS) CarPlayerScreen.show(carContext, link)
        }
        return CarHomeScreen(carContext, link)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val link = link ?: return
        if (intent.action in PLAYER_ACTIONS) CarPlayerScreen.show(carContext, link)
    }

    private companion object {
        const val TAG = "SpotishitCar"
        /** Sent by the car's mini player and media card to open the player (older hosts use the other two). */
        val PLAYER_ACTIONS = setOf(
            "androidx.car.app.media.action.SHOW_MEDIA_PLAYBACK",
            "androidx.car.app.media.MEDIA_SHOW_PLAYBACK_VIEW",
            "MEDIA_SHOW_PLAYBACK_VIEW",
        )
    }
}
