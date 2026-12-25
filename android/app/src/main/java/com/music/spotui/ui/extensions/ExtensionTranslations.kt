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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.lyrics.LyricsTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How the texts that extensions wrote are shown: in the app language, or as they are. */
internal val LocalExtensionText = staticCompositionLocalOf<(String) -> String> { { it } }

/** [text], written by an extension, as the current page shows it. */
@Composable
internal fun xt(text: String): String = LocalExtensionText.current(text)

/** Translations of texts that extensions wrote, by the original text. */
internal class ExtensionTranslations(private val known: Map<String, String> = emptyMap()) {
    /** The translation of [text], or [text] itself when there is none. */
    fun of(text: String): String = known[text]?.takeIf { LyricsTranslator.differs(text, it) } ?: text

    /** True when [text] is shown in other words than its own. */
    fun has(text: String): Boolean = LyricsTranslator.differs(text, known[text])

    fun plus(found: Map<String, String>) = ExtensionTranslations(known + found)
}

/**
 * The translations of [texts] into the app language ([ExtensionTexts]). Those kept on the phone are
 * there at once or shortly after; new ones follow when the translator has answered. Empty while the
 * listener has turned the translation off. [names] stay as they are.
 */
@Composable
internal fun rememberExtensionTranslations(texts: List<String>, names: List<String>): ExtensionTranslations {
    val context = LocalContext.current
    //noinspection RememberReturnType
    remember { ExtensionTexts.load(context) }
    val on by ExtensionTexts.on.collectAsState()
    var found by remember { mutableStateOf(ExtensionTranslations(ExtensionTexts.inMemory(texts))) }
    LaunchedEffect(texts, on) {
        if (!on || texts.isEmpty()) return@LaunchedEffect
        val stored = withContext(Dispatchers.IO) { ExtensionTexts.stored(context, texts) }
        found = found.plus(stored)
        val translated = withContext(Dispatchers.IO) {
            runCatching { ExtensionTexts.translate(context, texts, names) }.getOrDefault(emptyMap())
        }
        found = found.plus(translated)
    }
    return if (on) found else ExtensionTranslations()
}

/** The texts of [listings] that the lists and notices of the store show. */
internal fun listedTexts(listings: List<ExtensionListing>): List<String> =
    listings.flatMap { listOfNotNull(it.tagline, it.statusText, it.setup?.summary) + it.setup?.steps.orEmpty() }
        .distinct().filter(ExtensionTexts::worthSending)
