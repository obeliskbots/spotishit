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
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.extensions.LosslessSources
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.ui.plugins.PluginsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            try {
                val pending = withContext(Dispatchers.Default) {
                    runCatching {
                        ExtensionSetups.pending(host, LosslessSources.active(LosslessSources.Use.PLAYBACK)).map { inAppLanguage(context, it) }
                    }.getOrDefault(emptyList())
                }
                // The activity may have closed while the setups were read.
                if (pending.isNotEmpty()) runCatching { show(context, pending) }
            } finally {
                scope.cancel()
            }
        }
    }

    /** [pending] with its own texts translated, as far as the store's pages have translated them already. */
    private fun inAppLanguage(context: Context, pending: ExtensionSetups.Pending): ExtensionSetups.Pending {
        val setup = pending.setup
        val translated = ExtensionTranslations(ExtensionTexts.stored(context, setup.steps + setup.summary))
        return pending.copy(setup = setup.copy(summary = translated.of(setup.summary), steps = setup.steps.map(translated::of)))
    }

    private fun show(context: Context, pending: List<ExtensionSetups.Pending>) {
        val first = pending.first()
        if (pending.size == 1) {
            BitNotice.show(
                context,
                title = when (first.setup.kind) {
                    ExtensionSetup.Kind.API_KEY -> Lang.format("{} needs an API key", first.name)
                    ExtensionSetup.Kind.ACCOUNT -> Lang.format("{} needs an account", first.name)
                    ExtensionSetup.Kind.OTHER -> Lang.format("{} needs setting up", first.name)
                },
                body = Lang.format("{} Until then, your other sources play your songs.", first.setup.summary),
                points = first.setup.steps,
                primary = Lang.format("Set up {}", first.name),
                secondary = "Later",
                onPrimary = { PluginsActivity.openPlugin(context, first.id) },
            )
        } else {
            BitNotice.show(
                context,
                title = Lang.format("{} lossless sources need setting up", pending.size),
                body = "Lossless is on. These sources play only after you set them up; until then, your other sources play your songs.",
                points = pending.map { it.setup.summary },
                primary = "Show them",
                secondary = "Later",
                onPrimary = { PluginsActivity.open(context, PluginsActivity.ROUTE_LOSSLESS) },
            )
        }
    }
}
