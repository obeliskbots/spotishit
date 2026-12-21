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
package com.music.spotui.ui.extensions

import android.content.Context
import com.music.spotui.extensions.ExtensionSetups
import com.music.spotui.extensions.LosslessSources
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.ui.plugins.PluginsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tells the listener, right after Lossless quality is turned on, which switched-on lossless
 * sources still need something set up outside Spotishit (an account or an API key) before they
 * play, and opens the place where that is done. Sources that are ready, and sources that declare
 * no setup, are not mentioned; when none is left, nothing is shown.
 */
object LosslessSetupNotice {

    /** Checks the switched-on lossless sources and shows the sheet over [context]'s activity when one needs setup. */
    @JvmStatic
    fun afterLosslessOn(context: Context) {
        val host = SpotishitPlugins.host ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            val pending = withContext(Dispatchers.Default) {
                runCatching {
                    ExtensionSetups.pending(host, LosslessSources.active(LosslessSources.Use.PLAYBACK))
                }.getOrDefault(emptyList())
            }
            if (pending.isNotEmpty()) show(context, pending)
        }
    }

    private fun show(context: Context, pending: List<ExtensionSetups.Pending>) {
        val first = pending.first()
        if (pending.size == 1) {
            BitNotice.show(
                context,
                title = when (first.setup.kind) {
                    ExtensionSetup.Kind.API_KEY -> "${first.name} needs an API key"
                    ExtensionSetup.Kind.ACCOUNT -> "${first.name} needs an account"
                    ExtensionSetup.Kind.OTHER -> "${first.name} needs setting up"
                },
                body = first.setup.summary + " Until then, your other sources play your songs.",
                points = first.setup.steps,
                primary = "Set up ${first.name}",
                secondary = "Later",
                onPrimary = { PluginsActivity.openPlugin(context, first.id) },
            )
        } else {
            BitNotice.show(
                context,
                title = "${pending.size} lossless sources need setting up",
                body = "Lossless is on. These sources play only after you set them up; until then, your other sources play your songs.",
                points = pending.map { it.setup.summary },
                primary = "Show them",
                secondary = "Later",
                onPrimary = { PluginsActivity.open(context, PluginsActivity.ROUTE_LOSSLESS) },
            )
        }
    }
}
