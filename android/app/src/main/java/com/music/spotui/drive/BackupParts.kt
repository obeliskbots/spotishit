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
package com.music.spotui.drive

import android.content.Context
import com.music.spotui.additions.Additions
import com.music.spotui.dj.DjBackup
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.scrobble.Scrobbler
import com.music.spotui.stream.SettingsBackup
import com.music.spotui.tvsync.ExtensionNotes
import com.music.spotui.tvsync.ExtensionSetup
import com.music.spotui.tvsync.SyncedExtensions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject

/** The settings in two files of the form that a backup file made in Settings has. */
internal abstract class SettingsGroupPart(kind: String, title: String, icon: String, file: String, private val look: Boolean) :
    BackupPart(kind, title, icon, file) {
    override fun collect(context: Context): ByteArray = SettingsBackup.export(context, look).toByteArray()

    override fun fingerprint(context: Context): String = SettingsBackup.fingerprint(context, look)

    override fun restore(context: Context, saved: ByteArray) = SettingsBackup.restore(context, String(saved), look)
}

/** Themes, fonts, designs, layouts and the look of the lyrics. */
internal object AppearancePart : SettingsGroupPart("appearance", "Appearance", "palette", "appearance.json", look = true)

/** Every other setting. */
internal object SettingsPart : SettingsGroupPart("backup", "Settings", "gear", "settings.json", look = false)

private val json = Json { ignoreUnknownKeys = true }

/**
 * Which extensions are installed and in which order they are asked. What the listener entered in
 * them is left to [KeysPart]. They are installed again once the app has started with the backup.
 */
internal object ExtensionsPart : BackupPart("extensions", "Extensions", "extensions", "extensions.json") {
    @Serializable
    private class Saved(val extensions: SyncedExtensions, val order: Map<String, List<String>>)

    override fun collect(context: Context): ByteArray {
        val installed = ExtensionSetup.installed(context)
        val plain = installed.copy(
            bundles = installed.bundles.map { it.copy(kvJson = null) },
            orpheon = installed.orpheon.map { it.copy(settings = emptyMap(), boolSettings = emptyMap()) },
        )
        return json.encodeToString(Saved.serializer(), Saved(plain, ExtensionSetup.order(context))).toByteArray()
    }

    override fun restore(context: Context, saved: ByteArray) {
        val content = json.decodeFromString(Saved.serializer(), String(saved))
        if (content.order.isNotEmpty()) ExtensionSetup.setOrder(context, content.order)
        DriveRestore.installLater(context, content.extensions)
    }
}

/** The songs the listener added to playlists of others, which only the phone knows. */
internal object PlaylistsPart : BackupPart("playlists", "Playlists", "playlist", "playlists.json") {
    override fun collect(context: Context): ByteArray = Additions.collect(context).toString().toByteArray()

    override fun restore(context: Context, saved: ByteArray) = Additions.apply(context, JSONObject(String(saved)))
}

/**
 * What a listener typed in or signed in for: the DJ with its API keys, the scrobbling accounts and
 * the settings of extensions. The sign-in to Spotify, and the extensions that work with it, are
 * never included.
 */
internal object KeysPart : BackupPart("keys", "API keys", "key", "keys.json", hidden = true) {
    private const val DJ = "dj"
    private const val SCROBBLING = "scrobbling"
    private const val EXTENSIONS = "extensions"

    override fun collect(context: Context): ByteArray = content(context, withSettings(context))

    private fun content(context: Context, extensions: SyncedExtensions): ByteArray = JSONObject()
        .put(DJ, DjBackup.collect(context))
        .put(SCROBBLING, Scrobbler.accounts(context))
        .put(EXTENSIONS, JSONObject(json.encodeToString(SyncedExtensions.serializer(), extensions)))
        .toString().toByteArray()

    /** Stands for what the listener entered and, after a space, for everything. */
    override fun fingerprint(context: Context): String {
        val extensions = withSettings(context)
        val entered = extensions.copy(bundles = extensions.bundles.map { it.copy(kvJson = it.kvJson?.let(ExtensionNotes::without)) })
        return digest(content(context, entered)) + " " + digest(content(context, extensions))
    }

    /** What the listener entered is saved soon, new notes of the extensions as often as the listening history. */
    override fun due(saved: String, fingerprint: String, ageMs: Long): Boolean =
        fingerprint.substringBefore(' ') != saved.substringBefore(' ') ||
            fingerprint != saved && ageMs !in 0L until ListeningPart.pauseMs

    private fun withSettings(context: Context): SyncedExtensions = ExtensionSetup.installed(context).let { all ->
        all.copy(bundles = all.bundles.filter { it.id in WITHOUT_SPOTIFY })
    }

    /** What [saved] does not hold stays as it is. */
    override fun restore(context: Context, saved: ByteArray) {
        val content = JSONObject(String(saved))
        content.optJSONObject(DJ)?.let { DjBackup.apply(context, it) }
        content.optJSONObject(SCROBBLING)?.let { Scrobbler.applyAccounts(context, it) }
        content.optJSONObject(EXTENSIONS)?.let {
            DriveRestore.installLater(context, json.decodeFromString(SyncedExtensions.serializer(), it.toString()))
        }
    }

    /**
     * The extensions whose settings hold no part of the sign-in to Spotify. What an extension that is not
     * known here keeps in its settings cannot be told, so it is set up again on a new phone.
     */
    private val WITHOUT_SPOTIFY = setOf(
        ProviderDefaults.YOUTUBE_ID,
        ProviderDefaults.JIOSAAVN_ID,
        ProviderDefaults.NCM_ID,
        ProviderDefaults.MONOCHROME_ID,
        ProviderDefaults.QOBUZ_ID,
        ProviderDefaults.TIDAL_ID,
        ProviderDefaults.ARCOD_ID,
        ProviderDefaults.SPOTIFLAC_ID,
        ProviderDefaults.LOSSLESS_FLAC_ID,
        "com.music.spotui.plugin.webdav",
    )
}

internal fun digest(content: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
