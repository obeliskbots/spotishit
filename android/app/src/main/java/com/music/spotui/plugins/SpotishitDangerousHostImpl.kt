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
package com.music.spotui.plugins

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.dangerous.EngineTransportHost
import com.music.spotui.plugin.api.dangerous.HostUiEnvironment
import com.music.spotui.plugin.api.dangerous.SpotishitDangerousHost
import com.music.spotui.plugin.api.dangerous.WebPlaybackCoordinator
import com.music.spotui.plugin.api.v1.IPlaybackHostControl
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.RemoteCommand
import com.music.spotui.stream.ProviderBridge
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale

/** Supplies lifecycle, UI and transport adapters to explicitly approved in-process plugins. */
internal class SpotishitDangerousHostImpl(application: Application) : SpotishitDangerousHost {
    private val app = application.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var foreground = WeakReference<Activity>(null)
    private val owners = HashSet<String>()
    @Volatile private var webSnapshot = PlaybackSnapshot()

    init {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) { foreground = WeakReference(activity) }
            override fun onActivityPaused(activity: Activity) { if (foreground.get() === activity) foreground = WeakReference(null) }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) { if (foreground.get() === activity) foreground = WeakReference(null) }
        })
    }

    override fun getHostApiVersion() = PluginContract.API_VERSION
    override fun getApplicationContext(): Context = app
    override fun getActiveLocaleTag() = Locale.getDefault().toLanguageTag()

    override fun getEngineTransportHost(): EngineTransportHost = object : EngineTransportHost {
        override fun requestWebTransportOwnership(pluginId: String): Boolean = synchronized(owners) {
            if (owners.isNotEmpty() && pluginId !in owners) return false
            owners += pluginId
            true
        }
        override fun releaseWebTransportOwnership(pluginId: String, handoffToNative: Boolean) {
            synchronized(owners) { owners.remove(pluginId) }
            if (handoffToNative) SpotifyWebPlayer.beginNativeHandoff()
        }
        override fun isWebTransportOwner(pluginId: String) = synchronized(owners) { pluginId in owners }
        override fun notifyNativeSelectionHandoff(pluginId: String) { synchronized(owners) { owners.remove(pluginId) } }
        override fun notifyMediaCryptoReady(sessionId: String) = Unit
        override fun notifyMediaCryptoReleased(sessionId: String) = Unit
    }

    override fun getWebPlaybackCoordinator(): WebPlaybackCoordinator = object : WebPlaybackCoordinator {
        override fun registerWebPlaybackEngine(pluginId: String, engine: com.music.spotui.plugin.api.dangerous.DangerousWebPlaybackEngine) {
        }
        override fun unregisterWebPlaybackEngine(pluginId: String) = Unit
        override fun reportWebPlaybackState(snapshot: PlaybackSnapshot) {
            webSnapshot = snapshot
            val track = snapshot.track ?: return
            ProviderBridge.current().capture(
                JSONObject()
                    .put("type", "web-playback-state")
                    .put("trackId", track.spotifyTrackId.orEmpty())
                    .put("title", track.title)
                    .put("artists", track.artists.joinToString(", "))
                    .put("state", snapshot.state)
                    .put("positionMs", snapshot.positionMs)
                    .put("durationMs", snapshot.durationMs)
                    .put("reportableToExternalSync", snapshot.reportableToExternalSync),
            )
        }
        override fun reportWebPlaybackUnavailable(spotishitTrackId: String, reason: String) {
            ProviderBridge.current().capture(JSONObject().put("type", "web-playback-unavailable").put("trackId", spotishitTrackId).put("reason", reason))
        }
        override fun lookupTrackIdForUri(spotishitTrackId: String): String? =
            spotishitTrackId.split(':').lastOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9]{22}")) }
    }

    override fun getHostUiEnvironment(): HostUiEnvironment = object : HostUiEnvironment {
        override fun getForegroundActivity(): Activity? = foreground.get()
        override fun attachBackgroundHostView(view: View) {
            main.post {
                val root = foreground.get()?.findViewById<ViewGroup>(android.R.id.content) ?: return@post
                if (view.parent == null) root.addView(view, ViewGroup.LayoutParams(1, 1))
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        override fun detachBackgroundHostView(view: View) {
            main.post { (view.parent as? ViewGroup)?.removeView(view) }
        }
        override fun requestToast(message: String) {
            main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
        }
    }

    override fun getPlaybackControl(): IPlaybackHostControl = object : IPlaybackHostControl.Stub() {
        private fun unsupported() = PluginError(PluginContract.ErrorCode.ERROR_UNSUPPORTED, "Remote control is unavailable")
        override fun executeRemoteCommand(command: RemoteCommand?) = unsupported()
        override fun getCurrentSnapshot() = webSnapshot
        override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean) = unsupported()
        override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean) = unsupported()
        override fun setShuffle(enabled: Boolean) = unsupported()
        override fun setRepeatMode(repeatMode: Int) = unsupported()
        override fun alignQueue(queueTrackUris: List<String>?, currentIndex: Int) = unsupported()
    }
}
